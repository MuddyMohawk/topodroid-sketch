package com.topodroid.TDX;

import io.requery.android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.net.Uri;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.types.LegType;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDStatus;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.*;
import static org.junit.Assert.*;

final class ProjectDumpFixtures {
  static java.util.List<String> acknowledgeNotices() {
    java.util.List<String> messages = TopoDroidApp.mData.conversionProblems();
    TopoDroidApp.mData.acknowledgeConversionProblems(messages);
    return messages;
  }

  static final String NOTE = "Survey notes from the entrance.\nSecond line: café at station B.\n";
  static final String COMMENT = "Measured twice\nRésumé at B";
  static final String DATE = "2026.11.16";
  final TopoDroidApp app = (TopoDroidApp)InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
  final String rootCwd = TDInstance.cwd;

  File switchFolder(String name) throws IOException {
    if (TopoDroidApp.mData != null) TopoDroidApp.mData.closeDatabase();
    TDInstance.cwd = rootCwd + "/" + name;
    TDPath.setTdPaths(TDInstance.cwd);
    File directory = com.topodroid.store.ProjectRegistry.workFolder();
    if (!QaFixtureRule.owns(directory)) throw new IOException("Expected isolated QA folder");
    TDInstance.survey = null;
    TDInstance.sid = -1;
    TopoDroidApp.mData = null;
    return directory;
  }

  void open() { TopoDroidApp.mData = new DataHelper(app); }

  static InputStream asset(String name) throws IOException {
    return InstrumentationRegistry.getInstrumentation().getContext().getAssets().open(name);
  }

  static void copy(InputStream in, OutputStream out) throws IOException {
    byte[] buffer = new byte[16384];
    int count;
    while ((count = in.read(buffer)) != -1) out.write(buffer,0,count);
  }

  static void write(File file, byte[] bytes) throws IOException {
    File parent = file.getParentFile();
    if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
    try (OutputStream out = new FileOutputStream(file)) { out.write(bytes); }
  }

  long importAsset(String name) throws IOException {
    try (InputStream in = asset("fixtures/" + name + ".zip")) { assertTrue(Archiver.getOkManifest(app,in) >= 0); }
    try (InputStream in = asset("fixtures/" + name + ".zip")) { assertTrue(Archiver.unArchive(app,in) >= 0); }
    assertTrue(TopoDroidApp.mData.getSurveyIdFromName(name) > 0);
    return activate(name);
  }

