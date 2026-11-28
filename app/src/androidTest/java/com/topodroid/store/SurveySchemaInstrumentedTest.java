package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.QaFixtureRule;
import com.topodroid.TDX.QaJUnit4;
import com.topodroid.TDX.TopoDroidApp;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class SurveySchemaInstrumentedTest {
  private static List<String> acknowledged(ProjectRegistry registry) {
    List<String> notices = registry.migrationNotices();
    assertEquals(notices,registry.migrationNotices());
    registry.acknowledgeMigrationNotices(notices);
    return notices;
  }

  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static File previous(File root) throws Exception {
    return previous(root,5);
  }

  private static File previous(File root,int version) throws Exception {
    File file = ProjectRegistry.file(root,"Kitchen");
    assertTrue(file.getParentFile().mkdirs());
    try (InputStream in = InstrumentationRegistry.getInstrumentation().getContext().getAssets()
             .open("fixtures/schema/kitchen-v"+version+".sqlite");
         FileOutputStream out = new FileOutputStream(file)) {
      byte[] bytes = new byte[8192];
      int n;
      while ((n=in.read(bytes)) != -1) out.write(bytes,0,n);
    }
    return file;
  }

  private static String value(SQLiteDatabase db,String sql) {
    try (Cursor row = db.rawQuery(sql,null)) {
      assertTrue(sql,row.moveToFirst());
      String result = row.getString(0);
      assertFalse(sql,row.moveToNext());
      return result;
    }
  }

  /** Supply valid sync metadata so a rejected insert actually exercises the payload constraint. */
  private static void rejectsRow(SQLiteDatabase db,String table,String columns,String values) {
    violates(db,"INSERT INTO "+table+"(uuid,lamport,writer,local_seq,"+columns+") VALUES(randomblob(16),1,"
        +"(SELECT value FROM meta WHERE key='self_replica'),1,"+values+")");
  }

  private static void violates(SQLiteDatabase db,String sql) {
    try { db.execSQL(sql); fail("Accepted " + sql); }
    catch (android.database.sqlite.SQLiteConstraintException expected) { }
  }

  @Test public void migrationKeepsOldLocalIdOrderWithinTiedShotKeys() throws Exception {
    File root = new File(QaFixtureRule.root(),"tie-migration");
    File file = previous(root,10);
    String before;
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE shot SET ord='A'");
      before = value(old,"SELECT group_concat(id) FROM (SELECT id FROM shot ORDER BY ord,id)");
      assertTrue(before.contains(","));
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      SQLiteDatabase db = registry.db(registry.id("Kitchen"));
      assertEquals(before,value(db,"SELECT group_concat(id) FROM (SELECT id FROM shot_live ORDER BY ord,uuid)"));
    }
  }

  @Test public void defaultsAreCountedOnceAndOptionalFieldsRemainNull() throws Exception {
    File root = new File(QaFixtureRule.root(),"default-report");
    File file = previous(root);
    String revision;
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE fixeds SET id=1 WHERE id=-1");
      old.execSQL("UPDATE surveys SET team=NULL,xsections=NULL,created=NULL,immutable=NULL,note=NULL");
      revision = value(old,"SELECT value FROM meta WHERE key='revision'");
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      long sid = registry.id("Kitchen");
      SQLiteDatabase db = registry.db(sid);
      assertEquals("1/0/0/1",value(db,"SELECT id||'/'||created||'/'||immutable||'/'||"
          +"(team IS NULL AND xsections IS NULL AND note IS NULL) FROM survey"));
      assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
      assertEquals("0",value(db,"SELECT count(*) FROM meta WHERE key='routing_sid'"));
      List<String> messages = registry.migrationNotices();
      assertEquals(1,messages.size());
      String report = value(db,"SELECT value FROM meta WHERE key='migration_report:6'");
      assertTrue(report.contains("created: 1") && report.contains("immutable: 1"));
      assertTrue(messages.get(0).contains(report));
      assertEquals("1",value(db,"PRAGMA foreign_keys"));
      rejectsRow(db,"survey","id,name","1,'duplicate'");
      rejectsRow(db,"survey","id,name","2,'extra'");
      db.execSQL("INSERT INTO local_state VALUES ('unique-test-key','first')");
      violates(db,"INSERT INTO local_state VALUES ('unique-test-key','second')");
      violates(db,"UPDATE survey SET local_seq=local_seq+1,created='unrecognized'");
    }
    try (ProjectRegistry reopened = new ProjectRegistry(root,"qa")) {
      assertEquals(1,acknowledged(reopened).size());
      assertTrue(reopened.migrationNotices().isEmpty());
      assertTrue(reopened.id("Kitchen")>0);
    }
  }

  @Test public void invalidHeadersAndSettingsLeaveTheOldProjectUntouched() throws Exception {
    String[][] edits = {
        {"INSERT INTO configs SELECT * FROM configs LIMIT 1"},
        {"UPDATE surveys SET declination='bad'"},
        {"INSERT INTO surveys SELECT * FROM surveys"},
        {"UPDATE configs SET value=x'FF'"},
        {"DELETE FROM surveys"},
        {"DELETE FROM surveys","DELETE FROM meta WHERE key='project_uuid'"}
    };
    for (int i=0; i<edits.length; ++i) {
      File file = previous(new File(QaFixtureRule.root(),"invalid-"+i));
      String revision;
      try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        for (String edit : edits[i]) old.execSQL(edit);
        revision = value(old,"SELECT value FROM meta WHERE key='revision'");
      }
      try (ProjectStore ignored = ProjectStore.open(file)) { fail(java.util.Arrays.toString(edits[i])); }
      catch (StoreException expected) { assertFalse(expected.getMessage().isEmpty()); }
      try (SQLiteDatabase old = ProjectStore.openReader(file)) {
        assertEquals(5,old.getVersion());
        assertEquals(revision,value(old,"SELECT value FROM meta WHERE key='revision'"));
        assertEquals("1",value(old,"SELECT count(*) FROM sqlite_master WHERE name='surveys'"));
        assertEquals("0",value(old,"SELECT count(*) FROM sqlite_master WHERE name IN ('new_configs','survey','new_survey')"));
        assertEquals("0",value(old,"SELECT count(*) FROM meta WHERE key='routing_sid'"));
      }
    }
  }

  @Test public void stationAndFixedMigrationPreservesEveryLocationAndReportsOnlyRepairs() throws Exception {
    File root = new File(QaFixtureRule.root(),"fixed-recovery");
    File file = previous(root,9);
    String revision;
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE stations SET comment=NULL,flag=NULL,presentation=NULL,code=NULL,photoId=NULL");
      old.execSQL("UPDATE fixeds SET cs_name=NULL,accuracy_v=NULL,m_to_units=NULL");
      old.execSQL("INSERT INTO fixeds(surveyId,id,station,longitude,latitude,altitude,altimetric,status) "
          +"VALUES(2,-1,'C',-82.123456789,37.234567891,123,125,1),(2,20,'D',0,0,0,0,0)");
      revision = value(old,"SELECT value FROM meta WHERE key='revision'");
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      SQLiteDatabase db = registry.db(registry.id("Kitchen"));
      assertEquals(Migrations.VERSION,db.getVersion());
      assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
      assertEquals("1",value(db,"SELECT comment IS NULL AND flag=0 AND presentation='NIL' AND code='NIL' AND photoId=0 FROM stations_live WHERE name='B'"));
      assertEquals("1",value(db,"SELECT id=21 AND longitude=-83.01234 AND latitude=36.54321 AND cs_name IS NULL AND accuracy=1.5 AND accuracy_v=-1 AND m_to_units=1 FROM fixed_live WHERE station='A'"));
      assertEquals("1",value(db,"SELECT id=22 AND status=1 AND longitude=-82.123456789 AND latitude=37.234567891 AND altitude=123 AND altimetric=125 FROM fixed_live WHERE station='C'"));
      assertEquals("1",value(db,"SELECT id=20 AND longitude=0 AND latitude=0 FROM fixed_live WHERE station='D'"));
      assertEquals("3",value(db,"SELECT count(*) FROM fixed"));
      String report = value(db,"SELECT value FROM meta WHERE key='migration_report:10'");
      for (String term : new String[]{"Fixed points assigned new IDs: 2","stations.flag defaulted: 1","stations.photoId defaulted: 1",
          "stations.presentation defaulted: 1","stations.code defaulted: 1","fixeds.accuracy_v defaulted: 1","fixeds.m_to_units defaulted: 1"})
        assertTrue(report,report.contains(term));
      assertEquals(java.util.Collections.singletonList("Kitchen: "+report),acknowledged(registry));
      assertTrue(acknowledged(registry).isEmpty());
      rejectsRow(db,"stations","station_id","(SELECT id FROM station WHERE label='B')");
      rejectsRow(db,"stations","station_id","NULL");
      rejectsRow(db,"fixed","id,station_id,longitude,latitude,altitude,altimetric,status","20,(SELECT id FROM station_live WHERE label='D'),0,0,0,0,0");
      violates(db,"UPDATE fixed SET local_seq=local_seq+1,longitude='bad' WHERE id=20");
      try (Cursor fk = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
    try (ProjectRegistry reopened = new ProjectRegistry(root,"qa")) { assertTrue(acknowledged(reopened).isEmpty()); }
  }

  @Test public void invalidStationsOrFixedPointsLeaveBothOldTablesIntact() throws Exception {
    String[] invalid = {"INSERT INTO stations SELECT * FROM stations","UPDATE stations SET name=NULL","UPDATE stations SET flag='bad'",
        "UPDATE fixeds SET latitude='bad'","UPDATE fixeds SET altitude=NULL","UPDATE fixeds SET id=-2","UPDATE fixeds SET surveyId=31",
        "UPDATE fixeds SET id=4;INSERT INTO fixeds SELECT * FROM fixeds"};
    for (int i=0;i<invalid.length;i++) {
      File file = previous(new File(QaFixtureRule.root(),"invalid-station-fixed-"+i),9);
      String revision, count;
      try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        for (String statement : invalid[i].split(";")) old.execSQL(statement);
        revision=value(old,"SELECT value FROM meta WHERE key='revision'");
        count=value(old,"SELECT count(*) FROM fixeds");
      }
      try (ProjectStore ignored = ProjectStore.open(file)) { fail(invalid[i]); }
      catch (StoreException expected) { assertFalse(expected.getMessage().isEmpty()); }
      try (SQLiteDatabase old = ProjectStore.openReader(file)) {
        assertEquals(9,old.getVersion());
        assertEquals(revision,value(old,"SELECT value FROM meta WHERE key='revision'"));
        assertEquals(count,value(old,"SELECT count(*) FROM fixeds"));
        assertEquals("1",value(old,"SELECT count(*) FROM pragma_table_info('stations') WHERE name='surveyId'"));
        assertEquals("0",value(old,"SELECT count(*) FROM sqlite_master WHERE name IN ('fixed','new_fixed','new_stations')"));
      }
    }
  }

  @Test public void mediaMigrationKeepsRolesStationBacklinksAndUnownedRecords() throws Exception {
    File root = new File(QaFixtureRule.root(),"media-report");
    File file = previous(root,8);
    String revision;
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      db.execSQL("UPDATE fixeds SET id=1 WHERE id=-1");
      db.execSQL("INSERT INTO photos(surveyId,id,shotId,reftype) VALUES(2,4,1,3),(2,5,999,2),(2,6,1,0)");
      db.execSQL("UPDATE photos SET camera=NULL,code=NULL WHERE id=4");
      db.execSQL("UPDATE audios SET shotId=999,reftype=1 WHERE id=11");
      revision = value(db,"SELECT value FROM meta WHERE key='revision'");
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      SQLiteDatabase db = registry.db(registry.id("Kitchen"));
      assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
      assertEquals("6",value(db,"SELECT count(*) FROM photo"));
      assertEquals("1",value(db,"SELECT shot_id=1 AND plot_id IS NULL FROM photo WHERE id=1 AND reftype=1"));
      assertEquals("1",value(db,"SELECT plot_id=1 AND shot_id IS NULL FROM photo WHERE id=2 AND reftype=2"));
      assertEquals("1",value(db,"SELECT plot_id=1 AND camera=0 AND code='NIL' FROM photo WHERE id=4 AND reftype=3"));
      assertEquals("1",value(db,"SELECT photo.station_id=s.station_id AND photo.legacy_station_item=0 FROM photo JOIN stations_live s ON s.photoId=photo.id WHERE s.name='B'"));
      assertEquals("2",value(db,"SELECT count(*) FROM photo WHERE id IN (5,6) AND coalesce(shot_id,plot_id,station_id) IS NULL"));
      assertEquals("1",value(db,"SELECT shot_id IS NULL AND reftype=1 FROM audio WHERE id=11"));
      assertEquals("12.3",value(db,"SELECT value FROM sensor WHERE shot_id=1"));
      String report = value(db,"SELECT value FROM meta WHERE key='migration_report:9'");
      for (String term : new String[]{"photos.camera defaulted: 1","photos.code defaulted: 1",
          "photo missing owners detached: 1","photo undefined owners detached: 1","audio missing owners detached: 1"})
        assertTrue(report,report.contains(term));
      assertEquals(1,acknowledged(registry).size());
      assertTrue(acknowledged(registry).isEmpty());
      for (String table : new String[]{"photo","audio","sensor"}) {
        rejectsRow(db,table,"id","(SELECT min(id) FROM "+table+")");
        rejectsRow(db,table,"reftype,shot_id","1,999");
        rejectsRow(db,table,"reftype,plot_id","2,999");
        rejectsRow(db,table,"reftype,plot_id,shot_id","2,1,1");
        rejectsRow(db,table,"reftype,shot_id","3,1");
      }
      violates(db,"UPDATE photo SET local_seq=local_seq+1,asset_id=999 WHERE id=1");
      violates(db,"UPDATE audio SET local_seq=local_seq+1,asset_id=999 WHERE id=11");
      try (Cursor fk = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
  }

  @Test public void malformedMediaRollsBackAllThreeTables() throws Exception {
    String[] invalid = {"INSERT INTO audios SELECT * FROM audios","UPDATE sensors SET shotId='one'",
        "UPDATE photos SET reftype=9","UPDATE sensors SET surveyId=31","UPDATE photos SET format='jpeg'"};
    for (int i=0;i<invalid.length;i++) {
      File file = previous(new File(QaFixtureRule.root(),"invalid-media-"+i),8);
      String revision;
      try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        db.execSQL(invalid[i]);
        revision = value(db,"SELECT value FROM meta WHERE key='revision'");
      }
      try (ProjectStore ignored = ProjectStore.open(file)) { fail(invalid[i]); }
      catch (StoreException expected) { assertFalse(expected.getMessage().isEmpty()); }
      try (SQLiteDatabase db = ProjectStore.openReader(file)) {
        assertEquals(8,db.getVersion());
        assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
        assertEquals("3",value(db,"SELECT count(*) FROM photos"));
        assertEquals("0",value(db,"SELECT count(*) FROM sqlite_master WHERE name IN ('photo','audio','sensor')"));
      }
    }
  }

  @Test public void plotMigrationReportsDefaultsAndEnforcesOwners() throws Exception {
    File root = new File(QaFixtureRule.root(),"plot-report");
    File file = previous(root,7);
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      db.execSQL("UPDATE fixeds SET id=1 WHERE id=-1");
      db.execSQL("UPDATE plots SET orientation=NULL,view=NULL WHERE id=1");
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      SQLiteDatabase db = registry.db(registry.id("Kitchen"));
      assertEquals("1",value(db,"SELECT orientation=0 AND view IS NULL FROM plot_live WHERE id=1"));
      List<String> messages = acknowledged(registry);
      assertEquals(1,messages.size());
      assertTrue(messages.get(0),messages.get(0).contains("plots.orientation defaulted: 1"));
      assertTrue(acknowledged(registry).isEmpty());
      violates(db,"UPDATE sketch_item SET plot_id=99999,local_seq=local_seq+1 WHERE id=(SELECT min(id) FROM sketch_item)");
      violates(db,"DELETE FROM plot WHERE id=(SELECT plot_id FROM sketch_item LIMIT 1)");
      rejectsRow(db,"plot","id,name,type,status,ord","1,'duplicate',1,0,'A'");
      violates(db,"UPDATE plot SET local_seq=local_seq+1,ord='' WHERE id=1");
      violates(db,"UPDATE plot SET local_seq=local_seq+1,deleted=3 WHERE id=1");
    }
  }

  @Test public void invalidPlotsOrMissingDrawingOwnersLeaveSchemaSevenIntact() throws Exception {
    String[] invalid = {"INSERT INTO plots SELECT * FROM plots LIMIT 1",
        "UPDATE plots SET zoom='bad' WHERE id=1","DELETE FROM plots WHERE id=(SELECT plot_id FROM sketch_item LIMIT 1)"};
    for (int i=0;i<invalid.length;i++) {
      File file = previous(new File(QaFixtureRule.root(),"invalid-plot-"+i),7);
      String revision;
      try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        db.execSQL(invalid[i]);
        revision=value(db,"SELECT value FROM meta WHERE key='revision'");
      }
      try (ProjectStore ignored = ProjectStore.open(file)) { fail("Accepted "+invalid[i]); }
      catch (StoreException expected) { assertFalse(expected.getMessage().isEmpty()); }
      try (SQLiteDatabase db = ProjectStore.openReader(file)) {
        assertEquals(7,db.getVersion());
        assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
        assertEquals("0",value(db,"SELECT count(*) FROM sqlite_master WHERE name IN ('new_plot','plot','new_sketch_item')"));
        assertEquals("17",value(db,"SELECT count(*) FROM sketch_item"));
      }
    }
  }

  @Test public void shotMigrationReportsMissingParentsAndDefaultsOnce() throws Exception {
    File root = new File(QaFixtureRule.root(),"shot-report");
    File file = previous(root,6);
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE fixeds SET id=1 WHERE id=-1");
      old.execSQL("INSERT INTO originals(surveyId,shotId) VALUES(2,90001),(2,NULL)");
      old.execSQL("UPDATE shots SET address=NULL,millis=NULL WHERE id=1");
    }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      SQLiteDatabase db = registry.db(registry.id("Kitchen"));
      assertEquals("1",value(db,"SELECT count(*) FROM shot_original WHERE shot_id=1"));
      assertEquals("1",value(db,"SELECT address='' AND millis IS NULL FROM shot WHERE id=1"));
      List<String> notices = acknowledged(registry);
      assertEquals(1,notices.size());
      assertTrue(notices.get(0),notices.get(0).contains("Original measurements without a shot: 2"));
      assertTrue(notices.get(0),notices.get(0).contains("shots.address defaulted: 1"));
      rejectsRow(db,"shot_original","shot_id","90001");
      violates(db,"DELETE FROM shot WHERE id=1");
      rejectsRow(db,"shot","id,distance,bearing,clino,ord","1,1,1,1,'A'");
      violates(db,"UPDATE shot SET local_seq=local_seq+1,ord='' WHERE id=1");
      violates(db,"UPDATE shot SET local_seq=local_seq+1,distance=NULL WHERE id=1");
      assertEquals("1",value(db,"SELECT count(*) FROM shot_original"));
    }
    try (ProjectRegistry reopened = new ProjectRegistry(root,"qa")) { assertTrue(acknowledged(reopened).isEmpty()); }
  }

  @Test public void invalidShotMigrationLeavesEveryOriginalRowAvailable() throws Exception {
    String[] edits = {"UPDATE shots SET distance='bad' WHERE id=1","UPDATE shots SET ord='' WHERE id=1",
        "UPDATE shots SET surveyId=999 WHERE id=1","INSERT INTO shots SELECT * FROM shots LIMIT 1",
        "UPDATE originals SET bearing='bad'","UPDATE shots SET clino=NULL WHERE id=1"};
    for (int i=0; i<edits.length; ++i) {
      File file = previous(new File(QaFixtureRule.root(),"bad-shot-"+i),6);
      String revision, count;
      try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
        old.execSQL(edits[i]);
        revision = value(old,"SELECT value FROM meta WHERE key='revision'");
        count = value(old,"SELECT count(*) FROM shots");
      }
      try (ProjectStore ignored = ProjectStore.open(file)) { fail(edits[i]); }
      catch (StoreException expected) { assertFalse(expected.getMessage().isEmpty()); }
      try (SQLiteDatabase old = ProjectStore.openReader(file)) {
        assertEquals(6,old.getVersion());
        assertEquals(count,value(old,"SELECT count(*) FROM shots"));
        assertEquals("1",value(old,"SELECT count(*) FROM originals"));
        assertEquals(revision,value(old,"SELECT value FROM meta WHERE key='revision'"));
        assertEquals("0",value(old,"SELECT count(*) FROM sqlite_master WHERE name IN ('new_shot','shot','shot_original')"));
      }
    }
  }

  @Test public void noteAndAllFiveAssetOwnersSurviveWithTheirOriginalBytes() throws Exception {
    File dir = new File(QaFixtureRule.root(),"media");
    assertTrue(dir.mkdir());
    File file = new File(dir,ProjectStore.FILE_NAME);
    int[] kinds = {AssetStore.PHOTO,AssetStore.AUDIO,AssetStore.PHOTO,AssetStore.PHOTO,AssetStore.REFERENCE_IMAGE};
    String[] exts = {"jpg","wav","jpg","png","png"};
    long[] ids = new long[kinds.length];
    String revision;
    try (ProjectStore old = ProjectStore.createForLegacyCopy(file,"qa",null)) {
      assertEquals(5,old.db().getVersion());
      old.db().execSQL("INSERT INTO surveys(id,name,note) VALUES(43,'Media','Line one'||char(10)||'café')");
      AssetStore assets = new AssetStore(old);
      for (int i=0; i<ids.length; ++i) ids[i]=assets.put(new ByteArrayInputStream(new byte[]{(byte)(10+i)}),kinds[i],exts[i],null);
      old.db().execSQL("INSERT INTO shots(surveyId,id,ord,distance,bearing,clino) VALUES(43,19,'V00000',1,2,3)");
      old.db().execSQL("INSERT INTO photos(surveyId,id,shotId,reftype,asset_id) VALUES(43,2,19,1,?)",new Object[]{ids[0]});
      old.db().execSQL("INSERT INTO audios(surveyId,id,shotId,reftype,asset_id) VALUES(43,3,19,1,?)",new Object[]{ids[1]});
      old.db().execSQL("INSERT INTO plots(surveyId,id,name,type,status,section_jpg_asset_id,section_png_asset_id) VALUES(43,7,'xx0',5,0,?,?)",new Object[]{ids[2],ids[3]});
      old.write(tx -> {
        ContentValues row = new ContentValues();
        row.put("plot_id",7); row.put("scrap",0); row.put("kind",80); row.put("ord","V00000"); row.put("codec",604027);
        row.put("symbol","reference"); row.put("data",new byte[]{80}); row.put("link_asset_id",ids[4]);
        tx.insert("sketch_item",row);
        return null;
      });
      revision = value(old.db(),"SELECT value FROM meta WHERE key='revision'");
    }
    try (ProjectStore current = ProjectStore.open(file)) {
      SQLiteDatabase db = current.db();
      assertEquals("0",value(db,"SELECT count(*) FROM meta WHERE key='routing_sid'"));
      assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
      assertEquals("Line one\ncafé",value(db,"SELECT note FROM survey WHERE id=1"));
      assertEquals(""+ids[0],value(db,"SELECT asset_id FROM photo WHERE id=2 AND shot_id=19 AND reftype=1"));
      assertEquals(""+ids[1],value(db,"SELECT asset_id FROM audio WHERE id=3 AND shot_id=19 AND reftype=1"));
      assertEquals(""+ids[2],value(db,"SELECT section_jpg_asset_id FROM plot_live WHERE id=7"));
      assertEquals(""+ids[3],value(db,"SELECT section_png_asset_id FROM plot_live WHERE id=7"));
      assertEquals(""+ids[4],value(db,"SELECT link_asset_id FROM sketch_item WHERE plot_id=7 AND symbol='reference'"));
      AssetStore assets = new AssetStore(current);
      for (int i=0; i<ids.length; ++i) {
        assertTrue(assets.verify(ids[i]));
        try (java.io.FileInputStream in = new java.io.FileInputStream(assets.file(ids[i]))) {
          assertEquals(10+i,in.read()); assertEquals(-1,in.read());
        }
      }
    }
  }

  @Test public void missingProjectReportsTheDeviceWriteFailure() {
    AtomicReference<StoreException> reported = new AtomicReference<>();
    StoreFailureHandler.setHandler(reported::set);
    try {
      StoreException failure = assertThrows(StoreException.class,() ->
          TopoDroidApp.mData.insertDistoXShot(-1,-1,10,90,0,0,1,0,"",0));
      assertSame(failure,reported.get());
    } finally { StoreFailureHandler.setHandler(null); }
  }

  @Test public void failedPublicHeaderWriteRollsBackAndReportsTheSameError() throws Exception {
    TopoDroidApp app = (TopoDroidApp)InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    long sid = app.setSurveyFromName("WriteFailure",0,false,true);
    assertTrue(TopoDroidApp.mData.updateSurveyTeam(sid,"before"));
    File file = ProjectRegistry.file(ProjectRegistry.workFolder(),"WriteFailure");
    AtomicReference<StoreException> reported = new AtomicReference<>();
    StoreFailureHandler.setHandler(reported::set);
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      String revision = value(db,"SELECT value FROM meta WHERE key='revision'");
      db.execSQL("CREATE TRIGGER reject_team AFTER UPDATE OF team ON survey BEGIN SELECT RAISE(ABORT,'forced'); END");
      try { TopoDroidApp.mData.updateSurveyTeam(sid,"after"); fail("Reported a successful save"); }
      catch (StoreException expected) { assertSame(expected,reported.get()); }
      assertEquals("before",value(db,"SELECT team FROM survey"));
      assertEquals(revision,value(db,"SELECT value FROM meta WHERE key='revision'"));
    } finally { StoreFailureHandler.setHandler(null); }
  }
}
