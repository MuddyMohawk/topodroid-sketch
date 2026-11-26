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

  @Test public void moveRetriedAfterSourceFailureKeepsOneVerifiedCopy() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long a=data.setSurvey("Source",0), b=data.setSurvey("Target",0);
    File root=ProjectRegistry.workFolder();
    try (ProjectStore source=ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target=ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      SQLiteDatabase from=source.db(), to=target.db();
      from.execSQL("INSERT INTO shot (id,distance,bearing,clino,ord) VALUES (14,12.3456789012,2,3,'A')");
      from.execSQL("INSERT INTO shot_original (shot_id,distance) VALUES (14,9.8765432109)");
      from.execSQL("CREATE TRIGGER refuse_remove BEFORE DELETE ON shot BEGIN SELECT RAISE(ABORT,'injected source failure'); END");
      assertFalse(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(1,scalar(from,"SELECT count(*) FROM shot"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shot WHERE distance=12.3456789012"));
      from.execSQL("DROP TRIGGER refuse_remove");
      assertTrue(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(0,scalar(from,"SELECT count(*) FROM shot"));
      assertEquals(0,scalar(from,"SELECT count(*) FROM shot_original"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shot"));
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
    long section = data.insertPlot(oldSid,-1,"xs-B",com.topodroid.types.PlotType.PLOT_X_SECTION,0,"B","",0,0,1,0,0,"","",0);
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
      source.db().execSQL("INSERT INTO shot (id,fStation,tStation,distance,bearing,clino,ord) VALUES (40,'A','B',1,2,3,'A')");
      source.db().execSQL("CREATE TRIGGER fail_split BEFORE DELETE ON shot BEGIN SELECT RAISE(ABORT,'injected failure'); END");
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

  @Test public void splitMovesStationAndShotAttachmentsWithTheirFiles() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long a=data.setSurvey("Source",0), b=data.setSurvey("Target",0);
    File root=ProjectRegistry.workFolder();
    File photo=new File(QaFixtureRule.root(),"camera-capture.jpg");
    byte[] bytes={9,8,7};
    ProjectDumpFixtures.write(photo,bytes);
    try (ProjectStore source=ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target=ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      source.db().execSQL("INSERT INTO shot (id,fStation,tStation,distance,bearing,clino,ord) VALUES (40,'A','B',1,2,3,'A')");
      source.db().execSQL("INSERT INTO stations (surveyId,name) VALUES (?,'B')",new Object[]{a});
      com.topodroid.store.AssetStore sourceAssets = new com.topodroid.store.AssetStore(source);
      long attachment = sourceAssets.put(photo,com.topodroid.store.AssetStore.PHOTO,"jpg");
      source.db().execSQL("INSERT INTO photo (id,shot_id,reftype,asset_id) VALUES (7,40,1,?)",new Object[]{attachment});
      source.db().execSQL("INSERT INTO photo(id,station_id,reftype,asset_id) VALUES(8,0,4,?)",new Object[]{attachment});
      source.db().execSQL("UPDATE stations SET photoId=8 WHERE name='B'");
      source.db().execSQL("INSERT INTO sensor(id,title,reftype) VALUES(9,'detached',1)");
      source.db().execSQL("INSERT INTO sensor(id,shot_id,reftype,value) VALUES(10,40,1,'12.3400')");
      data.transferShots(b,a,40);
      assertEquals(1,scalar(source.db(),"SELECT count(*) FROM sensor WHERE id=9 AND shot_id IS NULL"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM sensor JOIN shot ON shot.id=sensor.shot_id WHERE value='12.3400'"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM photo f JOIN stations s ON s.photoId=f.id WHERE f.station_id=0 AND s.name='B'"));
      assertArrayEquals(bytes,LegacySketchJournalFixture.read(new File(SurveyAssets.photoPath(b,8))));
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM shot"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM shot JOIN photo ON shot.id=photo.shot_id"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM stations WHERE name='B'"));
      File transferred = new File(SurveyAssets.photoPath(b,7));
      assertArrayEquals(bytes,LegacySketchJournalFixture.read(transferred));
      assertEquals(sourceAssets.file(attachment).getName(),transferred.getName());
      assertTrue(sourceAssets.verify(attachment));
    }
  }
}
