package com.topodroid.TDX;

import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.os.Bundle;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import dalvik.system.BaseDexClassLoader;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class SqliteEngineInstrumentedTest {
  private static final String VERSION = "3.54.1";
  private static final String SOURCE_ID =
      "2026-10-16 14:45:20 555e07ef33f69a0957d24d8e555b702464a131d6f1607f4c3c1e4551e8e6ca76";

  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static String scalar(SQLiteDatabase db, String sql) {
    try (Cursor cursor = db.rawQuery(sql, null)) {
      assertTrue(sql, cursor.moveToFirst());
      return cursor.getString(0);
    }
  }

  private static void report(String text) {
    Bundle result = new Bundle();
    result.putString("stream", "SQLITE_ENGINE " + text + "\n");
    InstrumentationRegistry.getInstrumentation().sendStatus(0, result);
  }

  private static void expectConstraint(SQLiteDatabase db, String sql, String message) {
    try {
      db.execSQL(sql);
      fail("Expected constraint failure for " + sql);
    } catch (SQLiteConstraintException expected) {
      assertTrue(expected.toString(), expected.getMessage().contains(message));
    }
  }

  @Test public void sharedStorageEngineCapabilities() {
    File database = new File(QaFixtureRule.root(), "engine.sqlite");
    File snapshot = new File(QaFixtureRule.root(), "snapshot.sqlite");
    try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(database, null)) {
      String version = scalar(db, "SELECT sqlite_version()");
      assertEquals(VERSION, version);
      assertEquals(SOURCE_ID, scalar(db, "SELECT sqlite_source_id()"));
      BaseDexClassLoader loader = (BaseDexClassLoader) SQLiteDatabase.class.getClassLoader();
      String library = loader.findLibrary(SQLiteDatabase.LIBRARY_NAME);
      assertNotNull("Bundled SQLite JNI library", library);
      assertTrue(library, library.endsWith("/libsqlite3x.so"));
      try (android.database.sqlite.SQLiteDatabase platform = android.database.sqlite.SQLiteDatabase.create(null);
           Cursor cursor = platform.rawQuery("SELECT sqlite_version(), sqlite_source_id()", null)) {
        assertTrue(cursor.moveToFirst());
        // These Android releases ship older engines. Also check the JNI path above on newer devices.
        if (android.os.Build.VERSION.SDK_INT <= 33) {
          assertNotEquals("Platform SQLite was used", cursor.getString(0), version);
        }
        report("bundled=" + version + " source=" + SOURCE_ID + " native=" + library
            + " platform=" + cursor.getString(0) + " platformSource=" + cursor.getString(1));
      }
      db.setForeignKeyConstraintsEnabled(true);
      assertEquals("1", scalar(db, "PRAGMA foreign_keys"));
      db.execSQL("CREATE TABLE parent (id INTEGER PRIMARY KEY, value INTEGER) STRICT");
      db.execSQL("CREATE TABLE child (parent_id INTEGER REFERENCES parent(id))");
      expectConstraint(db, "INSERT INTO parent VALUES (1,'rock')", "INTEGER");
      expectConstraint(db, "INSERT INTO child VALUES (99)", "FOREIGN KEY");
      db.execSQL("INSERT INTO parent VALUES (1, 5)");
      db.execSQL("INSERT INTO parent VALUES (1, 17) ON CONFLICT(id) DO UPDATE SET value=excluded.value");
      assertEquals("17", scalar(db, "SELECT value FROM parent WHERE id=1"));
      db.execSQL("CREATE TRIGGER locked BEFORE UPDATE ON parent BEGIN SELECT RAISE(ABORT,'locked row'); END");
      expectConstraint(db, "UPDATE parent SET value=0 WHERE id=1", "locked row");
      assertTrue("Enable WAL in " + database, db.enableWriteAheadLogging());
      db.execSQL("PRAGMA synchronous=FULL");
      db.beginTransaction();
      try {
        db.execSQL("INSERT INTO child VALUES (1)");
        String journal = scalar(db, "PRAGMA journal_mode");
        String sync = scalar(db, "PRAGMA synchronous");
        report("writer journal_mode=" + journal + " synchronous=" + sync + " file=" + database);
        assertEquals("wal", journal);
        assertEquals("2", sync);
        db.setTransactionSuccessful();
      } finally {
        db.endTransaction();
      }
      db.execSQL("VACUUM INTO ?", new Object[]{snapshot.getAbsolutePath()});
    }
    assertTrue(snapshot.isFile());
    try (SQLiteDatabase copy = SQLiteDatabase.openDatabase(snapshot.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
      assertEquals("ok", scalar(copy, "PRAGMA integrity_check"));
      assertEquals("17", scalar(copy, "SELECT value FROM parent JOIN child ON parent.id=child.parent_id"));
    }
  }
}
