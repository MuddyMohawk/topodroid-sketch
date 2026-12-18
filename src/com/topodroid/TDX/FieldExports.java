package com.topodroid.TDX;

import android.content.SharedPreferences;
import android.database.Cursor;
import android.os.SystemClock;
import android.system.Os;
import com.topodroid.store.*;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDStatus;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;
import static com.topodroid.TDX.BackupPlan.*;

/** A persistent request per output family and location. Native success never depends on rendering. */
final class FieldExports {
  static final ExecutorService WORKER=Executors.newSingleThreadExecutor(r -> new Thread(() -> {
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
    r.run();
  },"field-exports"));
  private static final Object QUEUE=new Object();
  private final BackupJobs jobs;
  private final String loc,folder,generation,project;
  private final FileBackupTarget target;
  private final File latest;
  private final SharedPreferences state;
  private final JSONObject inventory;

  static void submit(BackupJobs jobs,String loc,String folder,BackupManifest m,List<Trigger> triggers) throws JSONException,IOException {
    JSONObject item=new JSONObject().put("folder",folder).put("id",m.generation).put("project",m.projectId);
    synchronized (QUEUE) {
      SharedPreferences.Editor edit=jobs.state.edit();
      for (Trigger t : triggers) for (String format : FORMATS) if (t.on(format)) {
        edit.putString("todo/"+loc+"/"+format,item.put("options",t.json).toString());
        if ("png".equals(format) && !jobs.state.contains("pngSince/"+loc))
          edit.putLong("pngSince/"+loc,jobs.active());
      }
      if (!edit.putString("todo/"+loc+"/readme",item.toString()).commit())
        throw new IOException("Couldn’t save the list of human readable files to write.");
    }
    WORKER.execute(() -> drain(jobs,loc));
  }

  // A retry belongs to the rule and drive that requested it. Editing a rule
  // must not silently restart a disabled export after the next cold launch.
  static void reconcilePlan(BackupJobs jobs,BackupPlan plan) {
    synchronized (QUEUE) {
      SharedPreferences state=jobs.state;
      SharedPreferences.Editor edit=state.edit();
      Set<String> valid=new HashSet<>();
      for (Trigger t : plan.triggers) if (t.on("enabled")) valid.addAll(t.destinations());
      for (String key : state.getAll().keySet()) {
        if (!key.startsWith("todo/") && !key.startsWith("exportError/")) continue;
        String[] parts=key.split("/",3);
        if (parts.length!=3) continue;
        String loc=parts[1],format=parts[2];
        if (!valid.contains(loc)) {
          edit.remove(key).remove("pngSince/"+loc);
        } else if (key.startsWith("todo/") && !"readme".equals(format)) {
          try {
            JSONObject request=new JSONObject(state.getString(key,"{}"));
            Trigger t=plan.find(request.getJSONObject("options").getString("id"));
            if (t==null || !t.on("enabled") || !t.on(format) || !t.destinations().contains(loc)) {
              edit.remove(key).remove("exportError/"+loc+"/"+format);
              if ("png".equals(format)) edit.remove("pngSince/"+loc);
            }
          } catch (JSONException e) { /* drain reports malformed requests */ }
        }
      }
      edit.apply();
    }
  }

  static void resume(BackupJobs jobs) {
    reconcilePlan(jobs,jobs.plan());
    for (String loc : jobs.locations()) for (String k : jobs.state.getAll().keySet())
      if (k.startsWith("todo/"+loc+"/")) { WORKER.execute(() -> drain(jobs,loc)); break; }
  }

  private static void drain(BackupJobs jobs,String loc) {
    if (jobs.retired) return;
    SharedPreferences s=jobs.state;
    Map<String,?> pending=s.getAll();
    String prefix="todo/"+loc+"/";
    Map<String,Map<String,String>> byId=new LinkedHashMap<>();
    for (String k : pending.keySet()) if (k.startsWith(prefix)) {
      try {
        String value=(String)pending.get(k),id=new JSONObject(value).getString("id");
        if (!byId.containsKey(id)) byId.put(id,new LinkedHashMap<>());
        byId.get(id).put(k.substring(prefix.length()),value);
      } catch (JSONException e) { s.edit().putString("exportError/"+loc+"/queue","Invalid export request").apply(); }
    }
    for (Map<String,String> tasks : byId.values()) {
      if (jobs.retired) return;
      long start=SystemClock.elapsedRealtime();
      try {
        FieldExports run=new FieldExports(jobs,loc,new JSONObject(tasks.values().iterator().next()));
        jobs.trace.event("export_start",0,"target="+loc+" version="+run.generation);
        run.render(tasks);
        jobs.trace.event("export_finished",start,"target="+loc+" version="+run.generation);
        s.edit().putLong("exportDuration/"+loc,SystemClock.elapsedRealtime()-start).remove("exportError/"+loc+"/queue").apply();
      } catch (Exception | OutOfMemoryError e) {
        if (jobs.retired || Collections.disjoint(s.getAll().keySet(),pendingKeys(prefix,tasks))) continue;
        jobs.trace.event("export_failed",start,"target="+loc+" cause="+e.getClass().getSimpleName());
        s.edit().putString("exportError/"+loc+"/queue",BackupJobs.message(e)).commit();
      }
    }
  }

