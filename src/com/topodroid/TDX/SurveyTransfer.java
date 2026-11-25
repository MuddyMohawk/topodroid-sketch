package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.store.ProjectStore;
import com.topodroid.util.TDLog;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Splits and moves commit the destination before removing any source rows or files. */
final class SurveyTransfer {
  private final SQLiteDatabase source, target;
  private final ProjectStore fromStore, toStore;
  private final long oldSid, sid, first;
  private final boolean split;
  private final Map<String,List<Long>> copied = new HashMap<>();
  private final Map<File,File> files = new HashMap<>();
  private final Map<Long,Long> transferredAssets = new HashMap<>();
  private final Set<String> stations = new HashSet<>();
  private final Set<Long> plots = new HashSet<>(), stationPhotos = new HashSet<>();
  private final File fromDir, toDir;
  private long offset, last;
  private boolean retry;

  private SurveyTransfer(ProjectStore source, ProjectStore target,long oldSid,long sid,long first,boolean split) {
    this.fromStore=source; this.toStore=target; this.source=source.db(); this.target=target.db(); this.oldSid=oldSid; this.sid=sid; this.first=first; this.split=split;
    fromDir = new File(this.source.getPath()).getParentFile();
    toDir = new File(this.target.getPath()).getParentFile();
  }

