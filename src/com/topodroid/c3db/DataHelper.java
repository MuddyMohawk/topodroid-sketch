/** @file DataHelper.java
 *
 * @author marco corvi
 * @date nov 2019
 *
 * @brief Interface to TopoDroid survey database
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.c3db;


// import java.io.File;
// import java.io.FileNotFoundException;
// import java.io.IOException;
// import java.io.FileReader;
// import java.io.BufferedReader;
// import java.io.FileWriter;
// import java.io.PrintWriter;
// import java.io.StringWriter;

// import android.content.ContentValues;
import android.database.Cursor;
// import android.database.SQLException;
import android.database.DataSetObservable;
import io.requery.android.database.sqlite.SQLiteDatabase;

// import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
// import java.util.Locale;

// @SuppressWarnings("SyntaxError")
public class DataHelper extends DataSetObservable implements java.io.Closeable
{
  private static final String SURVEY_TABLE = "survey_live";
  private static final String SHOT_TABLE   = "shot_live";

  private final static String WHERE_NAME        = "name=?";

  // private final static String WHERE_SID_ID      = "surveyId=? AND id=?";

  private final SQLiteDatabase myDB;

  static private final String[] mReducedShotFields =
    { "id", "millis", "fStation", "tStation", "distance", "bearing", "clino", "flag"};
  // static private String[] mFullShotFields =
  //   { "id", "fStation", "tStation", "distance", "bearing", "clino", "acceleration", "magnetic", "dip", // 0 ..  8
  //     "extend", "flag", "leg", "comment", "type", "millis", "color", "stretch", "address"              // 9 .. 17
  //   };

  private final long surveyId;

  public DataHelper(java.io.File project) {
    myDB = com.topodroid.store.ProjectStore.openReader(project);
    java.io.File folder = project.getParentFile();
    java.io.File catalogFile = new java.io.File(folder.getParentFile(),"catalog.sqlite");
    try (SQLiteDatabase catalog = SQLiteDatabase.openDatabase(catalogFile.getPath(),null,SQLiteDatabase.OPEN_READONLY);
         Cursor identity = myDB.rawQuery("SELECT hex(value) FROM meta WHERE key='project_uuid'",null)) {
      if (!identity.moveToFirst()) throw new IllegalStateException("Missing project identity");
      try (Cursor row = catalog.rawQuery("SELECT sid FROM project WHERE folder=? AND hex(uuid)=?",
          new String[]{folder.getName(),identity.getString(0)})) {
        if (!row.moveToFirst()) throw new IllegalStateException("Project is not registered: "+folder.getName());
        surveyId = row.getLong(0);
      }
    } catch (RuntimeException e) { myDB.close(); throw e; }
  }

  @Override public void close() { myDB.close(); }

  // /** print an error log
  //  * @param msg  header
  //  * @param e    exception
  //  */
  // private void logError( String msg, Exception e )
  // {
  //   TDLog.e( "DB " + msg + ": " + e.getMessage() );
  // }

  // /** handle a disk error
  //   * @param e  exception
  //  */
  // private void handleDiskIOError( SQLiteDiskIOException e )
  // {
  //   TDLog.e( "DB disk error " + e.getMessage() );
  // }

  // long getSurveyIdFromName( String name ) 
  // {
  //   long id = -1;
  //   if ( myDB == null ) { return -2; }
  //   Cursor cursor = myDB.query( SURVEY_TABLE, new String[] { "id" },
  //                               "name = ?", new String[] { name },
  //                               null, null, null );
  //   if (cursor != null ) {
  //     if (cursor.moveToFirst() ) {
  //       id = cursor.getLong(0);
  //     }
  //     if ( ! cursor.isClosed()) cursor.close();
  //   }
  //   return id;
  // }

  // ----------------------------------------------------------------
  // SELECT STATEMENTS - SHOT

  public List<DBlock> getSurveyShots( long sid, long status )
  {
    List< DBlock > list = new ArrayList<>();
    if ( myDB == null ) return list;
    Cursor cursor = myDB.query(SHOT_TABLE, mReducedShotFields, // { "id", "millis", "fStation", "tStation", "distance", "bearing", "clino", "flag"};
                    "status=? AND fStation!='' AND tStation!=''", new String[]{ Long.toString(status) },
                    null, null, com.topodroid.store.ShotOrder.ASC );
    if (cursor.moveToFirst()) {
      do {
        DBlock block = new DBlock();
        reducedFillBlock( sid, block, cursor );
        list.add( block );
      } while (cursor.moveToNext());
    }
    if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
    return list;
  }

  private void reducedFillBlock( long sid, DBlock blk, Cursor cursor )
  {
    blk.mId = cursor.getLong(0);
    blk.mSurveyId = sid;
    blk.mMillis  = cursor.getLong( 1 );
    blk.mFrom = cursor.getString(2);
    blk.mTo   = cursor.getString(3);
    // blk.backshot = (leg == LegType.BACK) );  // from - to
    blk.mLength       = cursor.getDouble(4);  // length [meters]
    blk.mBearing      = cursor.getDouble(5);  // bearing [degrees]
    blk.mClino        = cursor.getDouble(6);  // clino [degrees]
    blk.mFlag         = (int)( cursor.getLong(7) ); 
  }
  
  // ----------------------------------------------------------------------
  // SURVEY

  public SurveyInfo getSurveyInfo( String name )
  {
    // TDLog.v("DB get survey " + name );
    if ( myDB == null ) return null;
    SurveyInfo info = null;
    Cursor cursor = myDB.query( SURVEY_TABLE,
                               new String[] { "id", "name", "day", "team", "declination" }, // columns
                               WHERE_NAME, new String[] { name },
                               null, null, null );
    if (cursor.moveToFirst()) {
      info = new SurveyInfo();
      info.id      = surveyId;
      info.name    = cursor.getString( 1 );
      info.date    = cursor.getString( 2 );
      info.team    = cursor.getString( 3 );
      info.declination = cursor.getDouble( 4 );
      // TDLog.v("DB got survey " + name );
    }
    if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
    return info;
  }

  /** @return the fixed points of the survey - only those with status "0" (non deleted)
   * @param sid  survey ID
   */
  public List<SurveyFixed> getSurveyFixeds( long sid )
  {
    // TDLog.v("DB get fixed stations" );
    if ( myDB == null ) return null;
    List<SurveyFixed> ret = new ArrayList<>();
    Cursor cursor = myDB.query( "fixed_live", // FIXED_TABLE,
                               new String[] { "station", "longitude", "latitude", "altitude", "altimetric", "cs_name", "cs_longitude", "cs_latitude", "cs_altitude", "convergence", "m_to_units", "m_to_vunits" }, // columns
                               "status=?", new String[]{"0"},
                               null, null, null );
    if (cursor.moveToFirst()) {
      do {
        SurveyFixed fixed = new SurveyFixed( cursor.getString(0) );
        fixed.mLongitude  = cursor.getDouble(1); // longitude
        fixed.mLatitude   = cursor.getDouble(2);
        fixed.mEllipAlt   = cursor.getDouble(3);
        fixed.mGeoidAlt   = cursor.getDouble(4);
        fixed.mCsName     = cursor.getString(5);
        fixed.mCsLongitude = cursor.getDouble(6);
        fixed.mCsLatitude  = cursor.getDouble(7);
        fixed.mCsGeoidAlt  = cursor.getDouble(8);
        fixed.mConvergence = cursor.getDouble(9);
        fixed.mToUnits     = cursor.getDouble(10);
        fixed.mToVUnits    = cursor.getDouble(11);
        ret.add( fixed );
      } while (cursor.moveToNext());
    }
    if ( /* cursor != null && */ !cursor.isClosed()) cursor.close();
    return ret;
  }

  // ----------------------------------------------------------------------

  // @SuppressWarnings("SyntaxError")
  // private static class DistoXOpenHelper extends SQLiteOpenHelper
  // {
  //   // private static final String create_table = "CREATE TABLE IF NOT EXISTS ";

  //   DistoXOpenHelper(Context context, String database_name, int db_version ) 
  //   {
  //      super(context, database_name, null, db_version ); 
  //      // TDLog.v( "DB name " + database_name );
  //   }

  //   @Override
  //   public void onCreate(SQLiteDatabase db) 
  //   {
  //   }

  //   @Override
  //   public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion)
  //   {  
  //   }
  // }

}

