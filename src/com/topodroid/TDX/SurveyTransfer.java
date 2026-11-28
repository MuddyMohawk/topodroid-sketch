package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.Tx;
import com.topodroid.store.OrderKey;
import com.topodroid.store.ShotOrder;
import com.topodroid.types.LegType;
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
  private final List<String> copiedStationNames = new ArrayList<>();
  private final Set<Long> plots = new HashSet<>(), stationPhotos = new HashSet<>();
  private final File fromDir, toDir;
  private final ShotIdMap shots = new ShotIdMap();
  private final Map<Long,String> positions = new HashMap<>();
  private final Map<Long,Long> splitScanHeads = new HashMap<>();
  private boolean retry;

  private SurveyTransfer(ProjectStore source, ProjectStore target,long oldSid,long sid,long first,boolean split) {
    this.fromStore=source; this.toStore=target; this.source=source.db(); this.target=target.db(); this.oldSid=oldSid; this.sid=sid; this.first=first; this.split=split;
    fromDir = new File(this.source.getPath()).getParentFile();
    toDir = new File(this.target.getPath()).getParentFile();
  }

  static boolean move(ProjectStore source,ProjectStore target,long oldSid,long sid,long first,boolean split) {
    return move(source,target,oldSid,sid,first,split,false);
  }

  static synchronized boolean move(ProjectStore source,ProjectStore target,long oldSid,long sid,long first,boolean split,boolean requireReceipt) {
    if (source == null || target == null || oldSid == sid) return false;
    try {
      if (split) checkSplit(source.db(),first);
      new SurveyTransfer(source,target,oldSid,sid,first,split).run(requireReceipt);
      return true;
    }
    catch (IOException | JSONException | RuntimeException e) {
      TDLog.e("Survey transfer: " + e.getMessage());
      new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> TDToast.makeBad(e.getMessage()));
      return false;
    }
  }

  private static String scalar(SQLiteDatabase db,String sql,String... args) {
    try (Cursor c = db.rawQuery(sql,args)) { return c.moveToFirst() ? c.getString(0) : null; }
  }

  private static boolean movesPlot(long type,String start,String view,Set<Long> shots,Set<String> stations) {
    if (!com.topodroid.types.PlotType.isMultilegSection(type,view)) return stations.contains(start);
    if (start==null || start.trim().isEmpty()) return false;
    for (String token : start.trim().split("\\s+")) {
      try { if (!shots.contains(Long.parseLong(token))) return false; }
      catch (NumberFormatException e) { return false; }
    }
    return true;
  }

  static void checkSplit(SQLiteDatabase db,long first) {
    Set<Long> shotIds=new HashSet<>();
    Set<String> labels=new HashSet<>();
    try (Cursor c=db.rawQuery("SELECT id,fStation,tStation FROM shot_live WHERE (ord,uuid)>="+ShotOrder.BOUNDARY,
        new String[]{Long.toString(first)})) {
      while (c.moveToNext()) {
        shotIds.add(c.getLong(0));
        labels.add(c.getString(1)); labels.add(c.getString(2));
      }
    }
    labels.remove(""); labels.remove(null);
    try (Cursor c=db.rawQuery("SELECT child.name,child.type,child.start,child.view,owner.name,parent.type,parent.start,parent.view,0"
        +" FROM plot p JOIN plot_live child ON child.id=p.id JOIN plot owner ON owner.id=p.parent_plot"
        +" LEFT JOIN plot_live parent ON parent.id=owner.id"
        +" UNION ALL SELECT DISTINCT drawing.name,drawing.type,drawing.start,drawing.view,"
        +"target.name,section.type,section.start,section.view,1"
        +" FROM sketch_item_live i JOIN plot_live drawing ON drawing.id=i.plot_id"
        +" JOIN plot target ON target.id=i.link_plot_id LEFT JOIN plot_live section ON section.id=target.id",null)) {
      while (c.moveToNext()) {
        if (movesPlot(c.getLong(1),c.getString(2),c.getString(3),shotIds,labels)!=
            (!c.isNull(5) && movesPlot(c.getLong(5),c.getString(6),c.getString(7),shotIds,labels))) {
          if (c.getInt(8)==1)
            throw new com.topodroid.store.StoreException("Cannot split drawing "+c.getString(0)+" from its linked cross-section "+c.getString(4));
          throw new com.topodroid.store.StoreException("Cannot split private section "+c.getString(0)+" from its parent "+c.getString(4));
        }
      }
    }
  }

  static final String AWAITING_COPY = "awaiting-copy";

  static String receiptKey(SQLiteDatabase source,long first,boolean split) {
    String sourceUuid = scalar(source,"SELECT hex(value) FROM meta WHERE key='project_uuid'");
    return "pending_transfer:" + sourceUuid + ":" + first + ":" + split;
  }

  static boolean pendingSplit(DataHelper data,long sourceId,long destinationId,long first) {
    if (sourceId<=0 || destinationId<=0 || sourceId==destinationId || first<0) return false;
    try (com.topodroid.store.ProjectRegistry.Connection from=data.db(sourceId);
         com.topodroid.store.ProjectRegistry.Connection to=data.db(destinationId)) {
      return from.store!=null && to.store!=null && scalar(to.database,"SELECT value FROM meta WHERE key=?",
          receiptKey(from.database,first,true))!=null;
    }
  }

  private void run(boolean requireReceipt) throws IOException, JSONException {
    String receipt = receiptKey(source,first,split);
    fromStore.sketchSaves().flush();
    toStore.sketchSaves().flush();
    TopoDroidApp.mData.prepareSketches(oldSid,fromDir.getName(),null);
    TopoDroidApp.mData.prepareSketches(sid,toDir.getName(),null);
    fromStore.write(sourceTx -> {
      if (split) checkSplit(source,first);
      toStore.write(targetTx -> {
        String saved = scalar(target,"SELECT value FROM meta WHERE key=?",receipt);
        retry = saved != null && !AWAITING_COPY.equals(saved);
        if (requireReceipt && saved == null) throw new IOException("This destination has no matching pending split");
        JSONArray mapping = new JSONArray();
        if (retry) {
          JSONObject previous = new JSONObject(saved);
          if (!previous.has("shots")) throw new IOException("Unrecognized survey transfer receipt; both surveys were preserved");
          mapping = previous.getJSONArray("shots");
          for (int i = 0; i < mapping.length(); ++i) {
            JSONArray row = mapping.getJSONArray(i);
            shots.ids.put(row.getLong(0), row.getLong(1));
            positions.put(row.getLong(0), row.getString(2));
          }
          JSONArray pending = previous.getJSONArray("files");
          for (int i=0;i<pending.length();++i) {
            JSONArray pair = pending.getJSONArray(i);
            if (!"tdr".equals(pair.getString(0))) addFile(pair.getString(0),pair.getString(1),pair.getString(2));
          }
        } else {
          String key = ShotOrder.append(target);
          String suffix = "SELECT * FROM shot_live WHERE (ord,uuid) >= " + ShotOrder.BOUNDARY + " ORDER BY " + ShotOrder.ASC;
          try (Cursor rows = source.rawQuery(suffix, new String[]{Long.toString(first)})) {
            while (rows.moveToNext()) {
              ContentValues values = values(rows);
              long id = values.getAsLong("id");
              values.remove("id");
              values.put("ord",key);
              long next = DataHelper.rowInsert(targetTx,"shot",values);
              shots.ids.put(id,next);
              positions.put(id, key);
              mapping.put(new JSONArray().put(id).put(next).put(key));
              key = OrderKey.after(key);
            }
          }
          if (mapping.length() == 0) throw new IOException("Missing transfer start shot " + first);
        }
        // When a split starts inside a scan, its moved members need a head in the new survey.
        String scanRows = "SELECT id,idx FROM shot_live WHERE idx>0 AND leg BETWEEN ? AND ? ORDER BY " + ShotOrder.ASC;
        String[] scanTypes = {Integer.toString(LegType.SCAN), Integer.toString(LegType.VSCAN)};
        try (Cursor rows = source.rawQuery(scanRows, scanTypes)) {
          while (rows.moveToNext()) {
            Long member = shots.ids.get(rows.getLong(0));
            long head = rows.getLong(1);
            if (member != null && !shots.ids.containsKey(head)) splitScanHeads.putIfAbsent(head, member);
          }
        }
        copyMeasurements(targetTx);
        if (split) { copyRows("stations",targetTx); copyRows("fixed",targetTx); copyRows("plot",targetTx); }
        if (split) copyDrawings();
        copyRows("photo",targetTx); copyRows("audio",targetTx); copyRows("sensor",targetTx);
        for (Map.Entry<File,File> file : files.entrySet()) copyFile(file.getKey(),file.getValue());
        if (!retry) {
          JSONArray pending = new JSONArray();
          for (Map.Entry<File,File> file : files.entrySet()) {
            pending.put(new JSONArray().put(file.getKey().getParentFile().getName())
                .put(file.getKey().getName()).put(file.getValue().getName()));
          }
          String state = new JSONObject().put("shots",mapping).put("files",pending).toString();
          target.execSQL("INSERT OR REPLACE INTO meta (key,value) VALUES (?,?)",new Object[]{receipt,state});
        }
        return null;
      });
      if (!plots.isEmpty()) fromStore.write(tx -> {
        for (long plot : plots) {
          ProjectDrawings.removeItems(tx,plot);
          tx.db().delete("sketch_import","plot_id=?",new String[]{Long.toString(plot)});
        }
        return null;
      });
      // Remove all moved children before their parent shots.
      for (String table : new String[]{"photo","audio","sensor","shot_original","shot"}) {
        for (long id : copied.remove(table)) DataHelper.rowDelete(sourceTx,table,id);
      }
      for (String name : copiedStationNames) DataHelper.rowDelete(sourceTx,"stations",name);
      for (Map.Entry<String,List<Long>> t : copied.entrySet()) {
        for (long row : t.getValue()) {
          if (t.getKey().equals("plot")) { DataHelper.retirePlot(sourceTx,row); continue; }
          DataHelper.rowDelete(sourceTx,t.getKey(),row);
        }
      }
      return null;
    });
    toStore.write(tx -> tx.db().delete("meta","key=?",new String[]{receipt}));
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

  private void copyDrawings() {
    toStore.write(tx -> {
      for (long plot : plots) {
        String[] args = {Long.toString(plot)};
        String query = "SELECT scrap,ord,codec,kind,symbol,data,link_photo_id,link_audio_id,link_asset_id,"
            +"link_plot_id,link_station_id,link_plot_qualified,unresolved_section_name "
            +"FROM sketch_item_live WHERE plot_id=? ORDER BY scrap,ord,uuid";
        try (Cursor original = source.rawQuery(query,args)) {
          if (!retry) {
            while (original.moveToNext()) {
              ContentValues row=transferredDrawing(tx,original);
              row.put("plot_id",plot);
              tx.insert("sketch_item",row);
            }
            try (Cursor c = source.rawQuery("SELECT * FROM sketch_import WHERE plot_id=?",args)) {
              if (c.moveToFirst()) target.insertOrThrow("sketch_import",null,values(c));
            }
            original.moveToPosition(-1);
          }
          try (Cursor installed = target.rawQuery(query,args)) {
            while (original.moveToNext()) {
              ContentValues expected=transferredDrawing(tx,original);
              if (!installed.moveToNext() || original.getInt(0)!=installed.getInt(0)
                  || !original.getString(1).equals(installed.getString(1)) || original.getInt(2)!=installed.getInt(2)
                  || !java.util.Objects.equals(expected.getAsLong("link_asset_id"),installed.isNull(8) ? null : installed.getLong(8))
                  || !java.util.Objects.equals(original.getString(6),installed.getString(6))
                  || !java.util.Objects.equals(original.getString(7),installed.getString(7))
                  || !java.util.Objects.equals(expected.getAsLong("link_plot_id"),installed.isNull(9) ? null : installed.getLong(9))
                  || !java.util.Objects.equals(expected.getAsLong("link_station_id"),installed.isNull(10) ? null : installed.getLong(10))
                  || original.getInt(11)!=installed.getInt(11)
                  || !java.util.Objects.equals(original.getString(12),installed.getString(12))
                  || original.getInt(3)!=installed.getInt(3) || !java.util.Objects.equals(original.getString(4),installed.getString(4))
                  || !java.util.Arrays.equals(expected.getAsByteArray("data"),installed.getBlob(5)))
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
      if ("uuid".equals(name) || "lamport".equals(name) || "writer".equals(name) || "vv".equals(name)
          || "deleted".equals(name) || "local_seq".equals(name)) continue;
      // Name projections in these views are portable between projects. Local station keys are not.
      if ("from_station".equals(name) || "to_station".equals(name)
          || ("station_id".equals(name) && c.getColumnIndex("photoId")>=0)) continue;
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

  private ContentValues transferredDrawing(Tx tx,Cursor item) throws IOException {
    ContentValues row=values(item);
    translateAsset(row,"link_asset_id");
    if (!item.isNull(10)) {
      String label=scalar(source,"SELECT label FROM station WHERE id=?",item.getString(10));
      if (label==null) throw new IOException("Missing station for a transferred drawing marker");
      row.put("link_station_id",com.topodroid.store.StationSchema.stationId(tx,label));
    }
    row.put("data",SketchDrawingRewrite.translateShotReferences(item.getInt(2),item.getBlob(5),shots));
    return row;
  }

  private boolean select(String table, ContentValues row,Tx targetTx) throws IOException {
    switch (table) {
      case "stations":
        if (!stations.contains(row.getAsString("name"))) return false;
        Long photo = row.getAsLong("photoId");
        if (photo != null && photo > 0) stationPhotos.add(photo);
        return true;
      case "fixed": return stations.contains(row.getAsString("station"));
      case "plot":
        String start = row.getAsString("start");
        long plotType = row.getAsLong("type");
        String view = row.getAsString("view");
        if (!movesPlot(plotType,start,view,shots.ids.keySet(),stations)) return false;
        if (com.topodroid.types.PlotType.isMultilegSection(plotType, view)) {
          row.put("start", shots.plotStart(plotType, view, start));
        }
        translateAsset(row,"section_jpg_asset_id");
        translateAsset(row,"section_png_asset_id");
        plots.add(row.getAsLong("id"));
        return true;
      default:
        Long shot = row.getAsLong("shot_id"), plot = row.getAsLong("plot_id");
        if (shot!=null) {
          Long destination = shots.ids.get(shot);
          if (destination==null) return false;
          row.put("shot_id",destination);
        } else if (plot!=null) {
          if (!plots.contains(plot)) return false;
        } else if (row.getAsLong("station_id")!=null) {
          String label=scalar(source,"SELECT label FROM station_live WHERE id=?",row.getAsString("station_id"));
          if (!split || !stations.contains(label)) return false;
          row.put("station_id",com.topodroid.store.StationSchema.stationId(targetTx,label));
        } else if (!table.equals("photo") || row.getAsInteger("reftype")!=MediaInfo.TYPE_STATION
            || !stationPhotos.contains(row.getAsLong("id"))) return false;
        translateAsset(row,"asset_id");
        return true;
    }
  }

  private void copyMeasurements(Tx targetTx) throws IOException {
    List<Long> shotRows = new ArrayList<>(), originalRows = new ArrayList<>();
    copied.put("shot",shotRows);
    copied.put("shot_original",originalRows);
    for (Map.Entry<Long,Long> mapped : shots.ids.entrySet()) {
      long oldId = mapped.getKey(), newId = mapped.getValue();
      String[] oldKey = {Long.toString(oldId)}, newKey = {Long.toString(newId)};
      try (Cursor c = source.query("shot_live",null,"id=?",oldKey,null,null,null)) {
        if (!c.moveToFirst()) throw new IOException("Missing source shot " + oldId);
        ContentValues expected = values(c);
        stations.add(expected.getAsString("fStation"));
        stations.add(expected.getAsString("tStation"));
        expected.put("id",newId);
        expected.put("ord",positions.get(oldId));
        Long index = expected.getAsLong("idx"), leg = expected.getAsLong("leg");
        if (index != null && index > 0 && leg != null && leg >= LegType.SCAN && leg <= LegType.VSCAN) {
          Long head = splitScanHeads.get(index);
          long translated = head == null ? shots.reference(index) : head;
          expected.put("idx",translated);
          if (!retry && translated != index) {
            ContentValues change = new ContentValues();
            change.put("idx",translated);
            DataHelper.rowUpdate(targetTx,"shot",newId,change);
          }
        }
        try (Cursor installed = target.query("shot_live",null,"id=?",newKey,null,null,null)) {
          if (!installed.moveToFirst() || !expected.equals(values(installed)))
            throw new IOException("Destination shot differs from the source shot " + oldId);
        }
        shotRows.add(oldId);
      }
      // IDs are local to each project. Check every copied original before releasing its source.
      try (Cursor originals = source.query("shot_original_live",null,"shot_id=?",oldKey,null,null,"id")) {
        if (!retry) {
          while (originals.moveToNext()) {
            ContentValues copy = values(originals);
            copy.remove("id");
            copy.put("shot_id",newId);
            DataHelper.rowInsert(targetTx,"shot_original",copy);
          }
          originals.moveToPosition(-1);
        }
        try (Cursor installed = target.query("shot_original_live",null,"shot_id=?",newKey,null,null,"id")) {
          while (originals.moveToNext()) {
            ContentValues expected = values(originals);
            originalRows.add(expected.getAsLong("id"));
            if (!installed.moveToNext()) throw new IOException("Missing destination original for shot " + oldId);
            expected.put("id",installed.getLong(installed.getColumnIndexOrThrow("id")));
            expected.put("shot_id",newId);
            if (!expected.equals(values(installed))) throw new IOException("Changed destination original for shot " + oldId);
          }
          if (installed.moveToNext()) throw new IOException("Unexpected destination original for shot " + oldId);
        }
      }
    }
    stations.remove("");
    stations.remove(null);
  }

  private static boolean samePayload(ContentValues expected,Cursor installed,boolean station) {
    ContentValues actual = values(installed);
    if (station) actual.remove("id");
    return expected.equals(actual);
  }

  private void copyRows(String table,Tx targetTx) throws IOException {
    List<Long> rows = new ArrayList<>();
    boolean isPlot = table.equals("plot");
    boolean isStation = table.equals("stations");
    if (!isStation) copied.put(table,rows);
    String key = isStation ? "name" : "id";
    String query = isPlot ? "SELECT * FROM plot_live ORDER BY ord,id" :  "SELECT * FROM "+table+"_live ORDER BY "+key;
    List<ContentValues> pendingPlots=new ArrayList<>();
    try (Cursor c=source.rawQuery(query,null)) {
      while (c.moveToNext()) {
        ContentValues row=values(c);
        if (!select(table,row,targetTx)) continue;
        if (isStation) row.remove("id");
        String where=key+"=?";
        String[] args={row.getAsString(key)};
        try (Cursor existing=target.query(table+"_live",null,where,args,null,null,null)) {
          if (existing.moveToFirst()) {
            if (!retry || !samePayload(row,existing,isStation) || existing.moveToNext())
              throw new IOException("Conflicting "+table+" record "+args[0]+" in destination survey");
          } else {
            if (retry) throw new IOException("Destination record changed during transfer");
            if (isPlot) {
              ContentValues payload=new ContentValues(row);
              String parent=scalar(source,"SELECT parent_plot FROM plot WHERE id=?",args);
              if (parent!=null) payload.put("parent_plot",Long.parseLong(parent));
              DataHelper.rowInsert(targetTx,table,payload);
              pendingPlots.add(row);
            } else {
              DataHelper.rowInsert(targetTx,table,row);
              try (Cursor check=target.query(table+"_live",null,where,args,null,null,null)) {
                if (!check.moveToFirst() || !samePayload(row,check,isStation)) throw new IOException("Could not verify transferred "+table+" record");
              }
            }
          }
        }
        if (isStation) copiedStationNames.add(row.getAsString(key));
        else rows.add(row.getAsLong(key));
      }
    }
    for (ContentValues plot : pendingPlots) {
      try (Cursor c=target.query("plot_live",null,"id=?",new String[]{plot.getAsString("id")},null,null,null)) {
        if (!c.moveToFirst() || !samePayload(plot,c,false)) throw new IOException("Could not verify transferred plot "+plot.getAsString("name"));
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