  static synchronized boolean move(ProjectStore source,ProjectStore target,long oldSid,long sid,long first,boolean split) {
    if (source == null || target == null || oldSid == sid) return false;
    try { new SurveyTransfer(source,target,oldSid,sid,first,split).run(); return true; }
    catch (IOException | JSONException | RuntimeException e) {
      TDLog.e("Survey transfer: " + e.getMessage());
      new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> TDToast.makeBad(e.getMessage()));
      return false;
    }
  }

  private static String scalar(SQLiteDatabase db,String sql,String... args) {
    try (Cursor c = db.rawQuery(sql,args)) { return c.moveToFirst() ? c.getString(0) : null; }
  }

  private void run() throws IOException, JSONException {
    String sourceUuid = scalar(source,"SELECT hex(value) FROM meta WHERE key='project_uuid'");
    String receipt = "pending_transfer:" + sourceUuid + ":" + first + ":" + split;
    fromStore.sketchSaves().flush();
    toStore.sketchSaves().flush();
    TopoDroidApp.mData.prepareSketches(oldSid,fromDir.getName(),null);
    TopoDroidApp.mData.prepareSketches(sid,toDir.getName(),null);
    source.beginTransaction();
    try {
      target.beginTransaction();
      try {
        String saved = scalar(target,"SELECT value FROM meta WHERE key=?",receipt);
        retry = saved != null;
        if (retry) {
          JSONObject previous = new JSONObject(saved);
          offset = previous.getLong("offset");
          last = previous.getLong("last");
          JSONArray pending = previous.getJSONArray("files");
          for (int i=0;i<pending.length();++i) {
            JSONArray pair = pending.getJSONArray(i);
            if (!"tdr".equals(pair.getString(0))) addFile(pair.getString(0),pair.getString(1),pair.getString(2));
          }
        } else {
          long next = Long.parseLong(scalar(target,"SELECT coalesce(max(id),0)+1 FROM shots"));
          offset = next - first;
          last = Long.parseLong(scalar(source,"SELECT coalesce(max(id),-1) FROM shots"));
        }
        copyRows("shots");
        copyRows("originals");
        if (split) { copyRows("stations"); copyRows("fixeds"); copyRows("plots"); }
        if (split) copyDrawings();
        copyRows("photos"); copyRows("audios"); copyRows("sensors");
        for (Map.Entry<File,File> file : files.entrySet()) copyFile(file.getKey(),file.getValue());
        if (!retry) {
          JSONArray pending = new JSONArray();
          for (Map.Entry<File,File> file : files.entrySet()) {
            pending.put(new JSONArray().put(file.getKey().getParentFile().getName())
                .put(file.getKey().getName()).put(file.getValue().getName()));
          }
          String state = new JSONObject().put("offset",offset).put("last",last).put("files",pending).toString();
          target.execSQL("INSERT INTO meta (key,value) VALUES (?,?)",new Object[]{receipt,state});
        }
        target.setTransactionSuccessful();
      } finally { target.endTransaction(); }
      if (!plots.isEmpty()) fromStore.write(tx -> {
        for (long plot : plots) {
          ProjectDrawings.removeItems(tx,plot);
          tx.db().delete("sketch_import","plot_id=?",new String[]{Long.toString(plot)});
        }
        return null;
      });
      for (Map.Entry<String,List<Long>> t : copied.entrySet()) {
        for (long row : t.getValue()) {
          if (source.delete(t.getKey(),"rowid=?",new String[]{Long.toString(row)}) != 1)
            throw new IllegalStateException("Source row changed during transfer");
        }
      }
      source.setTransactionSuccessful();
    } finally { source.endTransaction(); }
    target.delete("meta","key=?",new String[]{receipt});
  }

  private void translateAsset(ContentValues row, String column) throws IOException {
    Long id = row.getAsLong(column);
    if (id == null) return;
    Long mapped = transferredAssets.get(id);
    if (mapped == null) {
      mapped = new com.topodroid.store.AssetStore(toStore).copyFrom(new com.topodroid.store.AssetStore(fromStore),id);
      transferredAssets.put(id,mapped);
    }
    row.put(column,mapped);
  }

  /** Check the installed destination rows before the source transaction is allowed to remove anything. */
  private void copyDrawings() {
    Map<String,String> names = new HashMap<>();
    for (long plot : plots) {
      String name = scalar(source,"SELECT name FROM plots WHERE id=?",Long.toString(plot));
      names.put(fromDir.getName()+"-"+name,toDir.getName()+"-"+name);
    }
    toStore.write(tx -> {
      for (long plot : plots) {
        String[] args = {Long.toString(plot)};
        String query = "SELECT scrap,ord,codec,kind,symbol,data,link_photo_id,link_audio_id,link_asset_id FROM sketch_item WHERE plot_id=? AND deleted=0 ORDER BY scrap,ord,uuid";
        try (Cursor original = source.rawQuery(query,args)) {
          if (!retry) {
            while (original.moveToNext()) {
              ContentValues row = values(original);
              translateAsset(row,"link_asset_id");
              row.put("plot_id",plot);
              row.put("data",SketchDrawingRewrite.rewriteItem(original.getInt(2),original.getBlob(5),names,0,0));
              tx.insert("sketch_item",row);
            }
            try (Cursor c = source.rawQuery("SELECT * FROM sketch_import WHERE plot_id=?",args)) {
              if (c.moveToFirst()) target.insertOrThrow("sketch_import",null,values(c));
            }
            original.moveToPosition(-1);
          }
          try (Cursor installed = target.rawQuery(query,args)) {
            while (original.moveToNext()) {
              ContentValues expected = values(original);
              translateAsset(expected,"link_asset_id");
              if (!installed.moveToNext() || original.getInt(0)!=installed.getInt(0)
                  || !original.getString(1).equals(installed.getString(1)) || original.getInt(2)!=installed.getInt(2)
                  || !java.util.Objects.equals(expected.getAsLong("link_asset_id"),installed.isNull(8) ? null : installed.getLong(8))
                  || !java.util.Objects.equals(original.getString(6),installed.getString(6))
                  || !java.util.Objects.equals(original.getString(7),installed.getString(7))
                  || original.getInt(3)!=installed.getInt(3) || !java.util.Objects.equals(original.getString(4),installed.getString(4))
                  || !java.util.Arrays.equals(SketchDrawingRewrite.rewriteItem(original.getInt(2),original.getBlob(5),names,0,0),installed.getBlob(5)))
                throw new IOException("Destination drawing differs from the source");
            }
            if (installed.moveToNext()) throw new IOException("Unexpected destination strokes");
          }
        }
      }
      return null;
    });
  }

  private static ContentValues values(Cursor c) {
    ContentValues result = new ContentValues();
    for (int i=0;i<c.getColumnCount();++i) {
      String name = c.getColumnName(i);
      if ("source_row".equals(name)) continue;
      switch (c.getType(i)) {
        case Cursor.FIELD_TYPE_NULL: result.putNull(name); break;
        case Cursor.FIELD_TYPE_INTEGER: result.put(name,c.getLong(i)); break;
        case Cursor.FIELD_TYPE_FLOAT: result.put(name,c.getDouble(i)); break;
        case Cursor.FIELD_TYPE_BLOB: result.put(name,c.getBlob(i)); break;
        default: result.put(name,c.getString(i));
      }
    }
    return result;
  }

  private boolean shot(long id) { return first <= id && id <= last; }

  private boolean select(String table, ContentValues row) throws IOException {
    switch (table) {
      case "shots":
        long id = row.getAsLong("id");
        if (!shot(id)) return false;
        stations.add(row.getAsString("fStation")); stations.add(row.getAsString("tStation"));
        stations.remove(""); stations.remove(null);
        row.put("id",id+offset);
        return true;
      case "originals":
        long original = row.getAsLong("shotId");
        if (!shot(original)) return false;
        row.put("shotId",original+offset); return true;
      case "stations":
        if (!stations.contains(row.getAsString("name"))) return false;
        Long photo = row.getAsLong("photoId");
        if (photo != null && photo > 0) stationPhotos.add(photo);
        return true;
      case "fixeds": return stations.contains(row.getAsString("station"));
      case "plots":
        if (!stations.contains(row.getAsString("start"))) return false;
        translateAsset(row,"section_jpg_asset_id");
        translateAsset(row,"section_png_asset_id");
        plots.add(row.getAsLong("id"));
        return true;
      default:
        int type = row.getAsInteger("reftype");
        long ref = row.getAsLong("shotId");
        long mediaId = row.getAsLong("id");
        if (type == MediaInfo.TYPE_SHOT || type == MediaInfo.TYPE_UNDEFINED) {
          if (!shot(ref)) return false;
          row.put("shotId",ref+offset);
        } else if (type == MediaInfo.TYPE_PLOT || type == MediaInfo.TYPE_XSECTION) {
          if (!plots.contains(ref)) return false;
        } else if (!table.equals("photos") || !stationPhotos.contains(mediaId)) return false;
        translateAsset(row,"asset_id");
        return true;
    }
  }

  private void copyRows(String table) throws IOException {
    List<Long> rows = new ArrayList<>();
    copied.put(table,rows);
    try (Cursor c=source.rawQuery("SELECT rowid AS source_row,* FROM "+table+" WHERE surveyId=?",new String[]{Long.toString(oldSid)})) {
      while (c.moveToNext()) {
        ContentValues row=values(c);
        if (!select(table,row)) continue;
        row.put("surveyId",sid);
        String key=table.equals("originals") ? "shotId" : table.equals("stations") ? "name" : "id";
        String where=key+"=?";
        String[] args={row.getAsString(key)};
        try (Cursor existing=target.query(table,null,where,args,null,null,null)) {
          if (existing.moveToFirst()) {
            if (!retry || !row.equals(values(existing)) || existing.moveToNext())
              throw new IOException("Conflicting "+table+" record "+args[0]+" in destination survey");
          } else {
            if (retry) throw new IOException("Destination record changed during transfer");
            long inserted=target.insertOrThrow(table,null,row);
            try (Cursor check=target.rawQuery("SELECT * FROM "+table+" WHERE rowid=?",new String[]{Long.toString(inserted)})) {
              if (!check.moveToFirst() || !row.equals(values(check))) throw new IOException("Could not verify transferred "+table+" record");
            }
          }
        }
        rows.add(c.getLong(0));
      }
    }
  }

  private void addFile(String subdir,String oldName,String newName) throws IOException {
    if (!subdir.equals("tdr") && !subdir.equals("photo") && !subdir.equals("audio"))
      throw new IOException("Invalid transfer file directory");
    File from=new File(new File(fromDir,subdir),oldName), to=new File(new File(toDir,subdir),newName);
    if (!from.getCanonicalFile().getParentFile().equals(new File(fromDir,subdir).getCanonicalFile())
        || !to.getCanonicalFile().getParentFile().equals(new File(toDir,subdir).getCanonicalFile()))
      throw new IOException("Invalid project file name");
    if (from.isFile()) files.put(from,to);
  }

  private static void copyFile(File from,File to) throws IOException {
    if (!to.exists()) {
      File dir=to.getParentFile();
      if (!dir.isDirectory() && !dir.mkdir()) throw new IOException("Cannot create "+dir);
      File temp=File.createTempFile("transfer-",".tmp",dir);
      try {
        try (FileInputStream in=new FileInputStream(from); FileOutputStream out=new FileOutputStream(temp)) {
          byte[] buf=new byte[32768];
          int n;
          while ((n=in.read(buf))!=-1) out.write(buf,0,n);
          out.getFD().sync();
        }
        if (!equalFiles(from,temp) || to.exists() || !temp.renameTo(to)) throw new IOException("Cannot install "+to);
      } finally { if (temp.exists()) temp.delete(); }
    }
    if (!equalFiles(from,to)) throw new IOException("Conflicting destination file "+to);
  }

  private static boolean equalFiles(File a,File b) throws IOException {
    if (a.length()!=b.length()) return false;
    try (java.io.BufferedInputStream left=new java.io.BufferedInputStream(new FileInputStream(a));
         java.io.BufferedInputStream right=new java.io.BufferedInputStream(new FileInputStream(b))) {
      int ch;
      while ((ch=left.read())!=-1) if (ch!=right.read()) return false;
      return right.read()==-1;
    }
  }
}