  private static Set<String> pendingKeys(String prefix,Map<String,String> tasks) {
    Set<String> keys=new HashSet<>();
    for (String format : tasks.keySet()) keys.add(prefix+format);
    return keys;
  }

  private FieldExports(BackupJobs jobs,String loc,JSONObject request) throws Exception {
    this.jobs=jobs;
    state=jobs.state;
    this.loc=loc;
    folder=request.getString("folder");
    generation=request.getString("id");
    project=request.getString("project");
    target=jobs.destinations.get(loc);
    latest=new File(new File(target.location(),folder),"Latest");
    if (!latest.getCanonicalFile().equals(latest) || !new File(target.location()).equals(latest.getParentFile().getParentFile()))
      throw new IOException("Invalid Latest folder");
    inventory=new JSONObject(state.getString("files/"+loc,"{}"));
  }

  private void render(Map<String,String> tasks) throws Exception {
    File image=File.createTempFile("field-", ".sqlite",SurveyBackup.staging(jobs.context));
    try (BackupEngine.Reader hold=BackupEngine.retain(target,folder,generation)) {
      BackupManifest m=BackupEngine.exportImage(target,folder,generation,project,image);
      try (SQLiteDatabase db=ProjectStore.openReader(image)) {
        SurveyInfo info=DataHelper.readSurveyInfo(db,1,true);
        readme();
        for (String format : FORMATS) {
          if (jobs.retired) return;
          String value=tasks.get(format);
          if (value==null || !value.equals(state.getString("todo/"+loc+"/"+format,null))) continue;
          try {
            Trigger options=new Trigger(new JSONObject(value).getJSONObject("options"));
            Set<String> wanted=new LinkedHashSet<>();
            if (format.equals("png")) {
              List<PlotInfo> plots=DataHelper.backupPlots(db);
              String geometry=geometry(db,m);
              List<String> errors=new ArrayList<>();
              for (PlotInfo plot : plots) {
                if (jobs.retired || !value.equals(state.getString("todo/"+loc+"/png",null))) break;
                boolean pair=PlotType.isSketch2D(plot.type);
                if (!pair && !PlotType.isAnySection(plot.type)) continue;
                String view=pair?(PlotType.isPlan(plot.type)?"Plan":"Profile"):"Section";
                String base=pair && plot.name.length()>1?plot.name.substring(0,plot.name.length()-1):plot.name;
                String name=resolve(options.json.optString("pngName","{sketch}-{view}"),info,base,view);
                String path="Sketches/"+name+".png";
                if (!wanted.add(path.toLowerCase(Locale.US))) {
                  path="Sketches/"+name+"-"+plot.id+".png";
                  if (!wanted.add(path.toLowerCase(Locale.US))) throw new IOException("Duplicate PNG name");
                }
                String signature="png2:"+geometry+options.option("png")+drawing(db,plot.id);
                long start=BackupTrace.now();
                String detail="target="+loc+" version="+generation+" plot="+plot.id;
                try {
                  output(path,format,signature,m,out -> new BackupPng(db,info,plot,plots,options,m,target,folder)
                      .write(out,jobs.trace,detail,start));
                } catch (Exception | OutOfMemoryError e) {
                  jobs.trace.event("png_failed",start,detail+" cause="+e.getClass().getSimpleName());
                  errors.add(plot.name+" - "+BackupJobs.message(e));
                }
              }
              if (!errors.isEmpty()) throw new IOException(android.text.TextUtils.join("\n",errors));
            } else {
              String name=resolve("{survey}",info,"","");
              String path=format.equals("notes")?"Notes.txt":format.equals("dat")?
                  resolve(options.json.optString("datName","{survey}"),info,"","")+".dat":
                  name+(format.equals("raw")?"-raw.csv":".csv");
              wanted.add(path.toLowerCase(Locale.US));
              ByteArrayOutputStream bytes=new ByteArrayOutputStream();
              try (BufferedWriter writer=new BufferedWriter(new OutputStreamWriter(bytes,StandardCharsets.UTF_8))) {
                int ok=1;
                switch (format) {
                  case "csv": ok=TDExporter.writeSurveyCsv(writer,info,DataHelper.readSurveyShots(db,1,info.datamode),
                      DataHelper.readStations(db),DataHelper.readFixedPoints(db,TDStatus.NORMAL)); break;
                  case "raw": ok=TDExporter.writeRawCsv(writer,info,DataHelper.readRawShots(db,1)); break;
                  case "dat": ok=TDExporter.writeCompass(writer,info,DataHelper.readSurveyShots(db,1,info.datamode),
                      options.on("prefix")?info.name:null,options.on("swap"),options.on("datSplays")); break;
                  case "notes": String notes=SurveyAssets.note(db); if (notes!=null) writer.write(notes); break;
                }
                if (ok!=1) throw new IOException("Couldn’t write "+path);
              }
              byte[] body=bytes.toByteArray();
              output(path,format,hash(body),m,out -> out.write(body));
            }
            if (jobs.retired || !value.equals(state.getString("todo/"+loc+"/"+format,null))) continue;
            retire(format,wanted);
            done(format,value,null);
          } catch (Exception | OutOfMemoryError failure) {
            jobs.trace.event("format_failed",0,"target="+loc+" version="+generation+" format="+format+
                " cause="+failure.getClass().getSimpleName());
            done(format,value,BackupJobs.message(failure));
          }
        }
        readme();
        done("readme",tasks.get("readme"),null);
      }
    } finally { if (image.exists() && !image.delete()) image.deleteOnExit(); }
  }

