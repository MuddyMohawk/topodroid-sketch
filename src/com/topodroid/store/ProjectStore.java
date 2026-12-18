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

/** Owns the connections for one installed project or one private conversion target. */
public final class ProjectStore implements Closeable {
  public static final String FILE_NAME = "project.sqlite";
  private final SQLiteDatabase database;
  private final SketchSaveQueue sketchSaves = new SketchSaveQueue();
  final SyncTables syncedTables = new SyncTables();
  private final ThreadLocal<WriteTransaction> writer = new ThreadLocal<>();
  private final ThreadLocal<SQLiteDatabase> reader = new ThreadLocal<>();

  public interface TxBody<T> { T run(Tx tx) throws Exception; }
  public interface ReadBody<T> { T run(SQLiteDatabase db); }

  // Android's default corruption handler can delete the file. A field project must survive a failed open.
  static final DatabaseErrorHandler PRESERVE_FILE = db -> {
    throw new SQLiteDatabaseCorruptException("Damaged database " + db.getPath() + ". Restore from backup.");
  };

  private ProjectStore(SQLiteDatabase database) { this.database = database; }

  public static ProjectStore create(File file, String appVersion, String legacySource) throws IOException {
    return create(file,appVersion,legacySource,Migrations.VERSION);
  }

  static ProjectStore createForLegacyCopy(File file, String appVersion, String legacySource) throws IOException {
    // Copy the original table shapes, then run the same strict migration as an existing project.
    return create(file,appVersion,legacySource,5);
  }

  private static ProjectStore create(File file, String appVersion, String legacySource, int target) throws IOException {
    if (!file.createNewFile()) throw new IOException("Project file already exists: " + file);
    SQLiteDatabase db = null;
    try {
      int flags = SQLiteDatabase.OPEN_READWRITE;
      if (legacySource == null) flags |= SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
      db = configure(file, flags);
      Migrations.apply(db,target);
      ContentValues identity = new ContentValues();
      identity.put("key", "project_uuid");
      identity.put("value", Uuids.random());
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
      configureReader(reader);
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

  /** Nested project helpers on a reader thread must see the same committed state. */
  public SQLiteDatabase db() {
    SQLiteDatabase snapshot = reader.get();
    return snapshot == null ? database : snapshot;
  }

  public SketchSaveQueue sketchSaves() { return sketchSaves; }

  public void observeBackupTiming(BackupTrace trace) { sketchSaves.trace=trace; }
  public BackupTrace backupTrace() { return sketchSaves.trace; }

  /** Write a standalone database image including pending drawing edits. */
  public void snapshotTo(File target) {
    requireIndependentTransaction();
    sketchSaves.flush();
    // VACUUM INTO starts its own read transaction. Keep that work off the active writer connection.
    database.acquireReference();
    try (SQLiteDatabase source = independentReader()) {
      source.execSQL("VACUUM INTO ?", new Object[]{target.getAbsolutePath()});
    } finally { database.releaseReference(); }
  }

  /** Give future edits to a restored copy their own author while retaining its history. */
  public void adoptAsNewReplica() {
    requireIndependentTransaction();
    write(tx -> {
      ContentValues replica = new ContentValues();
      replica.put("uuid", Uuids.random());
      replica.put("name", android.os.Build.MODEL);
      long index = tx.db().insertOrThrow("replica", null, replica);
      ContentValues self = new ContentValues();
      self.put("value", index);
      if (tx.db().update("meta", self, "key='self_replica'", null) != 1)
        throw new StoreException("Project has no current replica");
      return null;
    });
  }

  private void requireIndependentTransaction() {
    if (database.inTransaction() || reader.get() != null)
      throw new StoreException("Operation requires its own project transaction");
  }

  private static void configureReader(SQLiteDatabase db) {
    db.execSQL("PRAGMA foreign_keys=ON");
    db.execSQL("PRAGMA synchronous=FULL");
  }

  public long revision() {
    SQLiteDatabase snapshot = reader.get();
    return WriteTransaction.meta(snapshot == null ? database : snapshot, "revision");
  }

  public <T> T write(TxBody<T> body) {
    WriteTransaction tx = writer.get();
    if (tx != null) {
      try {
        tx.db();
        return body.run(tx);
      } catch (Throwable error) { throw tx.failed(error); }
    }
    tx = new WriteTransaction(database, syncedTables);
    BackupTrace trace=sketchSaves.trace;
    long started=trace==null?0:BackupTrace.now();
    boolean committed=false;
    try {
      if (reader.get() != null) throw new StoreException("Cannot promote a read snapshot to a writer");
      database.beginTransactionNonExclusive();
      try {
        writer.set(tx);
        T result = body.run(tx);
        if (tx.failure != null) throw tx.failure;
        database.setTransactionSuccessful();
        return result;
      } catch (Throwable error) {
        throw tx.failed(error);
      } finally {
        tx.finish();
        writer.remove();
        try { database.endTransaction(); }
        catch (RuntimeException endFailure) {
          if (tx.failure == null) throw endFailure;
          tx.failure.addSuppressed(endFailure);
        }
        committed=tx.failure==null;
      }
    } catch (Throwable error) {
      throw StoreException.reported(error);
    } finally {
      if (trace!=null && tx.shotWrite) trace.event("shot_transaction",started,committed?"saved":"failed");
    }
  }

  private SQLiteDatabase independentReader() {
    SQLiteDatabase source = SQLiteDatabase.openDatabase(database.getPath(),null,SQLiteDatabase.OPEN_READONLY,PRESERVE_FILE);
    try {
      configureReader(source);
      return source;
    } catch (RuntimeException e) {
      source.close();
      throw e;
    }
  }

  public <T> T read(ReadBody<T> body) {
    WriteTransaction tx = writer.get();
    if (tx != null) return body.run(tx.db());
    SQLiteDatabase nested = reader.get();
    if (nested != null) return body.run(nested);
    // The binding pins deferred transactions to a primary handle. A separate read-only
    // handle gives this snapshot its own connection while the project writer proceeds.
    database.acquireReference();
    try (SQLiteDatabase snapshot = independentReader()) {
      snapshot.beginTransactionDeferred();
      try {
        reader.set(snapshot);
        T result = body.run(snapshot);
        snapshot.setTransactionSuccessful();
        return result;
      } finally {
        reader.remove();
        snapshot.endTransaction();
      }
    } finally { database.releaseReference(); }
  }

  public void checkpoint() {
    try (Cursor result = database.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
      if (!result.moveToFirst() || result.getInt(0) != 0) {
        throw new IllegalStateException("Could not checkpoint " + database.getPath());
      }
    }
  }

  @Override public void close() {
    if (!database.isOpen()) return;
    sketchSaves.close();
    try { checkpoint(); } finally { database.close(); }
  }
}
