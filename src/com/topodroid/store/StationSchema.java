package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.TDX.SectionReferenceRepository;
import com.topodroid.types.PlotType;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.Set;
import java.util.TreeSet;

/** Schema 12. A station survives deletion of its optional details and its last shot. */
public final class StationSchema {
  private StationSchema() { }

  public static final String FIRST_BY_LABEL = "SELECT id FROM station_live WHERE label=? ORDER BY uuid LIMIT 1";

  /** Resolve a label inside the owning project's write transaction. */
  public static Long stationId(Tx tx,String label) {
    if (label==null || label.isEmpty()) return null;
    try (Cursor row = tx.db().rawQuery(FIRST_BY_LABEL,new String[]{label})) {
      if (row.moveToFirst()) return row.getLong(0);
    }
    ContentValues station = new ContentValues();
    station.put("label",label);
    return tx.insert("station",station);
  }

  private static final String HEADER = "uuid BLOB NOT NULL UNIQUE CHECK(length(uuid)=16),"
      +"lamport INTEGER NOT NULL,writer INTEGER NOT NULL REFERENCES replica(idx),vv BLOB,"
      +"local_seq INTEGER NOT NULL,deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1))";

  private static void add(Set<String> names,String name) {
    if (name!=null && !name.isEmpty()) names.add(name);
  }

  private static void addList(Set<String> names,String list) {
    if (list!=null) for (String name : list.split(" ")) add(names,name);
  }

  private static void collectPlotLabels(SQLiteDatabase db,Set<String> names,String where,String[] args) {
    try (Cursor rows = db.rawQuery("SELECT id,type,start,view,hide,section_refs FROM plot"+where,args)) {
      while (rows.moveToNext()) {
        long type = rows.getLong(1);
        String view = rows.getString(3);
        if (!PlotType.isMultilegSection(type,view)) add(names,rows.getString(2));
        if (PlotType.isSketch2D(type)) {
          addList(names,view);
          addList(names,rows.getString(4));
        } else if (PlotType.isLegSection(type)) add(names,view);
        if (!rows.isNull(5)) SectionReferenceRepository.addStationNames(rows.getString(5),names);
      }
    }
  }

  /** Discover names introduced by plot writes while those fields still use the name-based format. */
  public static void rememberPlot(Tx tx,long plot,ContentValues change) {
    if (!change.containsKey("start") && !change.containsKey("view") && !change.containsKey("hide")
        && !change.containsKey("type") && !change.containsKey("section_refs")) return;
    Set<String> names = new TreeSet<>();
    collectPlotLabels(tx.db(),names," WHERE id=?",new String[]{Long.toString(plot)});
    for (String name : names) stationId(tx,name);
  }

  static void rebuild(SQLiteDatabase db) {
    Set<String> names = new TreeSet<>();
    collectPlotLabels(db,names,"",null);
    try (Cursor rows = db.rawQuery("SELECT id,codec,data FROM sketch_item WHERE kind=85",null)) {
      while (rows.moveToNext()) {
        try { add(names,TdrCodec.userStationName(rows.getInt(1),rows.getBlob(2))); }
        catch (IOException e) { throw new StoreException("Invalid station marker "+rows.getLong(0)+": "+e.getMessage()); }
      }
    }
    try (Cursor rows = db.rawQuery("SELECT station FROM fixed UNION SELECT fStation FROM shot UNION SELECT tStation FROM shot UNION SELECT name FROM stations",null)) {
      while (rows.moveToNext()) add(names,rows.getString(0));
    }
    db.execSQL("CREATE TABLE station(id INTEGER PRIMARY KEY,"+HEADER+",label TEXT NOT NULL CHECK(label!='')) STRICT");
    db.execSQL("CREATE INDEX station_by_label ON station(label,uuid)");
    if (!names.isEmpty()) {
      for (String counter : new String[]{"lamport","local_seq"}) {
        long n = WriteTransaction.meta(db,counter);
        if (n==Long.MAX_VALUE) throw new StoreException("Project counter exhausted: "+counter);
        db.execSQL("UPDATE meta SET value=? WHERE key=?",new Object[]{n+1,counter});
      }
      long clock = WriteTransaction.meta(db,"lamport"), seq = WriteTransaction.meta(db,"local_seq");
      long self = WriteTransaction.meta(db,"self_replica");
      for (String name : names) db.execSQL("INSERT INTO station(uuid,lamport,writer,local_seq,label) VALUES(randomblob(16),?,?,?,?)",
          new Object[]{clock,self,seq,name});
    }
    db.execSQL("CREATE VIEW station_live AS SELECT * FROM station WHERE deleted=0");
    rebuildShots(db);
    rebuildDetails(db);
    db.execSQL("CREATE INDEX shot_order ON shot(ord,uuid)");
    db.execSQL("CREATE INDEX shot_from_station ON shot(from_station)");
    db.execSQL("CREATE INDEX shot_to_station ON shot(to_station)");
    db.execSQL("CREATE UNIQUE INDEX stations_live_owner ON stations(station_id) WHERE deleted=0");
    db.execSQL("CREATE VIEW shot_live AS SELECT s.*,coalesce(f.label,'') AS fStation,coalesce(t.label,'') AS tStation"
        +" FROM shot s LEFT JOIN station_live f ON f.id=s.from_station LEFT JOIN station_live t ON t.id=s.to_station WHERE s.deleted=0");
    db.execSQL("CREATE VIEW stations_live AS SELECT d.*,s.label AS name FROM stations d JOIN station_live s ON s.id=d.station_id WHERE d.deleted=0");
    for (String table : new String[]{"station","shot","stations"}) {
      SyncTables.createGuards(db,table);
      SyncTables.createRevisionTriggers(db,table);
    }
  }

