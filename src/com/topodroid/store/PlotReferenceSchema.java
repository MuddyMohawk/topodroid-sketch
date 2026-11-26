package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import android.text.TextUtils;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Project schema 13. Station numbers in legacy media rows were never project station identities. */
final class PlotReferenceSchema {
  private PlotReferenceSchema() { }
  private static final String HEADER="uuid BLOB NOT NULL UNIQUE CHECK(length(uuid)=16),lamport INTEGER NOT NULL,"
      +"writer INTEGER NOT NULL REFERENCES replica(idx),vv BLOB,local_seq INTEGER NOT NULL,"
      +"deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1))";

  static void rebuild(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE plot_hidden_station(id INTEGER PRIMARY KEY AUTOINCREMENT,"+HEADER
        +",plot_id INTEGER NOT NULL REFERENCES plot(id),station_id INTEGER NOT NULL REFERENCES station(id),"
        +"role INTEGER NOT NULL CHECK(role BETWEEN 0 AND 3),position INTEGER NOT NULL CHECK(position>=0),prefix TEXT NOT NULL) STRICT");
    db.execSQL("CREATE INDEX plot_members ON plot_hidden_station(plot_id,role,position,uuid)");
    live(db,"plot_hidden_station");
    plots(db);
    fixed(db);
    for (String table : new String[]{"photo","audio","sensor"}) media(db,table);
    for (String table : new String[]{"plot","fixed","photo","audio","sensor","plot_hidden_station"}) {
      SyncTables.createGuards(db,table);
      SyncTables.createRevisionTriggers(db,table);
    }
  }

  private static void live(SQLiteDatabase db,String table) {
    db.execSQL("CREATE VIEW "+table+"_live AS SELECT * FROM "+table+" WHERE deleted=0");
  }

  private static List<String> columns(SQLiteDatabase db,String table,String... omit) {
    List<String> names=new ArrayList<>();
    try (Cursor c=db.rawQuery("PRAGMA table_info("+table+")",null)) {
      while(c.moveToNext()) {
        String name=c.getString(1);
        if (!Arrays.asList(omit).contains(name)) names.add(SyncTables.identifier(name));
      }
    }
    return names;
  }

  // Keep the previous table's strict payload constraints, asset links and all allocation watermarks.
  private static String definition(SQLiteDatabase db,String table) {
    try (Cursor c=db.rawQuery("SELECT sql FROM sqlite_master WHERE type='table' AND name=?",new String[]{table})) {
      if (!c.moveToFirst()) throw new StoreException("Missing table "+table);
      String ddl=c.getString(0);
      return "CREATE TABLE new_"+table+ddl.substring(ddl.indexOf('('));
    }
  }

  private static void install(SQLiteDatabase db,String table) {
    if (SchemaChecks.scalar(db,"SELECT count(*) FROM new_"+table)!=SchemaChecks.scalar(db,"SELECT count(*) FROM "+table))
      throw new StoreException("Row count changed in "+table);
    long high=SchemaChecks.scalar(db,"SELECT coalesce(max(seq),0) FROM sqlite_sequence WHERE name='"+table+"'");
    db.execSQL("DROP VIEW "+table+"_live");
    db.execSQL("DROP TABLE "+table);
    db.execSQL("ALTER TABLE new_"+table+" RENAME TO "+table);
    db.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",new Object[]{high,table});
  }

