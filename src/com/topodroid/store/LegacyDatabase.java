package com.topodroid.store;

import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDiskIOException;
import android.database.sqlite.SQLiteException;
import com.topodroid.TDX.TDandroid;
import com.topodroid.util.TDLog;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;

/** Frozen v14..60 upgrades. Caller supplies only a snapshot in the private cache. */
final class LegacyDatabase {
  static final int VERSION = 60;
  private static final String create_table = "CREATE TABLE IF NOT EXISTS ";
  private static final String AUDIO_TABLE = "audios";
  private LegacyDatabase() { }

  static int prepare(File snapshot) {
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(snapshot.getPath(),null,
        SQLiteDatabase.OPEN_READWRITE, ProjectStore.PRESERVE_FILE)) {
      int version = db.getVersion();
      if (version < 14 || version > VERSION) throw new IllegalStateException("Unsupported legacy database version " + version);
      if (version < VERSION) {
        db.beginTransaction();
        try {
          updateTables(db,version,VERSION);
          db.setVersion(VERSION);
          db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
      }
      ProjectStore.check(db,"integrity_check");
      return version;
    }
  }

  static private void updateSymbolKeys( SQLiteDatabase db )
  {
    int pt = 0;
    int ln = 0;
    int ar = 0;
    try {
      db.beginTransaction();
      Cursor cursor = db.rawQuery( "select key from configs where key like \"p_u:%%\" ", new String[] {} );
      if ( cursor != null ) {
        if ( cursor.moveToFirst() ) {
          do {
            String old_key = cursor.getString(0);
            String new_key = old_key.startsWith("u:") ? old_key.substring(2) : old_key;
            db.execSQL( String.format("update configs set key=\"%s\" where key=\"%s\" ", new_key, old_key ) );
            ++ pt;
          } while ( cursor.moveToNext() );
        }
        if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
      }
      cursor = db.rawQuery( "select key from configs where key like \"l_u:%%\" ", new String[] {} );
      if ( cursor != null ) {
        if ( cursor.moveToFirst() ) {
          do {
            String old_key = cursor.getString(0);
            String new_key = old_key.startsWith("u:") ? old_key.substring(2) : old_key;
            db.execSQL( String.format("update configs set key=\"%s\" where key=\"%s\" ", new_key, old_key ) );
            ++ ln;
          } while ( cursor.moveToNext() );
        }
        if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
      }
      cursor = db.rawQuery( "select key from configs where key like \"a_u:%%\" ", new String[] {} );
      if ( cursor != null ) {
        if ( cursor.moveToFirst() ) {
          do {
            String old_key = cursor.getString(0);
            String new_key = old_key.startsWith("u:") ? old_key.substring(2) : old_key;
            db.execSQL( String.format("update configs set key=\"%s\" where key=\"%s\" ", new_key, old_key ) );
            ++ ar;
          } while ( cursor.moveToNext() );
        }
        if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
      }
      db.setTransactionSuccessful();
      // TDLog.v( "DB updated symbols: " + pt + " points, " + ln + " lines, " + ar + " areas");
    } catch ( SQLException e ) { throw e;
    } finally {
      db.endTransaction();
    }
  }

     static boolean columnExists( SQLiteDatabase db, String tableName, String columnName) {
      Cursor cursor = null;
      try {
        // Query the table_info pragma for the specified table
        cursor = db.rawQuery("PRAGMA table_info(" + tableName + ")", null);

        // Iterate through the result set to check for the column name
        if (cursor != null) {
          int nameIndex = cursor.getColumnIndex("name");
          while (cursor.moveToNext()) {
            String currentColumn = cursor.getString(nameIndex);
            if (currentColumn.equalsIgnoreCase(columnName)) {
              return true;
            }
          }
        }
      } finally {
        if (cursor != null) {
          cursor.close();
        }
      }
      return false;
    }


