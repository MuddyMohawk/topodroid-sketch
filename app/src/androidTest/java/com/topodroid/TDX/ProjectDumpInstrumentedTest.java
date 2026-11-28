package com.topodroid.TDX;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchImport;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.Until;
import androidx.test.uiautomator.UiDevice;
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

  @Test public void createdAndImportedSurveyHeadersAreCompleteOrUnchanged() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long sid = data.createSurveyWithInfo("Header",0,"2026.01.01","crew",1.5,"original","A",1);
    File file = com.topodroid.store.ProjectRegistry.file(com.topodroid.store.ProjectRegistry.workFolder(),"Header");
    assertEquals(sid,data.getSurveyId("Header"));
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      assertEquals("1",textValue(db,"SELECT lamport FROM survey_live"));
      db.execSQL("CREATE TRIGGER reject_import AFTER UPDATE OF init_station ON survey BEGIN SELECT RAISE(ABORT,'forced'); END");
      try {
        data.updateImportedSurveyInfo(sid,"2026.01.02","edited",2.0,"B","second");
        fail("Import reported success");
      } catch (com.topodroid.store.StoreException expected) { assertTrue(expected.getMessage().contains("forced")); }
      try (Cursor row = db.rawQuery("SELECT day,team,declination,comment,init_station,xsections FROM survey",null)) {
        assertTrue(row.moveToFirst());
        assertEquals("2026.01.01",row.getString(0));
        assertEquals("crew",row.getString(1));
        assertEquals(1.5,row.getDouble(2),0.0);
        assertEquals("original",row.getString(3));
        assertEquals("A",row.getString(4));
        assertEquals(1,row.getInt(5));
      }
    }
  }

  private static void writeZipWithTwoMissingOriginals(File archive) throws IOException {
    assertTrue(QaFixtureRule.owns(archive));
    try (ZipInputStream in = new ZipInputStream(ProjectDumpFixtures.asset("fixtures/Kitchen.zip"));
         ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
      ZipEntry entry;
      while ((entry = in.getNextEntry()) != null) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        if ("survey.sql".equals(entry.getName())) {
          ByteArrayOutputStream content = new ByteArrayOutputStream();
          ProjectDumpFixtures.copy(in,content);
          String sql = content.toString("UTF-8");
          int firstShot = sql.indexOf("INSERT into shots ");
          int validOriginal = sql.indexOf("INSERT into originals ");
          assertTrue(validOriginal > 0 && validOriginal < firstShot);
          String orphan = "INSERT into originals values( 1, 99999, 8.25, 90, 2, 0, 0 );\n";
          sql = sql.substring(0,firstShot) + orphan + sql.substring(firstShot) + orphan;
          out.write(sql.getBytes(StandardCharsets.UTF_8));
        } else ProjectDumpFixtures.copy(in,out);
        out.closeEntry();
      }
    }
  }

  private static final String RECOVERY_NOTICE =
      "Kitchen: Skipped 2 original measurements because the corresponding shot was missing from the ZIP.";

  @TestTier(TestTier.Tier.UI)
  @Test public void importingPartialZipShowsTheSkippedCountOnTheSurveyList() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("zip_recovery_notice");
    try {
      ui.prepareForCase(Collections.emptyList());
      ui.launchMainWindowOnAnyDevice();
      File archive = ui.getZipFile("Kitchen");
      writeZipWithTwoMissingOriginals(archive);
      InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> TopoDroidApp.mMainActivity.importZipFile(archive.getName()));
      UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
      assertTrue("Missing recovery dialog",device.wait(Until.hasObject(By.text(RECOVERY_NOTICE)),15000));
      assertTrue(TopoDroidApp.mData.getSurveyId("Kitchen") > 0);
      assertEquals(Collections.singletonList(RECOVERY_NOTICE),TopoDroidApp.mData.conversionProblems());
      device.pressBack(); // Leaving without acknowledgment must preserve the report.
      assertTrue(device.wait(Until.gone(By.text(RECOVERY_NOTICE)),5000));
      InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> TopoDroidApp.mMainActivity.showProjectNotices());
      assertTrue(device.wait(Until.hasObject(By.text(RECOVERY_NOTICE)),5000));
      device.findObject(By.res("android","button1")).click();
      assertTrue(device.wait(Until.gone(By.text(RECOVERY_NOTICE)),5000));
      assertTrue(TopoDroidApp.mData.conversionProblems().isEmpty());
    } finally { ui.finish(); }
  }

  @Test public void nativeZipRecoversValidReadingsAndReportsOnlyTheMissingParents() throws Exception {
    File archive = new File(QaFixtureRule.root(),"partial-originals.zip");
    writeZipWithTwoMissingOriginals(archive);
    byte[] source = LegacySketchJournalFixture.read(archive);
    try (InputStream in = new FileInputStream(archive)) { assertTrue(Archiver.getOkManifest(fixtures.app,in) >= 0); }
    try (InputStream in = new FileInputStream(archive)) { assertTrue(Archiver.unArchive(fixtures.app,in) >= 0); }
    assertArrayEquals(source,LegacySketchJournalFixture.read(archive));
    TopoDroidApp.mData.closeDatabase();
    fixtures.open();
    assertEquals(golden("Kitchen"),dumpTwice(fixtures.activate("Kitchen")));
    assertEquals(Collections.singletonList(RECOVERY_NOTICE),
        ProjectDumpFixtures.acknowledgeNotices());
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
  }

  private File stageKitchenWithAssets(int schemaVersion) throws IOException {
    File dir = new File(fixtures.switchFolder("pre-migration"),"Kitchen");
    assertTrue(new File(dir,"assets").mkdirs());
    File file = new File(dir,ProjectStore.FILE_NAME);
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v"+schemaVersion+".sqlite");
         FileOutputStream out = new FileOutputStream(file)) { ProjectDumpFixtures.copy(in,out); }
    try (ZipInputStream in = new ZipInputStream(ProjectDumpFixtures.asset("fixtures/schema/kitchen-v10-assets.zip"))) {
      ZipEntry entry;
      while ((entry=in.getNextEntry())!=null) {
        File asset = new File(dir,entry.getName());
        assertEquals(new File(dir,"assets").getCanonicalFile(),asset.getCanonicalFile().getParentFile());
        try (FileOutputStream out = new FileOutputStream(asset)) { ProjectDumpFixtures.copy(in,out); }
      }
    }
    return file;
  }

  @Test public void versionElevenProjectKeepsEveryShotEndpointAndIdentity() throws Exception {
    File file = stageKitchenWithAssets(11);
    String columns = "id,hex(uuid),ord,lamport,writer,local_seq,hex(vv),coalesce(fStation,''),coalesce(tStation,'')";
    List<List<String>> before;
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READONLY)) {
      assertEquals(11,db.getVersion());
      before = stringRows(db,"SELECT "+columns+" FROM shot ORDER BY ord,uuid");
    }
    assertEquals(7,before.size());
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      assertEquals(com.topodroid.store.Migrations.VERSION,project.database.getVersion());
      assertEquals(before,stringRows(project.database,"SELECT "+columns+" FROM shot_live ORDER BY ord,uuid"));
      assertTrue(stringRows(project.database,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  @Test public void schemaThirteenMovesDrawingNamesWithoutEditingTheDrawings() throws Exception {
    File file=stageKitchenWithAssets(13);
    String headers="id,hex(uuid),lamport,writer,hex(vv),local_seq,deleted,plot_id,scrap,ord,kind,codec,symbol";
    List<List<String>> identities;
    Map<Long,byte[]> original=new HashMap<>();
    try (SQLiteDatabase old=ProjectStore.openReader(file)) {
      assertEquals(13,old.getVersion());
      identities=stringRows(old,"SELECT "+headers+" FROM sketch_item ORDER BY id");
      try (Cursor c=old.rawQuery("SELECT id,data FROM sketch_item",null)) {
        while (c.moveToNext()) original.put(c.getLong(0),c.getBlob(1));
      }
    }
    fixtures.open();
    long sid=fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid)) {
      assertEquals(identities,stringRows(p.database,"SELECT "+headers+" FROM sketch_item ORDER BY id"));
      int stations=0, sections=0;
      try (Cursor c=p.database.rawQuery("SELECT id,codec,scrap,data,"+com.topodroid.store.SketchNameLinks.READ_COLUMNS
          +" FROM sketch_item_resolved ORDER BY id",null)) {
        while (c.moveToNext()) {
          com.topodroid.store.TdrCodec.Item item=new com.topodroid.store.TdrCodec.Item(c.getInt(1),c.getInt(2),c.getBlob(3));
          if (item.kind=='U') {
            assertEquals("",com.topodroid.store.TdrCodec.userStationName(item.codec,item.data));
            assertEquals("B",c.getString(4));
            ++stations;
          } else if ("section".equals(item.symbol)) {
            assertEquals("xx0",c.getString(5));
            assertFalse(new String(item.data,StandardCharsets.ISO_8859_1).contains("xx0"));
            ++sections;
          }
          assertArrayEquals(original.remove(c.getLong(0)),com.topodroid.store.SketchNameLinks.restore(item,c,4).data);
        }
      }
      assertTrue(original.isEmpty());
      assertEquals(2,stations);
      assertEquals(2,sections);
      assertTrue(stringRows(p.database,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  @Test public void malformedHistoricalMarkerRollsBackAllDrawingLinkConversions() throws Exception {
    File file=stageKitchenWithAssets(13);
    List<List<String>> original;
    String snapshot="SELECT id,hex(data),local_seq FROM sketch_item ORDER BY id";
    try (SQLiteDatabase old=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE sketch_item SET data=x'55',local_seq=local_seq+1 WHERE id=(SELECT max(id) FROM sketch_item WHERE kind=85)");
      original=stringRows(old,snapshot);
    }
    assertThrows(com.topodroid.store.StoreException.class,()->ProjectStore.open(file));
    try (SQLiteDatabase db=ProjectStore.openReader(file)) {
      assertEquals(13,db.getVersion());
      assertEquals(original,stringRows(db,snapshot));
      assertEquals("0",textValue(db,"SELECT count(*) FROM sqlite_master WHERE name IN ('new_sketch_item','sketch_item_resolved')"));
    }
  }

  @Test public void nativeZipRecreatesDrawingLinksAfterStationAndSectionRenames() throws Exception {
    long sid=fixtures.importAsset("Kitchen");
    DataHelper data=TopoDroidApp.mData;
    data.remapStationNames(sid,Collections.singletonList(new StationMap("B","Next")));
    long section=data.getPlotInfo(sid,"xx0").id;
    try (com.topodroid.store.ProjectRegistry.Connection p=data.db(sid)) {
      p.store.write(tx->{
        android.content.ContentValues name=new android.content.ContentValues();
        name.put("name","xx-next");
        tx.update("plot",section,name);
        return null;
      });
    }
    File zip=new File(QaFixtureRule.root(),"drawing-links.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
    try (java.util.zip.ZipFile archive=new java.util.zip.ZipFile(zip);
         InputStream in=archive.getInputStream(archive.getEntry("Kitchen-mainp.tdr"))) {
      ByteArrayOutputStream bytes=new ByteArrayOutputStream();
      ProjectDumpFixtures.copy(in,bytes);
      int checked=0;
      for (com.topodroid.store.TdrCodec.Item item : com.topodroid.store.TdrCodec.split(bytes.toByteArray()).items) {
        if (item.kind=='U') {
          assertEquals("Next",com.topodroid.store.TdrCodec.userStationName(item.codec,item.data));
          ++checked;
        } else if ("section".equals(item.symbol)) {
          DrawingPath path=DrawingIO.decodeItem(item,0,0,null);
          assertEquals(item.kind=='P' ? "Kitchen-xx-next" : "xx-next",path.getOption(item.kind=='P' ? "-scrap" : "-id"));
          ++checked;
        }
      }
      assertEquals(3,checked);
    }
    fixtures.switchFolder("drawing-links");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long imported=fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(imported)) {
      assertEquals("2",textValue(p.database,"SELECT count(*) FROM sketch_item_resolved WHERE station_label='Next' AND kind=85"));
      assertEquals("2",textValue(p.database,"SELECT count(*) FROM sketch_item_resolved WHERE section_name='xx-next' AND kind IN (76,80)"));
    }
  }

  @Test public void ambiguousDrawingTargetLeavesBothOriginalPlotsIntact() throws Exception {
    File file=stageKitchenWithAssets(13);
    try (SQLiteDatabase old=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE plot SET name='xx0',local_seq=local_seq+1 WHERE name='xx1'");
    }
    RuntimeException failure=assertThrows(com.topodroid.store.StoreException.class,()->ProjectStore.open(file));
    assertTrue(failure.getMessage().contains("Ambiguous cross-section"));
    try (SQLiteDatabase db=ProjectStore.openReader(file)) {
      assertEquals(13,db.getVersion());
      assertEquals("2",textValue(db,"SELECT count(*) FROM plot WHERE name='xx0'"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM sketch_item WHERE link_plot_id IS NOT NULL"));
    }
  }

  @Test public void unresolvedLiveMarkerAndDeletedHistoricalLinkSurviveMigration() throws Exception {
    File file=stageKitchenWithAssets(13);
    byte[] point;
    try (SQLiteDatabase old=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE plot SET deleted=1,local_seq=local_seq+1 WHERE name='xx0'");
      old.execSQL("UPDATE sketch_item SET deleted=1,local_seq=local_seq+1 WHERE symbol='section' AND kind=76");
      try (Cursor c=old.rawQuery("SELECT data FROM sketch_item WHERE symbol='section' AND kind=80",null)) {
        assertTrue(c.moveToFirst());
        point=c.getBlob(0);
      }
    }
    fixtures.open();
    long sid=fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid)) {
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM sketch_item i JOIN plot p ON i.link_plot_id=p.id "
          +"WHERE i.kind=76 AND i.deleted=1 AND p.deleted=1 AND p.name='xx0'"));
      try (Cursor c=p.database.rawQuery("SELECT codec,scrap,data,"+com.topodroid.store.SketchNameLinks.READ_COLUMNS
          +" FROM sketch_item_resolved WHERE symbol='section' AND kind=80 AND link_plot_id IS NULL",null)) {
        assertTrue(c.moveToFirst());
        assertEquals("Kitchen-xx0",c.getString(7));
        assertFalse(new String(c.getBlob(2),StandardCharsets.ISO_8859_1).contains("xx0"));
        com.topodroid.store.TdrCodec.Item stored=new com.topodroid.store.TdrCodec.Item(c.getInt(0),c.getInt(1),c.getBlob(2));
        assertArrayEquals(point,com.topodroid.store.SketchNameLinks.restore(stored,c,3).data);
      }
    }
    File zip=new File(QaFixtureRule.root(),"unmatched.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
    fixtures.switchFolder("unmatched");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(fixtures.activate("Kitchen"))) {
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM sketch_item_live WHERE unresolved_section_name='Kitchen-xx0' AND link_plot_id IS NULL"));
      assertEquals("0",textValue(p.database,"SELECT count(*) FROM plot WHERE name='xx0'"));
    }
  }

  @Test public void schemaTwelvePreservesPlotAndMediaOwnersAndTheGoldenDump() throws Exception {
    File file=stageKitchenWithAssets(12);
    String identity="id,hex(uuid),lamport,writer,local_seq,hex(vv),deleted";
    List<List<String>> plots, fixed;
    try (SQLiteDatabase old=ProjectStore.openReader(file)) {
      assertEquals(12,old.getVersion());
      plots=stringRows(old,"SELECT "+identity+",type,start,view,hide,section_refs,ord FROM plot ORDER BY id");
      fixed=stringRows(old,"SELECT "+identity+",station,longitude,latitude FROM fixed ORDER BY id");
    }
    fixtures.open();
    long sid=fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid)) {
      SQLiteDatabase db=p.database;
      assertEquals(plots,stringRows(db,"SELECT "+identity+",type,start,view,hide,section_refs,ord FROM plot_live ORDER BY id"));
      assertEquals(fixed,stringRows(db,"SELECT "+identity+",station,longitude,latitude FROM fixed_live ORDER BY id"));
      assertEquals("1",textValue(db,"SELECT child.parent_plot=parent.id FROM plot child JOIN plot parent ON parent.name='mainp' WHERE child.name='xx0'"));
      assertEquals("1",textValue(db,"SELECT f.station_id=d.station_id AND f.legacy_station_item=0 FROM photo f JOIN stations d ON d.photoId=f.id WHERE f.reftype=4"));
      assertTrue(stringRows(db,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  @Test public void missingParentRollsBackTheWholePlotMigration() throws Exception {
    File file=stageKitchenWithAssets(12);
    try (SQLiteDatabase old=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE plot SET hide='missing',local_seq=local_seq+1 WHERE name='xx0'");
    }
    assertThrows(com.topodroid.store.StoreException.class,()->ProjectStore.open(file));
    try (SQLiteDatabase db=ProjectStore.openReader(file)) {
      assertEquals(12,db.getVersion());
      assertEquals("missing",textValue(db,"SELECT hide FROM plot WHERE name='xx0'"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM sqlite_master WHERE name IN ('plot_hidden_station','new_plot')"));
      assertTrue(stringRows(db,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  @Test public void legacyStationMediaNumbersCannotClaimAnUnrelatedStation() throws Exception {
    File file=stageKitchenWithAssets(12);
    String revision;
    try (SQLiteDatabase old=SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE stations SET photoId=0,local_seq=local_seq+1 WHERE photoId=3");
      old.execSQL("UPDATE photo SET station_id=(SELECT id FROM station WHERE label='A'),local_seq=local_seq+1 WHERE id=3");
      old.execSQL("UPDATE plot SET hide=?,local_seq=local_seq+1 WHERE name='mainp'",new Object[]{"A\tListOnly"});
      revision=textValue(old,"SELECT value FROM meta WHERE key='revision'");
    }
    fixtures.open();
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(fixtures.activate("Kitchen"))) {
      assertEquals("1",textValue(p.database,"SELECT station_id IS NULL AND asset_id IS NOT NULL AND reftype=4"
          +" AND legacy_station_item=(SELECT id FROM station WHERE label='A') FROM photo WHERE id=3"));
      assertEquals("A\tListOnly",textValue(p.database,"SELECT hide FROM plot_live WHERE name='mainp'"));
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM plot_hidden_station_live m JOIN station_live s ON s.id=m.station_id WHERE s.label='ListOnly'"));
      assertEquals(revision,textValue(p.database,"SELECT value FROM meta WHERE key='revision'"));
    }
  }

  @Test public void stationImagesKeepTheirOwnersAndBytesAcrossNativeZip() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long sid=fixtures.importAsset("Kitchen");
    long annotation=data.nextPhotoId(sid);
    File file=new File(QaFixtureRule.root(),"annotation.png");
    byte[] bytes={7,12,0,5};
    ProjectDumpFixtures.write(file,bytes);
    assertTrue(SurveyAssets.savePhoto(sid,annotation,0,"B","2026.01.01","map",0,"",MediaInfo.TYPE_STATION,PhotoInfo.FORMAT_PNG,file.getPath()));
    data.insertPlot(sid,100,"later-parent",1,0,"A","",0,0,1,0,0,"","",0);
    data.insertPlot(sid,99,"earlier-section",5,0,"A","B",0,0,1,0,0,"later-parent","",0);
    File zip=new File(QaFixtureRule.root(),"station-images.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
    try (java.util.zip.ZipFile archive=new java.util.zip.ZipFile(zip)) {
      assertNotNull(archive.getEntry(StationMediaArchive.ENTRY));
    }
    fixtures.switchFolder("station-images");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long copy=fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p=TopoDroidApp.mData.db(copy)) {
      assertEquals("2",textValue(p.database,"SELECT count(*) FROM photo_live f JOIN station_live s ON s.id=f.station_id WHERE s.label='B' AND f.reftype=4"));
      assertEquals("3",textValue(p.database,"SELECT photoId FROM stations_live WHERE name='B'"));
      assertEquals("later-parent",textValue(p.database,"SELECT hide FROM plot_live WHERE name='earlier-section'"));
      assertArrayEquals(bytes,LegacySketchJournalFixture.read(new File(SurveyAssets.photoPath(copy,annotation))));
    }
  }

  @Test public void plotStationMembershipsFollowRenamesWithoutRewritingPlotsOrFixedPoints() throws Exception {
    long sid=fixtures.importAsset("Kitchen");
    DataHelper data=TopoDroidApp.mData;
    try (com.topodroid.store.ProjectRegistry.Connection p=data.db(sid)) {
      long plot=data.getPlotInfo(sid,"mainp").id;
      data.updatePlotHide(plot,sid," A  B ");
      data.updatePlotView(plot,sid,"B A");
      String stamps="SELECT hex(uuid),local_seq FROM %s ORDER BY id";
      List<List<String>> members=stringRows(p.database,String.format(stamps,"plot_hidden_station"));
      List<List<String>> fixed=stringRows(p.database,String.format(stamps,"fixed"));
      List<List<String>> plots=stringRows(p.database,String.format(stamps,"plot"));
      data.remapStationNames(sid,Arrays.asList(new StationMap("A","B"),new StationMap("B","A")));
      assertEquals(" B  A ",data.getPlotInfo(sid,"mainp").hide);
      assertEquals("A B",data.getPlotInfo(sid,"mainp").view);
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM fixed_live WHERE station='B'"));
      assertEquals(members,stringRows(p.database,String.format(stamps,"plot_hidden_station")));
      assertEquals(fixed,stringRows(p.database,String.format(stamps,"fixed")));
      assertEquals(plots,stringRows(p.database,String.format(stamps,"plot")));
      data.updatePlotHide(plot,sid,"B");
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM plot_hidden_station WHERE role=0 AND deleted=1"));
    }
  }

  @Test public void batchRenamePreservesStationAndShotIdentitiesAndRejectsOccupiedTargets() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      SQLiteDatabase db = p.database;
      List<List<String>> shots = stringRows(db,"SELECT id,hex(uuid),from_station,to_station,lamport,local_seq,ord FROM shot ORDER BY ord,uuid");
      String station = textValue(db,"SELECT hex(uuid) FROM station_live WHERE label='B'");
      String details = textValue(db,"SELECT hex(uuid) FROM stations_live WHERE name='B'");
      long revision = p.store.revision();
      assertThrows(com.topodroid.store.StoreException.class,() -> data.remapStationNames(sid,
          Arrays.asList(new StationMap("B","Free"),new StationMap("A","E"))));
      assertEquals(revision,p.store.revision());
      assertEquals(golden("Kitchen"),dumpTwice(sid));
      data.remapStationNames(sid,Arrays.asList(new StationMap("B","A"),new StationMap("A","B")));
      assertEquals(station,textValue(db,"SELECT hex(uuid) FROM station_live WHERE label='A'"));
      assertEquals(details,textValue(db,"SELECT hex(uuid) FROM stations_live WHERE name='A'"));
      assertEquals("B:A",textValue(db,"SELECT fStation||':'||tStation FROM shot_live WHERE id=1"));
      try (com.topodroid.c3db.DataHelper viewer = new com.topodroid.c3db.DataHelper(new File(db.getPath()))) {
        com.topodroid.c3db.DBlock first = viewer.getSurveyShots(sid,0).get(0);
        assertEquals(1,first.mId);
        assertEquals("B",first.mFrom);
        assertEquals("A",first.mTo);
      }
      assertEquals("B:A",textValue(db,"SELECT start||':'||view FROM plot_live WHERE name='xx0'"));
      assertEquals("1 7",textValue(db,"SELECT start FROM plot_live WHERE name='xx1'"));
      assertEquals(shots,stringRows(db,"SELECT id,hex(uuid),from_station,to_station,lamport,local_seq,ord FROM shot ORDER BY ord,uuid"));
      data.remapStationNames(sid,Arrays.asList(new StationMap("A","B"),new StationMap("B","A")));
      assertEquals(golden("Kitchen"),dumpTwice(sid));
      long section = data.getPlotInfo(sid,"xx0").id;
      assertTrue(data.saveSectionReferenceValue(sid,section,"older section setting"));
      data.remapStationNames(sid,Arrays.asList(new StationMap("A","Free")));
      assertEquals("Free:B",textValue(db,"SELECT fStation||':'||tStation FROM shot_live WHERE id=1"));
      assertEquals("older section setting",data.getValue(SectionReferenceRepository.key(sid,section)));
    }
  }

  @Test public void failedStationMigrationRestoresSchemaElevenAndItsOriginalShots() throws Exception {
    File file = stageKitchenWithAssets(11);
    List<List<String>> before;
    String query = "SELECT id,fStation,tStation,ord,hex(uuid),local_seq FROM shot ORDER BY ord,uuid";
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE stations SET name='',local_seq=local_seq+1");
      before = stringRows(old,query);
    }
    assertThrows(com.topodroid.store.StoreException.class,() -> ProjectStore.open(file));
    try (SQLiteDatabase old = ProjectStore.openReader(file)) {
      assertEquals(11,old.getVersion());
      assertEquals(before,stringRows(old,query));
      assertEquals("0",textValue(old,"SELECT count(*) FROM sqlite_master WHERE name IN ('station','new_shot','new_stations')"));
      assertTrue(stringRows(old,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  @Test public void stationWritesReuseExactLabelsAndResolveCollisionsByUuid() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      SQLiteDatabase db = p.database;
      data.updateShotName(1,sid,"New","New");
      data.updateShotName(2,sid,"New","new");
      assertEquals("1",textValue(db,"SELECT count(*) FROM station WHERE label='New'"));
      assertEquals("1",textValue(db,"SELECT count(*) FROM station WHERE label='new'"));
      assertEquals("1",textValue(db,"SELECT from_station=to_station FROM shot WHERE id=1"));
      data.updateShotName(1,sid,null,"");
      assertEquals("1",textValue(db,"SELECT from_station IS NULL AND to_station IS NULL FROM shot WHERE id=1"));
      assertEquals(":",textValue(db,"SELECT fStation||':'||tStation FROM shot_live WHERE id=1"));
      long earlier = Long.parseLong(textValue(db,"SELECT id FROM station_live WHERE label='New'"));
      // Model an incoming identity with a smaller UUID and a larger local id.
      db.execSQL("INSERT INTO station(uuid,lamport,writer,local_seq,label) SELECT zeroblob(16),lamport,writer,local_seq,'New'"
          +" FROM station WHERE id=?",new Object[]{earlier});
      data.updateShotName(1,sid,"New","New");
      assertEquals("1",textValue(db,"SELECT from_station=(SELECT id FROM station_live WHERE label='New' ORDER BY uuid LIMIT 1)"
          +" AND from_station=to_station FROM shot WHERE id=1"));
      assertEquals(Long.toString(earlier),textValue(db,"SELECT from_station FROM shot WHERE id=2"));
      assertNotEquals(Long.toString(earlier),textValue(db,"SELECT from_station FROM shot WHERE id=1"));
      String dump = dumpTwice(sid);
      for (List<String> row : stringRows(db,"SELECT hex(uuid) FROM station WHERE label='New'")) {
        assertTrue(dump.contains("STATION_COLLISION label=New uuid="+row.get(0)));
      }
    }
  }

  @Test public void schemaElevenDiscoversOnlyRealStationNamesIncludingHistoricalAndDrawingOnlyEndpoints() throws Exception {
    File file = stageKitchenWithAssets(11);
    String marker = "marker-Ω";
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      old.execSQL("UPDATE plot SET view='BarrierOne  BarrierTwo',hide='Hidden',local_seq=local_seq+1 WHERE name='mainp'");
      old.execSQL("UPDATE plot SET section_refs=?,local_seq=local_seq+1 WHERE name='xx0'",
          new Object[]{"{\"version\":1,\"stations\":[\"Choice\"],\"hiddenSplays\":[\"SplayChoice\"],\"showOutOfPlane\":true}"});
      old.execSQL("UPDATE fixed SET station='Coordinate',local_seq=local_seq+1");
      old.execSQL("UPDATE stations SET name='Details',local_seq=local_seq+1");
      old.execSQL("UPDATE survey SET init_station='SeedOnly',local_seq=local_seq+1");
      old.execSQL("UPDATE shot SET fStation='Historical',tStation=NULL,deleted=1,local_seq=local_seq+1 WHERE id=7");
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      try (DataOutputStream out = new DataOutputStream(bytes)) {
        out.writeByte('U'); out.writeFloat(1); out.writeFloat(2); out.writeInt(0); out.writeUTF(marker);
      }
      old.execSQL("UPDATE sketch_item SET data=?,codec=401089,local_seq=local_seq+1 WHERE kind=85",new Object[]{bytes.toByteArray()});
    }
    fixtures.open();
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(fixtures.activate("Kitchen"))) {
      Set<String> names = new HashSet<>();
      for (List<String> row : stringRows(p.database,"SELECT label FROM station")) names.add(row.get(0));
      assertEquals(new HashSet<>(Arrays.asList("A","B","Details","Coordinate","Historical","Hidden",
          "BarrierOne","BarrierTwo","Choice","SplayChoice",marker)),names);
      assertEquals("1",textValue(p.database,"SELECT s.label='Historical' AND q.to_station IS NULL FROM shot q JOIN station s ON s.id=q.from_station WHERE q.id=7"));
      assertTrue(stringRows(p.database,"PRAGMA foreign_key_check").isEmpty());
    }
  }

  private static List<List<String>> stringRows(SQLiteDatabase db,String query) {
    List<List<String>> rows = new ArrayList<>();
    try (Cursor cursor = db.rawQuery(query,null)) {
      while (cursor.moveToNext()) {
        List<String> values = new ArrayList<>();
        for (int index=0; index<cursor.getColumnCount(); index++) values.add(cursor.getString(index));
        rows.add(values);
      }
    }
    return rows;
  }

  @Test public void versionTenProjectKeepsDrawingAndAttachmentIdentitiesThroughRegistryMigration() throws Exception {
    File file = stageKitchenWithAssets(10);
    String[] checks = {
        "SELECT hex(value) FROM meta WHERE key='project_uuid'",
        "SELECT group_concat(identity) FROM (SELECT id||':'||hex(uuid)||':'||plot_id AS identity FROM sketch_item ORDER BY id)",
        "SELECT group_concat(identity) FROM (SELECT id||':'||hex(uuid)||':'||hex(sha256) AS identity FROM asset ORDER BY id)",
        "SELECT section_jpg_asset_id||':'||section_png_asset_id FROM plot WHERE name='xx0'"};
    String[] original = new String[checks.length];
    long clock,sequence;
    try (SQLiteDatabase old = SQLiteDatabase.openDatabase(file.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      assertEquals(10,old.getVersion());
      old.execSQL("INSERT INTO plot(id,name,type,status,ord,deleted) VALUES(200,'retired',5,0,'V00000',1)");
      old.execSQL("INSERT INTO sketch_item(uuid,lamport,writer,local_seq,deleted,plot_id,scrap,kind,ord,codec,data)"
          +" SELECT randomblob(16),lamport,writer,local_seq,1,200,scrap,kind,ord,codec,data FROM sketch_item LIMIT 1");
      for (int i=0;i<checks.length;i++) original[i] = textValue(old,checks[i]);
      assertEquals("5:6",original[3]);
      clock = Long.parseLong(textValue(old,"SELECT value FROM meta WHERE key='lamport'"));
      sequence = Long.parseLong(textValue(old,"SELECT value FROM meta WHERE key='local_seq'"));
      for (String key : new String[]{"backup.head","backup.branch","backup.identity"}) {
        old.execSQL("INSERT INTO configs VALUES(?,?)",new Object[]{key+":1",UUID.randomUUID().toString()});
      }
      old.execSQL("INSERT INTO configs VALUES('sketch_recent:1','mainp'),('l_phase11_probe','1')");
      old.execSQL("UPDATE sqlite_sequence SET seq=200 WHERE name='photo'");
    }
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      SQLiteDatabase db = project.database;
      for (int i=0;i<checks.length;i++) assertEquals(original[i],textValue(db,checks[i]));
      assertEquals("mainp",TopoDroidApp.mData.getValue("sketch_recent:"+sid));
      assertEquals("1",TopoDroidApp.mData.getValue("l_phase11_probe"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM meta WHERE key GLOB 'pending_catalog:*'"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM local_state WHERE key GLOB 'backup.*'"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM sqlite_master WHERE name='configs'"));
      assertEquals("0",textValue(db,"SELECT count(*) FROM meta WHERE key='routing_sid'"));
      assertEquals("200",textValue(db,"SELECT seq FROM sqlite_sequence WHERE name='photo'"));
      assertEquals("1",textValue(db,"SELECT count(*) FROM plot p JOIN sketch_item i ON p.id=i.plot_id WHERE p.id=200 AND p.deleted=1 AND i.deleted=1"));
      assertNull(TopoDroidApp.mData.getPlotInfo(sid,200));
      File exported = new File(QaFixtureRule.root(),"migrated.zip");
      assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(exported)));
      try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(exported);
           BufferedReader sql = new BufferedReader(new InputStreamReader(archive.getInputStream(archive.getEntry("survey.sql")),StandardCharsets.UTF_8))) {
        assertNull(archive.getEntry("Kitchen-retired.tdr"));
        for (String line; (line=sql.readLine())!=null;) assertFalse(line.contains("\"retired\""));
      }
      assertEquals(clock+3,Long.parseLong(textValue(db,"SELECT value FROM meta WHERE key='lamport'")));
      assertEquals(sequence+3,Long.parseLong(textValue(db,"SELECT value FROM meta WHERE key='local_seq'")));
      Set<String> identities = new HashSet<>();
      for (String table : new String[]{"survey","shot","shot_original","stations","plot","fixed","photo","audio","sensor"}) {
        try (Cursor rows = db.rawQuery("SELECT hex(uuid),lamport,local_seq,writer=(SELECT value FROM meta WHERE key='self_replica'),"
            +"vv IS NULL FROM "+table,null)) {
          assertTrue(table,rows.getCount()>0);
          while (rows.moveToNext()) {
            assertEquals(32,rows.getString(0).length());
            assertTrue(identities.add(rows.getString(0)));
            assertEquals(clock+1,rows.getLong(1));
            assertEquals(sequence+1,rows.getLong(2));
            assertEquals(1,rows.getInt(3));
            assertEquals(1,rows.getInt(4));
          }
        }
      }
      com.topodroid.store.AssetStore assets = new com.topodroid.store.AssetStore(project.store);
      try (Cursor ids = db.rawQuery("SELECT id FROM asset_live",null)) {
        assertEquals(7,ids.getCount());
        while (ids.moveToNext()) assertTrue(assets.verify(ids.getLong(0)));
      }
      try (Cursor fk = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
  }

  @Test public void deletingStationDetailsRetainsBothIdentitiesAndStampsThePhotoInTheSameWrite() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      SQLiteDatabase db = p.database;
      long photo = data.getStation(sid,"B",null).getPhotoId();
      String old = textValue(db,"SELECT hex(uuid) FROM stations_live WHERE name='B'");
      String location = textValue(db,"SELECT station_id FROM stations_live WHERE name='B'");
      assertEquals(location,textValue(db,"SELECT to_station FROM shot WHERE id=1"));
      long clock = Long.parseLong(textValue(db,"SELECT value FROM meta WHERE key='lamport'"));
      long seq = Long.parseLong(textValue(db,"SELECT value FROM meta WHERE key='local_seq'"));
      assertEquals(photo,data.deleteStation(sid,"B"));
      assertNull(data.getStation(sid,"B",null));
      assertEquals("1",textValue(db,"SELECT count(*) FROM stations WHERE hex(uuid)='"+old+"' AND deleted=1 AND lamport="+(clock+1)));
      assertEquals("1",textValue(db,"SELECT count(*) FROM photo WHERE id="+photo+" AND deleted=1 AND lamport="+(clock+1)));
      assertEquals(seq+2,Long.parseLong(textValue(db,"SELECT value FROM meta WHERE key='local_seq'")));
      assertTrue(data.insertStation(sid,"B","replacement",0,"B",""));
      assertNotEquals(old,textValue(db,"SELECT hex(uuid) FROM stations_live WHERE name='B'"));
      assertEquals(location,textValue(db,"SELECT station_id FROM stations_live WHERE name='B'"));
      assertEquals(location,textValue(db,"SELECT to_station FROM shot WHERE id=1"));
      assertEquals("2",textValue(db,"SELECT count(*) FROM stations d JOIN station s ON s.id=d.station_id WHERE s.label='B'"));
      File zip = new File(QaFixtureRule.root(),"recreated.zip");
      assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
      try (java.util.zip.ZipFile archive = new java.util.zip.ZipFile(zip);
           java.io.BufferedReader sql = new java.io.BufferedReader(new InputStreamReader(archive.getInputStream(archive.getEntry("survey.sql")),StandardCharsets.UTF_8))) {
        int stationRecords=0, photoRecords=0;
        for (String line;(line=sql.readLine())!=null;) {
          if (line.startsWith("INSERT into stations ")) { ++stationRecords; assertTrue(line.contains("replacement")); }
          if (line.startsWith("INSERT into photos ")) ++photoRecords;
        }
        assertEquals(1,stationRecords);
        assertEquals(2,photoRecords);
      }
    }
  }

  @Test public void aDeletedShotLeavesItsAttachmentUnassignedAcrossZipImport() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long sid = fixtures.importAsset("Kitchen");
    File zip = new File(QaFixtureRule.root(),"removed-owner.zip");
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      for (String table : new String[]{"survey","shot","shot_original","plot","stations","fixed","photo","audio","sensor","sketch_item","asset"}) {
        assertEquals(table,"1",textValue(p.database,"SELECT min(lamport)=1 AND max(lamport)=1 FROM "+table+"_live"));
      }
      long owner = Long.parseLong(textValue(p.database,"SELECT shot_id FROM sensor_live LIMIT 1"));
      p.store.write(tx -> { tx.remove("shot",owner); return null; });
      assertNull(data.selectShot(owner,sid));
      assertEquals(-1,data.selectAllSensors(sid,0).get(0).getItemId());
      assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
    }
    fixtures.switchFolder("import");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long imported = fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(imported)) {
      assertEquals("1",textValue(p.database,"SELECT count(*) FROM sensor_live WHERE shot_id IS NULL AND reftype=1"));
      assertEquals("6",textValue(p.database,"SELECT count(*) FROM shot_live"));
    }
  }

  @Test public void guardAndLiveViewApplyToEverySurveyTable() throws Exception {
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      SQLiteDatabase db = p.database;
      for (String table : new String[]{"shot_original","stations","fixed","photo","audio","sensor","plot","shot","station","survey"}) {
        long id = Long.parseLong(textValue(db,"SELECT min(id) FROM "+table+"_live"));
        String where = " WHERE id="+id;
        String uuid = textValue(db,"SELECT hex(uuid) FROM "+table+where);
        assertThrows(android.database.sqlite.SQLiteConstraintException.class,() -> db.execSQL("DELETE FROM "+table+where));
        assertThrows(android.database.sqlite.SQLiteConstraintException.class,() -> db.execSQL("UPDATE "+table+" SET lamport=lamport+1"+where));
        p.store.write(tx -> { tx.remove(table,id); return null; });
        assertEquals("0",textValue(db,"SELECT count(*) FROM "+table+"_live"+where));
        assertEquals(uuid,textValue(db,"SELECT hex(uuid) FROM "+table+where+" AND deleted=1"));
      }
      try (Cursor violations = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(violations.moveToFirst()); }
    }
  }

  @Test public void versionNineProjectPreservesStationPhotoAndCoordinatePrecision() throws Exception {
    fixtures.importFileProject("Kitchen");
    File file = new File(TDPath.getSurveyDir("Kitchen"),ProjectStore.FILE_NAME);
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(file));
    assertTrue(SQLiteDatabase.deleteDatabase(file));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v9.sqlite");
         OutputStream out = new FileOutputStream(file)) { ProjectDumpFixtures.copy(in,out); }
    try (SQLiteDatabase old = ProjectStore.openReader(file)) {
      assertEquals(9,old.getVersion());
      assertEquals("-1",textValue(old,"SELECT id FROM fixeds"));
      assertEquals("3",textValue(old,"SELECT photoId FROM stations WHERE name='B'"));
    }
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      SQLiteDatabase db = project.database;
      assertEquals("1",textValue(db,"SELECT id>0 AND longitude=-83.01234 AND latitude=36.54321 AND altitude=450.5 "
          +"AND altimetric=429.2 AND accuracy=1.5 AND accuracy_v=3 FROM fixed"));
      assertEquals("B",textValue(db,"SELECT name FROM stations_live s JOIN photo ON photo.id=s.photoId WHERE reftype=4"));
      try (Cursor fk = db.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
  }

  private static File fixedPointZip(String... morePoints) throws IOException {
    File archive = new File(QaFixtureRule.root(),"fixed-points.zip");
    try (ZipInputStream in = new ZipInputStream(ProjectDumpFixtures.asset("fixtures/Kitchen.zip"));
         ZipOutputStream out = new ZipOutputStream(new FileOutputStream(archive))) {
      ZipEntry entry;
      while ((entry=in.getNextEntry())!=null) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        if ("survey.sql".equals(entry.getName())) {
          ByteArrayOutputStream bytes = new ByteArrayOutputStream();
          ProjectDumpFixtures.copy(in,bytes);
          String sql = bytes.toString("UTF-8");
          int start = sql.indexOf("INSERT into fixeds ");
          String point = sql.substring(start,sql.indexOf('\n',start)).trim();
          StringBuilder rows = new StringBuilder();
          for (String fields : morePoints)
            rows.append(point.replace("1, 1, \"A\", -83.0123400",fields)).append('\n');
          rows.append(point);
          out.write(sql.replace(point,rows.toString()).getBytes(StandardCharsets.UTF_8));
        } else ProjectDumpFixtures.copy(in,out);
        out.closeEntry();
      }
    }
    return archive;
  }

  private int importZip(File zip) throws Exception {
    try (InputStream in = new FileInputStream(zip)) { assertTrue(Archiver.getOkManifest(fixtures.app,in)>=0); }
    try (InputStream in = new FileInputStream(zip)) { return Archiver.unArchive(fixtures.app,in); }
  }

  @Test public void nativeZipReservesGenuineFixedIdsBeforeRecoveringPlaceholders() throws Exception {
    File archive = fixedPointZip("1, -1, \"C\", -81.1234567","1, -1, \"D\", -82.2345678");
    assertTrue(importZip(archive)>=0);
    long sid = fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      assertEquals("1",textValue(project.database,"SELECT id=1 AND longitude=-83.01234 FROM fixed_live WHERE station='A'"));
      assertEquals("1",textValue(project.database,"SELECT id=2 AND longitude=-81.1234567 FROM fixed_live WHERE station='C'"));
      assertEquals("1",textValue(project.database,"SELECT id=3 AND longitude=-82.2345678 FROM fixed_live WHERE station='D'"));
    }
    assertEquals(Collections.singletonList("Kitchen: Fixed points assigned new IDs: 2"),ProjectDumpFixtures.acknowledgeNotices());
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
    File exported = new File(QaFixtureRule.root(),"recovered.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(exported)));
    TopoDroidApp.mData.doDeleteSurvey(sid);
    assertTrue(importZip(exported)>=0);
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(fixtures.activate("Kitchen"))) {
      assertEquals("3",textValue(project.database,"SELECT count(*) FROM fixed_live WHERE (id=1 AND station='A' AND longitude=-83.01234) "
          +"OR (id=2 AND station='C' AND longitude=-81.1234567) OR (id=3 AND station='D' AND longitude=-82.2345678)"));
    }
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
  }

  @Test public void duplicateOrInvalidRealFixedIdRejectsTheZipWithoutPublishingIt() throws Exception {
    for (String id : new String[]{"1","-2","bad"}) {
      assertTrue(importZip(fixedPointZip("1, "+id+", \"C\", -81.1234567"))<0);
      assertFalse(TopoDroidApp.mData.hasSurveyName("Kitchen"));
    }
  }

  @Test public void versionEightProjectKeepsAttachmentsAndCanonicalSurvey() throws Exception {
    fixtures.importFileProject("Kitchen");
    File file = new File(TDPath.getSurveyDir("Kitchen"),ProjectStore.FILE_NAME);
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(file));
    assertTrue(SQLiteDatabase.deleteDatabase(file));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v8.sqlite");
         OutputStream out = new FileOutputStream(file)) { ProjectDumpFixtures.copy(in,out); }
    try (SQLiteDatabase old = ProjectStore.openReader(file)) { assertEquals(8,old.getVersion()); }
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      assertEquals("3/1/1",textValue(p.database,"SELECT (SELECT count(*) FROM photo)||'/'||"
          +"(SELECT count(*) FROM audio)||'/'||(SELECT count(*) FROM sensor)"));
      try (Cursor fk = p.database.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
  }

  @Test public void versionSevenProjectKeepsPlotIdsDrawingOwnersAndCustomOrder() throws Exception {
    fixtures.importFileProject("Kitchen");
    File file = new File(TDPath.getSurveyDir("Kitchen"),"project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(file));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v7.sqlite");
         OutputStream out = new FileOutputStream(file)) { ProjectDumpFixtures.copy(in,out); }
    String items = "SELECT id,hex(uuid),writer,lamport,hex(vv),local_seq,deleted,plot_id,scrap,ord,codec,"
        +"link_photo_id,link_audio_id,link_asset_id FROM sketch_item ORDER BY id";
    List<String> before = new ArrayList<>();
    Map<Long,byte[]> originalBytes=new HashMap<>();
    try (SQLiteDatabase old = ProjectStore.openReader(file); Cursor c = old.rawQuery(items,null)) {
      assertEquals(7,old.getVersion());
      while (c.moveToNext()) before.add(android.database.DatabaseUtils.dumpCurrentRowToString(c));
      try (Cursor raw=old.rawQuery("SELECT id,data FROM sketch_item",null)) {
        while (raw.moveToNext()) originalBytes.put(raw.getLong(0),raw.getBlob(1));
      }
    }
    assertFalse(before.isEmpty());
    try (ProjectStore upgraded = ProjectStore.open(file); Cursor c = upgraded.db().rawQuery(items,null)) {
      List<String> after = new ArrayList<>();
      while (c.moveToNext()) after.add(android.database.DatabaseUtils.dumpCurrentRowToString(c));
      assertEquals(before,after);
      try (Cursor raw=upgraded.db().rawQuery("SELECT id,codec,scrap,data,"+com.topodroid.store.SketchNameLinks.READ_COLUMNS
          +" FROM sketch_item_resolved",null)) {
        while (raw.moveToNext()) {
          com.topodroid.store.TdrCodec.Item item=new com.topodroid.store.TdrCodec.Item(raw.getInt(1),raw.getInt(2),raw.getBlob(3));
          assertArrayEquals(originalBytes.remove(raw.getLong(0)),com.topodroid.store.SketchNameLinks.restore(item,raw,4).data);
        }
      }
      assertTrue(originalBytes.isEmpty());
      assertEquals("3,1,2,4,5,6",textValue(upgraded.db(),
          "SELECT group_concat(id) FROM (SELECT id FROM plot_live ORDER BY ord,id)"));
      assertEquals("0",textValue(upgraded.db(),"SELECT count(*) FROM local_state WHERE key='sketch_order'"));
      try (Cursor fk = upgraded.db().rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
  }

  @Test public void versionSixProjectKeepsShotIdsOrderAndOriginalMeasurements() throws Exception {
    fixtures.importFileProject("Kitchen");
    File database = new File(TDPath.getSurveyDir("Kitchen"),"project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(database));
    assertTrue(SQLiteDatabase.deleteDatabase(database));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v6.sqlite");
         OutputStream out = new FileOutputStream(database)) { ProjectDumpFixtures.copy(in,out); }
    List<String> before = new ArrayList<>();
    try (SQLiteDatabase old = ProjectStore.openReader(database)) {
      assertEquals(6,old.getVersion());
      try (Cursor c = old.rawQuery("SELECT id,ord,hex(cast(distance AS blob)) FROM shots ORDER BY ord,id",null)) {
        while (c.moveToNext()) before.add(c.getLong(0)+"/"+c.getString(1)+"/"+c.getString(2));
      }
    }
    fixtures.open();
    long sid = TopoDroidApp.mData.getSurveyId("Kitchen");
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (ProjectStore project = ProjectStore.open(database);
         Cursor c = project.db().rawQuery("SELECT id,ord,hex(cast(distance AS blob)) FROM shot ORDER BY ord,id",null)) {
      List<String> after = new ArrayList<>();
      while (c.moveToNext()) after.add(c.getLong(0)+"/"+c.getString(1)+"/"+c.getString(2));
      assertEquals(before,after);
      try (Cursor fk = project.db().rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(fk.moveToFirst()); }
    }
  }

  @Test public void versionOneProjectMigratesWithGoldenIntact() throws Exception {
    fixtures.importFileProject("Kitchen"); // Supplies the drawing, media and note files for the fixture.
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
      assertEquals(com.topodroid.store.Migrations.VERSION, migrated.db().getVersion());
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
          assertEquals(3,c.getLong(3)); // Identities, stations and plot memberships each receive a migration stamp.
          assertEquals(3,c.getLong(4));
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

  @Test public void versionFourKeepsShotIdsAndOrdersEveryStatusAtStoredPrecision() throws Exception {
    fixtures.importFileProject("Kitchen");
    File file = new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(file));
    assertTrue(SQLiteDatabase.deleteDatabase(file));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v4.sqlite");
         OutputStream out = new FileOutputStream(file)) { ProjectDumpFixtures.copy(in, out); }
    List<Long> ids = new ArrayList<>();
    List<Double> lengths = new ArrayList<>();
    try (SQLiteDatabase old = ProjectStore.openReader(file);
         Cursor rows = old.rawQuery("SELECT id,distance FROM shots ORDER BY id", null)) {
      assertEquals(4, old.getVersion());
      while (rows.moveToNext()) { ids.add(rows.getLong(0)); lengths.add(rows.getDouble(1)); }
    }
    try (ProjectStore migrated = ProjectStore.open(file);
         Cursor rows = migrated.db().rawQuery("SELECT id,distance,ord FROM shot ORDER BY ord,id", null)) {
      assertEquals(ids.size(), rows.getCount());
      String key = com.topodroid.store.OrderKey.first();
      for (int i = 0; rows.moveToNext(); ++i) {
        assertEquals(ids.get(i).longValue(), rows.getLong(0));
        assertEquals(lengths.get(i), rows.getDouble(1), 0);
        assertEquals(key, rows.getString(2));
        key = com.topodroid.store.OrderKey.after(key);
      }
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(file.getParentFile().getParentFile(), "catalog.sqlite")));
    fixtures.open();
    assertEquals(golden("Kitchen"), ProjectDump.dump(fixtures.activate("Kitchen")));
  }

  @Test public void versionFiveProjectRetainsHeaderAndScopedSettingsAfterCatalogRebuild() throws Exception {
    fixtures.importFileProject("Kitchen");
    File database = new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(database));
    assertTrue(SQLiteDatabase.deleteDatabase(database));
    try (InputStream source = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v5.sqlite");
         OutputStream target = new FileOutputStream(database)) {
      ProjectDumpFixtures.copy(source,target);
    }

    String sectionChoices, sketchOrder;
    try (SQLiteDatabase previous = ProjectStore.openReader(database)) {
      assertEquals(5,previous.getVersion());
      // This fixture originally had catalog handle 2, distinct from the new singleton header ID.
      assertEquals("2",textValue(previous,"SELECT id FROM surveys"));
      sectionChoices = textValue(previous,"SELECT value FROM configs WHERE key='section_refs:2:5'");
      sketchOrder = textValue(previous,"SELECT value FROM configs WHERE key='sketch_order:2'");
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(database.getParentFile().getParentFile(),"catalog.sqlite")));
    fixtures.open();
    DataHelper data = TopoDroidApp.mData;
    long sid = data.getSurveyIdFromName("Kitchen");
    assertTrue(sid > 0);
    assertEquals(sid,data.getSurveyInfo("Kitchen").id);
    assertEquals(sectionChoices,data.getValue(SectionReferenceRepository.key(sid,5)));
    List<Long> orderedIds = new ArrayList<>();
    for (SketchSummary sketch : new SketchManagementService(data,sid).list()) orderedIds.add(sketch.id());
    assertEquals(sketchOrder,SketchSummary.encodeOrder(orderedIds));
    assertNull(data.getValue("sketch_order:"+sid));
    assertFalse(data.selectAllPlotNames("Kitchen").isEmpty());
    assertEquals(golden("Kitchen"),dumpTwice(sid));
    try (com.topodroid.store.ProjectRegistry.Connection project = data.db(sid);
         Cursor violations = project.database.rawQuery("PRAGMA foreign_key_check",null)) {
      assertEquals(com.topodroid.store.Migrations.VERSION,project.database.getVersion());
      assertFalse(violations.moveToFirst());
    }
  }

  private static String textValue(SQLiteDatabase database, String sql) {
    try (Cursor value = database.rawQuery(sql,null)) {
      assertTrue(sql,value.moveToFirst());
      String result = value.getString(0);
      assertFalse(sql,value.moveToNext());
      return result;
    }
  }

  @Test public void versionTwoProjectMigratesWithoutImportingDrawings() throws Exception {
    fixtures.importFileProject("Kitchen");
    File project = new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite");
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(project));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v2.sqlite");
         OutputStream out = new FileOutputStream(project)) {
      ProjectDumpFixtures.copy(in, out);
    }
    try (SQLiteDatabase old = ProjectStore.openReader(project)) { assertEquals(2, old.getVersion()); }
    try (ProjectStore store = ProjectStore.open(project);
         Cursor c = store.db().rawQuery("SELECT (SELECT count(*) FROM sketch_item),"
             + "(SELECT count(*) FROM sketch_import),(SELECT count(*) FROM meta WHERE key='sketch_authority')", null)) {
      assertEquals(com.topodroid.store.Migrations.VERSION, store.db().getVersion());
      assertTrue(c.moveToFirst());
      assertEquals(0, c.getInt(0)); assertEquals(0, c.getInt(1)); assertEquals(0, c.getInt(2));
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(project.getParentFile().getParentFile(), "catalog.sqlite")));
    fixtures.open();
    assertEquals(golden("Kitchen"), ProjectDump.dump(TopoDroidApp.mData.getSurveyIdFromName("Kitchen")));
  }

  private void compareImportedSketches(long sid, String survey, String goldenName) throws Exception {
    assertEquals(golden(goldenName), ProjectDump.dump(sid));
    File project = new File(TDPath.getSurveyDir(survey), "project.sqlite");
    assertTrue(QaFixtureRule.owns(project));
    try (ProjectStore store = ProjectStore.open(project)) {
      for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
        File drawing = SketchManagementService.drawingFile(survey, plot.name);
        SketchImport.importPlot(store, plot.id, drawing);
        long revision = store.revision();
        SketchImport.importPlot(store, plot.id, drawing);
        assertEquals("Retrying " + plot.name, revision, store.revision());
      }
      assertEquals(golden(goldenName), ProjectDump.dump(sid, new RowItemSource(store.db())));
      com.topodroid.store.SketchCutover.run(store,new File(project.getParentFile(),"tdr"),survey,() -> {},null);
      long before = store.revision();
      long seq = localSequence(store);
      for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
        int mode = com.topodroid.types.PlotType.isPlan(plot.type) ? DrawingSurface.DRAWING_PLAN :
            com.topodroid.types.PlotType.isProfile(plot.type) ? DrawingSurface.DRAWING_PROFILE : DrawingSurface.DRAWING_SECTION;
        DrawingCommandManager manager = new DrawingCommandManager(mode,survey+"-"+plot.name);
        manager.openSketch(store,plot.id,survey);
        SketchSerializationInstrumentedTest.render(manager);
        manager.saveSketchRows(store);
        manager.closeSketch();
      }
      assertEquals(before,store.revision());
      assertEquals(seq,localSequence(store));
      assertEquals(golden(goldenName), ProjectDump.dump(sid));
    }
  }

  private static long localSequence(ProjectStore store) {
    try (Cursor c = store.db().rawQuery("SELECT value FROM meta WHERE key='local_seq'",null)) {
      assertTrue(c.moveToFirst());
      return c.getLong(0);
    }
  }

  @Test public void emptyHistoricalDrawingKeepsItsCodecAndChangedSourceIsRefused() throws Exception {
    long sid = fixtures.importFileProject("Kitchen");
    PlotInfo plot = TopoDroidApp.mData.getPlotInfo(sid, "mainp");
    File file = SketchManagementService.drawingFile("Kitchen", plot.name);
    com.topodroid.store.TdrCodec.Drawing drawing = com.topodroid.store.TdrCodec.split(LegacySketchJournalFixture.read(file));
    drawing.items.clear();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    com.topodroid.store.TdrCodec.write(bytes, drawing, 604027, null);
    try (ProjectStore store = ProjectStore.open(new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite"))) {
      SketchImport.importPlot(store, plot.id, file.getName(), bytes.toByteArray());
      SketchItemSource.Drawing restored = new RowItemSource(store.db()).read("Kitchen", plot.name);
      assertEquals(604027, restored.version);
      assertTrue(restored.items.isEmpty());
      long revision = store.revision();
      try {
        SketchImport.importPlot(store, plot.id, file);
        fail("Changed drawing was accepted");
      } catch (com.topodroid.store.StoreException expected) {
        assertTrue(expected.getCause().getMessage().contains(file.getName()));
      }
      assertEquals(revision, store.revision());
      assertEquals(604027, new RowItemSource(store.db()).read("Kitchen", plot.name).version);
    }
  }

  @Test public void importedRowsMatchFileAndGoldenForArchiveAndLegacyProjects() throws Exception {
    for (String survey : Arrays.asList("Kitchen", "Demo"))
      compareImportedSketches(fixtures.importFileProject(survey), survey, survey);
    File legacy = fixtures.switchFolder("legacy");
    ProjectDumpFixtures.unpack(legacy, ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    fixtures.open();
    for (String survey : Arrays.asList("Kitchen", "Demo"))
      compareImportedSketches(TopoDroidApp.mData.getSurveyIdFromName(survey), survey, "legacy-" + survey);
  }

  @Test public void failedReceiptRollsBackAllPlotItemsAndTheirCounters() throws Exception {
    long sid = fixtures.importFileProject("Kitchen");
    PlotInfo plot = TopoDroidApp.mData.getPlotInfo(sid, "mainp");
    File file = SketchManagementService.drawingFile("Kitchen", plot.name);
    try (ProjectStore store = ProjectStore.open(new File(TDPath.getSurveyDir("Kitchen"), "project.sqlite"))) {
      long revision = store.revision();
      long sequence = Long.parseLong(textValue(store.db(),"SELECT value FROM meta WHERE key='local_seq'"));
      store.db().execSQL("CREATE TEMP TRIGGER reject_receipt BEFORE INSERT ON sketch_import"
          + " BEGIN SELECT RAISE(ABORT,'injected receipt failure'); END");
      try {
        SketchImport.importPlot(store, plot.id, file);
        fail("Injected receipt failure was ignored");
      } catch (com.topodroid.store.StoreException expected) {
        assertTrue(expected.getMessage(), expected.getMessage().contains("injected receipt failure"));
      }
      assertEquals(revision, store.revision());
      try (Cursor c = store.db().rawQuery("SELECT (SELECT count(*) FROM sketch_item),"
          + "(SELECT count(*) FROM sketch_import),(SELECT value FROM meta WHERE key='local_seq')", null)) {
        assertTrue(c.moveToFirst());
        assertEquals(0, c.getLong(0)); assertEquals(0, c.getLong(1)); assertEquals(sequence, c.getLong(2));
      }
      store.db().execSQL("DROP TRIGGER reject_receipt");
      SketchImport.importPlot(store, plot.id, file);
      assertTrue(store.revision() > revision);
    }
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
    assertEquals(ProjectDumpFixtures.NOTE,SurveyAssets.readNote("Kitchen"));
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

  @Test public void releasedDatabaseWithRepeatedPlaceholderFixedIdsConvertsAllLocations() throws Exception {
    File root = fixtures.switchFolder("released-fixed");
    ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    File legacy = new File(root,"distox14.sqlite");
    File prepared = new File(root,"fixed-fixture-preparation.sqlite");
    assertTrue(legacy.renameTo(prepared));
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(prepared.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      db.execSQL("INSERT INTO fixeds(surveyId,id,station,longitude,latitude,altitude,altimetric,status) "
          +"SELECT surveyId,-1,'E',-81.000000123,37.000000456,301.123456,299.654321,0 FROM fixeds WHERE id=-1");
    }
    assertTrue(prepared.renameTo(legacy));
    byte[] frozen = LegacySketchJournalFixture.read(legacy);
    fixtures.open();
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(fixtures.activate("Kitchen"))) {
      SQLiteDatabase db = project.database;
      assertEquals("3",textValue(db,"SELECT count(*) FROM fixed"));
      assertEquals("0",textValue(db,"SELECT id FROM fixed_live WHERE station='D'"));
      assertEquals("2",textValue(db,"SELECT count(DISTINCT id) FROM fixed_live WHERE id>0 AND station IN ('A','E')"));
      assertEquals("1",textValue(db,"SELECT longitude=-81.000000123 AND latitude=37.000000456 AND altitude=301.123456 "
          +"AND altimetric=299.654321 FROM fixed_live WHERE station='E'"));
    }
    assertArrayEquals(frozen,LegacySketchJournalFixture.read(legacy));
    assertEquals(Collections.singletonList("Kitchen: Fixed points assigned new IDs: 2"),ProjectDumpFixtures.acknowledgeNotices());
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
  }

  @Test public void conversionRecoversPendingSketchEditsFromCopiedCommitTokens() throws Exception {
    File root = fixtures.switchFolder("journal-conversion");
    ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    File legacy = new File(root,"distox14.sqlite");
    File prepared = new File(root,"fixture-preparation.sqlite");
    assertTrue(legacy.renameTo(prepared));
    File demo = new File(root,"Demo/tdr/Demo-Demop.tdr");
    File kitchen = new File(root,"Kitchen/tdr/Kitchen-mainp.tdr");
    byte[] correctDemo = LegacySketchJournalFixture.read(demo);
    byte[] correctKitchen = LegacySketchJournalFixture.read(kitchen);
    List<File> journals = new ArrayList<>();
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(prepared.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      for (String name : Arrays.asList("Demo","Kitchen")) {
        long sid;
        try (Cursor c = db.rawQuery("SELECT id FROM surveys WHERE name=?",new String[]{name})) { assertTrue(c.moveToFirst()); sid=c.getLong(0); }
        File survey = new File(root,name);
        File journalDir = new File(survey,".sketch-edit-"+sid);
        boolean committed = name.equals("Demo");
        File drawing = committed ? demo : kitchen;
        if (committed) ProjectDumpFixtures.write(drawing,correctKitchen);
        LegacySketchJournalFixture journal = new LegacySketchJournalFixture(journalDir);
        journal.stage(drawing,drawing,correctDemo);
        journal.seal();
        journal.apply(null);
        String key=SketchManagementService.commitKey(sid);
        db.delete("configs","key=?",new String[]{key});
        db.execSQL("INSERT INTO configs (key,value) VALUES (?,?)",new Object[]{key,name.equals("Demo") ? journal.token : "older-token"});
        journals.add(journalDir);
      }
    }
    assertTrue(prepared.renameTo(legacy));
    byte[] frozen=LegacySketchJournalFixture.read(legacy);
    fixtures.open();
    assertEquals(Collections.singletonList("Kitchen: Fixed points assigned new IDs: 1"),ProjectDumpFixtures.acknowledgeNotices());
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
    assertArrayEquals(frozen,LegacySketchJournalFixture.read(legacy));
    for (String name : Arrays.asList("Demo","Kitchen")) {
      assertTrue(fixtures.activate(name) > 0);
      assertEquals(golden("legacy-"+name),ProjectDump.dump(TopoDroidApp.mData.getSurveyId(name)));
    }
    assertArrayEquals(correctDemo,LegacySketchJournalFixture.read(demo));
    assertArrayEquals(correctKitchen,LegacySketchJournalFixture.read(kitchen));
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
    long sid=fixtures.importFileProject("Kitchen");
    File previous=new File(root,"Kitchen"), renamed=new File(root,"Renamed");
    File[] drawings=new File(previous,"tdr").listFiles((dir,file) -> file.startsWith("Kitchen-") && file.endsWith(".tdr"));
    assertNotNull(drawings);
    assertTrue(drawings.length > 0);
    assertEquals(sid,fixtures.activate("Kitchen"));
    Map<String,byte[]> originals = new HashMap<>();
    for (File drawing : drawings) originals.put(drawing.getName(),LegacySketchJournalFixture.read(drawing));
    byte[] note=LegacySketchJournalFixture.read(new File(previous,"note/Kitchen.txt"));
    assertTrue(fixtures.app.renameCurrentSurvey(sid,"Renamed"));
    assertFalse(previous.exists());
    assertEquals(sid,TopoDroidApp.mData.getSurveyId("Renamed"));
    assertArrayEquals(note,LegacySketchJournalFixture.read(new File(renamed,"note/Kitchen.txt")));
    assertEquals(new String(note,StandardCharsets.UTF_8),SurveyAssets.readNote("Renamed"));
    for (File drawing : drawings) {
      assertArrayEquals(originals.get(drawing.getName()),LegacySketchJournalFixture.read(new File(new File(renamed,"tdr"),drawing.getName())));
      String newName = "Renamed-"+drawing.getName().substring("Kitchen-".length());
      File path = new File(new File(renamed,"tdr"),newName);
      assertFalse(path.exists());
      try (InputStream rows = ProjectDrawings.open(path.getPath())) {
        assertNotNull(newName,rows);
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        ProjectDumpFixtures.copy(rows,exported);
        assertEquals(com.topodroid.store.TdrCodec.split(originals.get(drawing.getName())).items.size(),
            com.topodroid.store.TdrCodec.split(exported.toByteArray()).items.size());
      }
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
    try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(new File(out,"legacy-workdir-v60.zip")))) {
      fixtures.packLegacy(legacy,zip);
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
      long sid = fixtures.importFileProject(name);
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
        long saveStart = System.nanoTime();
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        manager.exportDataStream((int)plot.type,new DataOutputStream(exported),plot,fullName,(int)plot.azimuth,0);
        assertEquals(count,com.topodroid.store.TdrCodec.split(exported.toByteArray()).items.size());
        long saved = System.nanoTime();
        assertEquals(count,new TdrFileItemSource().read(name,plot.name).items.size());
        android.os.Bundle result = new android.os.Bundle();
        result.putString("stream",String.format(Locale.US,"PROJECT_TIMING %s items=%d bytes=%d load_ms=%.3f save_ms=%.3f\n",
            fullName,count,size,(loaded-start)/1e6,(saved-saveStart)/1e6));
        InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
      }
    }
    measureLargestRowFixture();
  }

  private void measureLargestRowFixture() throws Exception {
    fixtures.switchFolder("row-benchmark");
    fixtures.open();
    long sid = fixtures.importAsset("Demo");
    File directory = new File(TDPath.getSurveyDir("Demo"));
    assertTrue(QaFixtureRule.owns(directory));
    File project = new File(directory, "project.sqlite");
    PlotInfo plot = TopoDroidApp.mData.getPlotInfo(sid, "Demop");
    try (ProjectStore store = ProjectStore.open(project)) {
      com.topodroid.store.SketchCutover.run(store, new File(directory, "tdr"), "Demo", () -> {}, null);
    }
    long start = System.nanoTime();
    try (ProjectStore store = ProjectStore.open(project)) {
      long opened = System.nanoTime();
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN, "Demo-Demop");
      manager.loadSketchRows(store, plot.id, "Demo");
      long loaded = System.nanoTime();
      long revision = store.revision();
      StringBuilder samples = new StringBuilder();
      for (int i = 0; i < 5; i++) {
        long before = System.nanoTime();
        int count = manager.captureSketch().size();
        long elapsed = System.nanoTime() - before;
        assertEquals(417, count);
        if (i != 0) samples.append(',');
        samples.append(String.format(Locale.US, "%.3f", elapsed / 1e6));
      }
      manager.saveSketchRows(store);
      assertEquals(revision, store.revision());
      android.os.Bundle result = new android.os.Bundle();
      result.putString("stream", String.format(Locale.US,
          "PROJECT_ROW_TIMING Demo-Demop items=417 open_ms=%.3f load_ms=%.3f capture_ms=%s\n",
          (opened-start)/1e6, (loaded-opened)/1e6, samples));
      InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
      measureSnapshot(store,directory);
      measureDurability(store,manager,plot.id);
    }
    measureKitchenRows();
  }

  private void measureKitchenRows() throws Exception {
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid)) {
        if (!ProjectDrawings.hasDrawing(project.store,plot.id)) continue;
        int mode = com.topodroid.types.PlotType.isPlan(plot.type) ? DrawingSurface.DRAWING_PLAN :
            com.topodroid.types.PlotType.isProfile(plot.type) ? DrawingSurface.DRAWING_PROFILE : DrawingSurface.DRAWING_SECTION;
        long start = System.nanoTime();
        DrawingCommandManager manager = new DrawingCommandManager(mode,"Kitchen-"+plot.name);
        manager.loadSketchRows(project.store,plot.id,"Kitchen");
        long elapsed = System.nanoTime() - start;
        android.os.Bundle result = new android.os.Bundle();
        result.putString("stream",String.format(Locale.US,"PROJECT_ROW_LOAD Kitchen-%s load_ms=%.3f\n",plot.name,elapsed/1e6));
        InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
      }
    }
  }

  private static void measureDurability(ProjectStore store,DrawingCommandManager manager,long plot) throws Exception {
    java.util.List<DrawingLinePath> strokes = new ArrayList<>();
    java.util.List<Long> edits = new ArrayList<>();
    java.util.List<Long> durable = new ArrayList<>();
    com.topodroid.store.SketchSaveQueue.Session session = store.sketchSaves().open(plot,() -> {
      manager.saveSketchRows(store);
      long now = System.nanoTime();
      synchronized (strokes) {
        for (int i = durable.size(); i < strokes.size() && strokes.get(i).itemId() != 0; i++) durable.add(now);
      }
    });
    long start = System.nanoTime();
    do {
      DrawingLinePath stroke = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
      int y = strokes.size();
      stroke.addStartPoint(0,y); stroke.addPoint(20,y);
      synchronized (strokes) {
        strokes.add(stroke); edits.add(System.nanoTime());
        manager.addCommand(stroke); session.changed();
      }
      android.os.SystemClock.sleep(80);
    } while (System.nanoTime()-start < 10_000_000_000L);
    session.flush();
    assertEquals(strokes.size(),durable.size());
    long max = 0;
    StringBuilder delays = new StringBuilder();
    for (int i=0; i<edits.size(); i++) {
      long delay = durable.get(i)-edits.get(i);
      max = Math.max(max,delay);
      delays.append(i==0?"":",").append(delay/1_000_000);
    }
    android.os.Bundle result = new android.os.Bundle();
    result.putString("stream","SKETCH_DURABILITY strokes="+durable.size()+" max_ms="+max/1e6+" per_stroke_ms="+delays+"\\n");
    InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
    assertTrue("Worst pen-up to durable commit: "+max/1e6+" ms",max<1_000_000_000L);
    session.close();
  }

  private static void measureSnapshot(ProjectStore store,File directory) throws IOException {
    if (!QaFixtureRule.owns(directory)) throw new IOException("Expected isolated QA project");
    store.db().execSQL("CREATE TABLE benchmark_payload(data BLOB)");
    store.db().execSQL("INSERT INTO benchmark_payload VALUES(zeroblob(20971520))");
    File file = new File(directory,"timed-snapshot.sqlite");
    long start = System.nanoTime();
    store.snapshotTo(file);
    long elapsed = System.nanoTime()-start;
    try (SQLiteDatabase copy = ProjectStore.openReader(file);
         Cursor c=copy.rawQuery("SELECT length(data) FROM benchmark_payload",null)) {
      assertTrue(c.moveToFirst()); assertEquals(20*1024*1024,c.getLong(0));
    }
    android.os.Bundle result = new android.os.Bundle();
    result.putString("stream","SKETCH_SNAPSHOT bytes="+file.length()+" ms="+elapsed/1e6+"\\n");
    InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
  }

  @Test public void changingOnlyLocalIdsLeavesTheDumpIdentical() throws Exception {
    long first = fixtures.importAsset("Kitchen");
    String baseline = dumpTwice(first);
    fixtures.switchFolder("second");
    fixtures.open();
    TopoDroidApp.mData.setSurvey("Spacer",0);
    long second = fixtures.importAsset("Kitchen");
    assertNotEquals(first,second);
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(second)) {
      project.store.write(tx -> { rekeyKitchen(tx,second); return null; });
    }
    assertEquals(baseline,dumpTwice(second));
  }

  private static List<Long> ids(SQLiteDatabase db,String table,long sid) {
    List<Long> result = new ArrayList<>();
    try (Cursor row = db.rawQuery("SELECT id FROM " + table + "_live ORDER BY id",null)) {
      while (row.moveToNext()) result.add(row.getLong(0));
    }
    return result;
  }

  // This test owns the second Kitchen import, including its files. Each domain has a distinct offset.
  private static void rekeyKitchen(com.topodroid.store.Tx tx,long sid) throws IOException {
    SQLiteDatabase db = tx.db();
    db.execSQL("PRAGMA defer_foreign_keys=ON");
    List<String> tables = Arrays.asList("shot","plot","photo","audio","sensor","fixed","station");
    Map<String,List<Long>> before = new HashMap<>();
    for (String table : tables) before.put(table,ids(db,table,sid));
    Map<String,Integer> offsets = new HashMap<>();
    for (int i=0; i<tables.size(); i++) offsets.put(tables.get(i),(i+1)*100);
    List<PlotInfo> plots = TopoDroidApp.mData.selectAllPlots(sid);
    try (Cursor c = tx.db().rawQuery("SELECT id,plot_id,codec,scrap,data,link_photo_id,link_audio_id FROM sketch_item ORDER BY id",null)) {
      while (c.moveToNext()) {
        android.content.ContentValues values = new android.content.ContentValues();
        byte[] bytes = c.getBlob(4);
        com.topodroid.store.TdrCodec.Item item = new com.topodroid.store.TdrCodec.Item(c.getInt(2),c.getInt(3),bytes);
        if (item.mediaIdOffset >= 0) {
          assertEquals(0,item.mediaId());
          if (item.kind == 'Y') values.put("link_photo_id",c.getLong(5)+offsets.get("photo"));
          else values.put("link_audio_id",c.getLong(6)+offsets.get("audio"));
        }
        values.put("plot_id",c.getLong(1)+offsets.get("plot"));
        tx.update("sketch_item",c.getLong(0),values);
      }
    }
    tx.db().execSQL("UPDATE sketch_import SET plot_id=plot_id+?",new Object[]{offsets.get("plot")});
    for (String table : tables) {
      assertFalse(table,before.get(table).isEmpty());
      for (long id : before.get(table)) {
        try (Cursor row = db.rawQuery("SELECT * FROM "+table+" WHERE deleted=0 AND id=?",new String[]{Long.toString(id)})) {
          assertTrue(row.moveToFirst());
          android.content.ContentValues copy = new android.content.ContentValues();
          for (String col : row.getColumnNames()) {
            if (Arrays.asList("id","uuid","lamport","writer","vv","deleted","local_seq").contains(col)) continue;
            int ix = row.getColumnIndexOrThrow(col);
            switch (row.getType(ix)) {
              case Cursor.FIELD_TYPE_NULL: copy.putNull(col); break;
              case Cursor.FIELD_TYPE_INTEGER: copy.put(col,row.getLong(ix)); break;
              case Cursor.FIELD_TYPE_FLOAT: copy.put(col,row.getDouble(ix)); break;
              default: copy.put(col,row.getString(ix));
            }
          }
          tx.insertWithId(table,id+offsets.get(table),copy);
        }
        tx.remove(table,id);
      }
      List<Long> expected = new ArrayList<>();
      for (long id : before.get(table)) expected.add(id + offsets.get(table));
      assertEquals(table,expected,ids(db,table,sid));
    }
    offsetReferences(tx,"shot_original","shot_id",offsets.get("shot"));
    for (String table : Arrays.asList("photo","audio","sensor")) {
      offsetReferences(tx,table,"shot_id",offsets.get("shot"));
      offsetReferences(tx,table,"plot_id",offsets.get("plot"));
    }
    offsetReferences(tx,"stations","photoId",offsets.get("photo"));
    offsetReferences(tx,"stations","station_id",offsets.get("station"));
    offsetReferences(tx,"fixed","station_id",offsets.get("station"));
    offsetReferences(tx,"plot","origin_station",offsets.get("station"));
    offsetReferences(tx,"plot","view_station",offsets.get("station"));
    offsetReferences(tx,"plot","parent_plot",offsets.get("plot"));
    offsetReferences(tx,"plot_hidden_station","plot_id",offsets.get("plot"));
    offsetReferences(tx,"plot_hidden_station","station_id",offsets.get("station"));
    offsetReferences(tx,"sketch_item","link_plot_id",offsets.get("plot"));
    offsetReferences(tx,"sketch_item","link_station_id",offsets.get("station"));
    for (String table : Arrays.asList("photo","audio","sensor")) offsetReferences(tx,table,"station_id",offsets.get("station"));
    offsetReferences(tx,"shot","from_station",offsets.get("station"));
    offsetReferences(tx,"shot","to_station",offsets.get("station"));
    for (PlotInfo plot : plots) {
      if (com.topodroid.types.PlotType.isMultilegSection(plot.type,plot.view)) {
        tx.update("plot",plot.id+offsets.get("plot"),FixtureRows.values("start_value",rekeyLegs(plot.start,offsets.get("shot"))));
      }
    }
  }

  private static void offsetReferences(com.topodroid.store.Tx tx,String table,String column,long offset) {
    try (Cursor rows = tx.db().rawQuery("SELECT id,"+column+" FROM "+table+" WHERE deleted=0 AND "+column+">0",null)) {
      while (rows.moveToNext()) tx.update(table,rows.getLong(0),FixtureRows.values(column,rows.getLong(1)+offset));
    }
  }

  private static String rekeyLegs(String ids,int offset) {
    StringJoiner legs = new StringJoiner(" ");
    for (String id : ids.trim().split("\\s+")) legs.add(Long.toString(Long.parseLong(id) + offset));
    return legs.toString();
  }

  @Test public void fileBytesPrecisionAttachmentsAndShotOrderEachChangeTheDump() throws Exception {
    long sid = fixtures.importAsset("Kitchen");
    String baseline = ProjectDump.dump(sid);
    try (SQLiteDatabase db = ProjectDumpFixtures.writable()) {
      long photo = ids(db,"photo",sid).get(0);
      for (String file : new String[]{SurveyAssets.mediaPath(sid,"photo","asset_id",photo),ReferencePointHelper.getSurveyAssetPath("reference-grid.png")}) {
        try (RandomAccessFile rw = new RandomAccessFile(file,"rw")) {
          int value = rw.readUnsignedByte();
          rw.seek(0); rw.write(value ^ 1);
          assertNotEquals(file,baseline,ProjectDump.dump(sid));
          rw.seek(0); rw.write(value);
        }
        assertEquals(baseline,ProjectDump.dump(sid));
      }
      List<Long> shots = ids(db,"shot",sid);
      long a = shots.get(0), b = shots.get(1);
      String firstKey = TopoDroidApp.mData.selectShot(a,sid).mOrd;
      String secondKey = TopoDroidApp.mData.selectShot(b,sid).mOrd;
      try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
        FixtureRows.update(p.store,"shot",FixtureRows.values("distance",6.25+0.0000000001),a);
        assertNotEquals(baseline,ProjectDump.dump(sid));
        FixtureRows.update(p.store,"shot",FixtureRows.values("distance",6.25),a);
        assertEquals(baseline,ProjectDump.dump(sid));
        FixtureRows.update(p.store,"photo",FixtureRows.values("shot_id",b),photo);
        assertNotEquals(baseline,ProjectDump.dump(sid));
        FixtureRows.update(p.store,"photo",FixtureRows.values("shot_id",a),photo);
        assertEquals(baseline,ProjectDump.dump(sid));
        FixtureRows.update(p.store,"shot",FixtureRows.values("ord",secondKey),a);
        FixtureRows.update(p.store,"shot",FixtureRows.values("ord",firstKey),b);
        assertNotEquals(baseline,ProjectDump.dump(sid));
        FixtureRows.update(p.store,"shot",FixtureRows.values("ord",firstKey),a);
        FixtureRows.update(p.store,"shot",FixtureRows.values("ord",secondKey),b);
        assertEquals(baseline,ProjectDump.dump(sid));
      }
    }
  }
}
