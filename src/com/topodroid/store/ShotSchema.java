package com.topodroid.store;

import static com.topodroid.store.SchemaChecks.copyColumns;
import static com.topodroid.store.SchemaChecks.reject;
import static com.topodroid.store.SchemaChecks.scalar;

import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/** Rebuild the two measurement tables without changing stored shot IDs or their list order. */
final class ShotSchema {
  private ShotSchema() { }

  private static final String SHOT_COLUMNS = "id,fStation,tStation,distance,bearing,clino,roll,acceleration,magnetic,dip,"
      + "extend,flag,leg,status,comment,type,millis,color,stretch,address,rawMx,rawMy,rawMz,rawGx,rawGy,rawGz,idx,time,ord";
  private static final String ORIGINAL_COLUMNS = "distance,bearing,clino,depth,datamode";

  static void rebuild(SQLiteDatabase db) {
    long shots = scalar(db,"SELECT count(*) FROM shots");
    long originals = scalar(db,"SELECT count(*) FROM originals");
    for (String table : new String[]{"shots","originals"}) {
      reject(db,"SELECT rowid FROM "+table+" WHERE surveyId IS NULL OR surveyId IS NOT (SELECT value FROM meta WHERE key='routing_sid') LIMIT 1",
          "Unexpected survey owner in "+table);
    }
    reject(db,"SELECT rowid FROM shots WHERE typeof(id)!='integer' OR id<=0 OR ord IS NULL OR ord='' LIMIT 1","Invalid shot ID or order");
    reject(db,"SELECT min(rowid) FROM shots GROUP BY id HAVING count(*)>1 LIMIT 1","Duplicate shot ID");
    reject(db,"SELECT rowid FROM originals WHERE shotId IS NOT NULL AND typeof(shotId)!='integer' LIMIT 1","Invalid original shot ID");
    String parent = "(shotId IS NOT NULL AND shotId IN (SELECT id FROM shots))";
    long orphaned = scalar(db,"SELECT count(*) FROM originals WHERE NOT "+parent);
    List<String> report = new ArrayList<>();
    if (orphaned > 0) report.add("Original measurements without a shot: "+orphaned);
    String shotValues = copyColumns(db,"shots",SHOT_COLUMNS,"1",report);
    String originalValues = copyColumns(db,"originals",ORIGINAL_COLUMNS,parent,report);
    reject(db,"SELECT rowid FROM shots WHERE distance IS NULL OR bearing IS NULL OR clino IS NULL LIMIT 1","Missing shot measurement");
    db.execSQL("CREATE TABLE new_shot(id INTEGER PRIMARY KEY AUTOINCREMENT,fStation TEXT,tStation TEXT,"
        +"distance REAL NOT NULL,bearing REAL NOT NULL,clino REAL NOT NULL,roll REAL,acceleration REAL,magnetic REAL,"
        +"dip REAL,extend INTEGER,flag INTEGER,leg INTEGER,status INTEGER,comment TEXT,type INTEGER,millis INTEGER,"
        +"color INTEGER,stretch REAL NOT NULL DEFAULT 0,address TEXT NOT NULL DEFAULT '',"
        +"rawMx INTEGER NOT NULL DEFAULT 0,rawMy INTEGER NOT NULL DEFAULT 0,rawMz INTEGER NOT NULL DEFAULT 0,"
        +"rawGx INTEGER NOT NULL DEFAULT 0,rawGy INTEGER NOT NULL DEFAULT 0,rawGz INTEGER NOT NULL DEFAULT 0,"
        +"idx INTEGER NOT NULL DEFAULT 0,time INTEGER NOT NULL DEFAULT 0,ord TEXT NOT NULL CHECK(length(ord)>0)) STRICT");
    db.execSQL("INSERT INTO new_shot("+SHOT_COLUMNS+") SELECT "+shotValues+" FROM shots");
    db.execSQL("CREATE TABLE new_shot_original(id INTEGER PRIMARY KEY AUTOINCREMENT,"
        +"shot_id INTEGER NOT NULL REFERENCES shot(id) ON DELETE RESTRICT,distance REAL,bearing REAL,clino REAL,"
        +"depth REAL,datamode INTEGER NOT NULL DEFAULT 0) STRICT");
    db.execSQL("INSERT INTO new_shot_original(id,shot_id,"+ORIGINAL_COLUMNS+") SELECT rowid,shotId,"+originalValues
        +" FROM originals WHERE "+parent);
    if (scalar(db,"SELECT count(*) FROM new_shot") != shots
        || scalar(db,"SELECT count(*) FROM new_shot_original")+orphaned != originals)
      throw new StoreException("Shot or original measurement count changed");
    db.execSQL("DROP TABLE originals");
    db.execSQL("DROP TABLE shots");
    db.execSQL("ALTER TABLE new_shot RENAME TO shot");
    db.execSQL("ALTER TABLE new_shot_original RENAME TO shot_original");
    db.execSQL("CREATE INDEX shot_order ON shot(ord,id)");
    db.execSQL("CREATE INDEX shot_original_owner ON shot_original(shot_id)");
    SyncTables.createRevisionTriggers(db,"shot");
    SyncTables.createRevisionTriggers(db,"shot_original");
    if (!report.isEmpty()) {
      String message = android.text.TextUtils.join(", ",report);
      db.execSQL("INSERT INTO meta(key,value) VALUES ('migration_report:7',?),('migration_notice:7',?)",new Object[]{message,message});
    }
  }
}
