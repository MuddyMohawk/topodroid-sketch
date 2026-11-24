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
      from.execSQL("INSERT INTO shots (surveyId,id,distance) VALUES (?,14,12.3456789012)",new Object[]{a});
      from.execSQL("INSERT INTO originals (surveyId,shotId,distance) VALUES (?,14,9.8765432109)",new Object[]{a});
      from.execSQL("CREATE TRIGGER refuse_remove BEFORE DELETE ON shots BEGIN SELECT RAISE(ABORT,'injected source failure'); END");
      assertFalse(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(1,scalar(from,"SELECT count(*) FROM shots"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shots WHERE distance=12.3456789012"));
      from.execSQL("DROP TRIGGER refuse_remove");
      assertTrue(data.moveShotsBetweenSurveys(a,14,b));
      assertEquals(0,scalar(from,"SELECT count(*) FROM shots"));
      assertEquals(0,scalar(from,"SELECT count(*) FROM originals"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM shots"));
      assertEquals(1,scalar(to,"SELECT count(*) FROM originals JOIN shots ON shots.id=originals.shotId WHERE originals.distance=9.8765432109"));
      assertEquals(0,scalar(to,"SELECT count(*) FROM meta WHERE key LIKE 'pending_transfer:%'"));
    }
  }

  @Test public void splitMovesStationAndShotAttachmentsWithTheirFiles() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long a=data.setSurvey("Source",0), b=data.setSurvey("Target",0);
    File root=ProjectRegistry.workFolder();
    File photo=new File(root,"Source/photo/7.jpg");
    byte[] bytes={9,8,7};
    ProjectDumpFixtures.write(photo,bytes);
    try (ProjectStore source=ProjectStore.open(ProjectRegistry.file(root,"Source"));
         ProjectStore target=ProjectStore.open(ProjectRegistry.file(root,"Target"))) {
      source.db().execSQL("INSERT INTO shots (surveyId,id,fStation,tStation) VALUES (?,40,'A','B')",new Object[]{a});
      source.db().execSQL("INSERT INTO stations (surveyId,name) VALUES (?,'B')",new Object[]{a});
      source.db().execSQL("INSERT INTO photos (surveyId,id,shotId,reftype) VALUES (?,7,40,1)",new Object[]{a});
      data.transferShots(b,a,40);
      assertEquals(0,scalar(source.db(),"SELECT count(*) FROM shots"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM shots JOIN photos ON shots.id=photos.shotId"));
      assertEquals(1,scalar(target.db(),"SELECT count(*) FROM stations WHERE name='B'"));
      assertArrayEquals(bytes,SketchFileJournal.read(new File(root,"Target/photo/7.jpg")));
      assertFalse(photo.exists());
    }
  }
}
