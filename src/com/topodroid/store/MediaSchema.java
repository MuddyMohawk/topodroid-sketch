package com.topodroid.store;

import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/** Media roles describe how an attachment is used. The nullable keys identify its owner. */
final class MediaSchema {
  private MediaSchema() { }

  static void rebuild(SQLiteDatabase db) {
    List<String> report = new ArrayList<>();
    rebuild(db,"photo","id,status,title,date,comment,camera,code,reftype,format,asset_id",
        "status INTEGER NOT NULL DEFAULT 0,title TEXT,date TEXT,comment TEXT,camera INTEGER NOT NULL DEFAULT 0,"
        +"code TEXT NOT NULL DEFAULT 'NIL',format INTEGER NOT NULL DEFAULT 0,asset_id INTEGER REFERENCES asset(id)",report);
    rebuild(db,"audio","id,date,reftype,asset_id","date TEXT,asset_id INTEGER REFERENCES asset(id)",report);
    rebuild(db,"sensor","id,status,title,date,comment,type,value,reftype",
        "status INTEGER NOT NULL DEFAULT 0,title TEXT,date TEXT,comment TEXT,type TEXT,value TEXT",report);
    if (!report.isEmpty()) {
      String message = android.text.TextUtils.join(", ",report);
      db.execSQL("INSERT INTO meta(key,value) VALUES ('migration_report:9',?),('migration_notice:9',?)",new Object[]{message,message});
    }
  }

  private static void rebuild(SQLiteDatabase db,String table,String columns,String payload,List<String> report) {
    String old = table+"s";
    long count = SchemaChecks.scalar(db,"SELECT count(*) FROM "+old);
    SchemaChecks.reject(db,"SELECT rowid FROM "+old+" WHERE typeof(id)!='integer' OR id<0 OR surveyId IS NULL"
        +" OR surveyId IS NOT (SELECT value FROM meta WHERE key='routing_sid') OR reftype NOT BETWEEN 0 AND 4"
        +" OR (shotId IS NOT NULL AND typeof(shotId)!='integer') LIMIT 1","Invalid "+old+" identity or reference");
    SchemaChecks.reject(db,"SELECT min(rowid) FROM "+old+" GROUP BY id HAVING count(*)>1 LIMIT 1","Duplicate "+table+" ID");
    String values = SchemaChecks.copyColumns(db,old,columns,"1",report);
    db.execSQL("CREATE TABLE "+table+"(id INTEGER PRIMARY KEY AUTOINCREMENT,"+payload+","
        +"reftype INTEGER NOT NULL DEFAULT 0 CHECK(reftype BETWEEN 0 AND 4),"
        +"shot_id INTEGER REFERENCES shot(id) ON DELETE RESTRICT,plot_id INTEGER REFERENCES plot(id) ON DELETE RESTRICT,station_id INTEGER,"
        +"CHECK((shot_id IS NOT NULL)+(plot_id IS NOT NULL)+(station_id IS NOT NULL)<=1),"
        +"CHECK(shot_id IS NULL OR reftype=1),CHECK(plot_id IS NULL OR reftype IN (2,3)),CHECK(station_id IS NULL OR reftype=4)) STRICT");
    db.execSQL("INSERT INTO "+table+"("+columns+",shot_id,plot_id,station_id) SELECT "+values
        +",CASE WHEN reftype=1 THEN (SELECT id FROM shot WHERE id=m.shotId) END"
        +",CASE WHEN reftype IN (2,3) THEN (SELECT id FROM plot WHERE id=m.shotId) END"
        +",CASE WHEN reftype=4 THEN shotId END FROM "+old+" m");
    if (SchemaChecks.scalar(db,"SELECT count(*) FROM "+table)!=count) throw new StoreException("Changed "+table+" count");
    long missing = SchemaChecks.scalar(db,"SELECT count(*) FROM "+table+" WHERE (reftype=1 AND shot_id IS NULL)"
        +" OR (reftype IN (2,3) AND plot_id IS NULL)");
    long undefined = SchemaChecks.scalar(db,"SELECT count(*) FROM "+old+" WHERE coalesce(reftype,0)=0 AND shotId!=0");
    if (missing>0) report.add(table+" missing owners detached: "+missing);
    if (undefined>0) report.add(table+" undefined owners detached: "+undefined);
    db.execSQL("DROP TABLE "+old);
    db.execSQL("CREATE INDEX "+table+"_shot ON "+table+"(shot_id) WHERE shot_id IS NOT NULL");
    db.execSQL("CREATE INDEX "+table+"_plot ON "+table+"(plot_id) WHERE plot_id IS NOT NULL");
    SyncTables.createRevisionTriggers(db,table);
  }
}
