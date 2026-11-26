package com.topodroid.TDX;

import android.database.Cursor;
import android.net.Uri;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.types.LegType;
import com.topodroid.util.TDStatus;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import java.util.zip.ZipFile;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.EXCHANGE})
public class ShotOrderInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private DataHelper data() { return TopoDroidApp.mData; }

  private long insert(long sid, Long anchor, int distance) {
    if (anchor == null) return data().insertManualShot(sid,-1,0,0,distance,90,0,0,1,0,0,0,1);
    return data().insertManualShotAt(sid,anchor,0,0,distance,90,0,0,1,0,0,0,1);
  }

  @Test public void randomAppendsAndInsertsMatchTheListAfterEveryOperation() {
    long sid = data().setSurvey("Insertion",0);
    List<Long> expected = new ArrayList<>();
    Random random = new Random(90415);
    for (int i = 0; i < 250; ++i) {
      int at = random.nextBoolean() ? expected.size() : random.nextInt(expected.size()+1);
      Long anchor = at == expected.size() ? null : expected.get(at);
      long id = insert(sid, anchor, i+1);
      assertTrue(id > 0 && !expected.contains(id));
      expected.add(at,id);
      List<DBlock> actual = data().selectAllShots(sid, TDStatus.NORMAL);
      assertEquals(expected.size(), actual.size());
      for (int j=0; j<actual.size(); ++j) {
        assertEquals(expected.get(j).longValue(), actual.get(j).mId);
        if (j>0) assertTrue(actual.get(j-1).mOrd.compareTo(actual.get(j).mOrd)<0);
      }
    }
  }

  @Test public void tiedShotsKeepUuidOrderInTheBufferAndWhenInsertingInsideTheTie() {
    long sid = data().setSurvey("TiedOrder",0);
    long[] existing = {insert(sid,null,1),insert(sid,null,2),insert(sid,null,3)};
    try (ProjectRegistry.Connection p = data().db(sid)) {
      FixtureRows.update(p.store,"shot",FixtureRows.values("ord",com.topodroid.store.OrderKey.first()),existing);
      List<DBlock> ordered = data().selectAllShots(sid,TDStatus.NORMAL);
      assertEquals(3,ordered.size());
      assertTrue(ordered.get(0).mOrderUuid.compareTo(ordered.get(1).mOrderUuid)<0);
      assertTrue(ordered.get(1).mOrderUuid.compareTo(ordered.get(2).mOrderUuid)<0);
      DBlockBuffer buffer = new DBlockBuffer();
      for (int i=2;i>=0;i--) buffer.add(ordered.get(i));
      buffer.sort();
      assertEquals(ordered,buffer.getBuffer());
      long previous = scalar(p.database,"SELECT value FROM meta WHERE key='lamport'");
      long added = insert(sid,ordered.get(1).mId,4);
      assertEquals(previous+1,scalar(p.database,"SELECT value FROM meta WHERE key='lamport'"));
      List<Long> observed = new ArrayList<>();
      for (DBlock row : data().selectAllShots(sid,TDStatus.NORMAL)) observed.add(row.mId);
      assertEquals(Arrays.asList(ordered.get(0).mId,added,ordered.get(1).mId,ordered.get(2).mId),observed);
    }
  }

  private static long scalar(SQLiteDatabase db, String sql) {
    try (Cursor row = db.rawQuery(sql,null)) {
      assertTrue(sql,row.moveToFirst());
      return row.getLong(0);
    }
  }

  @Test public void failedLrudGroupOrMeasurementEditLeavesNoPartialReadings() {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.app.setSurveyFromName("AtomicReadings",0,false,true);
    try (ProjectRegistry.Connection p = data().db(sid)) {
      p.database.execSQL("CREATE TRIGGER refuse_down AFTER INSERT ON shot WHEN NEW.clino=-90 BEGIN SELECT RAISE(ABORT,'down'); END");
      assertThrows(com.topodroid.store.StoreException.class,() -> fixtures.app.insertLRUDatStation(-1,"A",0,0,"1","2","3","4"));
      assertEquals(0,scalar(p.database,"SELECT count(*) FROM shot"));
      p.database.execSQL("DROP TRIGGER refuse_down");
      long id = data().insertDistoXShot(sid,-1,2.5,90,0,0,1,0,"",0);
      DBlock shot = data().selectShot(id,sid);
      p.database.execSQL("CREATE TRIGGER reject_edit BEFORE UPDATE OF distance ON shot BEGIN SELECT RAISE(ABORT,'edit'); END");
      assertThrows(com.topodroid.store.StoreException.class,() -> data().editShotMeasurement(sid,shot,5,0,0,false));
      assertFalse(shot.isTampered());
      assertFalse(data().selectShot(id,sid).isTampered());
      assertEquals(0,scalar(p.database,"SELECT count(*) FROM shot_original"));
      p.database.execSQL("DROP TRIGGER reject_edit");
      data().editShotMeasurement(sid,shot,5,0,0,false);
      assertTrue(data().selectShot(id,sid).isTampered());
      assertEquals(1,scalar(p.database,"SELECT count(*) FROM shot_original WHERE distance=2.5"));
    }
  }

  @Test public void deviceAllocationSurvivesDeletedHighestIdAndKeepsBothSensorChannels() {
    long sid = data().setSurvey("Readings",0);
    long first = insert(sid,null,1);
    try (ProjectRegistry.Connection p = data().db(sid)) {
      p.store.write(tx -> { tx.remove("shot",first); return null; });
      long head = data().insertCavwayShot(sid,-1,5,20,10,3,74,56,12,1,0,LegType.SCAN,0,"","",
          1,2,3,4,5,6,-1,123,true);
      assertTrue(head > first);
      assertEquals(head,scalar(p.database,"SELECT idx FROM shot WHERE magnetic=74 AND acceleration=56 AND type=-1 AND time=123"));
      data().insertBricShot(sid,7,40,1,0,0.5,1.25,50,1,0,0,"","",81,124);
      assertEquals(81,scalar(p.database,"SELECT idx FROM shot WHERE acceleration=0.5 AND magnetic=1.25 AND time=124"));
    }
  }

  @Test public void transferStartsAtListPositionAndRetriesTheSameReadings() {
    long source = data().setSurvey("TransferSource",0);
    long target = data().setSurvey("TransferTarget",0);
    long keep = insert(source,null,1);
    long tail = insert(source,null,3);
    long boundary = insert(source,tail,2);
    long existing = insert(target,null,7);
    long removed = insert(target,null,8);
    try (ProjectRegistry.Connection p = data().db(target)) {
      p.store.write(tx -> { tx.remove("shot",removed); return null; });
      FixtureRows.insert(p.store,"shot_original","shot_id,distance",existing,5);
    }
    try (ProjectRegistry.Connection p = data().db(source)) {
      FixtureRows.update(p.store,"shot",FixtureRows.values("leg,idx",LegType.SCAN,keep),keep,tail,boundary);
      FixtureRows.insert(p.store,"shot_original","shot_id,distance",tail,3.125);
      FixtureRows.insert(p.store,"shot_original","shot_id,distance",tail,3.5);
      p.database.execSQL("CREATE TRIGGER stop_transfer BEFORE UPDATE OF deleted ON shot WHEN NEW.deleted=1 BEGIN SELECT RAISE(ABORT,'retry'); END");
      assertFalse(data().moveShotsBetweenSurveys(source,boundary,target));
      p.database.execSQL("DROP TRIGGER stop_transfer");
    }
    long addedLater = insert(source,null,9);
    insert(target,null,8);
    assertTrue(data().moveShotsBetweenSurveys(source,boundary,target));
    List<DBlock> sourceRows = data().selectAllShots(source,TDStatus.NORMAL);
    assertEquals(2,sourceRows.size());
    assertEquals(keep,sourceRows.get(0).mId);
    assertEquals(addedLater,sourceRows.get(1).mId);
    List<DBlock> targetRows = data().selectAllShots(target,TDStatus.NORMAL);
    assertEquals(4,targetRows.size());
    int[] distances = {7,2,3,8};
    for (int i=0; i<distances.length; ++i) assertEquals(distances[i],targetRows.get(i).mLength,0);
    try (ProjectRegistry.Connection p = data().db(target)) {
      assertTrue(targetRows.get(1).mId > removed);
      assertEquals(2,scalar(p.database,"SELECT count(*) FROM shot_original WHERE shot_id="+targetRows.get(2).mId));
      assertEquals(2,scalar(p.database,"SELECT count(*) FROM shot WHERE leg=6 AND idx="+targetRows.get(1).mId));
      assertEquals(targetRows.get(2).mId,scalar(p.database,"SELECT shot_id FROM shot_original WHERE distance=3.125"));
    }
  }

  @Test public void transferRejectsAnAlteredDestinationOriginalBeforeRemovingTheSource() {
    long source = data().setSurvey("OriginalSource",0), target = data().setSurvey("OriginalTarget",0);
    long shot = insert(source,null,2);
    try (ProjectRegistry.Connection from = data().db(source); ProjectRegistry.Connection to = data().db(target)) {
      FixtureRows.insert(from.store,"shot_original","shot_id,distance",shot,1.25);
      to.database.execSQL("CREATE TRIGGER alter_original AFTER INSERT ON shot_original "
          + "BEGIN UPDATE shot_original SET distance=4 WHERE id=NEW.id; END");
      assertFalse(data().moveShotsBetweenSurveys(source,shot,target));
      assertEquals(1,scalar(from.database,"SELECT count(*) FROM shot_original WHERE distance=1.25"));
      assertEquals(1,scalar(from.database,"SELECT count(*) FROM shot"));
      assertEquals(0,scalar(to.database,"SELECT count(*) FROM shot_original"));
      assertEquals(0,scalar(to.database,"SELECT count(*) FROM shot"));
      to.database.execSQL("DROP TRIGGER alter_original");
      assertTrue(data().moveShotsBetweenSurveys(source,shot,target));
      assertEquals(1,scalar(to.database,"SELECT count(*) FROM shot_original WHERE distance=1.25"));
    }
  }

  @Test public void unrecognizedTransferReceiptLeavesBothProjectsIntact() {
    long source = data().setSurvey("ReceiptSource",0), target = data().setSurvey("ReceiptTarget",0);
    long boundary = insert(source,null,7), installed = insert(target,null,9);
    try (ProjectRegistry.Connection from = data().db(source);
         ProjectRegistry.Connection to = data().db(target);
         Cursor uuid = from.database.rawQuery("SELECT hex(value) FROM meta WHERE key='project_uuid'",null)) {
      assertTrue(uuid.moveToFirst());
      String receipt = "pending_transfer:" + uuid.getString(0) + ":" + boundary + ":false";
      to.database.execSQL("INSERT INTO meta(key,value) VALUES(?,?)",new Object[]{receipt,"{}"});
      assertFalse(data().moveShotsBetweenSurveys(source,boundary,target));
      assertEquals(7,data().selectShot(boundary,source).mLength,0);
      assertEquals(9,data().selectShot(installed,target).mLength,0);
      assertEquals(1,scalar(to.database,"SELECT count(*) FROM shot"));
    }
  }

  @Test public void stationAssignmentUsesInstrumentArrivalOrderWithExplicitIds() {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    int policy = StationPolicy.savedPolicy(), minimum = com.topodroid.prefs.TDSetting.mMinNrLegShots;
    String current = StationName.mCurrentStationName;
    String initial = DistoXStationName.mInitialStation, second = DistoXStationName.mSecondStation;
    try {
      StationPolicy.setPolicy(1);
      com.topodroid.prefs.TDSetting.mMinNrLegShots = 3;
      List<String> expected = null;
      for (boolean reversed : new boolean[]{false,true}) {
        long sid = fixtures.app.setSurveyFromName(reversed ? "InstrumentReverse" : "InstrumentForward",0,false,true);
        assertTrue(sid > 0);
        for (int i=0; i<6; ++i) {
          long id = reversed ? 20-i : i+1;
          assertEquals(id,data().insertDistoXShot(sid,id,i<3 ? 5 : 11,i<3 ? 90 : 20,0,0,1,0,"",0));
        }
        List<DBlock> downloaded = data().selectAllShots(sid,TDStatus.NORMAL);
        if (!reversed) {
          try (ProjectRegistry.Connection p = data().db(sid)) {
            p.database.execSQL("CREATE TRIGGER reject_last_station BEFORE UPDATE OF from_station ON shot WHEN NEW.id=4 "
                + "BEGIN SELECT RAISE(ABORT,'last station'); END");
            assertThrows(com.topodroid.store.StoreException.class,() ->
                fixtures.app.assignStationsAll(data().selectAllShots(sid,TDStatus.NORMAL)));
            assertEquals(0,scalar(p.database,"SELECT count(*) FROM shot_live WHERE fStation!='' OR tStation!=''"));
            p.database.execSQL("DROP TRIGGER reject_last_station");
            StationName.mCurrentStationName = current;
          }
        }
        assertTrue(fixtures.app.assignStationsAll(downloaded));
        List<String> assigned = new ArrayList<>();
        int heads = 0, repeats = 0;
        for (DBlock shot : downloaded) {
          // The naming pass classifies secondary legs in memory. It writes station names to the database.
          DBlock stored = data().selectShot(shot.mId,sid);
          assertEquals(shot.mFrom,stored.mFrom);
          assertEquals(shot.mTo,stored.mTo);
          if (shot.isLeg()) ++heads;
          if (shot.isSecLeg()) ++repeats;
          assigned.add(shot.mFrom + "/" + shot.mTo + "/" + shot.getLegType());
        }
        assertEquals(assigned.toString(),2,heads);
        assertEquals(4,repeats);
        if (reversed) assertEquals(expected,assigned); else expected=assigned;
      }
    } finally {
      StationPolicy.setPolicy(policy);
      com.topodroid.prefs.TDSetting.mMinNrLegShots = minimum;
      StationName.mCurrentStationName = current;
      DistoXStationName.mInitialStation = initial;
      DistoXStationName.mSecondStation = second;
    }
  }

  @Test public void insertingBeforeScanTouchesOnlyScanMembersOnDeleteRenameAndRestore() {
    long sid = data().setSurvey("ScanGroup",0);
    long head = insert(sid,null,4), member = insert(sid,null,5);
    long other = insert(sid,member,6);
    try (ProjectRegistry.Connection p = data().db(sid)) {
      FixtureRows.update(p.store,"shot",FixtureRows.values("leg,idx",LegType.SCAN,head),head,member);
      FixtureRows.update(p.store,"shot",FixtureRows.values("idx",head),other);
      data().updateScanSetName(member,sid,"","A",LegType.SCAN,LegType.HSCAN);
      assertTrue(data().updateScanSetStatus(member,sid,TDStatus.DELETED));
      assertEquals(2, scalar(p.database,"SELECT count(*) FROM shot_live WHERE fStation='A' AND leg=8 AND status=1"));
      assertEquals(1, scalar(p.database,"SELECT count(*) FROM shot WHERE id="+other+" AND status=0 AND leg=0"));
      data().undeleteShot(member,sid);
      assertEquals(3, scalar(p.database,"SELECT count(*) FROM shot WHERE status=0"));
    }
  }

  @Test public void zipTranslatesScanHeadsAndPreservesDeviceIndexes() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.activate("ScanArchive");
    long head = insert(sid,null,2), member = insert(sid,null,3);
    long otherDevice = insert(sid,head,1);
    try (ProjectRegistry.Connection p = data().db(sid)) {
      FixtureRows.update(p.store,"shot",FixtureRows.values("leg,idx",LegType.SCAN,head),head,member);
      FixtureRows.update(p.store,"shot",FixtureRows.values("idx",head),otherDevice);
    }
    File zip = new File(QaFixtureRule.root(),"scan.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,Uri.fromFile(zip)));
    fixtures.switchFolder("scan-roundtrip");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long imported = fixtures.activate("ScanArchive");
    List<DBlock> rows = data().selectAllShots(imported,TDStatus.NORMAL);
    assertEquals(3,rows.size());
    assertEquals(head,rows.get(0).mIndex);
    assertNotEquals(head,rows.get(1).mId);
    assertEquals(rows.get(1).mId,rows.get(1).mIndex);
    assertEquals(rows.get(1).mId,rows.get(2).mIndex);
  }

  @Test public void midListInsertKeepsOriginalsMediaAndSectionLegsThroughZip() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DBlock head = data().selectAllShots(sid,0).get(0);
    List<Long> existing = new ArrayList<>();
    try (ProjectRegistry.Connection p = data().db(sid);
         Cursor rows = p.database.rawQuery("SELECT id FROM shot ORDER BY ord,uuid",null)) {
      while (rows.moveToNext()) existing.add(rows.getLong(0));
    }
    File recording = new File(SurveyAssets.mediaPath(sid,"audio","asset_id",11));
    File capture = new File(QaFixtureRule.root(),"shot.wav");
    try (InputStream in = new FileInputStream(recording); OutputStream out = new FileOutputStream(capture)) {
      ProjectDumpFixtures.copy(in,out);
    }
    assertNotNull(SurveyAssets.saveAudio(sid,19,head.mId,MediaInfo.TYPE_SHOT,capture));
    insert(sid,head.mId,3);
    insert(sid,head.mId,4);
    try (ProjectRegistry.Connection p = data().db(sid)) {
      for (long id : existing) assertNotNull(data().selectShot(id,sid));
      assertTrue(scalar(p.database,"SELECT count(*) FROM shot_original WHERE shot_id="+head.mId)>0);
      for (String table : Arrays.asList("photo","audio","sensor")) {
        assertTrue(table, scalar(p.database,"SELECT count(*) FROM "+table+" WHERE shot_id="+head.mId
            +" AND reftype=1")>0);
      }
    }
    PlotInfo section = data().getPlotInfo(sid,"xx1");
    try (ProjectRegistry.Connection p = data().db(sid)) {
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_SECTION,"xx1");
      manager.loadSketchRows(p.store,section.id,"Kitchen");
      DrawingLinePath wall = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
      wall.addStartPoint(0,0); wall.addPoint(20,10);
      manager.addCommand(wall);
      manager.saveSketchRows(p.store);
    }
    String expected = ProjectDump.dump(sid);
    String oldDefinition = data().getPlotInfo(sid,"xx1").start;
    File zip = new File(QaFixtureRule.root(),"mid-list.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,Uri.fromFile(zip)));
    assertEquals(oldDefinition,data().getPlotInfo(sid,"xx1").start);
    List<RawDBlock> raw = data().selectAllShotsRawData(sid);
    try (ZipFile archive = new ZipFile(zip);
         BufferedReader sql = new BufferedReader(new InputStreamReader(archive.getInputStream(archive.getEntry("survey.sql")),"UTF-8"))) {
      Map<Long,Integer> positions = new HashMap<>();
      for (int i=0; i<raw.size(); ++i) positions.put(raw.get(i).mId,i+1);
      List<String> legs = new ArrayList<>();
      for (String id : oldDefinition.split(" ")) legs.add(Integer.toString(positions.get(Long.parseLong(id))));
      String expectedDefinition = android.text.TextUtils.join(" ",legs);
      try (InputStream in = archive.getInputStream(archive.getEntry("Kitchen-xx1.tdr"))) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ProjectDumpFixtures.copy(in,bytes);
        com.topodroid.store.TdrCodec.Drawing drawing = com.topodroid.store.TdrCodec.split(bytes.toByteArray());
        try (DataInputStream header = new DataInputStream(new ByteArrayInputStream(drawing.plotInfo))) {
          assertEquals('D',header.readUnsignedByte());
          for (int i=0; i<5; ++i) header.readFloat();
          assertEquals(expectedDefinition,header.readUTF());
        }
      }
      int count = 0;
      String line;
      while ((line = sql.readLine()) != null) if (line.startsWith("INSERT into shots ")) {
        String[] cols = line.substring(line.indexOf('(')+1).split(",",6);
        assertEquals(++count,Long.parseLong(cols[1].trim()));
        assertEquals(raw.get(count-1).mLength,Double.parseDouble(cols[4].trim()),.00051);
      }
      assertEquals(raw.size(),count);
    }
    fixtures.switchFolder("order-roundtrip");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long imported = fixtures.activate("Kitchen");
    assertNotEquals(oldDefinition,data().getPlotInfo(imported,"xx1").start);
    assertEquals(expected,ProjectDump.dump(imported));
  }

  @Test public void beddingSourcesInExportedDrawingAndReimportPointToOriginalMeasurements() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DBlock splay = null;
    for (DBlock shot : data().selectAllShots(sid,0)) if (shot.isSplay()) { splay=shot; break; }
    assertNotNull(splay);
    long original = splay.mId;
    insert(sid,original,19);
    int archiveId = 0;
    for (RawDBlock shot : data().selectAllShotsRawData(sid)) {
      ++archiveId;
      if (shot.mId == original) break;
    }
    assertNotEquals(original,archiveId);
    JSONObject payload = new JSONObject().put("mode","FITTED")
        .put("shotIds",new JSONArray().put(original))
        .put("sourceLengthsMeters",new JSONArray().put(splay.mLength))
        .put("station",splay.mFrom).put("futureField","retain me");
    JSONObject envelope = new JSONObject().put("envelope",1).put("stateVersion",1)
        .put("behavior","bedding-attitude").put("data",payload);
    String encoded = android.util.Base64.encodeToString(envelope.toString().getBytes("UTF-8"),
        android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
    String options = SketchPrivateOptions.storeOption("-test retained",SketchPrivateOptions.OPTION_SPECIAL,encoded);
    int codec = com.topodroid.util.TDVersion.compatCode();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (DataOutputStream out = new DataOutputStream(bytes)) {
      out.writeByte('P'); out.writeFloat(33); out.writeFloat(44); out.writeUTF("bedding-attitude");
      out.writeUTF(""); out.writeFloat(0); out.writeInt(0); out.writeInt(0); out.writeInt(0);
      out.writeUTF(""); out.writeUTF(options);
    }
    long plot = data().getPlotId(sid,"mainp");
    try (ProjectRegistry.Connection p = data().db(sid)) {
      p.store.write(tx -> {
        android.content.ContentValues row = new android.content.ContentValues();
        row.put("ord",com.topodroid.store.OrderKey.first()); row.put("plot_id",plot);
        row.put("scrap",0); row.put("kind",(int)'P'); row.put("symbol","bedding-attitude");
        row.put("codec",codec); row.put("data",bytes.toByteArray());
        tx.insert("sketch_item",row); return null;
      });
    }
    File zip = new File(QaFixtureRule.root(),"bedding.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,Uri.fromFile(zip)));
    assertArrayEquals(bytes.toByteArray(),beddingRecord(sid));
    fixtures.switchFolder("bedding-roundtrip");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false)>=0);
    long imported = fixtures.activate("Kitchen");
    try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(beddingRecord(imported)))) {
      assertEquals('P',in.readUnsignedByte()); in.readLong(); in.readUTF(); in.readUTF();
      in.readFloat(); in.readInt(); in.readInt(); in.readInt(); in.readUTF();
      SpecialPointEnvelope.Decoded restored = SpecialPointEnvelope.fromOptions(in.readUTF());
      assertEquals(archiveId,restored.payload.getJSONArray("shotIds").getLong(0));
      assertEquals(splay.mLength,data().selectShot(archiveId,imported).mLength,0);
      assertEquals("retain me",restored.payload.getString("futureField"));
      assertEquals(splay.mLength,restored.payload.getJSONArray("sourceLengthsMeters").getDouble(0),0);
    }
  }

  private byte[] beddingRecord(long sid) {
    try (ProjectRegistry.Connection p = data().db(sid);
         Cursor row = p.database.rawQuery("SELECT data FROM sketch_item WHERE symbol='bedding-attitude' AND deleted=0",null)) {
      assertTrue(row.moveToFirst());
      return row.getBlob(0);
    }
  }
}