  /** Older plot lists may use the tab separators accepted by the drawing window. */
  private static final class MigrationStamp {
    final SQLiteDatabase db;
    final long self;
    long clock, sequence;
    boolean used;
    MigrationStamp(SQLiteDatabase db) {
      this.db=db;
      self=WriteTransaction.meta(db,"self_replica");
      clock=WriteTransaction.meta(db,"lamport");
      sequence=WriteTransaction.meta(db,"local_seq");
    }
    void allocate() {
      if (used) return;
      if (clock==Long.MAX_VALUE || sequence==Long.MAX_VALUE) throw new StoreException("Project counter exhausted");
      db.execSQL("UPDATE meta SET value=value+1 WHERE key IN ('lamport','local_seq')");
      ++clock; ++sequence; used=true;
    }
    Long station(String label) {
      if (label==null || label.isEmpty()) return null;
      try (Cursor c=db.rawQuery(StationSchema.FIRST_BY_LABEL,new String[]{label})) {
        if (c.moveToFirst()) return c.getLong(0);
      }
      allocate();
      db.execSQL("INSERT INTO station(uuid,lamport,writer,local_seq,label) VALUES(randomblob(16),?,?,?,?)",
          new Object[]{clock,self,sequence,label});
      return SchemaChecks.scalar(db,"SELECT last_insert_rowid()");
    }
  }

  private static void plots(SQLiteDatabase db) {
    db.execSQL(definition(db,"plot").replace("start TEXT","start_value TEXT,origin_station INTEGER REFERENCES station(id)")
        .replace("view TEXT","view_value TEXT,view_station INTEGER REFERENCES station(id)")
        .replace("hide TEXT","hide_value TEXT,parent_plot INTEGER REFERENCES plot(id) DEFERRABLE INITIALLY DEFERRED")
        .replace("section_refs TEXT","section_opaque TEXT,section_show_out_of_plane INTEGER CHECK(section_show_out_of_plane IN (0,1))"));
    List<String> names=columns(db,"plot","start","view","hide","section_refs");
    String fields=TextUtils.join(",",names);
    db.execSQL("INSERT INTO new_plot("+fields+") SELECT "+fields+" FROM plot");
    long revision=WriteTransaction.meta(db,"revision");
    MigrationStamp stamp=new MigrationStamp(db);
    try (Cursor c=db.rawQuery("SELECT id,type,start,view,hide,section_refs,deleted FROM plot ORDER BY id",null)) {
      while (c.moveToNext()) {
        ContentValues input=new ContentValues();
        for (int i=2;i<=5;i++) input.put(c.getColumnName(i),c.getString(i));
        PlotStationLinks links=new PlotStationLinks(input,c.getLong(1),c.getString(3),
            stamp::station,name->PlotStationLinks.parent(db,name,true));
        db.update("new_plot",links.fields,"id=?",new String[]{c.getString(0)});
        for (Map.Entry<Integer,List<PlotStationLinks.Member>> role : links.roles.entrySet()) {
          int pos=0;
          for (PlotStationLinks.Member member : role.getValue()) {
            stamp.allocate();
            db.execSQL("INSERT INTO plot_hidden_station(uuid,lamport,writer,local_seq,deleted,plot_id,role,station_id,position,prefix)"
                +" VALUES(randomblob(16),?,?,?,?,?,?,?,?,?)",new Object[]{stamp.clock,stamp.self,stamp.sequence,c.getInt(6),c.getLong(0),
                role.getKey(),stamp.station(member.label),pos++,member.prefix});
          }
        }
      }
    }
    install(db,"plot");
    db.execSQL("UPDATE meta SET value=? WHERE key='revision'",new Object[]{revision});
    db.execSQL("CREATE INDEX plot_order ON plot(ord,id)");
    db.execSQL("CREATE INDEX plot_parent ON plot(parent_plot) WHERE parent_plot IS NOT NULL");
    List<String> projection=new ArrayList<>();
    for (String name : names) projection.add("p."+name);
    String hide=members(PlotStationLinks.HIDDEN,false),barrier=members(PlotStationLinks.BARRIER,false);
    String selected=members(PlotStationLinks.SELECTED,true),hidden=members(PlotStationLinks.HIDDEN_SPLAYS,true);
    db.execSQL("CREATE VIEW plot_live AS SELECT "+TextUtils.join(",",projection)
        +",coalesce(o.label,p.start_value) AS start,"
        +"coalesce(v.label,CASE WHEN p.type IN (1,2,8) THEN coalesce("+barrier+",'')||p.view_value ELSE p.view_value END) AS view,"
        +"coalesce(parent.name,CASE WHEN p.type IN (1,2,8) THEN coalesce("+hide+",'')||p.hide_value ELSE p.hide_value END) AS hide,"
        +"CASE WHEN p.section_show_out_of_plane IS NULL THEN p.section_opaque ELSE json_object('version',1,'stations',json("+selected+"),"
        +"'hiddenSplays',json("+hidden+"),'showOutOfPlane',json(CASE p.section_show_out_of_plane WHEN 1 THEN 'true' ELSE 'false' END)) END AS section_refs"
        +" FROM plot p LEFT JOIN station_live o ON o.id=p.origin_station LEFT JOIN station_live v ON v.id=p.view_station"
        +" LEFT JOIN plot parent ON parent.id=p.parent_plot WHERE p.deleted=0");
  }

