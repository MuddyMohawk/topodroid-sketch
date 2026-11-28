package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.store.AssetStore;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchMediaLinks;
import com.topodroid.store.StoreException;
import com.topodroid.store.TdrCodec;
import com.topodroid.store.Tx;
import com.topodroid.types.PlotType;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Maps project media to the names used by the camera, drawing codec and native survey ZIP. */
public final class SurveyAssets {
  private SurveyAssets() { }

  static boolean ready(SQLiteDatabase db) {
    try (Cursor c = db.rawQuery("SELECT 1 FROM meta WHERE key='media_authority' AND value='assets'", null)) {
      return c.moveToFirst();
    }
  }

  private static final class Link {
    final String table, column, name;
    final int kind;
    final long id, asset;
    final boolean optional;
    Link(String table, String column, long id, long asset, String name, int kind, boolean optional) throws IOException {
      checkName(name);
      this.table = table;
      this.column = column;
      this.id = id;
      this.asset = asset;
      this.name = name;
      this.kind = kind;
      this.optional = optional;
    }
    long current(Tx tx) {
      String owner = table.equals("sketch_item") ? table : table+"_live";
      try (Cursor c = tx.db().rawQuery("SELECT "+column+" FROM "+owner+" WHERE id=?",new String[]{Long.toString(id)})) {
        if (!c.moveToFirst()) throw new StoreException("Media owner disappeared: " + name);
        return c.getLong(0);
      }
    }

    void set(Tx tx, long value) {
      ContentValues v = new ContentValues();
      v.put(column, value);
      if (table.equals("sketch_item")) SketchMediaLinks.updateExisting(tx,id,v);
      else DataHelper.rowUpdate(tx,table,id,v);
    }
  }

  static void checkName(String name) throws IOException {
    if (name == null || name.isEmpty() || name.equals(".") || name.equals("..") || name.indexOf('/') >= 0
        || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0) throw new IOException("Invalid media filename");
  }

  private static List<Link> links(SQLiteDatabase db, Map<String,File> sourcePhotos, boolean includeDeletedItems) throws IOException {
    List<Link> links = new ArrayList<>();
    // Some cameras saved section images under the plot name even when a photo row also exists.
    try (Cursor c = db.rawQuery("SELECT f.id,f.asset_id,f.format,p.name,p.section_jpg_asset_id,p.section_png_asset_id"
        + " FROM photo_live f LEFT JOIN plot_live p ON p.id=f.plot_id AND f.reftype=? ORDER BY f.id",
        new String[]{Integer.toString(MediaInfo.TYPE_XSECTION)})) {
      while (c.moveToNext()) {
        boolean png = c.getInt(2) == PhotoInfo.FORMAT_PNG;
        String ext = png ? ".png" : ".jpg";
        String name = c.getLong(0) + ext;
        if (!c.isNull(3)) {
          String section = c.getString(3) + ext;
          boolean sharesPlotFile = sourcePhotos == null
              ? !c.isNull(1) && c.getLong(1) == c.getLong(png ? 5 : 4)
              : !sourcePhotos.containsKey(name) && sourcePhotos.containsKey(section);
          if (sharesPlotFile) name = section;
        }
        links.add(new Link("photo","asset_id",c.getLong(0),c.getLong(1),name,AssetStore.PHOTO,false));
      }
    }
    try (Cursor c = db.rawQuery("SELECT id,asset_id,reftype FROM audio_live ORDER BY id",null)) {
      while (c.moveToNext()) links.add(new Link("audio","asset_id",c.getLong(0),c.getLong(1),
          MediaInfo.getMediaName(c.getLong(0),c.getInt(2)) + ".wav",AssetStore.AUDIO,false));
    }
    try (Cursor c = db.rawQuery("SELECT id,type,name,section_jpg_asset_id,section_png_asset_id FROM plot_live ORDER BY id",null)) {
      while (c.moveToNext()) if (PlotType.isAnySection(c.getLong(1))) {
        links.add(new Link("plot","section_jpg_asset_id",c.getLong(0),c.getLong(3),c.getString(2)+".jpg",AssetStore.PHOTO,true));
        links.add(new Link("plot","section_png_asset_id",c.getLong(0),c.getLong(4),c.getString(2)+".png",AssetStore.PHOTO,true));
      }
    }
    try (Cursor c = db.rawQuery("SELECT id,scrap,codec,data,link_asset_id FROM "
        + (includeDeletedItems ? "sketch_item" : "sketch_item_live") + " WHERE kind=80"
        + " AND (symbol='reference' OR symbol LIKE '%:reference') ORDER BY id",null)) {
      while (c.moveToNext()) {
        String name = new TdrCodec.Item(c.getInt(2),c.getInt(1),c.getBlob(3)).referenceName();
        if (name != null) links.add(new Link("sketch_item","link_asset_id",c.getLong(0),c.getLong(4),
            name,AssetStore.REFERENCE_IMAGE,false));
      }
    }
    return links;
  }

