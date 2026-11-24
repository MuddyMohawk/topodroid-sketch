package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteException;
import com.topodroid.TDX.QaFixtureRule;
import com.topodroid.TDX.QaJUnit4;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class StoreGatewayInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private ProjectStore store;
  private final AtomicInteger failures = new AtomicInteger();
  private File project;

  @Before public void open() throws Exception {
    project = new File(QaFixtureRule.root(), ProjectStore.FILE_NAME);
    store = ProjectStore.create(project, "fixture", null);
    store.db().execSQL("CREATE TABLE sample(id INTEGER PRIMARY KEY, value TEXT NOT NULL, uuid BLOB NOT NULL UNIQUE,"
        + "lamport INTEGER NOT NULL, writer INTEGER NOT NULL REFERENCES replica(idx), vv BLOB,"
        + "deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)), local_seq INTEGER NOT NULL) STRICT");
    SyncTables.createGuards(store.db(), "sample");
    SyncTables.createRevisionTriggers(store.db(), "sample");
    store.syncedTables.register("sample");
    StoreFailureHandler.setHandler(error -> failures.incrementAndGet());
  }

  @After public void close() {
    StoreFailureHandler.setHandler(null);
    if (store != null) store.close();
  }

  private static ContentValues value(String text) {
    ContentValues v = new ContentValues();
    v.put("value", text);
    return v;
  }
  private long counter(String name) { return WriteTransaction.meta(store.db(), name); }
  private static long scalar(SQLiteDatabase db, String sql) {
    try (Cursor c = db.rawQuery(sql, null)) { assertTrue(c.moveToFirst()); return c.getLong(0); }
  }

  @Test public void stampsEveryCallAndAllowsRepeatedAndNestedWrites() {
    assertEquals(0, counter("lamport"));
    assertEquals(0, counter("local_seq"));
    long id = store.write(tx -> {
      long first = tx.insert("sample", value("one"));
      long second = tx.insert("sample", value("two"));
      assertNotEquals(first, second);
      assertEquals(1, scalar(tx.db(), "SELECT count(DISTINCT lamport) FROM sample"));
      assertEquals(2, scalar(tx.db(), "SELECT count(DISTINCT local_seq) FROM sample"));
      assertEquals(2, scalar(tx.db(), "SELECT count(DISTINCT uuid) FROM sample WHERE length(uuid)=16"
          + " AND deleted=0 AND vv IS NULL AND writer=(SELECT value FROM meta WHERE key='self_replica')"));
      tx.update("sample", first, value("three"));
      store.write(nested -> {
        assertSame(tx,nested);
        nested.remove("sample", first);
        assertEquals(1, scalar(tx.db(), "SELECT deleted FROM sample WHERE local_seq=4"));
        nested.restore("sample", first);
        nested.update("sample", first, value("four"));
        nested.update("sample", first, value("five"));
        return null;
      });
      return first;
    });
    assertEquals(1, counter("lamport"));
    assertEquals(7, counter("local_seq"));
    assertEquals(7, store.revision());
    assertEquals(1, scalar(store.db(), "SELECT count(*) FROM sample WHERE value='five' AND deleted=0"
        + " AND vv IS NULL AND lamport=1 AND local_seq=7"));
    store.write(tx -> { tx.update("sample",id,value("six")); return null; });
    store.write(tx -> null);
    assertEquals(2, counter("lamport"));
    assertEquals(8, counter("local_seq"));
    assertEquals(0, failures.get());
  }

  @Test public void remoteWriterIsIncludedOnceAcrossRepeatedLocalChanges() {
    store.db().execSQL("INSERT INTO replica(idx,uuid,name) VALUES(9,?,'other')",new Object[]{Uuids.random()});
    store.db().execSQL("INSERT INTO sample(id,value,uuid,lamport,writer,local_seq) VALUES(1,'remote',?,7,9,1)",
        new Object[]{Uuids.random()});
    store.db().execSQL("UPDATE meta SET value=7 WHERE key='lamport'");
    store.db().execSQL("UPDATE meta SET value=1 WHERE key='local_seq'");
    store.write(tx -> {
      tx.update("sample",1,value("first"));
      tx.remove("sample",1);
      tx.restore("sample",1);
      tx.update("sample",1,value("last"));
      return null;
    });
    try (Cursor c = store.db().rawQuery("SELECT vv,writer,local_seq,lamport,value,deleted FROM sample", null)) {
      assertTrue(c.moveToFirst());
      assertEquals(counter("self_replica"), c.getInt(1));
      assertEquals(new VersionVector().with(9,7).with(c.getInt(1),8), VersionVector.decode(c.getBlob(0)));
      assertEquals(5,c.getLong(2));
      assertEquals(8,c.getLong(3));
      assertEquals("last",c.getString(4));
      assertEquals(0,c.getInt(5));
    }
  }

  @Test public void caughtNestedFailureRollsBackAndReportsOnce() {
    long id = store.write(tx -> tx.insert("sample",value("saved")));
    StoreException failure = assertThrows(StoreException.class, () -> store.write(tx -> {
      tx.update("sample",id,value("pending"));
      try {
        store.write(inner -> {
          inner.remove("sample",id);
          inner.restore("sample",id);
          throw new IOException("fixture failure");
        });
      } catch (StoreException expected) { assertEquals("fixture failure", expected.getCause().getMessage()); }
      return null;
    }));
    assertTrue(failure.getCause() instanceof IOException);
    assertEquals(1, failures.get());
    assertEquals(1, counter("lamport"));
    assertEquals(1, counter("local_seq"));
    assertEquals(1, store.revision());
    assertEquals(1, scalar(store.db(), "SELECT count(*) FROM sample WHERE value='saved' AND deleted=0"));
  }

  @Test public void rejectedWritesPreserveIdentityTombstoneAndCounters() {
    long id = store.write(tx -> tx.insert("sample",value("saved")));
    store.write(tx -> { tx.remove("sample",id); return null; });
    assertThrows(StoreException.class, () -> store.write(tx -> { tx.update("sample",id,value("no")); return null; }));
    assertThrows(StoreException.class, () -> store.write(tx -> { tx.restore("sample",999); return null; }));
    assertThrows(StoreException.class, () -> store.write(tx -> tx.insert("shots",value("no"))));
    assertThrows(SQLiteException.class, () -> store.db().execSQL("UPDATE sample SET value='raw'"));
    assertThrows(SQLiteException.class, () -> store.db().execSQL("UPDATE sample SET uuid=randomblob(16),local_seq=3"));
    assertThrows(SQLiteException.class, () -> store.db().execSQL("DELETE FROM sample"));
    assertEquals(2, store.revision());
    assertEquals(2, counter("local_seq"));
    assertEquals(2, counter("lamport"));
    assertEquals(3, failures.get());
  }

  @Test public void failedOuterBodyRollsBackNewRowsAndCountersTogether() {
    assertThrows(StoreException.class, () -> store.write(tx -> {
      long id = tx.insert("sample",value("new"));
      tx.update("sample",id,value("revised"));
      throw new IOException("injected failure before commit");
    }));
    assertEquals(1, failures.get());
    assertEquals(0, scalar(store.db(),"SELECT count(*) FROM sample"));
    assertEquals(0, store.revision());
    assertEquals(0, counter("lamport"));
    assertEquals(0, counter("local_seq"));
  }

  @Test public void concurrentWriterAndReadSnapshot() throws Exception {
    ExecutorService workers = Executors.newFixedThreadPool(2);
    CountDownLatch writing = new CountDownLatch(1), reading = new CountDownLatch(1), release = new CountDownLatch(1);
    try {
      Future<Long> one = workers.submit(() -> store.write(tx -> {
        long id = tx.insert("sample",value("first"));
        writing.countDown();
        assertTrue(reading.await(8,TimeUnit.SECONDS));
        return id;
      }));
      assertTrue(writing.await(8,TimeUnit.SECONDS));
      Future<Long> reader = workers.submit(() -> store.read(db -> {
        long before = scalar(db,"SELECT count(*) FROM sample");
        reading.countDown();
        try { assertTrue(release.await(8,TimeUnit.SECONDS)); }
        catch (InterruptedException e) { throw new AssertionError(e); }
        assertSame(db,store.read(nested -> nested));
        assertEquals(before, scalar(db,"SELECT count(*) FROM sample"));
        assertEquals(before, store.revision());
        return before;
      }));
      // While the first writer is held, the second call must serialize on its connection.
      long second = store.write(tx -> tx.insert("sample",value("second")));
      assertNotEquals(one.get(8,TimeUnit.SECONDS).longValue(), second);
      release.countDown();
      assertEquals(0, reader.get(8,TimeUnit.SECONDS).longValue());
      assertEquals(2, scalar(store.db(),"SELECT count(DISTINCT local_seq) FROM sample"));
      assertEquals(2, counter("lamport"));
    } finally {
      release.countDown();
      reading.countDown();
      workers.shutdownNow();
    }
  }

  @Test public void everyProjectDataTableHasRevisionTriggersAndOpenIsReadOnlyForRevision() {
    Set<String> exempt = new HashSet<>(Arrays.asList("android_metadata","meta","replica","peer","local_state","backup_state","sketch_import"));
    try (Cursor tables = store.db().rawQuery("SELECT name FROM sqlite_master WHERE type='table' AND name NOT GLOB 'sqlite_*'", null)) {
      while (tables.moveToNext()) {
        String table = tables.getString(0);
        if (exempt.contains(table)) continue;
        for (String operation : new String[]{"insert","update","delete"}) {
          try (Cursor c = store.db().rawQuery("SELECT sql FROM sqlite_master WHERE type='trigger' AND tbl_name=? AND name=?",
              new String[]{table,table+"_revision_"+operation})) {
            assertTrue(table+" "+operation,c.moveToFirst());
            String sql = c.getString(0).toLowerCase(java.util.Locale.ROOT);
            assertTrue(sql.contains("after "+operation+" on "+table));
            assertTrue(sql.contains("update meta set value = value + 1 where key='revision'"));
          }
        }
      }
    }
    assertEquals(0,store.revision());
    assertEquals(0,store.read(db -> scalar(db,"SELECT count(*) FROM sample")).longValue());
    store.close();
    store = ProjectStore.open(project);
    assertEquals(0, store.revision());
  }

  @Test public void changingDatabaseLocalePreservesSurveyRevision() {
    store.write(tx -> tx.insert("sample", value("saved")));
    long savedRevision = store.revision();
    assertTrue(savedRevision > 0);
    for (Locale locale : Arrays.asList(Locale.FRENCH, Locale.JAPANESE)) {
      store.db().setLocale(locale);
      try (Cursor c = store.db().rawQuery("SELECT locale FROM android_metadata", null)) {
        assertTrue(c.moveToFirst());
        assertEquals(locale.toString(), c.getString(0));
        assertFalse(c.moveToNext());
      }
      assertEquals(savedRevision, store.revision());
    }
  }
}