  private void done(String format,String value,String error) {
    synchronized (QUEUE) {
      String suffix=loc+"/"+format;
      if (value==null || !value.equals(state.getString("todo/"+suffix,null))) return;
      SharedPreferences.Editor edit=state.edit();
      if (error==null) {
        edit.remove("todo/"+suffix).remove("exportError/"+suffix);
        if ("png".equals(format)) edit.remove("pngSince/"+loc);
      } else edit.putString("exportError/"+suffix,error);
      edit.commit();
    }
  }

  private static String resolve(String pattern,SurveyInfo info,String sketch,String view) throws IOException {
    String value=pattern.replace("{survey}",info.name).replace("{date}",info.date==null?"":info.date)
        .replace("{sketch}",sketch).replace("{view}",view).replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]","_").trim();
    if (value.isEmpty() || value.startsWith(".") || value.length()>160) throw new IOException("Choose a shorter valid file name");
    return value;
  }

  private interface Write { void write(OutputStream out) throws Exception; }
  private static String hex(byte[] digest) {
    StringBuilder out=new StringBuilder();
    for (byte b : digest) out.append(Integer.toHexString((b&255)+256).substring(1));
    return out.toString();
  }
  private static String hash(byte[] bytes) throws Exception { return hex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
  private static String hash(File f) throws Exception {
    MessageDigest md=MessageDigest.getInstance("SHA-256");
    byte[] block=new byte[65536];
    try (InputStream in=new FileInputStream(f)) {
      for (int n;(n=in.read(block))>=0;) md.update(block,0,n);
    }
    return hex(md.digest());
  }
  private static String query(SQLiteDatabase db,String sql,String[] args) throws Exception {
    MessageDigest md=MessageDigest.getInstance("SHA-256");
    try (Cursor c=db.rawQuery(sql,args)) {
      while (c.moveToNext()) for (int i=0;i<c.getColumnCount();i++) {
        int type=c.getType(i);
        md.update((byte)type);
        if (type==Cursor.FIELD_TYPE_NULL) continue;
        byte[] b=type==Cursor.FIELD_TYPE_BLOB?c.getBlob(i):c.getString(i).getBytes(StandardCharsets.UTF_8);
        for (int shift=0;shift<32;shift+=8) md.update((byte)(b.length>>shift));
        md.update(b);
      }
    }
    return hex(md.digest());
  }
  private static String geometry(SQLiteDatabase db,BackupManifest m) throws Exception {
    return m.appVersion+m.symbolFingerprint()+query(db,"SELECT * FROM shot_live ORDER BY ord,uuid",null)
        +query(db,"SELECT init_station,datamode FROM survey_live",null);
  }
  private static String drawing(SQLiteDatabase db,long plot) throws Exception {
    String[] args={Long.toString(plot)};
    return query(db,"SELECT name,type,start,view,hide,azimuth,clino,section_refs,intercept FROM plot_live WHERE id=?",args)
        +query(db,"SELECT * FROM sketch_item_resolved WHERE deleted=0 AND plot_id=? ORDER BY scrap,ord,uuid",args);
  }

  private File path(String relative) throws IOException {
    File file=new File(latest,relative);
    if (!file.getCanonicalFile().equals(file) || !file.getPath().startsWith(latest.getPath()+"/"))
      throw new IOException("Unexpected output path");
    return file;
  }
  private String publish(File file,Write write) throws Exception {
    File dir=file.getParentFile();
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot open "+dir);
    File part=File.createTempFile(".field-",".part",dir);
    try {
      MessageDigest md=MessageDigest.getInstance("SHA-256");
      try (FileOutputStream bytes=new FileOutputStream(part);
           OutputStream out=new BufferedOutputStream(new DigestOutputStream(bytes,md))) {
        write.write(out);
        out.flush();
        bytes.getFD().sync();
      }
      String checksum=hex(md.digest());
      if (!checksum.equals(hash(part))) throw new IOException("Failed read-back for "+file.getName());
      Os.rename(part.getPath(),file.getPath());
      return checksum;
    } finally { if (part.exists()) part.delete(); }
  }
  private void output(String relative,String format,String inputs,BackupManifest m,Write write) throws Exception {
    File file=path(relative);
    JSONObject old=inventory.optJSONObject(relative);
    String signature=hash(inputs.getBytes(StandardCharsets.UTF_8));
    if (old!=null && signature.equals(old.optString("inputs")) && file.isFile() &&
        file.length()==old.optLong("bytes") && file.lastModified()==old.optLong("modified")) {
      old.put("matches",generation);
    } else {
      String digest=publish(file,write);
      inventory.put(relative,new JSONObject().put("format",format).put("inputs",signature).put("digest",digest)
          .put("bytes",file.length()).put("modified",file.lastModified()).put("revision",m.revision)
          .put("source",m.utc).put("matches",generation));
    }
    state.edit().putString("files/"+loc,inventory.toString()).commit();
  }
  // Move only previously generated, unchanged files. Never erase edits made by the user.
  private void retire(String format,Set<String> wanted) throws Exception {
    List<String> obsolete=new ArrayList<>();
    for (Iterator<String> it=inventory.keys();it.hasNext();) {
      String name=it.next();
      if (inventory.getJSONObject(name).getString("format").equals(format) &&
          !wanted.contains(name.toLowerCase(Locale.US))) obsolete.add(name);
    }
    for (String name : obsolete) {
      File old=path(name);
      if (old.isFile() && hash(old).equals(inventory.getJSONObject(name).getString("digest"))) {
        File archive=path("Previous/"+UUID.randomUUID()+"-"+old.getName());
        if (!archive.getParentFile().isDirectory()) archive.getParentFile().mkdirs();
        Os.rename(old.getPath(),archive.getPath());
      }
      inventory.remove(name);
    }
    state.edit().putString("files/"+loc,inventory.toString()).commit();
  }
  private void readme() throws Exception {
    String latestId=state.getString("latest/"+loc,generation);
    StringBuilder text=new StringBuilder("TopoDroid Sketch - human readable files\r\n\r\n");
    text.append("Latest native version: ").append(latestId).append(" (UTC)\r\n")
        .append("These files are for viewing. Restore from Versions & restore in Sketch.\r\n")
        .append("Keep the entire backup folder together, including gen, assets and symbols.\r\n")
        .append("A file marked OLDER may be out of date. Previous contains retired files.\r\n")
        .append("A file check cannot tell whether survey measurements are correct.\r\n\r\n");
    for (String format : FORMATS) {
      String error=state.getString("exportError/"+loc+"/"+format,null);
      if (error!=null) text.append("FAILED ").append(format).append(" - ").append(error).append("\r\n");
      else if (state.contains("todo/"+loc+"/"+format)) text.append("PENDING ").append(format).append("\r\n");
    }
    for (Iterator<String> keys=inventory.keys();keys.hasNext();) {
      String name=keys.next();
      JSONObject info=inventory.getJSONObject(name);
      text.append(!path(name).isFile()?"UNAVAILABLE ":latestId.equals(info.getString("matches"))?"CURRENT ":"OLDER ")
          .append(name).append("  ").append(info.getString("source")).append("  revision ").append(info.getLong("revision")).append("\r\n");
    }
    publish(path("README.txt"),out -> out.write(text.toString().getBytes(StandardCharsets.US_ASCII)));
  }
}
