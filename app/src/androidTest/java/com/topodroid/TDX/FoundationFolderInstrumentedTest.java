package com.topodroid.TDX;

import android.database.Cursor;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.DRAWING, TestFeatures.Feature.EXCHANGE})
public class FoundationFolderInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  static long number(SQLiteDatabase db, String query) {
    try (Cursor c = db.rawQuery(query,null)) {
      assertTrue(query,c.moveToFirst());
      return c.getLong(0);
    }
  }

  static long meta(ProjectStore store,String key) {
    return number(store.db(),"SELECT value FROM meta WHERE key='"+key+"'");
  }

  static DrawingLinePath wall(DrawingCommandManager manager) {
    DrawingLinePath stroke = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
    stroke.addStartPoint(3,7);
    stroke.addPoint(21,35);
    manager.addCommand(stroke);
    return stroke;
  }

  static void copyFile(File source,File target) throws IOException {
    if (!QaFixtureRule.owns(source) || !QaFixtureRule.owns(target)) throw new IOException("Expected QA files");
    try (InputStream in = new FileInputStream(source); OutputStream out = new FileOutputStream(target)) {
      ProjectDumpFixtures.copy(in,out);
    }
  }

  private static void installCopy(File database, File original, File empty) throws IOException {
    assertFalse(new File(empty,"catalog.sqlite").exists());
    File project = new File(empty,"Kitchen");
    File assets = new File(project,"assets");
    assertTrue(assets.mkdirs());
    copyFile(database,new File(project,ProjectStore.FILE_NAME));
    File[] files = new File(original,"assets").listFiles();
    assertNotNull(files);
    for (File source : files) copyFile(source,new File(assets,source.getName()));
    assertEquals(new HashSet<>(Arrays.asList("assets",ProjectStore.FILE_NAME)),new HashSet<>(Arrays.asList(project.list())));
  }

  private static void checkIntegrity(SQLiteDatabase db) {
    try (Cursor c = db.rawQuery("PRAGMA integrity_check",null)) {
      assertTrue(c.moveToFirst());
      assertEquals("ok",c.getString(0));
      assertFalse(c.moveToNext());
    }
    try (Cursor c = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(c.moveToFirst()); }
  }

  private static void checkStoredPaths(SQLiteDatabase db,File source) {
    // Scan the frozen fixture, including non-synced settings and import receipts.
    // A surveyor's free text may legitimately mention a path in a different survey.
    try (Cursor tables = db.rawQuery("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%'",null)) {
      while (tables.moveToNext()) {
        String table = tables.getString(0);
        try (Cursor rows = db.rawQuery("SELECT * FROM \""+table.replace("\"","\"\"")+"\"",null)) {
          while (rows.moveToNext()) {
            for (int i=0;i<rows.getColumnCount();i++) {
              if (rows.getType(i)!=Cursor.FIELD_TYPE_STRING) continue;
              String value = rows.getString(i);
              assertFalse(table+"."+rows.getColumnName(i),value.contains(source.getAbsolutePath())
                  || new File(value).isAbsolute() || value.startsWith("content://") || value.startsWith("file://"));
            }
          }
        }
      }
    }
  }

  private static byte[] bytes(File file) throws IOException {
    try (InputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      ProjectDumpFixtures.copy(in,out);
      return out.toByteArray();
    }
  }

  private static Set<String> checkAssets(ProjectStore store) throws Exception {
    Set<String> hashes = new HashSet<>();
    File directory = new File(new File(store.db().getPath()).getParentFile(),"assets");
    try (Cursor c = store.db().rawQuery("SELECT lower(hex(uuid))||'.'||ext,size,sha256 FROM asset",null)) {
      while (c.moveToNext()) {
        File file = new File(directory,c.getString(0));
        assertEquals(directory.getCanonicalFile(),file.getCanonicalFile().getParentFile());
        assertTrue(file.isFile());
        assertEquals(file.length(),c.getLong(1));
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes(file));
        assertArrayEquals(c.getBlob(2),digest);
        hashes.add(Arrays.toString(digest));
      }
    }
    assertFalse(hashes.isEmpty());
    return hashes;
  }

  private static void checkItemLinks(SQLiteDatabase db) throws Exception {
    try (Cursor c = db.rawQuery("SELECT codec,scrap,data,link_station_id,link_plot_id,link_asset_id FROM sketch_item",null)) {
      assertTrue(c.getCount()>0);
      while (c.moveToNext()) {
        TdrCodec.Item item = new TdrCodec.Item(c.getInt(0),c.getInt(1),c.getBlob(2));
        assertEquals(0,item.mediaId());
        if (item.kind=='U') {
          assertEquals("",TdrCodec.userStationName(item.codec,item.data));
          assertFalse(c.isNull(3));
        }
        if ("section".equals(item.symbol) || (item.symbol!=null && item.symbol.endsWith(":section"))) {
          DrawingPath path = DrawingIO.decodeItem(item,0,0,null);
          String name = DrawingItemName.sectionOption(path.getOptions(),item.kind=='P' ? "-scrap" : "-id");
          if (name!=null) {
            assertEquals(".",name);
            assertFalse(c.isNull(4));
          }
        }
        String image = item.referenceName();
        if (image!=null && !image.isEmpty()) assertFalse(c.isNull(5));
      }
    }
  }

  private void snapshotPendingStroke(ProjectDumpFixtures folders,long sid) throws Exception {
    DataHelper data = TopoDroidApp.mData;
    File original = new File(TDPath.getSurveyDir("Kitchen"));
    File snapshot = new File(QaFixtureRule.root(),"drawing-snapshot.sqlite");
    String before = ProjectDump.dump(sid);
    String captured;
    long revision;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      long plot = data.getPlotInfo(sid,"mainp").id;
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      manager.openSketch(p.store,plot,"Kitchen");
      try {
        DrawingLinePath line = wall(manager);
        assertEquals(0,line.itemId());
        // A tool changed the manager without notifying the autosave timer.
        p.store.snapshotTo(snapshot);
        assertTrue(line.itemId()>0);
        captured = ProjectDump.dump(sid);
        assertNotEquals(before,captured);
        revision = p.store.revision();
      } finally { manager.closeSketch(); }
      SurveyAssets.writeNote("Kitchen","after snapshot",false);
      assertTrue(p.store.revision()>revision);
    }
    installCopy(snapshot,original,folders.switchFolder("snapshot-copy"));
    folders.open();
    long copy = TopoDroidApp.mData.getSurveyId("Kitchen");
    assertTrue(copy>0);
    assertEquals(captured,ProjectDump.dump(copy));
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(copy)) {
      assertEquals(revision,p.store.revision());
      checkIntegrity(p.database);
      checkAssets(p.store);
    }
  }

  @Test public void archiveSnapshotIncludesPendingSketchAtItsOwnRevision() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    snapshotPendingStroke(folders,folders.importAsset("Kitchen"));
  }

  private static int compareRows(SQLiteDatabase legacy,String source,long sid,SQLiteDatabase current,String query) {
    int count = 0;
    try (Cursor before = legacy.rawQuery(source,new String[]{Long.toString(sid)});
         Cursor after = current.rawQuery(query,null)) {
      assertEquals(before.getColumnCount(),after.getColumnCount());
      while (before.moveToNext()) {
        assertTrue("Missing converted row "+count,after.moveToNext());
        for (int i=0;i<before.getColumnCount();i++) {
          String field = before.getColumnName(i)+" at row "+count;
          assertEquals(field,before.getType(i),after.getType(i));
          switch (before.getType(i)) {
            case Cursor.FIELD_TYPE_INTEGER: assertFalse(field,after.isNull(i)); assertEquals(field,before.getLong(i),after.getLong(i)); break;
            case Cursor.FIELD_TYPE_FLOAT: assertFalse(field,after.isNull(i)); assertEquals(field,before.getDouble(i),after.getDouble(i),0); break;
            default: assertEquals(field,before.getString(i),after.getString(i));
          }
        }
        ++count;
      }
      assertFalse("Unexpected extra converted row",after.moveToNext());
    }
    return count;
  }

  @Test public void releasedMeasurementsAndAttachmentBytesSurviveDirectConversion() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    File root = fixtures.switchFolder("direct-conversion");
    // An explicit instrumentation argument selects a disposable private field rehearsal on the emulator.
    boolean field = "true".equals(InstrumentationRegistry.getArguments().getString("fieldRehearsal"));
    File input = new File(fixtures.app.getExternalFilesDir(null),"released-input.zip");
    ProjectDumpFixtures.unpack(root,field ? new FileInputStream(input) : ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    File source = new File(root,"distox14.sqlite");
    byte[] sourceHash = MessageDigest.getInstance("SHA-256").digest(bytes(source));
    fixtures.open();
    int projects = 0, shots = 0, originals = 0, plots = 0, attachments = 0;
    try (SQLiteDatabase legacy = SQLiteDatabase.openDatabase(source.getPath(),null,SQLiteDatabase.OPEN_READONLY);
         Cursor surveys = legacy.rawQuery("SELECT id,name FROM surveys ORDER BY id",null)) {
      while (surveys.moveToNext()) {
        String name = surveys.getString(1);
        long old = surveys.getLong(0);
        assertTrue("Legacy project was registered",TopoDroidApp.mData.getSurveyId(name)>0);
        long sid = fixtures.activate(name);
        try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
          checkIntegrity(p.database);
          String fields = "id,coalesce(fStation,''),coalesce(tStation,''),distance,bearing,clino,roll,"
              +"acceleration,magnetic,dip,coalesce(extend,0),coalesce(flag,0),coalesce(leg,0),coalesce(status,0)";
          shots += compareRows(legacy,"SELECT "+fields+" FROM shots WHERE surveyId=? ORDER BY id",old,p.database,
              "SELECT "+fields+" FROM shot_live ORDER BY ord,uuid");
          fields = "distance,bearing,clino,depth,datamode";
          originals += compareRows(legacy,"SELECT shotId,"+fields+" FROM originals WHERE surveyId=? AND EXISTS "
              +"(SELECT 1 FROM shots WHERE shots.surveyId=originals.surveyId AND shots.id=originals.shotId) ORDER BY shotId,rowid",
              old,p.database,"SELECT shot_id,"+fields+" FROM shot_original_live ORDER BY shot_id,id");
          fields = "id,name,type,status,coalesce(start,''),coalesce(view,'')";
          plots += compareRows(legacy,"SELECT "+fields+" FROM plots WHERE surveyId=? ORDER BY id",old,p.database,
              "SELECT "+fields+" FROM plot_live ORDER BY id");
          try (Cursor converted = p.database.rawQuery("SELECT source,source_sha256,item_count,plot_id FROM sketch_import",null)) {
            while (converted.moveToNext()) {
              if (converted.isNull(1)) continue;
              File original = new File(new File(root,name+"/tdr"),converted.getString(0));
              assertArrayEquals(converted.getBlob(1),MessageDigest.getInstance("SHA-256").digest(bytes(original)));
              assertEquals(converted.getLong(2),number(p.database,
                  "SELECT count(*) FROM sketch_item_live WHERE plot_id="+converted.getLong(3)));
            }
          }
          Map<String,File> files = SurveyAssets.archiveEntries(p.store);
          for (String sub : Arrays.asList("audio","photo")) {
            File[] originalsOnDisk = new File(new File(root,name),sub).listFiles(File::isFile);
            if (originalsOnDisk == null) continue;
            for (File original : originalsOnDisk) {
              assertTrue("Original attachment is exportable",files.containsKey(original.getName()));
              assertArrayEquals(bytes(original),bytes(files.get(original.getName())));
              ++attachments;
            }
          }
          ++projects;
        }
      }
    }
    assertEquals(projects,TopoDroidApp.mData.selectAllSurveys().size());
    assertArrayEquals(sourceHash,MessageDigest.getInstance("SHA-256").digest(bytes(source)));
    android.util.Log.i("ReleaseRehearsal","projects="+projects+" shots="+shots+" originals="+originals+" plots="+plots+" files="+attachments);
  }

  @Test public void snapshotDuringDrawingContainsACompletePrefixOfTheEdits() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    File snapshot = new File(QaFixtureRule.root(),"concurrent-snapshot.sqlite");
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      long plot = TopoDroidApp.mData.getPlotId(sid,"mainp");
      // Exercise a multi-page copy while the editor is committing changes.
      p.database.execSQL("INSERT INTO local_state(key,value) VALUES('qa_padding',hex(zeroblob(4194304)))");
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      manager.openSketch(p.store,plot,"Kitchen");
      java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
      java.util.concurrent.CountDownLatch first = new java.util.concurrent.CountDownLatch(1);
      java.util.concurrent.atomic.AtomicBoolean copying = new java.util.concurrent.atomic.AtomicBoolean(true);
      List<Long> committed = new ArrayList<>();
      java.util.concurrent.Future<Long> edits = executor.submit(() -> {
        long longest = 0;
        do {
          long started = android.os.SystemClock.elapsedRealtime();
          DrawingLinePath line = wall(manager);
          manager.sketchChanged();
          manager.flushSketch();
          longest = Math.max(longest,android.os.SystemClock.elapsedRealtime()-started);
          committed.add(line.itemId());
          first.countDown();
          android.os.SystemClock.sleep(5);
        } while (copying.get());
        return longest;
      });
      try {
        assertTrue(first.await(10,java.util.concurrent.TimeUnit.SECONDS));
        long started = android.os.SystemClock.elapsedRealtime();
        p.store.snapshotTo(snapshot);
        long elapsed = android.os.SystemClock.elapsedRealtime()-started;
        copying.set(false);
        long longest = edits.get(10,java.util.concurrent.TimeUnit.SECONDS);
        android.util.Log.i("SketchSnapshot","snapshotMs="+elapsed+" maxEditCommitMs="+longest);
        try (ProjectStore copy = ProjectStore.open(snapshot)) {
          checkIntegrity(copy.db());
          boolean pastSnapshot = false;
          for (long id : committed) {
            boolean included = number(copy.db(),"SELECT count(*) FROM sketch_item_live WHERE id="+id)==1;
            assertFalse("A later stroke appeared before an earlier one",included && pastSnapshot);
            if (!included) pastSnapshot = true;
          }
          assertEquals(1,number(copy.db(),"SELECT count(*) FROM sketch_item_live WHERE id="+committed.get(0)));
        }
      } finally {
        copying.set(false);
        executor.shutdown();
        assertTrue(executor.awaitTermination(10,java.util.concurrent.TimeUnit.SECONDS));
        manager.closeSketch();
      }
    }
  }

  @Test public void snapshotsRejectNestedCallsAndPreserveAnExistingDestination() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    long sid = folders.importAsset("Kitchen");
    File target = new File(QaFixtureRule.root(),"occupied.sqlite");
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      p.store.read(db -> {
        try { p.store.snapshotTo(target); fail("nested read snapshot"); }
        catch (StoreException expected) { assertFalse(target.exists()); }
        return null;
      });
      p.store.write(tx -> {
        try { p.store.snapshotTo(target); fail("nested write snapshot"); }
        catch (StoreException expected) { assertFalse(target.exists()); }
        try { p.store.adoptAsNewReplica(); fail("adoption inside a write"); }
        catch (StoreException expected) { assertEquals(1,number(p.database,"SELECT count(*) FROM replica")); }
        return null;
      });
      byte[] existing = {1,2,3,4};
      ProjectDumpFixtures.write(target,existing);
      try { p.store.snapshotTo(target); fail("overwrote an occupied destination"); }
      catch (android.database.SQLException expected) { assertArrayEquals(existing,bytes(target)); }
    }
  }

  @Test @TestTier(TestTier.Tier.UI)
  public void firstOpenOfReleasedFolderPreservesSourceFilesAndMakesAnIndependentProject() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    VisualTestSupport ui = new VisualTestSupport("foundation-first-open");
    File original;
    String expected;
    try {
      ui.prepareForCase(Collections.emptyList());
      File root = folders.switchFolder("released");
      assertTrue(android.preference.PreferenceManager.getDefaultSharedPreferences(folders.app)
          .edit().putString("DISTOX_CWD",TDInstance.cwd).commit());
      ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
      original = new File(root,"Kitchen");
      folders.open();
      long sid = TopoDroidApp.mData.getSurveyId("Kitchen");
      assertTrue(sid>0);
      assertTrue(TopoDroidApp.mData.needsSketchConversion(sid));
      try (InputStream in = ProjectDumpFixtures.asset("goldens/project-dump/legacy-Kitchen.txt");
           ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        ProjectDumpFixtures.copy(in,out);
        expected = out.toString("UTF-8");
      }
      assertEquals(expected,ProjectDump.dump(sid));
      // A conversion notice may own focus on the survey list. Invoke its normal open callback
      // after onResume, with the registry already pointing at the disposable work folder.
      try (androidx.test.core.app.ActivityScenario<MainWindow> main =
               androidx.test.core.app.ActivityScenario.launch(MainWindow.class)) {
        QaFixtureRule.awaitPaletteLoad();
        main.onActivity(activity -> activity.doOpenSurvey("Kitchen"));
        ui.waitForShotWindow();
        assertEquals(sid,TDInstance.sid);
        assertFalse(TopoDroidApp.mData.needsSketchConversion(sid));
        assertEquals(expected,ProjectDump.dump(sid));
        try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
          checkIntegrity(p.database);
          checkItemLinks(p.database);
          Set<String> hashes = checkAssets(p.store);
          for (String part : Arrays.asList("audio","photo")) {
            File[] sources = new File(original,part).listFiles();
            assertNotNull(sources);
            assertTrue(sources.length>0);
            for (File file : sources)
              assertTrue(file.getName(),hashes.contains(Arrays.toString(MessageDigest.getInstance("SHA-256").digest(bytes(file)))));
          }
          assertEquals(new String(bytes(new File(original,"note/Kitchen.txt")),"UTF-8"),SurveyAssets.readNote("Kitchen"));
          p.store.checkpoint();
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> TopoDroidApp.mShotWindow.finish());
      }
    } finally { ui.finish(); }
    installCopy(new File(original,ProjectStore.FILE_NAME),original,folders.switchFolder("portable"));
    File released = original.getParentFile();
    File offline = new File(released.getParentFile(),"offline-original");
    assertTrue(QaFixtureRule.owns(released) && QaFixtureRule.owns(offline));
    assertTrue("Take the disposable original offline",released.renameTo(offline));
    folders.open();
    long discovered = TopoDroidApp.mData.getSurveyId("Kitchen");
    assertTrue(discovered>0);
    assertEquals(expected,ProjectDump.dump(discovered));
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(discovered)) {
      checkIntegrity(p.database);
      checkStoredPaths(p.database,released);
      checkAssets(p.store);
      checkItemLinks(p.database);
    }
    folders.activate("Kitchen");
    snapshotPendingStroke(folders,discovered);
  }
}
