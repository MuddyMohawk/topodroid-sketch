package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectStore;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class ProjectStoreInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static String scalar(SQLiteDatabase db, String query) {
    try (Cursor c = db.rawQuery(query, null)) {
      assertTrue(query, c.moveToFirst());
      return c.getString(0);
    }
  }

  @Test public void createCheckpointReopenAndRefuseNewerVersion() throws Exception {
    File file = new File(QaFixtureRule.root(), ProjectStore.FILE_NAME);
    String id;
    try (ProjectStore store = ProjectStore.create(file, "qa", null)) {
      SQLiteDatabase db = store.db();
      assertEquals(com.topodroid.store.Migrations.VERSION, db.getVersion());
      id = scalar(db, "SELECT hex(value) FROM meta WHERE key='project_uuid'");
      assertEquals(32, id.length());
      assertEquals("qa", scalar(db, "SELECT value FROM meta WHERE key='created_by'"));
      db.beginTransaction();
      try {
        db.execSQL("INSERT INTO surveys (id,name) VALUES (17,'Kitchen')");
        assertEquals("wal", scalar(db, "PRAGMA journal_mode"));
        assertEquals("2", scalar(db, "PRAGMA synchronous"));
        assertEquals("1", scalar(db, "PRAGMA foreign_keys"));
        db.setTransactionSuccessful();
      } finally { db.endTransaction(); }
      store.checkpoint();
      assertEquals(0L, new File(file + "-wal").length());
    }
    try (SQLiteDatabase reader = ProjectStore.openReader(file)) {
      assertTrue(reader.isReadOnly());
      assertEquals("wal", scalar(reader, "PRAGMA journal_mode"));
      assertEquals("2", scalar(reader, "PRAGMA synchronous"));
      assertEquals("1", scalar(reader, "PRAGMA foreign_keys"));
    }
    try (ProjectStore store = ProjectStore.open(file)) {
      assertEquals(id, scalar(store.db(), "SELECT hex(value) FROM meta WHERE key='project_uuid'"));
      assertEquals("Kitchen", scalar(store.db(), "SELECT name FROM surveys"));
      store.db().setVersion(com.topodroid.store.Migrations.VERSION + 1);
    }
    byte[] saved = LegacySketchJournalFixture.read(file);
    try (ProjectStore ignored = ProjectStore.open(file)) { fail("Opened a newer project"); }
    catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains(Integer.toString(com.topodroid.store.Migrations.VERSION + 1))); }
    assertArrayEquals(saved, LegacySketchJournalFixture.read(file));
  }

  @Test public void additionalWalConnectionUsesProjectSettings() throws Exception {
    File file = new File(QaFixtureRule.root(), ProjectStore.FILE_NAME);
    try (ProjectStore store = ProjectStore.create(file, "qa", null)) {
      SQLiteDatabase db = store.db();
      ExecutorService other = Executors.newFixedThreadPool(2);
      CountDownLatch readerActive = new CountDownLatch(1), releaseReader = new CountDownLatch(1);
      db.addCustomFunction("hold_reader",0,args -> {
        readerActive.countDown();
        try { if (!releaseReader.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("Reader timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
        return "released";
      });
      db.beginTransaction();
      try {
        db.execSQL("INSERT INTO surveys (id,name) VALUES (1,'pending')");
        Future<String> held = other.submit(() -> scalar(db,"SELECT coalesce(hold_reader(),0)"));
        assertTrue(readerActive.await(5,TimeUnit.SECONDS));
        Future<String> read = other.submit(() -> scalar(db,
            "SELECT (SELECT count(*) FROM surveys) || '/' || foreign_keys || '/' || synchronous "
            + "FROM pragma_foreign_keys, pragma_synchronous"));
        assertEquals("0/1/2", read.get(5, TimeUnit.SECONDS));
        releaseReader.countDown();
        held.get(5,TimeUnit.SECONDS);
      } finally {
        releaseReader.countDown();
        db.endTransaction();
        other.shutdownNow();
      }
    }
  }

  @Test public void damagedProjectIsPreservedAndRefused() throws Exception {
    File file = new File(QaFixtureRule.root(),ProjectStore.FILE_NAME);
    try (ProjectStore ignored = ProjectStore.create(file,"qa",null)) { }
    try (java.io.RandomAccessFile damaged = new java.io.RandomAccessFile(file,"rw")) {
      damaged.seek(0);
      damaged.write(new byte[16]);
    }
    byte[] before=LegacySketchJournalFixture.read(file);
    try (ProjectStore ignored = ProjectStore.open(file)) { fail("Accepted a damaged project"); }
    catch (android.database.sqlite.SQLiteException expected) {
      assertTrue(expected.getMessage(),expected.getMessage().toLowerCase(java.util.Locale.ROOT).contains("restore"));
    }
    assertArrayEquals(before,LegacySketchJournalFixture.read(file));
  }
}
