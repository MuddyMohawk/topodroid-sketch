package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class SurveyTransferInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static long scalar(SQLiteDatabase db,String sql) {
    try (Cursor c=db.rawQuery(sql,null)) { assertTrue(c.moveToFirst()); return c.getLong(0); }
  }

  @Test public void fixedEditsRollBackAndBothCoordinateReadersAgree() {
    DataHelper data = TopoDroidApp.mData;
    long sid = data.setSurvey("Coordinates",0);
    long id = data.insertFixed(sid,-1,"A",-83.123456789,36.543219876,320,310,"before",0,2,1.25,2.5);
    File file = ProjectRegistry.file(ProjectRegistry.workFolder(),"Coordinates");
    try (ProjectStore project = ProjectStore.open(file)) {
      SQLiteDatabase db = project.db();
      FixtureRows.update(project,"fixed",FixtureRows.values("cs_name,cs_longitude,cs_latitude,cs_altitude,m_to_units,m_to_vunits","grid",234,567,600,2,3),id);
      FixedInfo summary = data.selectSurveyFixed("Coordinates",0);
      assertEquals(summary.lng,FixedDialog.editedAngle(FixedInfo.double2degree(summary.lng),summary.lng,com.topodroid.util.TDUtil.DEGREE),0);
      assertEquals(summary.lat,FixedDialog.editedAngle(FixedInfo.double2ddmmss(summary.lat),summary.lat,com.topodroid.util.TDUtil.DDMMSS),0);
      assertEquals(42.375,FixedDialog.editedHeight("42",42.375),0);
      assertEquals(45.5,FixedDialog.editedHeight("45.5",42.375),0);
      assertEquals(-83.123456789,summary.lng,0);
      assertEquals(36.543219876,summary.lat,0);
      assertEquals(234,summary.cs_lng,0);
      assertEquals(567,summary.cs_lat,0);
      try (com.topodroid.c3db.DataHelper viewer = new com.topodroid.c3db.DataHelper(file)) {
        com.topodroid.c3db.SurveyFixed point = viewer.getSurveyFixeds(sid).get(0);
        assertEquals(summary.lng,point.mLongitude,0);
        assertEquals(summary.lat,point.mLatitude,0);
        assertEquals(summary.cs_lng,point.mCsLongitude,0);
        assertEquals(summary.cs_lat,point.mCsLatitude,0);
        assertEquals(320,point.mEllipAlt,0);
        assertEquals(310,point.mGeoidAlt,0);
        assertEquals(600,point.mCsGeoidAlt,0);
        assertEquals(2,point.mToUnits,0);
        assertEquals(3,point.mToVUnits,0);
      }
      db.execSQL("CREATE TRIGGER reject_decl BEFORE UPDATE OF declination ON survey BEGIN SELECT RAISE(ABORT,'forced'); END");
      long revision = scalar(db,"SELECT value FROM meta WHERE key='revision'");
      assertThrows(com.topodroid.store.StoreException.class,() -> data.saveFixedEdit(sid,id,"B","after",true,1,2,3,4,5f));
      assertEquals(revision,scalar(db,"SELECT value FROM meta WHERE key='revision'"));
      assertEquals(1,scalar(db,"SELECT count(*) FROM fixed_live WHERE station='A' AND comment='before' AND longitude=-83.123456789"));
      db.execSQL("DROP TRIGGER reject_decl");
      data.saveFixedEdit(sid,id,"B","after",false,0,0,0,0,5f);
      assertEquals(1,scalar(db,"SELECT count(*) FROM fixed_live WHERE station='B' AND comment='after' AND longitude=-83.123456789"));
      assertEquals(5,scalar(db,"SELECT declination FROM survey"));
      data.updateFixedStatus(id,sid,1);
      db.execSQL("CREATE TRIGGER reject_fixed BEFORE INSERT ON fixed BEGIN SELECT RAISE(ABORT,'forced'); END");
      assertThrows(com.topodroid.store.StoreException.class,() -> data.insertFixed(sid,-1,"B",1,2,3,4,"replacement",0,2,0,0));
      assertEquals(id,scalar(db,"SELECT id FROM fixed_live WHERE station='B' AND status=1"));
      db.execSQL("DROP TRIGGER reject_fixed");
      assertTrue(data.insertFixed(sid,-1,"B",1,2,3,4,"replacement",0,2,0,0)>id);
      assertEquals(1,scalar(db,"SELECT count(*) FROM fixed_live"));
    }
  }

  @Test public void prefixAndConflictingRenamePreserveStationAttributesAndTheirPhotoLinks() {
    DataHelper data = TopoDroidApp.mData;
    long sid = data.setSurvey("Prefix",0);
    data.updateStationGeocode(sid,"A","pending");
    assertNull(data.getStation(sid,"A",null));
    assertTrue(data.insertStation(sid,"A","first",1,"A",""));
    assertTrue(data.insertStation(sid,"PA","second",2,"PA",""));
    data.updateStationPhoto(sid,"A",7);
    assertTrue(data.insertStation(sid,"A","updated",1,"A","mark"));
    try (ProjectStore project = ProjectStore.open(ProjectRegistry.file(ProjectRegistry.workFolder(),"Prefix"))) {
      SQLiteDatabase db = project.db();
      FixtureRows.insert(project,"shot","id,fStation,tStation,distance,bearing,clino,ord",42,"A","PA",1,2,3,"A");
      data.insertFixed(sid,-1,"A",1,2,3,4,"point",0,2,0,0);
      data.prefixSurveyStations(sid,"P");
      assertEquals(1,scalar(db,"SELECT count(*) FROM stations_live WHERE name='PA' AND photoId=7 AND comment='updated' AND code='mark'"));
      assertEquals(1,scalar(db,"SELECT count(*) FROM stations_live WHERE name='PPA' AND comment='second'"));
      assertThrows(com.topodroid.store.StoreException.class,() ->
          data.remapStationNames(sid,java.util.Collections.singletonList(new StationMap("PA","PPA"))));
      assertEquals(1,scalar(db,"SELECT count(*) FROM shot_live WHERE fStation='PA' AND tStation='PPA'"));
      assertEquals(1,scalar(db,"SELECT count(*) FROM fixed_live WHERE station='PA'"));
      assertEquals(2,scalar(db,"SELECT count(*) FROM stations_live"));
      data.remapStationNames(sid,java.util.Collections.singletonList(new StationMap("PA","Q")));
      assertEquals(1,scalar(db,"SELECT count(*) FROM stations_live WHERE name='Q' AND photoId=7 AND flag=1"));
      assertEquals(1,scalar(db,"SELECT count(*) FROM fixed_live WHERE station='Q'"));
    }
  }

  @Test public void moveRetriedAfterSourceFailureKeepsOneVerifiedCopy() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long a=data.setSurvey("Source",0), b=data.setSurvey("Target",0);
    File root=ProjectRegistry.workFolder();
    try (ProjectStore source=ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target=ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      SQLiteDatabase from=source.db(), to=target.db();
      FixtureRows.insert(source,"shot","id,distance,bearing,clino,ord",14,12.3456789012,2,3,"A");
      FixtureRows.insert(source,"shot_original","shot_id,distance",14,9.8765432109);
      from.execSQL("CREATE TRIGGER refuse_remove BEFORE UPDATE OF deleted ON shot WHEN NEW.deleted=1 BEGIN SELECT RAISE(ABORT,'injected source failure'); END");
      assertFalse(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(1,scalar(from,"SELECT count(*) FROM shot_live"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shot WHERE distance=12.3456789012"));
      from.execSQL("DROP TRIGGER refuse_remove");
      assertTrue(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(0,scalar(from,"SELECT count(*) FROM shot_live"));
      assertEquals(0,scalar(from,"SELECT count(*) FROM shot_original_live"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shot_live"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shot_original JOIN shot ON shot.id=shot_original.shot_id WHERE shot_original.distance=9.8765432109"));
      assertEquals(0,scalar(to,"SELECT count(*) FROM meta WHERE key LIKE 'pending_transfer:%'"));
    }
  }

  @Test public void splitRetriesDrawingRowsAndLeavesLegacyFilesInPlace() throws Exception {
    DataHelper data = TopoDroidApp.mData;
    long oldSid = data.setSurvey("Source",0), newSid = data.setSurvey("Target",0);
    File root = ProjectRegistry.workFolder();
    byte[] drawing = SketchManagementFixtures.drawing("Source-mainp",(int)com.topodroid.types.PlotType.PLOT_PLAN,"Source-mainp",0,0,"B");
    File frozen = SketchManagementService.drawingFile("Source","mainp");
    ProjectDumpFixtures.write(frozen,drawing);
    long plot = data.insertPlot(oldSid,7,"mainp",com.topodroid.types.PlotType.PLOT_PLAN,0,"B","",0,0,1,0,0,"","",0);
    long section = data.insertPlot(oldSid,-1,"xs-B",com.topodroid.types.PlotType.PLOT_X_SECTION,0,"B","",0,0,1,0,0,"mainp","",0);
    SectionReferenceSelection choices = new SectionReferenceSelection();
    choices.setStation("B",true);
    choices.setSplays("B",false);
    choices.showOutOfPlane=false;
    assertTrue(SectionReferenceRepository.save(data,oldSid,section,choices));
    String sourceKey=SectionReferenceRepository.key(oldSid,section);
    String targetKey=SectionReferenceRepository.key(newSid,section);
    String saved=data.getValue(sourceKey);
    try (ProjectStore source = ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target = ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      com.topodroid.store.SketchImport.importPlot(source,plot,frozen);
      FixtureRows.insert(source,"shot","id,fStation,tStation,distance,bearing,clino,ord",40,"A","B",1,2,3,"A");
      FixtureRows.insert(source,"stations","name,comment,flag","B","saved",3);
      FixtureRows.insert(source,"fixed","id,station,longitude,latitude,altitude,altimetric,status",71,"B",-83.123456789,36.543219876,100,105,0);
      source.db().execSQL("CREATE TRIGGER fail_split BEFORE UPDATE OF deleted ON shot WHEN NEW.deleted=1 BEGIN SELECT RAISE(ABORT,'injected failure'); END");
      assertFalse(SurveyTransfer.move(source,target,oldSid,newSid,40,true));
      String live = "SELECT count(*) FROM sketch_item WHERE deleted=0";
      long count = scalar(source.db(),live);
      assertTrue(count>0);
      assertEquals(count,scalar(target.db(),live));
      source.db().execSQL("DROP TRIGGER fail_split");
      assertEquals(saved,data.getValue(targetKey));
      data.setValue(targetKey,"changed");
      assertFalse(SurveyTransfer.move(source,target,oldSid,newSid,40,true));
      assertNotNull(data.getPlotInfo(oldSid,section));
      assertEquals(saved,data.getValue(sourceKey));
      assertEquals(count,scalar(source.db(),live));
      data.setValue(targetKey,saved);
      assertTrue(SurveyTransfer.move(source,target,oldSid,newSid,40,true));
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM stations_live"));
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM fixed_live"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM stations_live WHERE name='B' AND comment='saved' AND flag=3"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM fixed WHERE id=71 AND longitude=-83.123456789 AND latitude=36.543219876"));
      assertEquals(0,scalar(source.db(),live));
      assertEquals(count,scalar(target.db(),live));
      assertEquals(count,scalar(source.db(),"SELECT count(*) FROM sketch_item s JOIN plot p ON s.plot_id=p.id WHERE s.deleted=1 AND p.deleted=1"));
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM plot_live"));
      assertNull(data.getPlotInfo(oldSid,plot));
      assertNull(data.getValue(sourceKey));
      assertEquals(saved,data.getValue(targetKey));
      assertNotNull(data.getPlotInfo(newSid,plot));
      assertArrayEquals(drawing,LegacySketchJournalFixture.read(frozen));
      assertFalse(SketchManagementService.drawingFile("Target","mainp").exists());
    }
  }

  @Test public void splitMapsDrawingMarkersIntoTheDestinationProject() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long oldSid=data.setSurvey("Source",0), newSid=data.setSurvey("Target",0);
    long parent=data.insertPlot(oldSid,7,"mainp",1,0,"B","",0,0,1,0,0,"","",0);
    long section=data.insertPlot(oldSid,8,"xs-B",0,0,"B","",0,0,1,0,0,"","",0);
    try (ProjectRegistry.Connection source=data.db(oldSid); ProjectRegistry.Connection target=data.db(newSid)) {
      FixtureRows.insert(source.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",40,"A","B",1,2,3,"A");
      FixtureRows.insert(target.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",3,"X","Y",1,2,3,
          com.topodroid.store.OrderKey.first());
      byte[] drawing=SketchManagementFixtures.drawing("Source-mainp",1,"Source-xs-B",0,0,"B");
      java.util.List<com.topodroid.store.TdrCodec.Item> items=com.topodroid.store.TdrCodec.split(drawing).items;
      items.add(new com.topodroid.store.TdrCodec.Item(604028,0,
          DrawingIO.encodeItem(new DrawingStationUser("Marker",8,10,1,0),0)));
      data.prepareSketches(oldSid,"Source",null);
      source.store.write(tx->{ ProjectDrawings.replace(tx,parent,items); return null; });
      long sourceStation=scalar(source.database,"SELECT link_station_id FROM sketch_item_live WHERE kind=85");
      assertTrue(SurveyTransfer.move(source.store,target.store,oldSid,newSid,40,true));
      long targetStation=scalar(target.database,"SELECT link_station_id FROM sketch_item_live WHERE kind=85");
      assertNotEquals(sourceStation,targetStation);
      assertEquals(1,scalar(target.database,"SELECT count(*) FROM station WHERE id="+targetStation+" AND label='Marker'"));
      assertEquals(2,scalar(target.database,"SELECT count(*) FROM sketch_item_resolved WHERE link_plot_id="+section
          +" AND section_name='xs-B' AND survey_name='Target' AND deleted=0"));
    }
  }

  @Test public void splitChecksConfirmedLinksAndLeavesUnmatchedMarkersAlone() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long sid=data.setSurvey("Source",0), dest=data.setSurvey("Target",0);
    long drawing=data.insertPlot(sid,1,"mainp",1,0,"A","",0,0,1,0,0,"","",0);
    try (ProjectRegistry.Connection p=data.db(sid); ProjectRegistry.Connection target=data.db(dest)) {
      FixtureRows.insert(p.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",1,"A","B",1,2,3,"A");
      FixtureRows.insert(p.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",2,"C","D",4,5,6,"B");
      data.prepareSketches(sid,"Source",null);
      byte[] wire=SketchManagementFixtures.drawing("Source-mainp",1,"Source-xs-C",0,0,"A");
      java.util.List<com.topodroid.store.TdrCodec.Item> markers=new java.util.ArrayList<>();
      for (com.topodroid.store.TdrCodec.Item item : com.topodroid.store.TdrCodec.split(wire).items) {
        if ("section".equals(item.symbol)) markers.add(item);
      }
      assertEquals(2,markers.size());
      markers.add(markers.get(0));
      p.store.write(tx->{ProjectDrawings.replace(tx,drawing,markers); return null;});
      long section=data.insertPlot(sid,2,"xs-C",0,0,"C","",0,0,1,0,0,"","",0);
      SurveyTransfer.checkSplit(p.database,2);
      int index=0;
      try (Cursor c=p.database.rawQuery("SELECT id,codec,scrap,data,"+com.topodroid.store.SketchNameLinks.READ_COLUMNS
          +" FROM sketch_item_resolved ORDER BY id",null)) {
        while(c.moveToNext()) {
          com.topodroid.store.TdrCodec.Item stored=new com.topodroid.store.TdrCodec.Item(c.getInt(1),c.getInt(2),c.getBlob(3));
          assertFalse(new String(stored.data,"ISO-8859-1").contains("xs-C"));
          assertArrayEquals(markers.get(index++).data,com.topodroid.store.SketchNameLinks.restore(stored,c,4).data);
        }
      }
      assertEquals(3,index);
      long point=scalar(p.database,"SELECT min(id) FROM sketch_item WHERE kind=80");
      long line=scalar(p.database,"SELECT id FROM sketch_item WHERE kind=76");
      p.store.write(tx->{
        com.topodroid.store.SketchNameLinks.confirmSection(tx,drawing,section,point,"xs-C","Source");
        com.topodroid.store.SketchNameLinks.confirmSection(tx,drawing,section,line,"xs-C","Source");
        return null;
      });
      assertEquals(1,scalar(p.database,"SELECT count(*) FROM sketch_item WHERE unresolved_section_name='Source-xs-C' AND link_plot_id IS NULL"));
      long sourceRevision=p.store.revision(),targetRevision=target.store.revision();
      RuntimeException conflict=assertThrows(com.topodroid.store.StoreException.class,()->SurveyTransfer.checkSplit(p.database,2));
      assertTrue(conflict.getMessage().contains("mainp"));
      assertTrue(conflict.getMessage().contains("xs-C"));
      assertFalse(SurveyTransfer.move(p.store,target.store,sid,dest,2,true));
      assertEquals(sourceRevision,p.store.revision());
      assertEquals(targetRevision,target.store.revision());
    }
  }

  @Test public void splitRejectsSeparatingPrivateDrawingsBeforeEitherProjectChanges() {
    DataHelper data=TopoDroidApp.mData;
    long sourceId=data.setSurvey("Source",0), targetId=data.setSurvey("Target",0);
    data.insertPlot(sourceId,1,"parent",1,0,"A","",0,0,1,0,0,"","",0);
    data.insertPlot(sourceId,2,"section",5,0,"C","D",0,0,1,0,0,"parent","",0);
    try (ProjectRegistry.Connection source=data.db(sourceId); ProjectRegistry.Connection target=data.db(targetId)) {
      FixtureRows.insert(source.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",1,"A","B",1,2,3,"A");
      FixtureRows.insert(source.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",2,"C","D",4,5,6,"B");
      long beforeSource=source.store.revision(),beforeTarget=target.store.revision();
      RuntimeException conflict=assertThrows(com.topodroid.store.StoreException.class,()->SurveyTransfer.checkSplit(source.database,2));
      assertTrue(conflict.getMessage().contains("section"));
      assertTrue(conflict.getMessage().contains("parent"));
      assertFalse(data.transferShots(targetId,sourceId,2));
      assertEquals(beforeSource,source.store.revision());
      assertEquals(beforeTarget,target.store.revision());
      assertEquals(2,scalar(source.database,"SELECT count(*) FROM shot_live"));
      assertEquals(0,scalar(target.database,"SELECT count(*) FROM shot_live"));
    }
  }

  @Test public void splitMovesStationAndShotAttachmentsWithTheirFiles() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long a=data.setSurvey("Source",0), b=data.setSurvey("Target",0);
    File root=ProjectRegistry.workFolder();
    File photo=new File(QaFixtureRule.root(),"camera-capture.jpg");
    byte[] bytes={9,8,7};
    ProjectDumpFixtures.write(photo,bytes);
    try (ProjectStore source=ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target=ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      FixtureRows.insert(source,"shot","id,fStation,tStation,distance,bearing,clino,ord",40,"A","B",1,2,3,"A");
      FixtureRows.insert(source,"stations","name","B");
      com.topodroid.store.AssetStore sourceAssets = new com.topodroid.store.AssetStore(source);
      long attachment = sourceAssets.put(photo,com.topodroid.store.AssetStore.PHOTO,"jpg");
      FixtureRows.insert(source,"photo","id,shot_id,reftype,asset_id",7,40,1,attachment);
      FixtureRows.insert(source,"photo","id,legacy_station_item,reftype,asset_id",8,0,4,attachment);
      FixtureRows.update(source,"stations",FixtureRows.values("photoId",8),scalar(source.db(),"SELECT id FROM stations_live WHERE name='B'"));
      FixtureRows.insert(source,"sensor","id,title,reftype",9,"detached",1);
      FixtureRows.insert(source,"sensor","id,shot_id,reftype,value",10,40,1,"12.3400");
      data.transferShots(b,a,40);
      assertEquals(1,scalar(source.db(),"SELECT count(*) FROM sensor WHERE id=9 AND shot_id IS NULL"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM sensor JOIN shot ON shot.id=sensor.shot_id WHERE value='12.3400'"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM photo f JOIN stations_live s ON s.photoId=f.id WHERE f.station_id=s.station_id AND f.legacy_station_item=0 AND s.name='B'"));
      assertArrayEquals(bytes,LegacySketchJournalFixture.read(new File(SurveyAssets.photoPath(b,8))));
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM shot_live"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM shot JOIN photo ON shot.id=photo.shot_id"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM stations_live WHERE name='B'"));
      File transferred = new File(SurveyAssets.photoPath(b,7));
      assertArrayEquals(bytes,LegacySketchJournalFixture.read(transferred));
      assertEquals(sourceAssets.file(attachment).getName(),transferred.getName());
      assertTrue(sourceAssets.verify(attachment));
    }
  }
}
