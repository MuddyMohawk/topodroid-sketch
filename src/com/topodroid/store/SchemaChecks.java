package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/** Check counts, types and documented defaults before SQLite applies affinity to a rebuilt table. */
final class SchemaChecks {
  private SchemaChecks() { }

  static long scalar(SQLiteDatabase db,String sql) {
    try (Cursor row = db.rawQuery(sql,null)) {
      if (!row.moveToFirst()) throw new StoreException("Missing migration count");
      return row.getLong(0);
    }
  }

  static void reject(SQLiteDatabase db,String query,String problem) {
    try (Cursor row = db.rawQuery(query,null)) {
      if (row.moveToFirst()) throw new StoreException(problem + " at row " + row.getLong(0));
    }
  }

  // Validate the original storage class before SQLite can apply affinity to the copy.
  static String copyColumns(SQLiteDatabase db,String table,String columns,String filter,List<String> report) {
    List<String> expressions = new ArrayList<>();
    try (Cursor schema = db.rawQuery("PRAGMA table_info("+table+")",null)) {
      for (String col : columns.split(",")) {
        schema.moveToPosition(-1);
        while (schema.moveToNext() && !col.equals(schema.getString(1))) { }
        if (schema.isAfterLast()) throw new StoreException("Missing "+table+"."+col);
        String type = schema.getString(2);
        String allowed = type.equals("REAL") ? "'real','integer'" : type.equals("TEXT") ? "'text'" : "'integer'";
        reject(db,"SELECT rowid FROM "+table+" WHERE "+filter+" AND "+col+" IS NOT NULL AND typeof("+col+") NOT IN ("+allowed+") LIMIT 1",
            "Invalid "+table+"."+col);
        String defaultValue = schema.getString(4);
        // The legacy DDL used the unquoted text literal NIL for photo.code.
        if (type.equals("TEXT") && "NIL".equals(defaultValue)) defaultValue = "'NIL'";
        if (defaultValue == null || col.equals("ord")) {
          expressions.add(col);
        } else {
          long nulls = scalar(db,"SELECT count(*) FROM "+table+" WHERE "+filter+" AND "+col+" IS NULL");
          if (nulls > 0) report.add(table+"."+col+" defaulted: "+nulls);
          expressions.add("coalesce("+col+","+defaultValue+")");
        }
      }
    }
    return android.text.TextUtils.join(",",expressions);
  }
}
