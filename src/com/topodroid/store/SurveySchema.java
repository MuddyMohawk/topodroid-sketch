package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;

/** Phase 10A. The singleton header and the catalog's temporary routing handle are separate identities. */
public final class SurveySchema {
  private SurveySchema() { }

  public static void updateHeader(Tx tx, ContentValues values) {
    if (tx.db().update("survey",values,"id=1",null) != 1) throw new StoreException("Missing survey header");
  }

  /** Retire after child surveyId columns, scoped setting keys and the standalone 3D reader no longer need it. */
  public static long routingId(SQLiteDatabase db) {
    try (Cursor row = db.rawQuery("SELECT value FROM meta WHERE key='routing_sid' AND typeof(value)='integer'", null)) {
      if (!row.moveToFirst() || row.getLong(0) <= 0) throw new StoreException("Missing project routing ID");
      return row.getLong(0);
    }
  }

  static void setRoutingId(SQLiteDatabase db, long sid) {
    if (sid <= 0) throw new IllegalArgumentException("Invalid project routing ID");
    db.execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES ('routing_sid',?)", new Object[]{sid});
  }

  private static long scalarLong(SQLiteDatabase db, String query) {
    try (Cursor row = db.rawQuery(query, null)) {
      if (!row.moveToFirst()) throw new StoreException("Missing migration value");
      return row.getLong(0);
    }
  }

  private static void reject(SQLiteDatabase db, String sql, String problem) {
    try (Cursor row = db.rawQuery(sql, null)) {
      if (row.moveToFirst()) throw new StoreException(problem + " at row " + row.getLong(0));
    }
  }

  private static void requireType(SQLiteDatabase db, String table, String field, String types) {
    reject(db, "SELECT rowid FROM " + table + " WHERE " + field + " IS NOT NULL AND typeof(" + field
        + ") NOT IN (" + types + ") LIMIT 1", "Invalid " + table + "." + field);
  }

  static void rebuild(SQLiteDatabase db, boolean newDatabase) {
    long headers = scalarLong(db,"SELECT count(*) FROM surveys");
    long settings = scalarLong(db,"SELECT count(*) FROM configs");
    if (headers == 0 && !newDatabase)
      throw new StoreException("Missing survey header in existing project");
    reject(db,"SELECT rowid FROM surveys ORDER BY rowid LIMIT 1 OFFSET 1","Extra survey header");
    reject(db,"SELECT rowid FROM surveys WHERE typeof(id)!='integer' OR id<=0 OR name IS NULL",
        "Missing or invalid survey identity");
    for (String field : new String[]{"name","day","team","comment","init_station","note"})
      requireType(db,"surveys",field,"'text'");
    for (String field : new String[]{"xsections","datamode","extend","created","immutable"})
      requireType(db,"surveys",field,"'integer'");
    requireType(db,"surveys","declination","'real','integer'");
    requireType(db,"configs","key","'text'");
    requireType(db,"configs","value","'text'");
    reject(db,"SELECT min(rowid) FROM configs GROUP BY key HAVING key IS NULL OR count(*)>1",
        "Missing or duplicate project setting key");

    long created = scalarLong(db,"SELECT count(*) FROM surveys WHERE created IS NULL");
    long immutable = scalarLong(db,"SELECT count(*) FROM surveys WHERE immutable IS NULL");
    db.execSQL("CREATE TABLE new_survey(id INTEGER PRIMARY KEY CHECK(id=1), name TEXT NOT NULL,"
        + "day TEXT,team TEXT,comment TEXT,declination REAL,init_station TEXT,xsections INTEGER,"
        + "datamode INTEGER,extend INTEGER,created INTEGER NOT NULL DEFAULT 0,"
        + "immutable INTEGER NOT NULL DEFAULT 0,note TEXT) STRICT");
    if (headers == 1) {
      setRoutingId(db,scalarLong(db,"SELECT id FROM surveys"));
      db.execSQL("INSERT INTO new_survey SELECT 1,name,day,team,comment,declination,init_station,"
          + "xsections,datamode,extend,coalesce(created,0),coalesce(immutable,0),note FROM surveys");
    }
    db.execSQL("CREATE TABLE new_configs(key TEXT PRIMARY KEY,value TEXT) STRICT");
    db.execSQL("INSERT INTO new_configs SELECT key,value FROM configs");
    if (headers != scalarLong(db,"SELECT count(*) FROM new_survey") || settings != scalarLong(db,"SELECT count(*) FROM new_configs"))
      throw new StoreException("Survey or settings row count changed");
    db.execSQL("DROP TABLE surveys");
    db.execSQL("DROP TABLE configs");
    db.execSQL("ALTER TABLE new_survey RENAME TO survey");
    db.execSQL("ALTER TABLE new_configs RENAME TO configs");
    SyncTables.createRevisionTriggers(db,"survey");
    SyncTables.createRevisionTriggers(db,"configs");
    if (created + immutable > 0) {
      String report = "Applied default 0 to missing survey values (created: " + created + ", immutable: " + immutable + ").";
      db.execSQL("INSERT INTO meta(key,value) VALUES ('migration_report:6',?),('migration_notice:6',?)",
          new Object[]{report,report});
    }
  }
}
