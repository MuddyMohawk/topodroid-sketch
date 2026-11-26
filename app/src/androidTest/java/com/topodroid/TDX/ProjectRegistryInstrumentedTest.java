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
      FixtureRows.insert(store,"survey","id,name",1,"Second");
      FixtureRows.insert(store,"shot","id,fStation,tStation,millis,status,distance,bearing,clino,ord",13,"A","B",null,0,4,90,0,"A");
      FixtureRows.insert(store,"shot","id,fStation,tStation,millis,status,distance,bearing,clino,ord",14,"B","",42,0,1,12,3,"B");
      FixtureRows.insert(store,"plot","id,name,type,status,ord,section_refs",37,"xx0",5,0,"A","choice");
    }
    long renamedHandle;
    assertTrue(SQLiteDatabase.deleteDatabase(new File(root,"catalog.sqlite")));
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      assertEquals(Arrays.asList("First","Second"),registry.names());
      long sid = registry.id("Second");
      assertTrue(sid > 1);
      try (Cursor c = registry.db(sid).rawQuery("SELECT s.id,m.id,p.section_refs FROM survey_live s,plot_live p,shot_live m ORDER BY m.id",null)) {
        assertTrue(c.moveToFirst());
        assertEquals(1,c.getLong(0));
        assertEquals(13,c.getLong(1));
        assertEquals("choice",c.getString(2));
      }
      try (Cursor c = registry.catalog().rawQuery("SELECT key FROM config",null)) { assertFalse(c.moveToFirst()); }
      try (com.topodroid.c3db.DataHelper viewer = new com.topodroid.c3db.DataHelper(ProjectRegistry.file(root,"Second"))) {
        long handle = viewer.getSurveyInfo("Second").id;
        assertEquals(sid,handle);
        assertEquals(1,viewer.getSurveyShots(handle,0).size());
      }
      assertTrue(registry.rename(sid,"Renamed"));
      assertEquals(sid,registry.id("Renamed"));
      renamedHandle=sid;
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(root,"catalog.sqlite")));
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      long sid=registry.id("Renamed");
      assertEquals(renamedHandle,sid);
      try (Cursor row = registry.db(sid).rawQuery("SELECT section_refs FROM plot_live WHERE id=37",null)) {
        assertTrue(row.moveToFirst());
        assertEquals("choice",row.getString(0));
      }
      try (com.topodroid.c3db.DataHelper viewer = new com.topodroid.c3db.DataHelper(ProjectRegistry.file(root,"Renamed"))) {
        java.util.List<com.topodroid.c3db.DBlock> legs = viewer.getSurveyShots(viewer.getSurveyInfo("Renamed").id,0);
        assertEquals(1,legs.size());
        assertEquals(13,legs.get(0).mId);
      }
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
      try (ProjectRegistry.Connection pending = registry.borrow(sid)) {
        FixtureRows.insert(pending.store,"shot","id,distance,bearing,clino,ord",9,1,0,0,"A");
      }
      assertFalse(ProjectRegistry.file(root,"Kitchen").exists());
      assertEquals(-1,registry.id("Kitchen"));
      assertTrue(registry.names().isEmpty());
    }
    try (ProjectRegistry registry=new ProjectRegistry(root,"qa")) {
      assertTrue(registry.names().isEmpty());
      long sid=registry.beginNew("Kitchen",0);
      assertEquals(sid,registry.finishNew(sid));
      try (Cursor c=registry.db(sid).rawQuery("SELECT count(*) FROM shot",null)) {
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
          FixtureRows.insert(held.store,"shot","id,distance,bearing,clino,ord",1,1,0,0,"A");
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