  private static String members(int role,boolean json) {
    String ordered=" FROM plot_hidden_station_live m JOIN station_live s ON s.id=m.station_id"
        +" WHERE m.plot_id=p.id AND m.role="+role+" ORDER BY m.position,m.uuid";
    return json ? "(SELECT json_group_array(label) FROM (SELECT s.label"+ordered+"))"
                : "(SELECT group_concat(token,'') FROM (SELECT m.prefix||s.label AS token"+ordered+"))";
  }

  private static void fixed(SQLiteDatabase db) {
    db.execSQL(definition(db,"fixed").replace("station TEXT NOT NULL","station_id INTEGER REFERENCES station(id)"));
    List<String> names=columns(db,"fixed","station");
    String fields=TextUtils.join(",",names);
    db.execSQL("INSERT INTO new_fixed("+fields+",station_id) SELECT "+fields
        +",(SELECT id FROM station_live WHERE label=f.station ORDER BY uuid LIMIT 1) FROM fixed f");
    SchemaChecks.reject(db,"SELECT f.id FROM fixed f JOIN new_fixed n ON n.id=f.id LEFT JOIN station s ON s.id=n.station_id"
        +" WHERE nullif(f.station,'') IS NOT s.label LIMIT 1","Unresolved fixed station");
    install(db,"fixed");
    for (int i=0;i<names.size();i++) names.set(i,"f."+names.get(i));
    db.execSQL("CREATE VIEW fixed_live AS SELECT "+TextUtils.join(",",names)+",coalesce(s.label,'') AS station"
        +" FROM fixed f LEFT JOIN station_live s ON s.id=f.station_id WHERE f.deleted=0");
    db.execSQL("CREATE INDEX fixed_station ON fixed(station_id)");
  }

  private static void media(SQLiteDatabase db,String table) {
    db.execSQL(definition(db,table).replace("station_id INTEGER,","station_id INTEGER REFERENCES station(id),legacy_station_item INTEGER,"));
    String fields=TextUtils.join(",",columns(db,table,"station_id"));
    String owner="NULL";
    if (table.equals("photo")) {
      SchemaChecks.reject(db,"SELECT p.id FROM photo p JOIN stations d ON d.photoId=p.id WHERE p.reftype=4 AND p.id>0"
          +" GROUP BY p.id HAVING count(DISTINCT d.station_id)>1 LIMIT 1","Multiple stations claim the same photo");
      owner="(SELECT d.station_id FROM stations d WHERE d.photoId=m.id AND m.id>0 AND m.reftype=4 LIMIT 1)";
    }
    db.execSQL("INSERT INTO new_"+table+"("+fields+",legacy_station_item,station_id) SELECT "+fields+",m.station_id,"+owner+" FROM "+table+" m");
    install(db,table);
    for (String key : new String[]{"shot","plot","station"})
      db.execSQL("CREATE INDEX "+table+"_"+key+" ON "+table+"("+key+"_id) WHERE "+key+"_id IS NOT NULL");
    live(db,table);
  }
}
