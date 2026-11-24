package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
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
  private final long oldSid, sid, first;
  private final boolean split;
  private final Map<String,List<Long>> copied = new HashMap<>();
  private final Map<File,File> files = new HashMap<>();
  private final Set<String> stations = new HashSet<>();
  private final Set<Long> plots = new HashSet<>(), stationPhotos = new HashSet<>();
  private final File fromDir, toDir;
  private long offset, last;
  private boolean retry;

  private SurveyTransfer(SQLiteDatabase source, SQLiteDatabase target,long oldSid,long sid,long first,boolean split) {
    this.source=source; this.target=target; this.oldSid=oldSid; this.sid=sid; this.first=first; this.split=split;
    fromDir = new File(source.getPath()).getParentFile();
    toDir = new File(target.getPath()).getParentFile();
  }

  static synchronized boolean move(SQLiteDatabase source,SQLiteDatabase target,long oldSid,long sid,long first,boolean split) {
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
            addFile(pair.getString(0),pair.getString(1),pair.getString(2));
          }
        } else {
          long next = Long.parseLong(scalar(target,"SELECT coalesce(max(id),0)+1 FROM shots"));
          offset = next - first;
          last = Long.parseLong(scalar(source,"SELECT coalesce(max(id),-1) FROM shots"));
        }
        copyRows("shots");
        copyRows("originals");
        if (split) { copyRows("stations"); copyRows("fixeds"); copyRows("plots"); }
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
      for (Map.Entry<String,List<Long>> t : copied.entrySet()) {
        for (long row : t.getValue()) {
          if (source.delete(t.getKey(),"rowid=?",new String[]{Long.toString(row)}) != 1)
            throw new IllegalStateException("Source row changed during transfer");
        }
      }
      source.setTransactionSuccessful();
    } finally { source.endTransaction(); }
    for (Map.Entry<File,File> file : files.entrySet()) {
      if (file.getKey().exists() && equalFiles(file.getKey(),file.getValue()) && !file.getKey().delete())
        throw new IOException("Could not remove copied file " + file.getKey());
    }
    target.delete("meta","key=?",new String[]{receipt});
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
        plots.add(row.getAsLong("id"));
        String plot = row.getAsString("name");
        String oldName=fromDir.getName()+"-"+plot+".tdr", newName=toDir.getName()+"-"+plot+".tdr";
        addFile("tdr",oldName,newName);
        addFile("tdr",oldName+".bck",newName+".bck");
        for (int i=0;i<5;++i) addFile("tdr",oldName+".bck"+i,newName+".bck"+i);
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
        if (table.equals("photos")) {
          String ext = row.getAsInteger("format") == PhotoInfo.FORMAT_PNG ? ".png" : ".jpg";
          addFile("photo",mediaId+ext,mediaId+ext);
        } else if (table.equals("audios")) {
          String name=MediaInfo.getMediaName(mediaId,type)+".wav";
          addFile("audio",name,name);
        }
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
