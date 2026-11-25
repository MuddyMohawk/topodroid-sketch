package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import io.requery.android.database.sqlite.SQLiteStatement;

/** Survey-list order in a single project database. Call key allocation inside the insert transaction. */
public final class ShotOrder {
  public static final String ASC = "ord, id";
  public static final String DESC = "ord DESC, id DESC";
  public static final String BOUNDARY = "(SELECT ord, id FROM shots WHERE id=?)";

  private ShotOrder() { }

  public static String append(SQLiteDatabase db) {
    try (Cursor row = db.rawQuery("SELECT ord FROM shots ORDER BY " + DESC + " LIMIT 1", null)) {
      return row.moveToFirst() ? OrderKey.after(row.getString(0)) : OrderKey.first();
    }
  }

  public static String before(SQLiteDatabase db, long id) {
    String[] args = {Long.toString(id)};
    try (Cursor row = db.rawQuery("SELECT ord FROM shots WHERE (ord,id) <= " + BOUNDARY
        + " ORDER BY " + DESC + " LIMIT 2", args)) {
      if (!row.moveToFirst()) throw new IllegalArgumentException("Missing insertion anchor " + id);
      String next = row.getString(0);
      return row.moveToNext() ? OrderKey.between(row.getString(0), next) : OrderKey.before(next);
    }
  }

  /** Used only when reading an entire legacy project whose IDs encode list position. */
  public static void initializeLegacyOrder(SQLiteDatabase db) {
    String key = OrderKey.first();
    try (Cursor rows = db.rawQuery("SELECT rowid FROM shots ORDER BY id, rowid", null);
         SQLiteStatement update = db.compileStatement("UPDATE shots SET ord=? WHERE rowid=?")) {
      while (rows.moveToNext()) {
        update.bindString(1, key);
        update.bindLong(2, rows.getLong(0));
        update.executeUpdateDelete();
        key = OrderKey.after(key);
      }
    }
  }
}
