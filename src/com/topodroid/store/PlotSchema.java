package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Stable drawing owners and sketch order inside a single project. */
public final class PlotSchema {
  private PlotSchema() { }

  private static final String COLUMNS = "id,name,type,status,start,view,xoffset,yoffset,zoom,azimuth,clino,"
      + "hide,nick,orientation,maxscrap,intercept,center_x,center_y,center_z,section_jpg_asset_id,section_png_asset_id";

  public static String appendOrder(SQLiteDatabase db) {
    try (Cursor row = db.rawQuery("SELECT ord FROM plot_live ORDER BY ord DESC,id DESC LIMIT 1", null)) {
      return row.moveToFirst() ? OrderKey.after(row.getString(0)) : OrderKey.first();
    }
  }

  static void rebuild(SQLiteDatabase db) {
    long plots = SchemaChecks.scalar(db,"SELECT count(*) FROM plots");
    long items = SchemaChecks.scalar(db,"SELECT count(*) FROM sketch_item");
    long revision = WriteTransaction.meta(db,"revision");
    SchemaChecks.reject(db,"SELECT rowid FROM plots WHERE typeof(id)!='integer' OR id<0 OR name IS NULL OR type IS NULL OR status IS NULL"
        +" OR surveyId IS NULL OR surveyId IS NOT (SELECT value FROM meta WHERE key='routing_sid') LIMIT 1","Invalid plot");
    SchemaChecks.reject(db,"SELECT min(rowid) FROM plots GROUP BY id HAVING count(*)>1 LIMIT 1","Duplicate plot ID");
    SchemaChecks.reject(db,"SELECT id FROM sketch_item WHERE plot_id NOT IN (SELECT id FROM plots) LIMIT 1","Missing plot for drawing item");
    List<String> report = new ArrayList<>();
    String values = SchemaChecks.copyColumns(db,"plots",COLUMNS,"1",report);
    db.execSQL("CREATE TABLE new_plot(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,type INTEGER NOT NULL,status INTEGER NOT NULL,"
        +"start TEXT,view TEXT,xoffset REAL,yoffset REAL,zoom REAL,azimuth REAL,clino REAL,hide TEXT,nick TEXT,"
        +"orientation INTEGER NOT NULL DEFAULT 0,maxscrap INTEGER NOT NULL DEFAULT 0,intercept REAL NOT NULL DEFAULT -1,"
        +"center_x REAL NOT NULL DEFAULT 0,center_y REAL NOT NULL DEFAULT 0,center_z REAL NOT NULL DEFAULT 0,"
        +"section_jpg_asset_id INTEGER REFERENCES asset(id),section_png_asset_id INTEGER REFERENCES asset(id),"
        +"ord TEXT NOT NULL CHECK(length(ord)>0),deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1))) STRICT");
    db.execSQL("INSERT INTO new_plot("+COLUMNS+",ord) SELECT "+values+",'"+OrderKey.first()+"' FROM plots");
    initializeOrder(db);
    db.execSQL("CREATE TABLE new_sketch_item (id INTEGER PRIMARY KEY, uuid BLOB NOT NULL UNIQUE,"
        +"lamport INTEGER NOT NULL,writer INTEGER NOT NULL REFERENCES replica(idx),vv BLOB,"
        +"deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)),local_seq INTEGER NOT NULL,"
        +"plot_id INTEGER NOT NULL REFERENCES plot(id) ON DELETE RESTRICT,scrap INTEGER NOT NULL,kind INTEGER NOT NULL,ord TEXT NOT NULL,"
        +"codec INTEGER NOT NULL,symbol TEXT,data BLOB NOT NULL,link_photo_id INTEGER,link_audio_id INTEGER,"
        +"link_plot_id INTEGER,link_station_id INTEGER,link_asset_id INTEGER REFERENCES asset(id)) STRICT");
    db.execSQL("INSERT INTO new_sketch_item SELECT * FROM sketch_item");
    if (SchemaChecks.scalar(db,"SELECT count(*) FROM new_plot") != plots
        || SchemaChecks.scalar(db,"SELECT count(*) FROM new_sketch_item") != items)
      throw new StoreException("Plot or drawing item count changed");
    db.execSQL("DROP TABLE sketch_item");
    db.execSQL("DROP TABLE plots");
    db.execSQL("ALTER TABLE new_plot RENAME TO plot");
    db.execSQL("ALTER TABLE new_sketch_item RENAME TO sketch_item");
    db.execSQL("CREATE VIEW plot_live AS SELECT * FROM plot WHERE deleted=0");
    db.execSQL("CREATE INDEX plot_order ON plot(ord,id)");
    db.execSQL("CREATE INDEX sketch_item_by_plot ON sketch_item(plot_id,scrap,ord)");
    SyncTables.createGuards(db,"sketch_item");
    SyncTables.createRevisionTriggers(db,"sketch_item");
    SyncTables.createRevisionTriggers(db,"plot");
    db.execSQL("UPDATE meta SET value=? WHERE key='revision'",new Object[]{revision});
    if (!report.isEmpty()) {
      String message = android.text.TextUtils.join(", ",report);
      db.execSQL("INSERT INTO meta(key,value) VALUES ('migration_report:8',?),('migration_notice:8',?)",new Object[]{message,message});
    }
  }

  private static void initializeOrder(SQLiteDatabase db) {
    LinkedHashSet<Long> remaining = new LinkedHashSet<>();
    try (Cursor ids = db.rawQuery("SELECT id FROM plots ORDER BY id",null)) {
      while (ids.moveToNext()) remaining.add(ids.getLong(0));
    }
    // A new project runs the migrations before the registry assigns its handle.
    if (remaining.isEmpty() && SchemaChecks.scalar(db,"SELECT count(*) FROM meta WHERE key='routing_sid'")==0) return;
    String key = "sketch_order:" + SurveySchema.routingId(db);
    String saved;
    try (Cursor row = db.query("configs",new String[]{"value"},"key=?",new String[]{key},null,null,null)) {
      saved = row.moveToFirst() ? row.getString(0) : null;
    }
    String position = OrderKey.first();
    for (long id : legacyOrder(saved,remaining)) {
      db.execSQL("UPDATE new_plot SET ord=? WHERE id=?",new Object[]{position,id});
      position = OrderKey.after(position);
    }
    db.delete("configs","key=?",new String[]{key});
  }

  public static List<Long> legacyOrder(String saved,java.util.Collection<Long> ids) {
    LinkedHashSet<Long> available = new LinkedHashSet<>(ids);
    LinkedHashSet<Long> ordered = new LinkedHashSet<>();
    if (saved!=null && saved.startsWith("1:")) {
      try {
        for (String token : saved.substring(2).split(",")) {
          if (token.isEmpty()) continue;
          long id = Long.parseLong(token);
          if (available.contains(id)) ordered.add(id);
        }
      } catch (NumberFormatException malformed) { ordered.clear(); }
    }
    ordered.addAll(available);
    return new ArrayList<>(ordered);
  }
}
