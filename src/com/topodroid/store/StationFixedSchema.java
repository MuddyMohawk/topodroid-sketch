package com.topodroid.store;

import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;
import static com.topodroid.store.SchemaChecks.*;

/** The last two survey-scoped tables. Station attributes retain their name and photo backlink. */
final class StationFixedSchema {
  private StationFixedSchema() { }

  private static final String STATION_FIELDS = "name,comment,flag,presentation,code,photoId";
  private static final String FIXED_FIELDS = "station,longitude,latitude,altitude,altimetric,comment,status,cs_name,"
      +"cs_longitude,cs_latitude,cs_altitude,source,cs_decimals,convergence,accuracy,accuracy_v,m_to_units,m_to_vunits";

  static void rebuild(SQLiteDatabase db) {
    List<String> report = new ArrayList<>();
    for (String table : new String[]{"stations","fixeds"}) {
      reject(db,"SELECT rowid FROM "+table+" WHERE surveyId IS NULL OR surveyId IS NOT "
          +"(SELECT value FROM meta WHERE key='routing_sid') LIMIT 1","Unexpected survey owner in "+table);
    }
    reject(db,"SELECT rowid FROM stations WHERE name IS NULL LIMIT 1","Missing station attribute name");
    reject(db,"SELECT min(rowid) FROM stations GROUP BY name HAVING count(*)>1 LIMIT 1","Duplicate station attribute name");
    String stationValues = copyColumns(db,"stations",STATION_FIELDS,"1",report);
    db.execSQL("CREATE TABLE new_stations(name TEXT NOT NULL PRIMARY KEY,comment TEXT,flag INTEGER NOT NULL DEFAULT 0,"
        +"presentation TEXT NOT NULL DEFAULT 'NIL',code TEXT NOT NULL DEFAULT 'NIL',photoId INTEGER NOT NULL DEFAULT 0) STRICT");
    db.execSQL("INSERT INTO new_stations("+STATION_FIELDS+") SELECT "+stationValues+" FROM stations");
    finish(db,"stations","stations");
    rebuildFixed(db,report);
    if (!report.isEmpty()) {
      String message = android.text.TextUtils.join(", ",report);
      db.execSQL("INSERT INTO meta(key,value) VALUES ('migration_report:10',?),('migration_notice:10',?)",new Object[]{message,message});
    }
  }

  private static void rebuildFixed(SQLiteDatabase db,List<String> report) {
    reject(db,"SELECT rowid FROM fixeds WHERE typeof(id)!='integer' OR id<-1 OR station IS NULL OR longitude IS NULL"
        +" OR latitude IS NULL OR altitude IS NULL OR altimetric IS NULL OR status IS NULL LIMIT 1","Invalid fixed point");
    db.execSQL("CREATE TABLE new_fixed(id INTEGER PRIMARY KEY AUTOINCREMENT,station TEXT NOT NULL,longitude REAL NOT NULL,"
        +"latitude REAL NOT NULL,altitude REAL NOT NULL,altimetric REAL NOT NULL,comment TEXT,status INTEGER NOT NULL,"
        +"cs_name TEXT,cs_longitude REAL,cs_latitude REAL,cs_altitude REAL,source INTEGER,cs_decimals INTEGER,"
        +"convergence REAL NOT NULL DEFAULT 0,accuracy REAL NOT NULL DEFAULT -1,accuracy_v REAL NOT NULL DEFAULT -1,"
        +"m_to_units REAL NOT NULL DEFAULT 1,m_to_vunits REAL NOT NULL DEFAULT 1) STRICT");
    String values = copyColumns(db,"fixeds",FIXED_FIELDS,"1",report);
    reject(db,"SELECT min(rowid) FROM fixeds WHERE id>=0 GROUP BY id HAVING count(*)>1 LIMIT 1","Duplicate fixed point ID");
    db.execSQL("INSERT INTO new_fixed(id,"+FIXED_FIELDS+") SELECT id,"+values+" FROM fixeds WHERE id>=0");
    // Released 0.44 ZIP imports wrote -1 for every fixed point. Reserve real IDs before allocating replacements.
    long placeholders = scalar(db,"SELECT count(*) FROM fixeds WHERE id=-1");
    if (placeholders>0) {
      db.execSQL("INSERT INTO new_fixed("+FIXED_FIELDS+") SELECT "+values+" FROM fixeds WHERE id=-1 ORDER BY rowid");
      report.add("Fixed points assigned new IDs: "+placeholders);
    }
    finish(db,"fixeds","fixed");
  }

  private static void finish(SQLiteDatabase db,String source,String target) {
    if (scalar(db,"SELECT count(*) FROM "+source)!=scalar(db,"SELECT count(*) FROM new_"+target))
      throw new StoreException("Row count changed rebuilding "+source);
    db.execSQL("DROP TABLE "+source);
    db.execSQL("ALTER TABLE new_"+target+" RENAME TO "+target);
    SyncTables.createRevisionTriggers(db,target);
  }
}