  /** Recreate the previous build's file-backed state for migration and byte-oracle tests. */
  long importFileProject(String name) throws IOException {
    ByteArrayOutputStream metadata = new ByteArrayOutputStream();
    try (ZipInputStream in = new ZipInputStream(asset("fixtures/" + name + ".zip"));
         ZipOutputStream out = new ZipOutputStream(metadata)) {
      ZipEntry entry;
      while ((entry = in.getNextEntry()) != null) {
        if (entry.getName().endsWith(".tdr")) {
          File file = new File(new File(TDPath.getSurveyDir(name),"tdr"),entry.getName());
          if (!QaFixtureRule.owns(file)) throw new IOException("Expected QA drawing");
          ByteArrayOutputStream drawing = new ByteArrayOutputStream();
          copy(in,drawing);
          write(file,drawing.toByteArray());
        } else {
          ByteArrayOutputStream content = new ByteArrayOutputStream();
          copy(in,content);
          byte[] value = content.toByteArray();
          String filename = entry.getName();
          String folder = filename.endsWith(".wav") ? "audio" : filename.endsWith(".txt") ? "note"
              : filename.endsWith(".jpg") || filename.endsWith(".png") ? "photo" : null;
          if (folder != null) {
            File legacy = new File(new File(TDPath.getSurveyDir(name),folder),filename);
            if (!QaFixtureRule.owns(legacy)) throw new IOException("Expected QA media");
            write(legacy,value);
          } else {
            out.putNextEntry(new ZipEntry(filename));
            out.write(value);
            out.closeEntry();
          }
        }
      }
    }
    byte[] zip = metadata.toByteArray();
    assertTrue(Archiver.getOkManifest(app,new ByteArrayInputStream(zip)) >= 0);
    assertTrue(Archiver.unArchive(app,new ByteArrayInputStream(zip)) >= 0);
    long sid = activate(name);
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      project.database.delete("meta","key IN ('sketch_authority','media_authority','missing_media_notice')",null);
    }
    return sid;
  }

  long activate(String name) {
    long sid = TopoDroidApp.mData.setSurvey(name,0);
    TDInstance.sid = sid;
    TDInstance.survey = name;
    TDPath.setSurveyPaths(name);
    return sid;
  }

  static SQLiteDatabase writable() {
    File file = com.topodroid.store.ProjectRegistry.file(com.topodroid.store.ProjectRegistry.workFolder(),TDInstance.survey);
    if (!QaFixtureRule.owns(file)) throw new AssertionError("Expected QA database");
    return SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
  }

  private static long instrument(long sid, double d, double b, double c, int status, String from, String to) {
    DataHelper data = TopoDroidApp.mData;
    long id = data.insertDistoXShot(sid,-1,d,b,c,0,1,status,"02:00:00:00:00:01",5);
    assertTrue(id > 0);
    data.updateShotName(id,sid,from,to);
    return id;
  }

  void kitchen(File archive) throws Exception {
    long sid = activate("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    data.updateSurveyInfo(sid,DATE,"QA",1.2345,"Synthetic cave","A",0);
    long leg = instrument(sid,6.125,25.37,2.15,0,"A","B");
    long back = instrument(sid,6.122,205.37,-2.15,0,"B","A");
    data.updateShotLeg(back,sid,LegType.BACK);
    instrument(sid,1.125,90,5,0,"B","");
    instrument(sid,0.8,10,55,TDStatus.DELETED,"B","");
    instrument(sid,55,75,60,TDStatus.OVERSHOOT,"B","");
    // Insert a right-wall LRUD splay before the existing backsight, before attaching media.
    long crossSplay = data.insertManualShotAt(sid,back,1700000000,0,1.75,115.37,0,0,0,0,0,LegType.XSPLAY,1);
    assertTrue(crossSplay > 0 && crossSplay != back);
    data.updateShotName(crossSplay,sid,"B","");
    long nextLeg = instrument(sid,4.25,31.5,1.25,0,"B","E");
    data.updateShotComment(leg,sid,"Café \"entrée\"");
    data.saveShotDistanceBearingClino(sid,data.selectShot(leg,sid));
    data.updateShotDistanceBearingClino(leg,sid,6.25f,25.4f,2.25f);
    assertTrue(data.insertStation(sid,"B","Repère \"rouge\"",1,"B","mark"));
    assertTrue(data.insertFixed(sid,-1,"A",-83.01234,36.54321,450.5,429.2,"Entrance",0,2,1.5,3.0)>=0);
    SketchManagementService service = new SketchManagementService(data,sid);
    SketchSummary main = service.create(SketchManagementFixtures.draft("main"));
    SketchSummary old = service.create(SketchManagementFixtures.draft("old"));
    service.reorder(Arrays.asList(old.id(),main.id()));
    service.setDeleted(old.id(),true);
    long section = data.insertPlot(sid,-1,"xx0",PlotType.PLOT_SECTION,0,"A","B",0,0,1,90,0,"mainp","Passage",0);
    long other = data.insertPlot(sid,-1,"xx1",PlotType.PLOT_SECTION,0,leg+" "+nextLeg,"",0,0,1,270,0,"mainp","Multileg",0);
    assertTrue(section >= 0 && other >= 0);
    SectionReferenceSelection choices = new SectionReferenceSelection();
    choices.setStation("A",true); choices.setSplays("B",false); choices.showOutOfPlane = false;
    assertTrue(SectionReferenceRepository.save(data,sid,section,choices));
    long shotPhoto = photo(sid,leg,MediaInfo.TYPE_SHOT,"Survey marker",0);
    long plotPhoto = photo(sid,main.id(),MediaInfo.TYPE_PLOT,"Breakdown",1);
    long stationPhoto = photo(sid,0,MediaInfo.TYPE_STATION,"B",0);
    data.updateStationPhoto(sid,"B",stationPhoto);
    assertTrue(shotPhoto != plotPhoto);
    data.updateAudio(sid,11,main.id(),DATE,MediaInfo.TYPE_PLOT);
    short[] samples = {0,1024,2048,0,-2048,-1024,0};
    ByteBuffer wav = ByteBuffer.allocate(44+2*samples.length).order(ByteOrder.LITTLE_ENDIAN);
    wav.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(wav.capacity()-8);
    wav.put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII)).putInt(16).putShort((short)1).putShort((short)1);
    wav.putInt(8000).putInt(16000).putShort((short)2).putShort((short)16);
    wav.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(2*samples.length);
    for (short sample : samples) wav.putShort(sample);
    write(new File(TDPath.getSurveyWavFile("Kitchen",MediaInfo.getMediaName(11,MediaInfo.TYPE_PLOT))),wav.array());
    assertTrue(data.insertSensor(sid,-1,leg,"Temperature",DATE,"Air","Celsius","12.3",MediaInfo.TYPE_SHOT)>=0);
    image(new File(TDPath.getSurveyPngFile("Kitchen","reference-grid")),true,0xff007733);
    for (PlotInfo plot : new PlotInfo[]{main.plan, main.profile, data.getPlotInfo(sid,section),data.getPlotInfo(sid,other)}) {
      drawing(plot,plotPhoto);
      if (PlotType.isSketch2D(plot.type)) data.updatePlotMaxScrap(sid,plot.id,1);
    }
    write(new File(TDPath.getSurveyNoteFile("Kitchen")),NOTE.getBytes(StandardCharsets.UTF_8));
    // Pin clock-generated fields so a second authoring run has the same semantic output.
    try (SQLiteDatabase db = writable()) {
      db.delete("meta","key IN ('sketch_authority','media_authority')",null);
      data.writeProject(sid,tx -> {
        tx.update("survey",1,FixtureRows.values("created",1700000000));
        try (android.database.Cursor rows = tx.db().rawQuery("SELECT id FROM shot_live",null)) {
          while (rows.moveToNext()) tx.update("shot",rows.getLong(0),FixtureRows.values("millis",1700000000));
        }
        return null;
      });
    }
    assertTrue(new Archiver().archiveSurvey(app,Uri.fromFile(archive)));
  }

  private static long photo(long sid,long target,int type,String title,int format) throws IOException {
    long id = TopoDroidApp.mData.insertOrUpdatePhoto(sid,-1,target,title,DATE,"Fixture image",0,"",type,format);
    assertTrue(id >= 0);
    image(new File(TDPath.getSurveyPhotoDir("Kitchen"),id + (format == 0 ? ".jpg" : ".png")),
        format != 0,0xff003311 | type << 20);
    return id;
  }

  private static void image(File file, boolean png, int color) throws IOException {
    if (!file.getParentFile().isDirectory() && !file.getParentFile().mkdirs()) throw new IOException("Cannot create photo directory");
    Bitmap bitmap = Bitmap.createBitmap(12,8,Bitmap.Config.ARGB_8888);
    bitmap.eraseColor(color);
    bitmap.setPixel(2,3,0xffffffff);
    try (FileOutputStream out = new FileOutputStream(file)) {
      assertTrue(bitmap.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG,90,out));
    } finally { bitmap.recycle(); }
  }

  private static void drawing(PlotInfo plot,long photo) throws IOException {
    boolean plan = PlotType.isPlan(plot.type);
    boolean paired = PlotType.isSketch2D(plot.type);
    DrawingCommandManager manager = new DrawingCommandManager(plan ? DrawingSurface.DRAWING_PLAN :
        paired ? DrawingSurface.DRAWING_PROFILE : DrawingSurface.DRAWING_SECTION,plot.name);
    DrawingLinePath wall = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
    wall.addStartPoint(4,8); wall.addPoint(24,32); wall.addPoint(60,20);
    manager.addCommand(wall);
    if (paired) {
      DrawingAreaPath pool = new DrawingAreaPath(BrushManager.getAreaIndexByThName("water"),1,"a",true,1);
      pool.addStartPoint(10,10); pool.addPoint(25,10); pool.addPoint(20,30); pool.closePath();
      manager.addCommand(pool);
      manager.addCommand(new DrawingPointPath(BrushManager.getPointIndexByThName("user"),20,12,0,1));
      manager.addCommand(new DrawingLabelPath("Étage B",22,24,0,"",1));
      manager.addUserStation(new DrawingStationUser("B",30,18,0,1));
    }
    if (plan) {
      DrawingLinePath section = new DrawingLinePath(BrushManager.getLineIndexByThName("section"),0);
      section.addStartPoint(20,5); section.addPoint(20,35); section.setOptions("-id xx0");
      manager.addCommand(section);
      manager.addCommand(new DrawingPointPath(BrushManager.getPointIndexByThName("section"),30,40,0,"","-scrap Kitchen-xx0",0));
      manager.addCommand(new DrawingPhotoPath("Breakdown",33,44,0,"",photo,1));
      manager.addCommand(new DrawingAudioPath(55,32,0,"",11,1));
      DrawingReferencePath ref = new DrawingReferencePath(BrushManager.getPointIndexByThName("reference"),50,60,0,1);
      ref.setSourceName("reference-grid.png"); ref.setSceneSize(80,50);
      ReferencePointHelper.setAlpha(ref,0.45f); ReferencePointHelper.setVisible(ref,true);
      ref.setOrientation(30);
      manager.addCommand(ref);
    }
    try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(SketchManagementService.drawingFile("Kitchen",plot.name))))) {
      DrawingIO.exportDataStreamFile(manager,(int)plot.type,plot,out,"Kitchen-"+plot.name,0,0);
    }
  }

  void addPrecision(long sid) {
    DataHelper data = TopoDroidApp.mData;
    long precise = instrument(sid,12.3456789012,123.456789012,-7.000000001,0,"B","C");
    long edit = instrument(sid,12.345678329467773,100.25000762939453,-3.000000238418579,0,"C","D");
    data.saveShotDistanceBearingClino(sid,data.selectShot(edit,sid));
    data.updateShotDistanceBearingClino(edit,sid,13f,100f,-3f);
    data.updateShotComment(edit,sid,COMMENT);
    assertTrue(data.updateSurveyDeclination(sid,0.1234567890123));
    assertTrue(data.insertFixed(sid,-1,"D",-83.123456789012,36.987654321098,431.123456789,410.987654321,"Precision",0,2,0.12,0.34)>=0);
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      FixtureRows.update(p.store,"shot",FixtureRows.values("millis",1700000001),precise,edit);
    }
  }

  /** Author a v60 input from the isolated candidate projects, even after the production cutover. */
  void packLegacy(File root,ZipOutputStream out) throws IOException {
    if (!QaFixtureRule.owns(root)) throw new IOException("Expected a QA work folder");
    File fixture = File.createTempFile("v60-",".sqlite",QaFixtureRule.root());
    try {
      // The original project schema has the v60 survey columns, with one extra project meta table.
      try (InputStream in = asset("fixtures/schema/kitchen-v1.sqlite"); OutputStream dest = new FileOutputStream(fixture)) {
        copy(in,dest);
      }
      try (SQLiteDatabase db = SQLiteDatabase.openDatabase(fixture.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        String[] tables = {"surveys","shots","stations","plots","fixeds","photos","audios","sensors","originals","configs"};
        db.execSQL("DROP TABLE meta");
        for (String table : tables) db.delete(table,null,null);
        for (String survey : new String[]{"Demo","Kitchen"}) {
          db.execSQL("ATTACH DATABASE ? AS project",new Object[]{new File(root,survey+"/project.sqlite").getPath()});
          for (String table : tables) {
            java.util.List<String> columns = new java.util.ArrayList<>();
            try (android.database.Cursor fields = db.rawQuery("PRAGMA main.table_info("+table+")",null)) {
              while (fields.moveToNext()) columns.add(fields.getString(1));
            }
            String names = android.text.TextUtils.join(",",columns);
            String source = table;
            String owner = Long.toString(TopoDroidApp.mData.getSurveyId(survey));
            if ("configs".equals(table)) {
              db.execSQL("INSERT INTO main.configs SELECT CASE key WHEN 'sketch_profile_survey' THEN key||'_' ELSE key||':' END||?,value FROM project.local_state",new Object[]{owner});
              db.execSQL("INSERT INTO main.configs SELECT 'section_refs:'||?||':'||id,section_refs FROM project.plot_live WHERE section_refs IS NOT NULL",new Object[]{owner});
              continue;
            }
            if ("surveys".equals(table)) {
              source = "survey";
              columns.set(columns.indexOf("id"),owner);
            } else if (table.equals("stations") || table.equals("fixeds")) {
              source = table.equals("stations") ? "stations" : "fixed";
              columns.set(columns.indexOf("surveyId"),owner);
            } else if ("plots".equals(table)) {
              source = "plot_live";
              columns.set(columns.indexOf("surveyId"),owner);
            } else if (table.equals("photos") || table.equals("audios") || table.equals("sensors")) {
              source = table.substring(0,table.length()-1);
              columns.set(columns.indexOf("surveyId"),owner);
              columns.set(columns.indexOf("shotId"),"coalesce(shot_id,plot_id,station_id,0)");
            } else if ("shots".equals(table) || "originals".equals(table)) {
              source = "shots".equals(table) ? "shot" : "shot_original";
              columns.set(columns.indexOf("surveyId"),owner);
              if ("originals".equals(table)) columns.set(columns.indexOf("shotId"),"shot_id");
            }
            db.execSQL("INSERT INTO main."+table+" ("+names+") SELECT "+android.text.TextUtils.join(",",columns)+" FROM project."+source+(source.endsWith("_live") ? "" : "_live"));
          }
          // The v60 global database stores the user-visible sketch order by representative ID.
          long sid = TopoDroidApp.mData.getSurveyId(survey);
          java.util.List<Long> order = new java.util.ArrayList<>();
          for (SketchSummary sketch : new SketchManagementService(TopoDroidApp.mData,sid).list()) order.add(sketch.id());
          db.execSQL("INSERT INTO main.configs(key,value) VALUES (?,?)",new Object[]{"sketch_order:"+sid,SketchSummary.encodeOrder(order)});
          db.execSQL("DETACH DATABASE project");
        }
        db.execSQL("ATTACH DATABASE ? AS catalog",new Object[]{new File(root,"catalog.sqlite").getPath()});
        db.execSQL("INSERT INTO configs (key,value) SELECT key,value FROM catalog.config");
        db.execSQL("DETACH DATABASE catalog");
        db.setVersion(60);
      }
      out.putNextEntry(new ZipEntry("distox14.sqlite"));
      try (InputStream in = new FileInputStream(fixture)) { copy(in,out); }
      out.closeEntry();
      for (String survey : new String[]{"Demo","Kitchen"}) {
        activate(survey);
        File archive = File.createTempFile("fixture-", ".zip",QaFixtureRule.root());
        try {
          if (!new Archiver().archiveSurvey(app,Uri.fromFile(archive))) throw new IOException("Could not export QA fixture");
          try (ZipInputStream input = new ZipInputStream(new FileInputStream(archive))) {
            ZipEntry entry;
            while ((entry = input.getNextEntry()) != null) {
              String name = entry.getName();
              String folder = name.endsWith(".tdr") ? "tdr" : name.endsWith(".wav") ? "audio"
                  : name.equals(survey+".txt") ? "note" : name.endsWith(".jpg") || name.endsWith(".png") ? "photo" : null;
              if (folder == null) continue;
              out.putNextEntry(new ZipEntry(survey+"/"+folder+"/"+name));
              copy(input,out);
              out.closeEntry();
            }
          }
        } finally { archive.delete(); }
      }
    } finally { SQLiteDatabase.deleteDatabase(fixture); }
  }

  static void unpack(File root, InputStream input) throws IOException {
    try (ZipInputStream zip = new ZipInputStream(input)) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        File dest = new File(root,entry.getName());
        if (!dest.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator)) throw new IOException("Invalid fixture entry");
        File dir = entry.isDirectory() ? dest : dest.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create " + dir);
        if (!entry.isDirectory()) {
          try (OutputStream out = new FileOutputStream(dest)) { copy(zip,out); }
        }
      }
    }
  }
}
