package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import java.io.File;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class ProjectRevisionInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static long scalar(ProjectStore store, String query) {
    try (Cursor c = store.db().rawQuery(query,null)) { assertTrue(c.moveToFirst()); return c.getLong(0); }
  }

  private static void raisesRevision(ProjectStore store, Runnable operation) {
    long before = store.revision();
    operation.run();
    assertTrue("Expected revision above " + before, store.revision() > before);
  }

  @Test public void unavailableProjectReportsMediaWriteFailureToCallerAndHandler() {
    java.util.concurrent.atomic.AtomicBoolean reported = new java.util.concurrent.atomic.AtomicBoolean();
    Runnable listener = () -> reported.set(true);
    com.topodroid.store.StoreFailureHandler.observe(listener);
    try {
      reported.set(false);
      assertThrows(com.topodroid.store.StoreException.class,() -> TopoDroidApp.mData.updatePhotoCommentAndCode(-1,1,"edit",""));
      assertTrue(reported.get());
    } finally { com.topodroid.store.StoreFailureHandler.stopObserving(listener); }
  }

  @Test public void legacyDataHelperWritesRaiseRevision() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    File project = ProjectRegistry.file(ProjectRegistry.workFolder(),"Kitchen");
    DataHelper data = TopoDroidApp.mData;
    try (ProjectStore store = ProjectStore.open(project)) {
      long initialSequence = scalar(store,"SELECT value FROM meta WHERE key='local_seq'");
      long before = store.revision();
      long shot = data.insertDistoXShot(sid,-1,1,2,3,0,1,0,"",5);
      assertTrue(shot > 0 && store.revision() > before);
      raisesRevision(store, () -> data.updateShotDistanceBearingClino(shot,sid,7f,8f,9f));
      raisesRevision(store, () -> data.insertStation(sid,"B","Revised station",1,"B","mark"));
      long plot = scalar(store,"SELECT id FROM plot_live LIMIT 1");
      raisesRevision(store, () -> data.updatePlotName(sid,plot,"updatedplot"));
      long photo = scalar(store,"SELECT id FROM photo LIMIT 1");
      raisesRevision(store, () -> data.deletePhotoRecord(sid,photo));
      assertEquals(initialSequence+5,scalar(store,"SELECT value FROM meta WHERE key='local_seq'"));
    }
  }
}
