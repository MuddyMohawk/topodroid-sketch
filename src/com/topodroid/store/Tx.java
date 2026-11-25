package com.topodroid.store;

import android.content.ContentValues;
import io.requery.android.database.sqlite.SQLiteDatabase;

public interface Tx {
  long insert(String table, ContentValues values);
  /** Publish a file-backed asset using the identity already allocated for its immutable file. */
  long insertAsset(java.util.UUID identity, ContentValues values);
  void update(String table, long id, ContentValues values);
  void remove(String table, long id);
  void restore(String table, long id);
  /** For reads and writes to tables outside the sync registry. */
  SQLiteDatabase db();
}