  private static Map<String,File> entries(File directory) throws IOException {
    Map<String,File> result = new LinkedHashMap<>();
    if (!directory.exists()) return result;
    File[] files = directory.listFiles();
    if (files == null) throw new IOException("Cannot list media directory " + directory);
    for (File file : files) if (file.isFile()) {
      if (!directory.getCanonicalFile().equals(file.getCanonicalFile().getParentFile()))
        throw new IOException("Media file outside project: " + file.getName());
      result.put(file.getName(),file);
    }
    return result;
  }

  static void convertLegacy(ProjectStore project, String survey) throws IOException {
    if (ready(project.db())) return;
    File directory = new File(project.db().getPath()).getParentFile();
    checkName(survey);
    String original = com.topodroid.store.SketchCutover.originalSurveyName(project.db(),survey);
    File note = com.topodroid.store.SketchCutover.pendingFile(new File(directory,"note"),original,survey,".txt");
    if (note.exists() && !note.isFile()) throw new IOException("Cannot read survey note "+note.getName());
    importFiles(project,entries(new File(directory,"photo")),entries(new File(directory,"audio")),
        note.isFile() ? note : null);
  }

  /** Import individual files atomically. Existing owner links are receipts when conversion resumes. */
  static void importFiles(ProjectStore project, Map<String,File> photos, Map<String,File> audios, File note)
      throws IOException {
    AssetStore assets = new AssetStore(project);
    Set<String> usedPhotos = new HashSet<>(), usedAudio = new HashSet<>();
    Set<String> missing = new java.util.LinkedHashSet<>();
    Map<String,Long> copiedPhotos = new LinkedHashMap<>();
    for (Link link : links(project.db(),photos,true)) {
      boolean audio = link.kind == AssetStore.AUDIO;
      (audio ? usedAudio : usedPhotos).add(link.name);
      if (link.asset > 0) {
        if (link.kind == AssetStore.PHOTO) copiedPhotos.put(link.name,link.asset);
        continue;
      }
      File file = (audio ? audios : photos).get(link.name);
      if (file == null) { if (!link.optional) missing.add(link.name); continue; }
      long asset = project.write(tx -> {
        long current = link.current(tx);
        if (current > 0) return current;
        long existing = link.kind == AssetStore.REFERENCE_IMAGE ? AssetStore.namedAsset(tx.db(),link.name,link.kind)
            : link.kind == AssetStore.PHOTO ? copiedPhotos.getOrDefault(link.name,0L) : 0;
        long result = existing > 0 ? existing : copy(assets,file,link.kind,link.name);
        link.set(tx,result);
        return result;
      });
      if (link.kind == AssetStore.PHOTO) copiedPhotos.put(link.name,asset);
    }
    for (Map<String,File> files : java.util.Arrays.asList(photos,audios)) {
      Set<String> used = files == photos ? usedPhotos : usedAudio;
      for (Map.Entry<String,File> entry : files.entrySet()) {
        String name = entry.getKey();
        if (used.contains(name)) continue;
        project.write(tx -> {
          long existing = AssetStore.namedAsset(tx.db(),name,AssetStore.OTHER);
          if (existing == 0) copy(assets,entry.getValue(),AssetStore.OTHER,name);
          else if (!assets.matches(existing,entry.getValue()))
            throw new IOException("Different attachments share the archive filename " + name);
          return null;
        });
      }
    }
    SketchMediaLinks.convert(project);
    String text = note == null ? null : readNote(note);
    project.write(tx -> {
      if (ready(tx.db())) return null;
      if (text != null) setNote(tx,text);
      if (!missing.isEmpty()) tx.db().execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('missing_media_notice',?)",
          new Object[]{android.text.TextUtils.join("\n",missing)});
      tx.db().execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES('media_authority','assets')");
      return null;
    });
  }

  private static String readNote(File file) throws IOException {
    try (InputStream in = new FileInputStream(file); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) != -1) bytes.write(buffer,0,n);
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
    }
  }

  private static long copy(AssetStore assets, File file, int kind, String name) throws IOException {
    checkName(name);
    String ext = name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
    if (!ext.matches("[a-z0-9]+")) ext = "bin";
    return assets.put(file,kind,ext,name);
  }

  static String takeMissingNotice(ProjectStore project) {
    try (Cursor c = project.db().rawQuery("SELECT value FROM meta WHERE key='missing_media_notice'",null)) {
      if (!c.moveToFirst()) return null;
    }
    return project.write(tx -> {
      try (Cursor c = tx.db().rawQuery("SELECT value FROM meta WHERE key='missing_media_notice'",null)) {
        if (!c.moveToFirst()) return null;
        String message = c.getString(0);
        tx.db().delete("meta","key='missing_media_notice'",null);
        return message;
      }
    });
  }

  private static ProjectRegistry.Connection project(long sid) {
    ProjectRegistry.Connection connection = TopoDroidApp.mData.db(sid);
    if (connection.store == null) {
      connection.close();
      throw new StoreException("Project is unavailable");
    }
    return connection;
  }

  static String mediaPath(long sid, String table, String column, long id) {
    try (ProjectRegistry.Connection p = project(sid);
         Cursor c = p.database.rawQuery("SELECT " + column + " FROM " + table + "_live WHERE id=?",
             new String[]{Long.toString(id)})) {
      if (c.moveToFirst() && !c.isNull(0)) {
        File file = new AssetStore(p.store).file(c.getLong(0));
        if (file != null) return file.getPath();
      }
      return null;
    }
  }

  public static String photoPath(long sid, long photoId) {
    return mediaPath(sid,"photo","asset_id",photoId);
  }

  static String photoPath(PhotoInfo photo) {
    return photoPath(photo.sid,photo.id);
  }

  static String scratch(String ext) {
    return PendingCapture.scratch(ext).getPath();
  }

  static boolean savePhoto(long sid, long id, long item, String title, String date, String comment,
                           int camera, String code, int type, int format, String staging) {
    return savePhoto(sid,id,item,title,date,comment,camera,code,type,format,staging,null);
  }

  static boolean savePhoto(long sid,long id,long item,String title,String date,String comment,
                           int camera,String code,int type,int format,String staging,DrawingPhotoPath point) {
    try {
      PendingCapture.save(sid,"photo",id,item,type,format,title,date,comment,camera,code,new File(staging),point);
      return true;
    } catch (StoreException e) { TDToast.makeBad(e.getMessage()); return false; }
  }

  static void saveSection(long sid, long plotId, File file, MediaManager camera) {
    PendingCapture.save(sid,"section",-1,plotId,MediaInfo.TYPE_XSECTION,PhotoInfo.FORMAT_JPEG,
        camera.getTitle(),com.topodroid.util.TDUtil.currentDateTime(),camera.getComment(),camera.getCamera(),"",file,null);
  }

  static String saveAudio(long sid, long id, long item, int refType, File file) {
    return saveAudio(sid,id,item,refType,file,null);
  }

  static String saveAudio(long sid,long id,long item,int refType,File file,DrawingAudioPath point) {
    long asset = PendingCapture.save(sid,"audio",id,item,refType,0,null,com.topodroid.util.TDUtil.currentDate(),null,0,null,file,point);
    try (ProjectRegistry.Connection p = project(sid)) { return new AssetStore(p.store).file(asset).getPath(); }
  }

  static long installCapture(DataHelper data, ProjectStore store, Tx tx, long sid, org.json.JSONObject job, File file) throws Exception {
    long id = job.getLong("id"), item = job.getLong("owner");
    int type = job.getInt("role"), format = job.getInt("format"), camera = job.getInt("camera");
    String date = job.optString("date",null), title = job.optString("title",null);
    String comment = job.optString("comment",""), code = job.optString("code","");
    if (!data.isSurveyMutable(sid,"saveCapture")) throw new StoreException("Survey is immutable");
    if (type == MediaInfo.TYPE_SHOT || type == MediaInfo.TYPE_PLOT || type == MediaInfo.TYPE_XSECTION) {
      String table = type == MediaInfo.TYPE_SHOT ? "shot_live" : "plot_live";
      try (Cursor owner = tx.db().rawQuery("SELECT 1 FROM "+table+" WHERE id=?",new String[]{Long.toString(item)})) {
        if (!owner.moveToFirst()) throw new IOException("The capture owner is missing");
      }
    }
    if (job.has("station")) {
      try (Cursor c = tx.db().rawQuery("SELECT label FROM station_live WHERE id=?",new String[]{job.getString("station")})) {
        if (!c.moveToFirst()) throw new IOException("The capture station was deleted");
        title = c.getString(0);
      }
    }
    AssetStore assets = new AssetStore(store);
    if ("audio".equals(job.getString("kind"))) {
      data.updateAudio(sid,id,item,date,type);
      long asset = assets.put(file,AssetStore.AUDIO,"wav");
      new Link("audio","asset_id",id,0,file.getName(),AssetStore.AUDIO,false).set(tx,asset);
      return asset;
    }
    if ("section".equals(job.getString("kind"))) {
      long row = -1;
      try (Cursor c = tx.db().rawQuery("SELECT f.id FROM photo_live f JOIN plot_live p ON p.id=f.plot_id"
          + " WHERE p.id=? AND f.reftype=? AND f.format=? AND f.asset_id IS p.section_jpg_asset_id ORDER BY f.id LIMIT 1",
          new String[]{Long.toString(item),Integer.toString(type),Integer.toString(format)})) {
        if (c.moveToFirst()) row = c.getLong(0);
      }
      row = data.insertOrUpdatePhoto(sid,row,item,title,date,comment,camera,code,type,format);
      if (row < 0) throw new IOException("Could not record section photo");
      long asset = assets.put(file,AssetStore.PHOTO,"jpg");
      new Link("plot","section_jpg_asset_id",item,0,file.getName(),AssetStore.PHOTO,true).set(tx,asset);
      new Link("photo","asset_id",row,0,file.getName(),AssetStore.PHOTO,false).set(tx,asset);
      return asset;
    }
    boolean station = type == MediaInfo.TYPE_STATION && format == PhotoInfo.FORMAT_JPEG;
    long row = -1;
    if (station) {
      try (Cursor current = tx.db().rawQuery("SELECT f.id FROM stations_live s JOIN photo_live f ON f.id=s.photoId"
          + " WHERE s."+DataHelper.DETAILS_FOR_LABEL+" AND f.reftype=?",new String[]{title,Integer.toString(type)})) {
        if (current.moveToFirst()) row = current.getLong(0);
      }
    }
    if (row >= 0) {
      ContentValues replacement = data.makePhotoContentValues(-1,item,com.topodroid.util.TDStatus.NORMAL,
          "",date,comment,camera,code,type,format);
      DataHelper.rowUpdate(tx,"photo",row,replacement);
    } else {
      row = data.insertPhotoRecord(sid,id,item,type==MediaInfo.TYPE_STATION ? "" : title,date,comment,camera,code,type,format);
      if (row < 0) throw new IOException("Could not record photo");
    }
    if (station) {
      ContentValues link = new ContentValues();
      link.put("photoId",row);
      DataHelper.rowUpdate(tx,"stations",title,link);
    } else if (type==MediaInfo.TYPE_STATION && title!=null && !title.isEmpty()) {
      ContentValues owner=new ContentValues();
      owner.put("station_id",com.topodroid.store.StationSchema.stationId(tx,title));
      tx.update("photo",row,owner);
    }
    String ext = format == PhotoInfo.FORMAT_PNG ? "png" : "jpg";
    long asset = assets.put(file,AssetStore.PHOTO,ext);
    new Link("photo","asset_id",row,0,row+"."+ext,AssetStore.PHOTO,false).set(tx,asset);
    return asset;
  }

  static String readNote(String survey) {
    try (ProjectRegistry.Connection p = project(TopoDroidApp.mData.getSurveyId(survey))) { return note(p.database); }
  }

  static void writeNote(String survey, String text, boolean append) {
    DataHelper data = TopoDroidApp.mData;
    try (ProjectRegistry.Connection p = data.db(data.getSurveyId(survey))) {
      if (p.store == null) throw StoreException.unavailable();
      p.store.write(tx -> {
        String previous = append && text != null ? note(tx.db()) : null;
        setNote(tx,previous == null ? text : previous + text);
        return null;
      });
    }
  }

  private static void setNote(com.topodroid.store.Tx tx, String text) {
    android.content.ContentValues values = new android.content.ContentValues();
    values.put("note",text);
    com.topodroid.store.SurveySchema.updateHeader(tx,values);
  }

  static String note(SQLiteDatabase db) {
    try (Cursor c = db.rawQuery("SELECT note FROM survey_live",null)) { return c.moveToFirst() ? c.getString(0) : null; }
  }

  static Map<String,File> archiveEntries(ProjectStore project) throws IOException {
    Map<String,File> files = new LinkedHashMap<>();
    AssetStore assets = new AssetStore(project);
    for (Link link : links(project.db(),null,false)) if (link.asset > 0) add(files,assets,link.name,link.asset);
    try (Cursor c = project.db().rawQuery("SELECT id,legacy_name FROM asset_live WHERE kind=? ORDER BY id",
        new String[]{Integer.toString(AssetStore.OTHER)})) {
      while (c.moveToNext()) add(files,assets,c.getString(1),c.getLong(0));
    }
    return files;
  }

  private static void add(Map<String,File> files, AssetStore assets, String name, long id) throws IOException {
    checkName(name);
    File file = assets.file(id);
    if (file == null) throw new IOException("Asset pending: " + name);
    if (!assets.verify(id)) throw new IOException("Media checksum mismatch: " + name);
    File prior = files.put(name,file);
    if (prior != null && !prior.equals(file) && !assets.matches(id,prior))
      throw new IOException("Two media attachments require the same archive name: " + name);
  }
}
