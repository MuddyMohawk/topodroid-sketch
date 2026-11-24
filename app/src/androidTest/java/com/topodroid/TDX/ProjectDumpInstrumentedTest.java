package com.topodroid.TDX;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipOutputStream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.EXCHANGE})
public class ProjectDumpInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private ProjectDumpFixtures fixtures;

  @Before public void initialize() { fixtures = new ProjectDumpFixtures(); }

  @Test public void versionOneProjectMigratesWithGoldenIntact() throws Exception {
    fixtures.importAsset("Kitchen"); // Supplies the drawing, media and note files for the fixture.
    File project = new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(project));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v1.sqlite");
         OutputStream out = new FileOutputStream(project)) {
      ProjectDumpFixtures.copy(in, out);
    }
    byte[] projectId, replicaId;
    try (SQLiteDatabase reader = com.topodroid.store.ProjectStore.openReader(project);
         Cursor c = reader.rawQuery("SELECT value FROM meta WHERE key='project_uuid'",null)) {
      assertEquals(1, reader.getVersion());
      assertTrue(c.moveToFirst());
      projectId = c.getBlob(0);
    }
    try (com.topodroid.store.ProjectStore migrated = com.topodroid.store.ProjectStore.open(project)) {
      assertEquals(2, migrated.db().getVersion());
      assertEquals(0, migrated.revision());
      try (Cursor c = migrated.db().rawQuery("SELECT uuid,name,(SELECT value FROM meta WHERE key='project_uuid'),"
          + "(SELECT value FROM meta WHERE key='lamport'),(SELECT value FROM meta WHERE key='local_seq')"
          + " FROM replica WHERE idx=(SELECT value FROM meta WHERE key='self_replica')",null)) {
        assertTrue(c.moveToFirst());
        replicaId = c.getBlob(0);
        assertEquals(16,replicaId.length);
        assertFalse(Arrays.equals(projectId,replicaId));
        assertEquals(android.os.Build.MODEL,c.getString(1));
        assertArrayEquals(projectId,c.getBlob(2));
        assertEquals(0,c.getLong(3));
        assertEquals(0,c.getLong(4));
        assertFalse(c.moveToNext());
      }
    }
    try (com.topodroid.store.ProjectStore reopened = com.topodroid.store.ProjectStore.open(project);
         Cursor c = reopened.db().rawQuery("SELECT uuid FROM replica",null)) {
      assertTrue(c.moveToFirst());
      assertArrayEquals(replicaId,c.getBlob(0));
      assertFalse(c.moveToNext());
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(project.getParentFile().getParentFile(), "catalog.sqlite")));
    fixtures.open();
    assertEquals(golden("Kitchen"), dumpTwice(TopoDroidApp.mData.getSurveyIdFromName("Kitchen")));
  }

  private static String dumpTwice(long sid) throws IOException {
    String first = ProjectDump.dump(sid);
    assertEquals(first,ProjectDump.dump(sid));
    assertFalse(first.matches("(?s).*(?:surveyId|shotId|photoId|plotId|rowid)=.*"));
    return first;
  }

  private static String golden(String name) throws IOException {
    try (InputStream input = ProjectDumpFixtures.asset("goldens/project-dump/" + name + ".txt")) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ProjectDumpFixtures.copy(input,out);
      return out.toString("UTF-8");
    }
  }

  @Test public void archivesMatchGoldens() throws Exception {
    long demo = fixtures.importAsset("Demo");
    long kitchen = fixtures.importAsset("Kitchen");
    // The active survey is Kitchen while the first dump resolves Demo's files.
    assertEquals(golden("Demo"),dumpTwice(demo));
    assertEquals(golden("Kitchen"),dumpTwice(kitchen));
    File note = new File(TDPath.getSurveyNoteFile("Kitchen"));
    assertEquals(ProjectDumpFixtures.NOTE,new String(SketchFileJournal.read(note),StandardCharsets.UTF_8));
  }

  @Test public void legacyFolderMatchesBothGoldensAtStoredPrecision() throws Exception {
    File root = fixtures.switchFolder("legacy");
    ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    fixtures.open();
    for (String name : Arrays.asList("Demo","Kitchen")) {
      long sid = TopoDroidApp.mData.getSurveyIdFromName(name);
      assertTrue(sid > 0);
      String dump = dumpTwice(sid);
      assertEquals(golden("legacy-" + name),dump);
      if (name.equals("Kitchen")) assertPrecision(dump);
    }
  }

  @Test public void conversionRecoversPendingSketchEditsFromCopiedCommitTokens() throws Exception {
    File root = fixtures.switchFolder("journal-conversion");
    ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    File legacy = new File(root,"distox14.sqlite");
    File prepared = new File(root,"fixture-preparation.sqlite");
    assertTrue(legacy.renameTo(prepared));
    byte[] before = {1,2,3}, after = {4,5,6};
    List<File> originals = new ArrayList<>(), targets = new ArrayList<>(), journals = new ArrayList<>();
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(prepared.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      for (String name : Arrays.asList("Demo","Kitchen")) {
        long sid;
        try (Cursor c = db.rawQuery("SELECT id FROM surveys WHERE name=?",new String[]{name})) { assertTrue(c.moveToFirst()); sid=c.getLong(0); }
        File survey = new File(root,name);
        File journalDir=new File(survey,".sketch-edit-"+sid), from=new File(survey,"tdr/before.tdr"), to=new File(survey,"tdr/after.tdr");
        ProjectDumpFixtures.write(from,before);
        SketchFileJournal journal=new SketchFileJournal(journalDir);
        journal.stage(from,to,after);
        journal.seal();
        journal.apply(null);
        String key=SketchManagementService.commitKey(sid);
        db.delete("configs","key=?",new String[]{key});
        db.execSQL("INSERT INTO configs (key,value) VALUES (?,?)",new Object[]{key,name.equals("Demo") ? journal.token : "older-token"});
        originals.add(from); targets.add(to); journals.add(journalDir);
      }
    }
    assertTrue(prepared.renameTo(legacy));
    byte[] frozen=SketchFileJournal.read(legacy);
    fixtures.open();
    assertTrue(TopoDroidApp.mData.takeConversionProblems().isEmpty());
    assertArrayEquals(frozen,SketchFileJournal.read(legacy));
    assertFalse(originals.get(0).exists());
    assertArrayEquals(after,SketchFileJournal.read(targets.get(0)));
    assertArrayEquals(before,SketchFileJournal.read(originals.get(1)));
    assertFalse(targets.get(1).exists());
    for (File journal : journals) assertFalse(journal.exists());
  }

  private static void assertPrecision(String dump) {
    assertTrue(dump.contains("d=12.3456789012 b=123.456789012 c=-7.000000001"));
    assertTrue(dump.contains("d=12.345678329467773 b=100.25000762939453 c=-3.000000238418579"));
    assertTrue(dump.contains("declination=0.1234567890123"));
    assertTrue(dump.contains("lon=-83.123456789012 lat=36.987654321098"));
    assertTrue(dump.contains("comment=" + ProjectDump.escape(ProjectDumpFixtures.COMMENT)));
  }

  @Test public void appRenameKeepsDrawingsNoteAndViewerInTheRenamedProject() throws Exception {
    File root=fixtures.switchFolder("native-rename");
    fixtures.open();
    long sid=fixtures.importAsset("Kitchen");
    File previous=new File(root,"Kitchen"), renamed=new File(root,"Renamed");
    File[] drawings=new File(previous,"tdr").listFiles((dir,file) -> file.startsWith("Kitchen-") && file.endsWith(".tdr"));
    assertNotNull(drawings);
    assertTrue(drawings.length > 0);
    byte[] note=SketchFileJournal.read(new File(previous,"note/Kitchen.txt"));
    assertTrue(fixtures.app.renameCurrentSurvey(sid,"Renamed"));
    assertFalse(previous.exists());
    assertEquals(sid,TopoDroidApp.mData.getSurveyId("Renamed"));
    assertArrayEquals(note,SketchFileJournal.read(new File(renamed,"note/Renamed.txt")));
    for (File drawing : drawings) {
      assertTrue(drawing.getName(),new File(renamed,"tdr/Renamed-"+drawing.getName().substring("Kitchen-".length())).isFile());
    }
    try (com.topodroid.c3db.DataHelper viewer = new com.topodroid.c3db.DataHelper(new File(renamed,"project.sqlite"))) {
      assertEquals(sid,viewer.getSurveyInfo("Renamed").id);
      assertFalse(viewer.getSurveyShots(sid,0).isEmpty());
      assertNull(viewer.getSurveyInfo("Kitchen"));
    }
    assertFalse(new File(root,"distox14.sqlite").exists());
  }

  @Test @TestTier(TestTier.Tier.DIAGNOSTIC)
  public void buildFixtureCandidates() throws Exception {
    File out = new File(QaFixtureRule.root(),"candidates");
    if (!out.mkdir()) throw new IOException("Could not create candidate directory");
    File kitchenZip = new File(out,"Kitchen.zip");
    fixtures.kitchen(kitchenZip);
    File legacy = fixtures.switchFolder("legacy");
    fixtures.open();
    long demo = fixtures.importAsset("Demo");
    assertTrue(new Archiver().unArchive(fixtures.app,kitchenZip.getPath(),false) >= 0);
    assertTrue(TopoDroidApp.mData.getSurveyIdFromName("Kitchen") > 0);
    long kitchen = fixtures.activate("Kitchen");
    writeGolden(out,"Demo",dumpTwice(demo));
    writeGolden(out,"Kitchen",dumpTwice(kitchen));
    fixtures.addPrecision(kitchen);
    writeGolden(out,"legacy-Demo",dumpTwice(demo));
    String precise = dumpTwice(kitchen);
    assertPrecision(precise);
    writeGolden(out,"legacy-Kitchen",precise);
    TopoDroidApp.mData.closeDatabase();
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(new File(out,"legacy-workdir-v60.zip")))) {
      ProjectDumpFixtures.packLegacy(legacy,zip);
    }
    if ("true".equals(InstrumentationRegistry.getArguments().getString("project_fixture_output"))) {
      File dest = new File(fixtures.app.getExternalFilesDir(null),"project-dump-" + System.currentTimeMillis());
      if (!dest.mkdir()) throw new IOException("Could not create fixture output directory");
      File[] files = out.listFiles();
      assertNotNull(files);
      for (File file : files) {
        try (InputStream in = new FileInputStream(file); OutputStream target = new FileOutputStream(new File(dest,file.getName()))) {
          ProjectDumpFixtures.copy(in,target);
        }
      }
      android.os.Bundle result = new android.os.Bundle();
      result.putString("stream","PROJECT_FIXTURES " + dest + "\n");
      InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
    }
  }

  private static void writeGolden(File dir,String name,String dump) throws IOException {
    ProjectDumpFixtures.write(new File(dir,name + ".txt"),dump.getBytes(StandardCharsets.UTF_8));
  }

  @Test @TestTier(TestTier.Tier.DIAGNOSTIC)
  public void measureFixtureSketchLoadAndSave() throws Exception {
    for (String name : Arrays.asList("Demo","Kitchen")) {
      long sid = fixtures.importAsset(name);
      for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
        File file = SketchManagementService.drawingFile(name,plot.name);
        if (!file.exists()) continue;
        assertTrue(QaFixtureRule.owns(file));
        int count = new TdrFileItemSource().read(name,plot.name).items.size();
        long size = file.length();
        String fullName = name + "-" + plot.name;
        DrawingSurface[] view = new DrawingSurface[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
          view[0] = new DrawingSurface(fixtures.app,null);
          int mode = com.topodroid.types.PlotType.isPlan(plot.type) ? DrawingSurface.DRAWING_PLAN :
              com.topodroid.types.PlotType.isProfile(plot.type) ? DrawingSurface.DRAWING_PROFILE : DrawingSurface.DRAWING_SECTION;
          view[0].resetManager(mode,fullName,com.topodroid.types.PlotType.isExtended(plot.type));
          view[0].setManager(mode,(int)plot.type);
        });
        long start = System.nanoTime();
        assertTrue(DrawingIO.doLoadDataStream(view[0],file.getPath(),0,0,new SymbolsPalette(),null,false,plot.name));
        long loaded = System.nanoTime();
        DrawingCommandManager manager = view[0].getManager(plot.type);
        SavePlotFileTask save = new SavePlotFileTask(fixtures.app,fixtures.app,null,null,null,null,manager,plot,
            fullName,plot.type,(int)plot.azimuth,0,PlotSave.HANDLER,1,false);
        long saveStart = System.nanoTime();
        assertTrue(save.doInBackground());
        long saved = System.nanoTime();
        assertEquals(count,new TdrFileItemSource().read(name,plot.name).items.size());
        android.os.Bundle result = new android.os.Bundle();
        result.putString("stream",String.format(Locale.US,"PROJECT_TIMING %s items=%d bytes=%d load_ms=%.3f save_ms=%.3f\n",
            fullName,count,size,(loaded-start)/1e6,(saved-saveStart)/1e6));
        InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
      }
    }
  }

  @Test public void changingOnlyLocalIdsLeavesTheDumpIdentical() throws Exception {
    long first = fixtures.importAsset("Kitchen");
    String baseline = dumpTwice(first);
    fixtures.switchFolder("second");
    fixtures.open();
    TopoDroidApp.mData.setSurvey("Spacer",0);
    long second = fixtures.importAsset("Kitchen");
    assertNotEquals(first,second);
    try (SQLiteDatabase db = ProjectDumpFixtures.writable()) {
      rekeyKitchen(db,second);
    }
    assertEquals(baseline,dumpTwice(second));
  }

  private static List<Long> ids(SQLiteDatabase db,String table,long sid) {
    List<Long> result = new ArrayList<>();
    try (Cursor row = db.rawQuery("SELECT id FROM " + table + " WHERE surveyId=? ORDER BY id",new String[]{Long.toString(sid)})) {
      while (row.moveToNext()) result.add(row.getLong(0));
    }
    return result;
  }

  // This test owns the second Kitchen import, including its files. Each domain has a distinct offset.
  private static void rekeyKitchen(SQLiteDatabase db,long sid) throws IOException {
    List<String> tables = Arrays.asList("shots","plots","photos","audios","sensors","fixeds");
    Map<String,List<Long>> before = new HashMap<>();
    for (String table : tables) before.put(table,ids(db,table,sid));
    Map<String,Integer> offsets = new HashMap<>();
    for (int i=0; i<tables.size(); i++) offsets.put(tables.get(i),(i+1)*100);
    List<SketchSummary> order = new SketchManagementService(TopoDroidApp.mData,sid).list();
    List<Long> newOrder = new ArrayList<>();
    for (SketchSummary sketch : order) newOrder.add(sketch.id()+offsets.get("plots"));
    for (long id : before.get("photos")) {
      File folder = new File(TDPath.getSurveyPhotoDir("Kitchen"));
      File old = new File(folder,id + ".jpg");
      String ext = old.exists() ? ".jpg" : ".png";
      assertTrue(new File(folder,id+ext).renameTo(new File(folder,(id+offsets.get("photos"))+ext)));
    }
    for (long id : before.get("audios")) {
      File folder = new File(TDPath.getSurveyAudioDir("Kitchen"));
      assertTrue(new File(folder,id+"p.wav").renameTo(new File(folder,(id+offsets.get("audios"))+"p.wav")));
    }
    List<PlotInfo> plots = TopoDroidApp.mData.selectAllPlots(sid);
    for (PlotInfo plot : plots) {
      File file = SketchManagementService.drawingFile("Kitchen",plot.name);
      if (!file.exists()) continue;
      byte[] bytes = SketchFileJournal.read(file);
      ByteBuffer record = ByteBuffer.wrap(bytes);
      SketchDrawingRewrite.scan(bytes,(kind,scrap,start,end,media) -> {
        if (media >= 0) record.putInt(media,record.getInt(media) + offsets.get(kind == 'Y' ? "photos" : "audios"));
      });
      if (com.topodroid.types.PlotType.isMultilegSection(plot.type,plot.view)) {
        bytes = SketchDrawingRewrite.rewrite(bytes,Collections.emptyMap(),0,0,rekeyLegs(plot.start,offsets.get("shots")));
      }
      ProjectDumpFixtures.write(file,bytes);
    }
    db.beginTransaction();
    try {
      for (String table : tables) {
        assertFalse(table,before.get(table).isEmpty());
        db.execSQL("UPDATE "+table+" SET id=id+? WHERE surveyId=?",new Object[]{offsets.get(table),sid});
        List<Long> expected = new ArrayList<>();
        for (long id : before.get(table)) expected.add(id + offsets.get(table));
        assertEquals(table,expected,ids(db,table,sid));
      }
      db.execSQL("UPDATE originals SET shotId=shotId+? WHERE surveyId=?", new Object[]{offsets.get("shots"),sid});
      for (String table : Arrays.asList("photos","audios","sensors")) {
        db.execSQL("UPDATE "+table+" SET shotId=shotId+? WHERE surveyId=? AND reftype=1",new Object[]{offsets.get("shots"),sid});
        db.execSQL("UPDATE "+table+" SET shotId=shotId+? WHERE surveyId=? AND reftype IN (2,3)",new Object[]{offsets.get("plots"),sid});
      }
      db.execSQL("UPDATE stations SET photoId=photoId+? WHERE surveyId=? AND photoId>0",new Object[]{offsets.get("photos"),sid});
      for (PlotInfo plot : plots) {
        if (com.topodroid.types.PlotType.isMultilegSection(plot.type,plot.view)) {
          db.execSQL("UPDATE plots SET start=? WHERE surveyId=? AND id=?",
              new Object[]{rekeyLegs(plot.start,offsets.get("shots")),sid,plot.id+offsets.get("plots")});
        }
      }
      db.execSQL("UPDATE configs SET value=? WHERE key=?",new Object[]{SketchSummary.encodeOrder(newOrder),SketchManagementService.orderKey(sid)});
      for (long plot : before.get("plots")) {
        db.execSQL("UPDATE configs SET key=? WHERE key=?",new Object[]{SectionReferenceRepository.key(sid,plot+offsets.get("plots")),SectionReferenceRepository.key(sid,plot)});
      }
      db.setTransactionSuccessful();
    } finally { db.endTransaction(); }
  }

  private static String rekeyLegs(String ids,int offset) {
    StringJoiner legs = new StringJoiner(" ");
    for (String id : ids.trim().split("\\s+")) legs.add(Long.toString(Long.parseLong(id) + offset));
    return legs.toString();
  }

  @Test public void fileBytesPrecisionAttachmentsAndShotOrderEachChangeTheDump() throws Exception {
    long sid = fixtures.importAsset("Kitchen");
    String baseline = ProjectDump.dump(sid);
    File photos = new File(TDPath.getSurveyPhotoDir("Kitchen"));
    try (SQLiteDatabase db = ProjectDumpFixtures.writable()) {
      long photo = ids(db,"photos",sid).get(0);
      for (String file : new String[]{photo+".jpg","reference-grid.png"}) {
        try (RandomAccessFile rw = new RandomAccessFile(new File(photos,file),"rw")) {
          int value = rw.readUnsignedByte();
          rw.seek(0); rw.write(value ^ 1);
          assertNotEquals(file,baseline,ProjectDump.dump(sid));
          rw.seek(0); rw.write(value);
        }
        assertEquals(baseline,ProjectDump.dump(sid));
      }
      List<Long> shots = ids(db,"shots",sid);
      long a = shots.get(0), b = shots.get(1);
      String[] changes = {
        "UPDATE shots SET distance=distance+0.0000000001 WHERE id="+a,
        "UPDATE photos SET shotId="+b+" WHERE id="+photo,
        "UPDATE shots SET id=CASE id WHEN "+a+" THEN "+b+" ELSE "+a+" END WHERE id IN ("+a+","+b+")"
      };
      String[] reversals = {
        "UPDATE shots SET distance=6.25 WHERE id="+a,
        "UPDATE photos SET shotId="+a+" WHERE id="+photo,changes[2]
      };
      for (int i=0; i<changes.length; i++) {
        db.execSQL(changes[i]+" AND surveyId=?",new Object[]{sid});
        assertNotEquals(changes[i],baseline,ProjectDump.dump(sid));
        db.execSQL(reversals[i]+" AND surveyId=?",new Object[]{sid});
        assertEquals(baseline,ProjectDump.dump(sid));
      }
    }
  }
}
