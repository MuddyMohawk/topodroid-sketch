package com.topodroid.store;

import android.database.Cursor;
import android.text.TextUtils;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/** Give converted survey rows a permanent identity while preserving their local references. */
final class IdentitySchema {
  private IdentitySchema() { }

  private static final String HEADER = "uuid BLOB NOT NULL UNIQUE CHECK(length(uuid)=16),"
      + "lamport INTEGER NOT NULL,writer INTEGER NOT NULL REFERENCES replica(idx),vv BLOB,local_seq INTEGER NOT NULL,";
  private static final String DELETED = "deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)),";
  private static final String STATIONS = "id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,comment TEXT,"
      + "flag INTEGER NOT NULL DEFAULT 0,presentation TEXT NOT NULL DEFAULT 'NIL',"
      + "code TEXT NOT NULL DEFAULT 'NIL',photoId INTEGER NOT NULL DEFAULT 0) STRICT";

  static void rebuild(SQLiteDatabase db) {
    db.execSQL("DROP VIEW plot_live");
    // Empty new projects acquire their first version on the first actual survey write.
    boolean populated = false;
    for (String table : SyncTables.SURVEY) {
      if (SchemaChecks.scalar(db,"SELECT EXISTS(SELECT 1 FROM "+table+")")!=0) { populated=true; break; }
    }
    long clock = WriteTransaction.meta(db,"lamport");
    long sequence = WriteTransaction.meta(db,"local_seq");
    if (populated) {
      clock = advance(db,"lamport",clock);
      sequence = advance(db,"local_seq",sequence);
    }
    long self = WriteTransaction.meta(db,"self_replica");
    for (String table : SyncTables.SURVEY) rebuildTable(db,table,clock,sequence,self);
    splitSettings(db);
    db.execSQL("CREATE INDEX shot_order ON shot(ord,uuid)");
    db.execSQL("CREATE UNIQUE INDEX stations_live_name ON stations(name) WHERE deleted=0");
    for (String table : SyncTables.SURVEY) {
      SyncTables.createGuards(db,table);
      SyncTables.createRevisionTriggers(db,table);
      createLiveView(db,table);
    }
    createLiveView(db,"asset");
    createLiveView(db,"sketch_item");
  }

  private static void splitSettings(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE local_state(key TEXT PRIMARY KEY,value TEXT) STRICT");
    try (Cursor rows = db.rawQuery("SELECT key,value FROM configs",null)) {
      while (rows.moveToNext()) {
        String key = rows.getString(0);
        String value = rows.getString(1);
        long owner = ProjectConfig.owner(key);
        if (owner<=0) {
          // Registration publishes these to the catalog after this project commits.
          db.execSQL("INSERT INTO meta(key,value) VALUES(?,?)",new Object[]{"pending_catalog:"+key,value});
          continue;
        }
        if (owner!=SurveySchema.routingId(db)) throw new StoreException("Unexpected survey owner for setting "+key);
        Long plot = ProjectConfig.sectionPlot(key);
        if (plot!=null) {
          android.content.ContentValues choice = new android.content.ContentValues();
          choice.put("section_refs",value);
          if (db.update("plot",choice,"id=?",new String[]{Long.toString(plot)})!=1)
            throw new StoreException("Missing plot for legacy section setting "+key);
        } else {
          String local = ProjectConfig.localKey(key);
          // These three pointers belong only to the discontinued 0.43 Sketch backup prototype.
          if (local.equals("backup.head") || local.equals("backup.branch") || local.equals("backup.identity")) continue;
          db.execSQL("INSERT INTO local_state(key,value) VALUES(?,?)",new Object[]{local,value});
        }
      }
    }
    db.execSQL("DROP TABLE configs");
    db.delete("meta","key='routing_sid'",null);
  }

  private static long advance(SQLiteDatabase db,String counter,long previous) {
    if (previous == Long.MAX_VALUE) throw new StoreException("Project counter exhausted: " + counter);
    db.execSQL("UPDATE meta SET value=? WHERE key=?",new Object[]{previous+1,counter});
    return previous+1;
  }

  private static void createLiveView(SQLiteDatabase db,String table) {
    db.execSQL("CREATE VIEW "+table+"_live AS SELECT * FROM "+table+" WHERE deleted=0");
  }

  private static void rebuildTable(SQLiteDatabase db,String table,long clock,long sequence,long self) {
    boolean plot = table.equals("plot");
    boolean stations = table.equals("stations");
    List<String> indices = new ArrayList<>();
    try (Cursor rows = db.rawQuery("SELECT sql FROM sqlite_master WHERE type='index' AND tbl_name=?"
        +" AND sql IS NOT NULL AND name!='shot_order'",new String[]{table})) {
      while (rows.moveToNext()) indices.add(rows.getString(0));
    }
    // The previous strict DDL already specifies all payload checks and foreign keys.
    String payload;
    try (Cursor ddl = db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})) {
      if (!ddl.moveToFirst()) throw new StoreException("Missing project table " + table);
      String source = ddl.getString(0);
      payload = stations ? STATIONS : source.substring(source.indexOf('(')+1);
    }
    db.execSQL("CREATE TABLE new_"+table+"("+HEADER+(plot ? "section_refs TEXT," : DELETED)+payload);
    List<String> names = new ArrayList<>();
    try (Cursor columns = db.rawQuery("PRAGMA table_info("+table+")",null)) {
      while (columns.moveToNext()) names.add(SyncTables.identifier(columns.getString(1)));
    }
    String fields = TextUtils.join(",",names);
    long count = SchemaChecks.scalar(db,"SELECT count(*) FROM "+table);
    long highWater = SchemaChecks.scalar(db,"SELECT coalesce(max(seq),0) FROM sqlite_sequence WHERE name='"+table+"'");
    String identity = "randomblob(16)";
    String orderMapping = "";
    // A previous build used the local ID to order tied keys. Assign the random UUIDs in
    // that same order so merely opening a survey cannot change its exported readings.
    if (table.equals("shot") && SchemaChecks.scalar(db,"SELECT EXISTS(SELECT 1 FROM shot GROUP BY ord HAVING count(*)>1)")==1) {
      orderMapping = "WITH ids AS MATERIALIZED (SELECT id,ord,randomblob(16) AS identity FROM shot),"
          + " positions AS (SELECT id,ord,row_number() OVER (PARTITION BY ord ORDER BY id) AS pos FROM ids),"
          + " identities AS (SELECT identity,ord,row_number() OVER (PARTITION BY ord ORDER BY identity) AS pos FROM ids),"
          + " by_id AS (SELECT id,identity FROM positions JOIN identities USING(ord,pos)) ";
      identity = "(SELECT identity FROM by_id WHERE by_id.id=shot.id)";
    }
    db.execSQL(orderMapping+"INSERT INTO new_"+table+"(uuid,lamport,local_seq,writer,"+(stations?"id,":"")+fields+")"
        +" SELECT "+identity+",?,?,?,"+(stations?"rowid,":"")+fields+" FROM "+table,new Object[]{clock,sequence,self});
    if (SchemaChecks.scalar(db,"SELECT count(*) FROM new_"+table) != count)
      throw new StoreException("Row count changed rebuilding "+table);
    db.execSQL("DROP TABLE "+table);
    db.execSQL("ALTER TABLE new_"+table+" RENAME TO "+table);
    // A camera may already hold an allocated ID for a row it has not saved yet.
    if (highWater>0) db.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",new Object[]{highWater,table});
    for (String index : indices) db.execSQL(index);
  }
}
