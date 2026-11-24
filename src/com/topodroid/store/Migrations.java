package com.topodroid.store;

import io.requery.android.database.sqlite.SQLiteDatabase;

/** Each numbered change runs in its own transaction. */
public final class Migrations {
  public static final int VERSION = 1;

  private Migrations() { }

  static void apply(SQLiteDatabase db) {
    int version = db.getVersion();
    if (version > VERSION) throw new IllegalStateException("Project schema " + version + " requires a newer app");
    if (version != 0) return;
    db.beginTransaction();
    try {
      createVersionOne(db);
      db.setVersion(1);
      db.setTransactionSuccessful();
    } finally {
      db.endTransaction();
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