    static void updateTables( SQLiteDatabase db, int oldVersion, int newVersion)
     {
        // FIXME this is called at each start when the database file exists
        TDLog.v( "DB open helper - upgrade old " + oldVersion + " new " + newVersion );
        switch ( oldVersion ) {
          case 14: 
            db.execSQL( "ALTER TABLE surveys ADD COLUMN declination REAL default 0" );
            // db.execSQL( "ALTER TABLE gms ADD COLUMN status INTEGER default 0" );
          case 15:
            // db.execSQL( "ALTER TABLE devices ADD COLUMN name TEXT" );
           case 16:
// FIXME DEVICE_DB
//              db.execSQL( "ALTER TABLE calibs ADD COLUMN coeff BLOB" );
//            case 17:
//              db.execSQL( "ALTER TABLE calibs ADD COLUMN error REAL default 0" );
//              db.execSQL( "ALTER TABLE calibs ADD COLUMN max_error REAL default 0" );
//              db.execSQL( "ALTER TABLE calibs ADD COLUMN iterations INTEGER default 0" );
//            case 18:
//              db.execSQL( "ALTER TABLE calibs ADD COLUMN algo INTEGER default 1" );
           case 19:
             db.execSQL( "CREATE TABLE stations ( surveyId INTEGER, name TEXT, comment TEXT )" );
           case 20:
             db.execSQL( "UPDATE plots SET type=5 WHERE type=3" );
             db.execSQL( "ALTER TABLE plots ADD COLUMN clino REAL default 0" );
           case 21:
             db.execSQL( "ALTER TABLE shots ADD COLUMN type INTEGER default 0" );
           case 22:
             db.execSQL( "ALTER TABLE surveys ADD COLUMN init_station TEXT default \"0\"" );
           case 23:
// FIXME DEVICE_DB
//              db.execSQL( "ALTER TABLE devices ADD COLUMN nickname TEXT default \"\"" );
           case 24:
             db.execSQL( "ALTER TABLE plots ADD COLUMN hide TEXT default \"\"" );
           case 25:
             db.execSQL( "ALTER TABLE stations ADD COLUMN flag INTEGER default 0" );
           case 26:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN cs_name TEXT default \"\"" );
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN cs_longitude REAL default 0" );
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN cs_latitude REAL default 0" );
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN cs_altitude REAL default 0" );
           case 27:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN source INTEGER default 0" );
           case 28:
             db.execSQL( 
                 create_table + AUDIO_TABLE
               + " ( surveyId INTEGER, "
               +   " id INTEGER, " // PRIMARY KEY AUTOINCREMENT, "
               +   " shotId INTEGER, "
               +   " date TEXT "
               +   ")"
             );
           case 29:
             db.execSQL( "ALTER TABLE surveys ADD COLUMN xsections INTEGER default 0" );
           case 30:
             db.execSQL( "ALTER TABLE plots ADD COLUMN nick TEXT default \"\"" );
           case 31:
             db.execSQL( "ALTER TABLE shots ADD COLUMN millis INTEGER default 0" );
	   case 32:
             db.execSQL( "ALTER TABLE plots ADD COLUMN orientation INTEGER default 0" );
	   case 33:
             db.execSQL( "ALTER TABLE shots ADD COLUMN color INTEGER default 0" );
	   case 34:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN cs_decimals INTEGER default 2" );
	   case 35:
             db.execSQL( "ALTER TABLE shots ADD COLUMN stretch REAL default 0" );
	   case 36:
             db.execSQL( "ALTER TABLE surveys ADD COLUMN datamode INTEGER default 0" );
	   case 37:
             db.execSQL( "ALTER TABLE shots ADD COLUMN address TEXT default \"\"" );
	   case 38:
             db.execSQL( "ALTER TABLE surveys ADD COLUMN extend INTEGER default 90" );
	   case 39:
             db.execSQL( "ALTER TABLE photos ADD COLUMN camera INTEGER default 0" );
	   case 40:
             db.execSQL( "update surveys set declination=1080 where declination>720" );
	   case 41:
             db.execSQL( "ALTER TABLE plots ADD COLUMN maxscrap INTEGER default 0" );
	   case 42:
             db.execSQL( "ALTER TABLE plots ADD COLUMN intercept REAL default -1" );
	   case 43:
             updateSymbolKeys( db );
	   case 44:
             db.execSQL( "ALTER TABLE plots ADD COLUMN center_x REAL default 0" ); // east
             db.execSQL( "ALTER TABLE plots ADD COLUMN center_y REAL default 0" ); // south
             db.execSQL( "ALTER TABLE plots ADD COLUMN center_z REAL default 0" ); // down
	   case 45:
             db.execSQL( "ALTER TABLE stations ADD COLUMN presentation TEXT default NIL" ); 
	   case 46:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN convergence REAL default 0" ); 
	   case 47:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN accuracy REAL default -1" ); 
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN accuracy_v REAL default -1" ); 
	   case 48:
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN m_to_units REAL default 1" ); 
             db.execSQL( "ALTER TABLE fixeds ADD COLUMN m_to_vunits REAL default 1" ); 
	   case 49:
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawMx INTEGER default 0 " );
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawMy INTEGER default 0 " );
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawMz INTEGER default 0 " );
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawGx INTEGER default 0 " );
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawGy INTEGER default 0 " );
             db.execSQL( "ALTER TABLE shots ADD COLUMN rawGz INTEGER default 0 " );
           case 50:
             db.execSQL( "ALTER TABLE shots ADD COLUMN idx INTEGER default 0 " );
           case 51:
             db.execSQL( "ALTER TABLE shots ADD COLUMN time INTEGER default 0 " );
           case 52:
             db.execSQL( "ALTER TABLE photos ADD COLUMN code TEXT default NIL" );
             db.execSQL( "ALTER TABLE stations ADD COLUMN code TEXT default NIL" );
           case 53:
             db.execSQL( "ALTER TABLE photos ADD COLUMN reftype INTEGER default 0" );
             db.execSQL( "ALTER TABLE audios ADD COLUMN reftype INTEGER default 0" );
             db.execSQL( "ALTER TABLE sensors ADD COLUMN reftype INTEGER default 0" );
           case 54:
             if ( !columnExists( db, "photos", "reftype" ) ) {
               db.execSQL( "ALTER TABLE photos ADD COLUMN reftype INTEGER default 0" );
             }
             if ( !columnExists( db, "audios", "reftype" ) ) {
               db.execSQL( "ALTER TABLE audios ADD COLUMN reftype INTEGER default 0" );
             }
             if ( !columnExists( db, "sensors", "reftype" ) ) {
               db.execSQL( "ALTER TABLE sensors ADD COLUMN reftype INTEGER default 0" );
             }
           case 55:
             if ( !columnExists( db, "photos", "format" ) ) {
               db.execSQL( "ALTER TABLE photos ADD COLUMN format INTEGER default 0" );
             }
           case 56:
             if ( !columnExists( db, "surveys", "created" ) ) {
               db.execSQL( "ALTER TABLE surveys ADD COLUMN created INTEGER default 0" );
             }
             if ( !columnExists( db, "surveys", "immutable" ) ) {
               db.execSQL( "ALTER TABLE surveys ADD COLUMN immutable INTEGER default 0" );
             }
           case 57:
             db.execSQL( "CREATE TABLE originals ( surveyId INTEGER, shotId INTEGER, distance REAL, bearing REAL, clino REAL, depth REAL, datamode INTEGER default 0)" );
           case 58:
             if ( columnExists( db, "originals", "length" ) ) {
               if ( TDandroid.ABOVE_API_29 ) {
                 db.execSQL( "ALTER TABLE originals RENAME COLUMN \"length\" TO \"distance\" " ); 
               } else { // sqlite before v. 3.25.0
                 try {
                   db.beginTransaction();
                   db.execSQL( "CREATE TABLE temp ( surveyId INTEGER, shotId INTEGER, distance REAL, bearing REAL, clino REAL, depth REAL, datamode INTEGER default 0)" );
                   db.execSQL( "INSERT INTO temp ( surveyId, shotId, distance, bearing, clino, depth, datamode ) SELECT surveyId, shotId, length, bearing, clino, depth, datamode FROM originals " );
                   db.execSQL( "DROP TABLE originals " );
                   db.execSQL( "ALTER TABLE temp RENAME TO originals " );
                   db.setTransactionSuccessful();
                 } catch ( SQLiteDiskIOException e0 ) { TDLog.v( e0.getMessage() ); throw e0;
                 } catch ( SQLiteException e1 )       { TDLog.v( e1.getMessage() ); throw e1;
                 } catch ( IllegalStateException e2 ) { TDLog.v( e2.getMessage() ); throw e2;
                 } finally { db.endTransaction(); }
               }
             }
           case 59:
             db.execSQL( "ALTER TABLE stations ADD COLUMN photoId INTEGER default 0" );
           case 60:
             // TDLog.v( "current version " + oldVersion );
           default:
             break;
         }
      }
}
