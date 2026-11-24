package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabaseCorruptException;
import io.requery.android.database.DatabaseErrorHandler;
import io.requery.android.database.sqlite.SQLiteDatabase;
import io.requery.android.database.sqlite.SQLiteDatabaseConfiguration;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.UUID;

/** Owns the connections for one installed project or one private conversion target. */
public final class ProjectStore implements Closeable {
  public static final String FILE_NAME = "project.sqlite";
  private final SQLiteDatabase database;

  // Android's default corruption handler can delete the file. A field project must survive a failed open.
  static final DatabaseErrorHandler PRESERVE_FILE = db -> {
    throw new SQLiteDatabaseCorruptException("Damaged database " + db.getPath() + ". Restore from backup.");
  };

  private ProjectStore(SQLiteDatabase database) { this.database = database; }

  public static ProjectStore create(File file, String appVersion, String legacySource) throws IOException {
    if (!file.createNewFile()) throw new IOException("Project file already exists: " + file);
    SQLiteDatabase db = null;
    try {
      int flags = SQLiteDatabase.OPEN_READWRITE;
      if (legacySource == null) flags |= SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
      db = configure(file, flags);
      Migrations.apply(db);
      UUID uuid = UUID.randomUUID();
      ContentValues identity = new ContentValues();
      identity.put("key", "project_uuid");
      identity.put("value", ByteBuffer.allocate(16).putLong(uuid.getMostSignificantBits())
          .putLong(uuid.getLeastSignificantBits()).array());
      db.beginTransaction();
      try {
        db.insertOrThrow("meta", null, identity);
        db.execSQL("INSERT INTO meta VALUES ('created_by',?)", new Object[]{appVersion});
        if (legacySource != null) db.execSQL("INSERT INTO meta VALUES ('legacy_source',?)", new Object[]{legacySource});
        db.setTransactionSuccessful();
      } finally { db.endTransaction(); }
      return new ProjectStore(db);
    } catch (RuntimeException e) {
      if (db != null) db.close();
      SQLiteDatabase.deleteDatabase(file);
      throw e;
    }
  }

  public static SQLiteDatabase openReader(File file) {
    SQLiteDatabase reader = SQLiteDatabase.openDatabase(file.getPath(), null, SQLiteDatabase.OPEN_READONLY, PRESERVE_FILE);
    try {
      int version = reader.getVersion();
      if (version < 1 || version > Migrations.VERSION) {
        throw new IllegalStateException("Unsupported project schema " + version + " in " + file);
      }
      check(reader, "quick_check");
      // The binding skips writable connection initialization on standalone readers.
      reader.execSQL("PRAGMA foreign_keys=ON");
      reader.execSQL("PRAGMA synchronous=FULL");
      return reader;
    } catch (RuntimeException e) {
      reader.close();
      throw e;
    }
  }

  public static ProjectStore open(File file) {
    // Validate before a writable open can change the journal mode or the file header.
    try (SQLiteDatabase checked = openReader(file)) { }
    SQLiteDatabase db = configure(file, SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
    try {
      Migrations.apply(db);
      return new ProjectStore(db);
    } catch (RuntimeException e) {
      db.close();
      throw e;
    }
  }

  private static SQLiteDatabase configure(File file, int flags) {
    SQLiteDatabaseConfiguration config = new SQLiteDatabaseConfiguration(file.getPath(), flags);
    config.foreignKeyConstraintsEnabled = true;
    config.fullWalSync = true;
    SQLiteDatabase db = SQLiteDatabase.openDatabase(config, null, PRESERVE_FILE);
    try {
      boolean pooled = (flags & SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING) != 0;
      // A conversion must keep ATTACH and DETACH on the same connection.
      try (Cursor c = db.rawQuery(pooled ? "PRAGMA journal_mode" : "PRAGMA journal_mode=WAL",null)) {
        if (!c.moveToFirst() || !"wal".equalsIgnoreCase(c.getString(0)))
          throw new IllegalStateException("Could not enable WAL for " + file);
      }
      if (!pooled) db.execSQL("PRAGMA synchronous=FULL");
      return db;
    } catch (RuntimeException e) {
      db.close();
      throw e;
    }
  }

  static void check(SQLiteDatabase db, String pragma) {
    try (Cursor result = db.rawQuery("PRAGMA " + pragma, null)) {
      if (!result.moveToFirst() || !"ok".equals(result.getString(0)) || result.moveToNext()) {
        throw new SQLiteDatabaseCorruptException("Integrity check failed for " + db.getPath() + ". Restore from backup.");
      }
    }
  }

  public SQLiteDatabase db() { return database; }

  public void checkpoint() {
    try (Cursor result = database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
      if (!result.moveToFirst() || result.getInt(0) != 0) {
        throw new IllegalStateException("Could not checkpoint " + database.getPath());
      }
    }
  }

  @Override public void close() {
    if (!database.isOpen()) return;
    try { checkpoint(); } finally { database.close(); }
  }
}
