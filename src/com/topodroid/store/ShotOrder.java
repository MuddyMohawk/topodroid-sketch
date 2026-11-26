package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import io.requery.android.database.sqlite.SQLiteStatement;

/** Survey-list order in a single project database. Call key allocation inside the insert transaction. */
public final class ShotOrder {
  public static final String ASC = "ord, uuid";
  public static final String DESC = "ord DESC, uuid DESC";
  public static final String BOUNDARY = "(SELECT ord, uuid FROM shot_live WHERE id=?)";

  private ShotOrder() { }

  public static String append(SQLiteDatabase db) {
    try (Cursor row = db.rawQuery("SELECT ord FROM shot_live ORDER BY " + DESC + " LIMIT 1", null)) {
      return row.moveToFirst() ? OrderKey.after(row.getString(0)) : OrderKey.first();
    }
  }

  public static String before(Tx tx, long id) {
    SQLiteDatabase db = tx.db();
    String[] args = {Long.toString(id)};
    try (Cursor row = db.rawQuery("SELECT ord FROM shot_live WHERE (ord,uuid) <= " + BOUNDARY
        + " ORDER BY " + DESC + " LIMIT 2", args)) {
      if (!row.moveToFirst()) throw new IllegalArgumentException("Missing insertion anchor " + id);
      String next = row.getString(0);
      if (!row.moveToNext()) return OrderKey.before(next);
      String previous = row.getString(0);
      if (!previous.equals(next)) return OrderKey.between(previous,next);
    }
    // Make room inside a tie without disturbing the UUID order of its remaining members.
    java.util.List<Long> suffix = new java.util.ArrayList<>();
    String key;
    try (Cursor tied = db.rawQuery("SELECT id,ord FROM shot_live WHERE ord=(SELECT ord FROM shot_live WHERE id=?)"
        +" AND (ord,uuid)>="+BOUNDARY+" ORDER BY "+ASC,new String[]{args[0],args[0]})) {
      if (!tied.moveToFirst()) throw new IllegalArgumentException("Missing insertion anchor "+id);
      key = tied.getString(1);
      do { suffix.add(tied.getLong(0)); } while (tied.moveToNext());
    }
    String upper;
    try (Cursor following = db.rawQuery("SELECT ord FROM shot_live WHERE ord>? ORDER BY "+ASC+" LIMIT 1",new String[]{key})) {
      upper = following.moveToFirst() ? following.getString(0) : null;
    }
    String inserted = upper==null ? OrderKey.after(key) : OrderKey.between(key,upper);
    String position = inserted;
    for (long member : suffix) {
      position = upper==null ? OrderKey.after(position) : OrderKey.between(position,upper);
      android.content.ContentValues change = new android.content.ContentValues();
      change.put("ord",position);
      tx.update("shot",member,change);
    }
    return inserted;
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
