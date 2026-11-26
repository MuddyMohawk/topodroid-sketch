/* @file StationsDialog.java
 *
 * @author marco corvi
 * @date jul 2020
 *
 * @brief TopoDroid stations dialog
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.TDX;

import com.topodroid.ui.MyDialog;
import com.topodroid.util.TDLog;
import com.topodroid.util.TDFile;
import com.topodroid.util.TDString;

import android.os.Bundle;
import android.content.Context;

import android.widget.Button;
import android.widget.ListView;

import android.view.View;
import android.view.View.OnClickListener;


// import java.util.List;
import java.util.Set;
import java.util.ArrayList;

import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.IOException;

class StationsDialog extends MyDialog
                     implements OnClickListener
                     // , OnItemClickListener
                     // , OnItemLongClickListener
{
  private final SurveyWindow mParent;
  private ListView mList;
  // private Button   mButtonCancel;
  // private Button   mButtonOK;
  // private Button   mButtonImport;

  private ArrayList< StationMap > mStations;
  private StationAdapter mAdapter;

  /** cstr
   * @param context   context
   * @param parent    parent window
   * @param audios    audio list
   * @param shots     data list
   */
  StationsDialog( Context context, SurveyWindow parent, Set< String > stations )
  {
    super( context, null, R.string.StationsDialog ); // null app
    mParent   = parent;
    mStations = new ArrayList< StationMap >();
    for ( String name : stations ) {
      mStations.add( new StationMap( name ) );
      // TDLog.v("Stations dialog: name " + name );
    }
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) 
  {
    super.onCreate(savedInstanceState);

    initLayout(R.layout.stations_dialog, R.string.title_stations );

    mList = (ListView) findViewById( R.id.list );
    // mList.setOnItemClickListener( this );
    // mList.setOnItemLongClickListener( this );
    mList.setDividerHeight( 2 );
    mAdapter = new StationAdapter( mContext, mParent, R.layout.two_columns, mStations );
    mList.setAdapter( mAdapter );
    
    ( (Button) findViewById(R.id.button_cancel ) ).setOnClickListener( this );
    ( (Button) findViewById(R.id.button_ok ) ).setOnClickListener( this );
    ( (Button) findViewById(R.id.button_import ) ).setOnClickListener( this );
  }

  public void onClick( View v ) 
  {
    if ( v.getId() == R.id.button_ok ) {
      mAdapter.setTargetNames();
      if (mParent.remapStationNames(mStations)) dismiss();
    } else if ( v.getId() == R.id.button_import ) {
      mParent.doReadNameMap( this );
    } else {
      // TDLog.v("Button Cancel");
      dismiss();
    }
  }

  /** read the station names map from a file
   *  each line contains two names: the existing name and the new name
   * @param isr input stream reader for the file of the names-map 
   */
  void readNames( InputStreamReader isr ) throws IOException
  {
    boolean update = false;
    BufferedReader br = new BufferedReader( isr );
    String line;
    while ( (line = br.readLine()) != null ) {
      // TDLog.v(line);
      String[] names = TDString.splitOnSpaces( line.trim() );
      if ( names.length == 2 ) {
        for ( StationMap sm : mStations ) if ( sm.mFrom.equals( names[0] ) ) {
          sm.mTo = names[1];
          update = true;
          break;
        }
      }
    }
    if ( update ) {
      mAdapter = new StationAdapter( mContext, mParent, R.layout.two_columns, mStations );
      mList.setAdapter( mAdapter );
    }
  }

}

