package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

final class WriteTransaction implements Tx {
  private static final Set<String> RESERVED = new HashSet<>(Arrays.asList(
      "id", "rowid", "_rowid_", "oid", "uuid", "writer", "lamport", "vv", "deleted", "local_seq"));
  private final SQLiteDatabase database;
  private final SyncTables tables;
  private final Thread owner = Thread.currentThread();
  private boolean active = true;
  private long lamport, sequence;
  private int self;
  StoreException failure;
  boolean shotWrite;

  WriteTransaction(SQLiteDatabase database, SyncTables tables) { this.database = database; this.tables = tables; }
  void finish() { active = false; }
  StoreException failed(Throwable error) {
    if (failure == null) failure = StoreException.wrap(error);
    return failure;
  }

  @Override public SQLiteDatabase db() {
    if (owner != Thread.currentThread() || !active) throw new StoreException("Transaction is outside its write callback");
    if (failure != null) throw failure;
    return database;
  }

  static long meta(SQLiteDatabase db, String key) {
    try (Cursor c = db.rawQuery("SELECT value FROM meta WHERE key=?", new String[]{key})) {
      if (!c.moveToFirst() || c.getType(0) != Cursor.FIELD_TYPE_INTEGER || c.getLong(0) < 0)
        throw new StoreException("Missing or invalid project counter: " + key);
      return c.getLong(0);
    }
  }

  private long advance(String key, long prior) {
    if (prior == Long.MAX_VALUE) throw new StoreException("Project counter exhausted: " + key);
    database.execSQL("UPDATE meta SET value=? WHERE key=?", new Object[]{prior+1, key});
    return prior+1;
  }

  private void stamp(ContentValues values) {
    if (lamport == 0) {
      long index = meta(database, "self_replica");
      if (index > Integer.MAX_VALUE) throw new StoreException("Replica index exceeds the stored vector format");
      self = (int)index;
      lamport = advance("lamport", meta(database, "lamport"));
      sequence = meta(database, "local_seq");
    }
    sequence = advance("local_seq", sequence);
    values.put("lamport", lamport);
    values.put("writer", self);
    values.put("local_seq", sequence);
  }

  private ContentValues columns(String table, ContentValues supplied) {
    tables.require(table);
    if ("shot".equals(table)) shotWrite=true;
    for (String key : supplied.keySet()) {
      SyncTables.identifier(key);
      if (RESERVED.contains(key.toLowerCase(Locale.ROOT))) throw new StoreException("Reserved row column: " + key);
    }
    return new ContentValues(supplied);
  }

  @Override public long insert(String table, ContentValues supplied) {
    return insert(table, supplied, Uuids.random(),null);
  }

  @Override public long insertAsset(java.util.UUID identity, ContentValues supplied) {
    return insert("asset", supplied, Uuids.toBytes(identity),null);
  }

  @Override public long insertWithId(String table,long id,ContentValues supplied) {
    db();
    if (!SyncTables.isSurveyTable(table) || id<0) throw failed(new StoreException("Invalid explicit local ID for "+table));
    return insert(table,supplied,Uuids.random(),id);
  }

  private long insert(String table, ContentValues supplied, byte[] identity,Long id) {
    db();
    try {
      ContentValues values = columns(table, supplied);
      stamp(values);
      if (id!=null) values.put("id",id);
      values.put("uuid", identity);
      values.putNull("vv");
      values.put("deleted", 0);
      return database.insertOrThrow(table, null, values);
    } catch (RuntimeException error) { throw failed(error); }
  }

  @Override public void update(String table, long id, ContentValues values) { change(table, id, values, null); }
  @Override public void remove(String table, long id) { change(table, id, new ContentValues(), 1); }
  @Override public void remove(String table, long id, ContentValues changes) { change(table,id,changes,1); }
  @Override public void restore(String table, long id) { change(table, id, new ContentValues(), 0); }

  private void change(String table, long id, ContentValues supplied, Integer deletion) {
    db();
    try {
      ContentValues values = columns(table, supplied);
      String[] row = {Long.toString(id)};
      try (Cursor c = database.rawQuery("SELECT writer,lamport,vv,deleted FROM " + table + " WHERE id=?", row)) {
        if (!c.moveToFirst()) throw new StoreException("Missing row " + id + " in " + table);
        if (deletion == null && c.getInt(3) != 0) throw new StoreException("Cannot update deleted row " + id);
        stamp(values);
        int writer = c.getInt(0);
        if (c.isNull(2) && writer == self) values.putNull("vv");
        else {
          byte[] stored = c.isNull(2) ? null : c.getBlob(2);
          values.put("vv", VersionVector.of(stored, writer, c.getLong(1)).with(self, lamport).encode());
        }
      }
      if (deletion != null) values.put("deleted", deletion);
      if (database.update(table, values, "id=?", row) != 1) throw new StoreException("Could not update row " + id);
    } catch (RuntimeException error) { throw failed(error); }
  }
}
