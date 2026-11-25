package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchCutover;
import com.topodroid.store.StoreException;
import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA})
public class SketchCutoverInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private static int count(ProjectStore store, String table) {
    try (Cursor c = store.db().rawQuery("SELECT count(*) FROM " + table, null)) {
      assertTrue(c.moveToFirst());
      return c.getInt(0);
    }
  }

  @Test public void interruptedCutoverVerifiesExistingImportsBeforeSwitching() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    String expected = ProjectDump.dump(sid);
    File file = SketchManagementService.drawingFile("Kitchen", "mainp");
    File project = new File(TDPath.getSurveyDir("Kitchen"), ProjectStore.FILE_NAME);
    try (ProjectStore store = ProjectStore.open(project)) {
      try {
        SketchCutover.run(store, file.getParentFile(), "Kitchen", () -> {}, (plot, n, total) -> {
          assertFalse(SketchCutover.usesRows(store.db()));
          throw new IOException("injected interruption");
        });
        fail();
      } catch (IOException expectedFailure) { assertEquals("injected interruption", expectedFailure.getMessage()); }
      assertEquals(1, count(store, "sketch_import"));
      assertFalse(SketchCutover.usesRows(store.db()));
    }
    try (ProjectStore store = ProjectStore.open(project)) {
      byte[] original = LegacySketchJournalFixture.read(file);
      ProjectDumpFixtures.write(file, LegacySketchJournalFixture.read(SketchManagementService.drawingFile("Kitchen", "xx0")));
      try {
        SketchCutover.run(store, file.getParentFile(), "Kitchen", () -> {}, null);
        fail();
      } catch (StoreException expectedFailure) { assertTrue(expectedFailure.getMessage().contains("mainp")); }
      assertFalse(SketchCutover.usesRows(store.db()));
      ProjectDumpFixtures.write(file, original);
      SketchCutover.run(store, file.getParentFile(), "Kitchen", () -> {}, null);
      assertTrue(SketchCutover.usesRows(store.db()));
      assertEquals(6, count(store, "sketch_import"));
      assertEquals(17, count(store, "sketch_item"));
      ProjectDumpFixtures.write(file, new byte[]{0});
      SketchCutover.run(store, file.getParentFile(), "Kitchen", () -> fail("Recovery after cutover"), null);
      assertEquals(file.getName(),SketchCutover.changedFileWarning(store,file.getParentFile()));
      assertNull(SketchCutover.changedFileWarning(store,file.getParentFile()));
      assertEquals(expected, ProjectDump.dump(sid, new RowItemSource(store.db())));
    }
  }

  @Test public void invalidFileBlocksCutoverAndLatestFileEditIsImportedOnRetry() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    File last = SketchManagementService.drawingFile("Kitchen", "xx1");
    byte[] original = LegacySketchJournalFixture.read(last);
    ProjectDumpFixtures.write(last, new byte[]{'V'});
    try (ProjectStore store = ProjectStore.open(new File(TDPath.getSurveyDir("Kitchen"), ProjectStore.FILE_NAME))) {
      long revision = store.revision();
      try {
        SketchCutover.run(store, last.getParentFile(), "Kitchen", () -> {}, null);
        fail();
      } catch (IOException e) { assertTrue(e.getMessage(), e.getMessage().contains("xx1")); }
      assertEquals(0, count(store, "sketch_item")); assertEquals(0, count(store, "sketch_import"));
      assertEquals(revision, store.revision());
      assertFalse(SketchCutover.usesRows(store.db()));
      assertArrayEquals(new byte[]{'V'}, LegacySketchJournalFixture.read(last));
      ProjectDumpFixtures.write(last, original);
      File main = SketchManagementService.drawingFile("Kitchen", "mainp");
      ProjectDumpFixtures.write(main, original);
      String edited = ProjectDump.dump(sid);
      SketchCutover.run(store, last.getParentFile(), "Kitchen", () -> {}, null);
      assertEquals(edited, ProjectDump.dump(sid, new RowItemSource(store.db())));
    }
  }
}