  private static final String VERSION_FIELDS = "uuid,lamport,writer,vv,local_seq,deleted,id";

  private static void rebuildShots(SQLiteDatabase db) {
    String readings = "distance,bearing,clino,roll,acceleration,magnetic,dip,extend,flag,leg,status,comment,type,millis,color,"
        +"stretch,address,rawMx,rawMy,rawMz,rawGx,rawGy,rawGz,idx,time,ord";
    db.execSQL("CREATE TABLE new_shot("+HEADER+",id INTEGER PRIMARY KEY AUTOINCREMENT,"
        +"from_station INTEGER REFERENCES station(id),to_station INTEGER REFERENCES station(id),"
        +"distance REAL NOT NULL,bearing REAL NOT NULL,clino REAL NOT NULL,roll REAL,acceleration REAL,magnetic REAL,dip REAL,"
        +"extend INTEGER,flag INTEGER,leg INTEGER,status INTEGER,comment TEXT,type INTEGER,millis INTEGER,color INTEGER,"
        +"stretch REAL NOT NULL DEFAULT 0,address TEXT NOT NULL DEFAULT '',rawMx INTEGER NOT NULL DEFAULT 0,"
        +"rawMy INTEGER NOT NULL DEFAULT 0,rawMz INTEGER NOT NULL DEFAULT 0,rawGx INTEGER NOT NULL DEFAULT 0,"
        +"rawGy INTEGER NOT NULL DEFAULT 0,rawGz INTEGER NOT NULL DEFAULT 0,idx INTEGER NOT NULL DEFAULT 0,"
        +"time INTEGER NOT NULL DEFAULT 0,ord TEXT NOT NULL CHECK(length(ord)>0)) STRICT");
    db.execSQL("INSERT INTO new_shot("+VERSION_FIELDS+",from_station,to_station,"+readings+") SELECT "+VERSION_FIELDS
        +",(SELECT id FROM station WHERE label=s.fStation),(SELECT id FROM station WHERE label=s.tStation),"+readings+" FROM shot s");
    SchemaChecks.reject(db,"SELECT s.id FROM shot s JOIN new_shot n ON n.id=s.id"
        +" LEFT JOIN station f ON f.id=n.from_station LEFT JOIN station t ON t.id=n.to_station"
        +" WHERE nullif(s.fStation,'') IS NOT f.label OR nullif(s.tStation,'') IS NOT t.label LIMIT 1","Unresolved shot endpoint");
    install(db,"shot");
  }

  private static void rebuildDetails(SQLiteDatabase db) {
    SchemaChecks.reject(db,"SELECT id FROM stations WHERE name='' LIMIT 1","Missing name for saved station details");
    db.execSQL("CREATE TABLE new_stations("+HEADER+",id INTEGER PRIMARY KEY AUTOINCREMENT,station_id INTEGER NOT NULL REFERENCES station(id),"
        +"comment TEXT,flag INTEGER NOT NULL DEFAULT 0,presentation TEXT NOT NULL DEFAULT 'NIL',"
        +"code TEXT NOT NULL DEFAULT 'NIL',photoId INTEGER NOT NULL DEFAULT 0) STRICT");
    String details = "comment,flag,presentation,code,photoId";
    db.execSQL("INSERT INTO new_stations("+VERSION_FIELDS+",station_id,"+details+") SELECT "+VERSION_FIELDS
        +",(SELECT id FROM station WHERE label=d.name),"+details+" FROM stations d");
    install(db,"stations");
  }

  private static void install(SQLiteDatabase db,String table) {
    long high = SchemaChecks.scalar(db,"SELECT coalesce(max(seq),0) FROM sqlite_sequence WHERE name='"+table+"'");
    if (SchemaChecks.scalar(db,"SELECT count(*) FROM new_"+table)!=SchemaChecks.scalar(db,"SELECT count(*) FROM "+table))
      throw new StoreException("Row count changed in "+table);
    db.execSQL("DROP VIEW "+table+"_live");
    db.execSQL("DROP TABLE "+table);
    db.execSQL("ALTER TABLE new_"+table+" RENAME TO "+table);
    db.execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",new Object[]{high,table});
  }
}
