package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class ProjectRegistryInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  @Test public void rebuildResolvesIdCollisionsAndDropsMissingProjects() throws Exception {
    File root = new File(QaFixtureRule.root(),"projects");
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      assertEquals(1,registry.create("First",0));
      registry.catalog().execSQL("INSERT INTO config VALUES ('toolset','test')");
    }
    assertTrue(new File(root,"Second").mkdir());
    try (ProjectStore store = ProjectStore.create(ProjectRegistry.file(root,"Second"),"qa",null)) {
      store.db().execSQL("INSERT INTO surveys (id,name) VALUES (1,'Second')");
      store.db().execSQL("INSERT INTO shots (surveyId,id) VALUES (1,13)");
      store.db().execSQL("INSERT INTO configs VALUES ('section_refs:1:37','choice')");
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(root,"catalog.sqlite")));
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      assertEquals(Arrays.asList("First","Second"),registry.names());
      long sid = registry.id("Second");
      assertTrue(sid > 1);
      try (Cursor c = registry.db(sid).rawQuery("SELECT surveys.id,surveyId,key FROM surveys,configs,shots",null)) {
        assertTrue(c.moveToFirst());
        assertEquals(sid,c.getLong(0));
        assertEquals(sid,c.getLong(1));
        assertEquals("section_refs:"+sid+":37",c.getString(2));
      }
      try (Cursor c = registry.catalog().rawQuery("SELECT key FROM config",null)) { assertFalse(c.moveToFirst()); }
      assertTrue(registry.rename(sid,"Renamed"));
      assertEquals(sid,registry.id("Renamed"));
      registry.delete(sid);
      assertFalse(ProjectRegistry.file(root,"Renamed").exists());
    }
    assertTrue(SQLiteDatabase.deleteDatabase(ProjectRegistry.file(root,"First")));
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) { assertTrue(registry.names().isEmpty()); }
  }

  @Test public void unfinishedArchiveIsInvisibleAndCanBeImportedAgain() throws Exception {
    File root=new File(QaFixtureRule.root(),"projects");
    try (ProjectRegistry registry=new ProjectRegistry(root,"qa")) {
      long sid=registry.beginNew("Kitchen",0);
      registry.db(sid).execSQL("INSERT INTO shots (surveyId,id) VALUES (?,9)",new Object[]{sid});
      assertFalse(ProjectRegistry.file(root,"Kitchen").exists());
      assertEquals(-1,registry.id("Kitchen"));
      assertTrue(registry.names().isEmpty());
    }
    try (ProjectRegistry registry=new ProjectRegistry(root,"qa")) {
      assertTrue(registry.names().isEmpty());
      long sid=registry.beginNew("Kitchen",0);
      assertEquals(sid,registry.finishNew(sid));
      try (Cursor c=registry.db(sid).rawQuery("SELECT count(*) FROM shots",null)) {
        assertTrue(c.moveToFirst()); assertEquals(0,c.getLong(0));
      }
    }
  }

  @Test public void activeReaderSurvivesCacheEvictionAndDeferredCheckpoint() throws Exception {
    File root=new File(QaFixtureRule.root(),"projects");
    try (ProjectRegistry registry=new ProjectRegistry(root,"qa")) {
      long first=registry.create("First",0);
      try (ProjectRegistry.Connection held=registry.borrow(first)) {
        held.database.beginTransaction();
        try {
          held.database.execSQL("INSERT INTO shots (surveyId,id) VALUES (?,1)",new Object[]{first});
          registry.checkpoint();
          for (int i=0;i<4;++i) {
            long sid=registry.create("Project"+i,0);
            try (ProjectRegistry.Connection project=registry.borrow(sid)) { assertTrue(project.database.isOpen()); }
          }
          assertTrue(held.database.isOpen());
          held.database.setTransactionSuccessful();
        } finally { held.database.endTransaction(); }
      }
      assertEquals(0,new File(root,"First/project.sqlite-wal").length());
    }
  }
}
