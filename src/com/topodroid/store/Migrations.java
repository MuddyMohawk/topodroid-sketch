package com.topodroid.store;

import android.content.ContentValues;
import android.os.Build;
import io.requery.android.database.sqlite.SQLiteDatabase;

/** Each numbered change runs in its own transaction. */
public final class Migrations {
  public static final int VERSION = 14;

  private Migrations() { }

  static void apply(SQLiteDatabase db) { apply(db, VERSION); }

  static void apply(SQLiteDatabase db, int target) {
    boolean newDatabase = db.getVersion() == 0;
    while (true) {
      int version = db.getVersion();
      if (version > VERSION) throw new IllegalStateException("Project schema " + version + " requires a newer app");
      if (version >= target) return;
      boolean rebuild = version >= 5;
      if (rebuild) db.setForeignKeyConstraintsEnabled(false);
      try {
        db.beginTransactionNonExclusive();
        try {
          if (db.getVersion() != version) continue;
          if (version == 0) createVersionOne(db);
          else if (version == 1) createVersionTwo(db);
          else if (version == 2) createVersionThree(db);
          else if (version == 3) createVersionFour(db);
          else if (version == 4) createVersionFive(db);
          else {
            if (version == 5) SurveySchema.rebuild(db,newDatabase);
            else if (version == 6) ShotSchema.rebuild(db);
            else if (version == 7) PlotSchema.rebuild(db);
            else if (version == 8) MediaSchema.rebuild(db);
            else if (version == 9) StationFixedSchema.rebuild(db);
            else if (version == 10) IdentitySchema.rebuild(db);
            else if (version == 11) StationSchema.rebuild(db);
            else if (version == 12) PlotReferenceSchema.rebuild(db);
            else SketchReferenceSchema.rebuild(db);
            try (android.database.Cursor rows = db.rawQuery("PRAGMA foreign_key_check",null)) {
              if (rows.moveToFirst()) throw new StoreException("Foreign key violation in " + rows.getString(0));
            }
          }
          db.setVersion(version + 1);
          db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
      } finally {
        if (rebuild) db.setForeignKeyConstraintsEnabled(true);
      }
    }
  }

  private static void createVersionFive(SQLiteDatabase db) {
    db.execSQL("ALTER TABLE shots ADD COLUMN ord TEXT NOT NULL DEFAULT ''");
    // This backfill records the existing list. Preserve the project's edit watermark.
    long revision = WriteTransaction.meta(db, "revision");
    ShotOrder.initializeLegacyOrder(db);
    db.execSQL("UPDATE meta SET value=? WHERE key='revision'", new Object[]{revision});
    db.execSQL("CREATE INDEX shots_order ON shots(ord,id)");
  }

  private static void createVersionFour(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE asset (id INTEGER PRIMARY KEY, uuid BLOB NOT NULL UNIQUE,"
        + "lamport INTEGER NOT NULL, writer INTEGER NOT NULL REFERENCES replica(idx), vv BLOB,"
        + "deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)), local_seq INTEGER NOT NULL,"
        + "kind INTEGER NOT NULL, ext TEXT NOT NULL, size INTEGER NOT NULL CHECK(size >= 0),"
        + "sha256 BLOB NOT NULL CHECK(length(sha256)=32), legacy_name TEXT) STRICT");
    SyncTables.createGuards(db, "asset");
    SyncTables.createRevisionTriggers(db, "asset");
    db.execSQL("ALTER TABLE photos ADD COLUMN asset_id INTEGER REFERENCES asset(id)");
    db.execSQL("ALTER TABLE audios ADD COLUMN asset_id INTEGER REFERENCES asset(id)");
    db.execSQL("ALTER TABLE surveys ADD COLUMN note TEXT");
    db.execSQL("ALTER TABLE plots ADD COLUMN section_jpg_asset_id INTEGER REFERENCES asset(id)");
    db.execSQL("ALTER TABLE plots ADD COLUMN section_png_asset_id INTEGER REFERENCES asset(id)");
    db.execSQL("ALTER TABLE sketch_item ADD COLUMN link_asset_id INTEGER REFERENCES asset(id)");
  }

  private static void createVersionThree(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE sketch_item (id INTEGER PRIMARY KEY, uuid BLOB NOT NULL UNIQUE,"
        + "lamport INTEGER NOT NULL, writer INTEGER NOT NULL REFERENCES replica(idx), vv BLOB,"
        + "deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)), local_seq INTEGER NOT NULL,"
        + "plot_id INTEGER NOT NULL, scrap INTEGER NOT NULL, kind INTEGER NOT NULL, ord TEXT NOT NULL,"
        + "codec INTEGER NOT NULL, symbol TEXT, data BLOB NOT NULL,"
        + "link_photo_id INTEGER, link_audio_id INTEGER, link_plot_id INTEGER, link_station_id INTEGER) STRICT");
    db.execSQL("CREATE INDEX sketch_item_by_plot ON sketch_item(plot_id,scrap,ord)");
    SyncTables.createGuards(db, "sketch_item");
    SyncTables.createRevisionTriggers(db, "sketch_item");
    db.execSQL("CREATE TABLE sketch_import (plot_id INTEGER PRIMARY KEY, source TEXT NOT NULL,"
        + "source_sha256 BLOB, source_size INTEGER, source_codec INTEGER, item_count INTEGER NOT NULL) STRICT");
  }

  private static void createVersionTwo(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE replica (idx INTEGER PRIMARY KEY, uuid BLOB NOT NULL UNIQUE,"
        + " name TEXT NOT NULL DEFAULT '') STRICT");
    ContentValues self = new ContentValues();
    self.put("uuid", Uuids.random());
    self.put("name", Build.MODEL);
    long index = db.insertOrThrow("replica", null, self);
    db.execSQL("INSERT INTO meta (key,value) VALUES ('self_replica',?),('lamport',0),('local_seq',0),('revision',0)",
        new Object[]{index});
    // android_metadata holds the binding's locale. Changing it must preserve the survey revision.
    for (String table : new String[]{"surveys","shots","stations","plots","fixeds","photos","audios","sensors","originals","configs"}) {
      SyncTables.createRevisionTriggers(db, table);
    }
  }

  private static void createVersionOne(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE configs (key TEXT NOT NULL, value TEXT)");
    db.execSQL("CREATE TABLE surveys (id INTEGER, name TEXT, day TEXT, team TEXT, comment TEXT, "
        + "declination REAL, init_station TEXT, xsections INTEGER, datamode INTEGER, "
        + "extend INTEGER, created INTEGER default 0, immutable INTEGER default 0)");
    db.execSQL("CREATE TABLE shots (surveyId INTEGER, id INTEGER, fStation TEXT, tStation TEXT, "
        + "distance REAL, bearing REAL, clino REAL, roll REAL, acceleration REAL, magnetic REAL, "
        + "dip REAL, extend INTEGER, flag INTEGER, leg INTEGER, status INTEGER, comment TEXT, "
        + "type INTEGER, millis INTEGER, color INTEGER, stretch REAL default 0, "
        + "address TEXT default \"\", rawMx INTEGER default 0, rawMy INTEGER default 0, "
        + "rawMz INTEGER default 0, rawGx INTEGER default 0, rawGy INTEGER default 0, "
        + "rawGz INTEGER default 0, idx INTEGER default 0, time INTEGER default 0)");
    db.execSQL("CREATE TABLE fixeds (surveyId INTEGER, id INTEGER, station TEXT, longitude REAL, "
        + "latitude REAL, altitude REAL, altimetric REAL, comment TEXT, status INTEGER, "
        + "cs_name TEXT, cs_longitude REAL, cs_latitude REAL, cs_altitude REAL, source INTEGER, "
        + "cs_decimals INTEGER, convergence REAL default 0, accuracy REAL default -1, "
        + "accuracy_v REAL default -1, m_to_units REAL default 1, m_to_vunits REAL default 1)");
    db.execSQL("CREATE TABLE stations (surveyId INTEGER, name TEXT, comment TEXT, "
        + "flag INTEGER default 0, presentation TEXT default NIL, code TEXT default NIL, "
        + "photoId INTEGER default 0)");
    db.execSQL("CREATE TABLE plots (surveyId INTEGER, id INTEGER, name TEXT, type INTEGER, "
        + "status INTEGER, start TEXT, view TEXT, xoffset REAL, yoffset REAL, zoom REAL, "
        + "azimuth REAL, clino REAL, hide TEXT, nick TEXT, orientation INTEGER default 0, "
        + "maxscrap INTEGER default 0, intercept REAL default -1, center_x REAL default 0, "
        + "center_y REAL default 0, center_z REAL default 0)");
    db.execSQL("CREATE TABLE photos (surveyId INTEGER, id INTEGER, shotId INTEGER, "
        + "status INTEGER default 0, title TEXT, date TEXT, comment TEXT, "
        + "camera INTEGER default 0, code TEXT default NIL, reftype INTEGER default 0, "
        + "format INTEGER default 0)");
    db.execSQL("CREATE TABLE sensors (surveyId INTEGER, id INTEGER, shotId INTEGER, "
        + "status INTEGER default 0, title TEXT, date TEXT, comment TEXT, type TEXT, value TEXT, "
        + "reftype INTEGER default 0)");
    db.execSQL("CREATE TABLE audios (surveyId INTEGER, id INTEGER, shotId INTEGER, date TEXT, "
        + "reftype INTEGER default 0)");
    db.execSQL("CREATE TABLE originals (surveyId INTEGER, shotId INTEGER, distance REAL, bearing REAL, "
        + "clino REAL, depth REAL, datamode INTEGER default 0)");
    db.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value ANY) STRICT");
  }
}
