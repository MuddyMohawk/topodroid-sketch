/** @file ParserDat.java
 *
 * @author marco corvi
 * @date nov 2011
 *
 * @brief compass file parser
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.c3in;

import com.topodroid.util.TDLog;
import com.topodroid.util.TDString;

import com.topodroid.TDX.TopoGL;
import com.topodroid.TDX.TglParser;
import com.topodroid.inport.ParserCompass;
import com.topodroid.inport.ParserShot;
import com.topodroid.TDX.Cave3DSurvey;
import com.topodroid.TDX.Cave3DStation;
import com.topodroid.TDX.Cave3DShot;
import com.topodroid.TDX.Cave3DFix;
import com.topodroid.TDX.TDPath;

// import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.FileNotFoundException;
// import java.io.FileReader;
import java.io.InputStreamReader;
import java.io.BufferedReader;
// import java.io.StringWriter;
// import java.io.PrintWriter;
import java.util.ArrayList;

public class ParserDat extends TglParser
{
  static final int FLIP_NONE       = 0;
  static final int FLIP_HORIZONTAL = 1;
  static final int FLIP_VERTICAL   = 2;

  static final int DATA_NONE      = 0;
  static final int DATA_NORMAL    = 1;
  static final int DATA_DIMENSION = 2;

  // static final public int DAT = 1; // type DAT
  // static final public int MAK = 2;

  // MAK file
  // @param app
  // @param isr       input stream reader
  // @param name      survey name
  // @param pathname  MAK-file pathname
  public ParserDat( TopoGL app, InputStreamReader isr, String name, String pathname ) throws ParserException
  {
    super( app, name );
    // TDLog.v( "Parser MAK " + pathname );
    readFileMak( isr, pathname );
    // processShots();
    setShotSurveys();
    setSplaySurveys();
    setStationDepths();
  }

  // DAT file
  // @param app
  // @param isr   input stream reader
  // @param name  survey name
  public ParserDat( TopoGL app, InputStreamReader isr, String name ) throws ParserException
  {
    super( app, name );

    // TDLog.v( "Parser DAT " + name );
    readFileDat( isr, name, null, 0.0f, 0.0f, 0.0f );
    // processShots();
    setShotSurveys();
    setSplaySurveys();
    setStationDepths();
  }

  /** read input MAK file
   */
  private boolean readFileMak( InputStreamReader isr, String pathname )
                  throws ParserException
  {
    if ( isr == null ) {
      TDLog.e("Parser Mak: null input stream reader");
      return false;
    }

    String dirname = "./";
    int i = pathname.lastIndexOf('/');
    if ( i > 0 ) dirname = pathname.substring(0, i+1);
    // TDLog.v( "MAK file " + pathname + " dir " + dirname );

    try {
      BufferedReader br = new BufferedReader( isr );
      linenr = 0;
      for ( String line = nextLine( br ); line != null; line = nextLine( br ) ) {
        // line = line.trim();
        if ( line.startsWith( "#" ) ) {
          i = line.lastIndexOf( ',' );
          String file = line.substring(1,i);
          String filename0 = dirname + file;

          line = nextLine( br );
          if ( line == null || line.length() == 0 ) continue; // no georeference
	  i = line.indexOf( '[' );
          if ( i <= 0 ) continue; // missing station name
	  String station = line.substring(0,i);
	  int j = line.indexOf( ']' );
          if ( j <= i+3 ) continue; // bad syntax

	  String data = line.substring( i+3, j );
          String[] vals = data.split( "," );
          if ( vals.length >= 3 ) {
            try {
              int idx = TDString.nextIndex( vals, -1 );
	      double x = Double.parseDouble( vals[idx] );
              idx = TDString.nextIndex( vals, idx );
	      double y = Double.parseDouble( vals[idx] );
              idx = TDString.nextIndex( vals, idx );
	      double z = Double.parseDouble( vals[idx] );
              String survey = TDPath.getMainname( file );
              InputStreamReader isr0 = new InputStreamReader( new FileInputStream( filename0 ) );
	      readFileDat( isr0, survey, station, x, y, z ); // FIXME
	    } catch ( FileNotFoundException e ) {
	      TDLog.e(  "Error DAT file " + filename0 + " not found");
	    } catch ( NumberFormatException e ) {
	      TDLog.e(  "Error MAK file " + pathname + ":" + linenr );
	    }
	  }
	}
      }
    } catch ( IOException e ) {
      TDLog.e(  "MAK I/O error " + e.getMessage() );
      throw new ParserException( getName(), linenr );
    }
    // TDLog.v( "done read MAK file " + pathname );

    return ( shots.size() > 0 );
  }

  /** read input DAT file
   */
  private boolean readFileDat( InputStreamReader isr, String survey, String station, double x, double y, double z )
                  throws ParserException
  {
    ArrayList< Cave3DShot > temp_shots  = new ArrayList<>();
    ArrayList< Cave3DShot > temp_splays = new ArrayList<>();

    if ( isr == null ) {
      TDLog.e("Parser Dat: null input stream reader");
      return false;
    }

    // MAK references use the DAT filename as their survey namespace.
    String suffix = "@" + survey;
    try {
      for (ParserShot row : ParserCompass.readForViewer(isr, survey, mSplayUse > SPLAY_USE_SKIP)) {
        long flags = (row.duplicate ? Cave3DShot.FLAG_DUPLICATE : 0)
                   | (row.noPlot ? Cave3DShot.FLAG_COMMENTED : 0);
        if (row.to.isEmpty()) {
          if (mSplayUse > SPLAY_USE_SKIP && !row.noPlot) {
            Cave3DShot splay = new Cave3DShot(row.from + suffix, row.from + "-s" + temp_splays.size() + suffix, row.len, row.ber, row.cln, flags, 0, mColor);
            temp_splays.add(splay);
            splays.add(splay);
          }
        } else {
          if (station == null) station = row.from;
          Cave3DShot shot = new Cave3DShot(row.from + suffix, row.to + suffix, row.len, row.ber, row.cln, flags, 0, mColor);
          temp_shots.add(shot);
          shots.add(shot);
        }
      }
      if (station != null) fixes.add(new Cave3DFix(station + suffix, x, y, z, null, 1, 1, 0.0));
    } catch ( IOException e ) {
      TDLog.e( "DAT I/O error " + e.getMessage() );
      throw new ParserException( getName() + survey, linenr );
    }
    // TDLog.v( "DAT shots " + temp_shots.size() );
    processShots( temp_shots, temp_splays );
    return ( temp_shots.size() > 0 );
  }

  private void setShotSurveys()
  {
    for ( Cave3DShot sh : shots ) {
      Cave3DStation sf = sh.from_station;
      Cave3DStation st = sh.to_station;
      sh.mSurvey = null;
      if ( sf != null && st != null ) {
        String sv = sh.from;
        sv = sv.substring( 1 + sv.indexOf('@', 0) );
        for ( Cave3DSurvey srv : surveys ) {
          if ( srv.hasName( sv ) ) {
            // sh.mSurvey = srv;
            // sh.mSurveyNr = srv.number;
            // srv.addShotInfo( sh );
            srv.addShot( sh );
            break;
          }
        }
        if ( sh.mSurvey == null ) {
          Cave3DSurvey survey = new Cave3DSurvey(sv, 0);
          // sh.mSurvey = survey;
          // sh.mSurveyNr = survey.number;
          // survey.addShotInfo( sh );
          survey.addShot( sh );
          surveys.add( survey );
        } 
      }
    }
  }

  private void setSplaySurveys()
  {
    if ( mSplayUse == SPLAY_USE_SKIP ) return;
    for ( Cave3DShot sh : splays ) {
      String sv = null;
      Cave3DStation sf = sh.from_station;
      if ( sf == null ) {
        sf = sh.to_station;
        sv = sh.to;
      } else {
        sv = sh.from;
      }
      if ( sf != null ) {
        sv = sv.substring( 1 + sv.indexOf('@', 0) );
        for ( Cave3DSurvey srv : surveys ) {
          if ( srv.hasName( sv ) ) {
            // sh.mSurvey = srv;
            // sh.mSurveyNr = srv.number;
            // srv.addSplayInfo( sh );
            srv.addSplay( sh );
            break;
          }
        }
      }
    }
  }

  private void processShots( ArrayList<Cave3DShot> t_shots, ArrayList<Cave3DShot> t_splays )
  {
    if ( t_shots.size() == 0 ) return;
    if ( fixes.size() == 0 ) {
      // TDLog.v( "shots " + t_shots.size() + " fixes " + fixes.size() );
      Cave3DShot sh = t_shots.get( 0 );
      fixes.add( new Cave3DFix( sh.from, 0.0f, 0.0f, 0.0f, null, 1, 1, 0.0 ) ); // no WGS84 - M_TO_UNITS = 1 - zero convergence
    }
 
    int mLoopCnt = 0;
    // Cave3DFix f0 = fixes.get( 0 );
    // TDLog.v( "Process Shots. Fix " + f0.name + " " + f0.x + " " + f0.y + " " + f0.z );

    mCaveLength = 0.0f;
    mSurfaceLength = 0.0f;

    for ( Cave3DFix fix : fixes ) {
      boolean found = false;
      // TDLog.v( "checking fix " + fix.name );
      for ( Cave3DStation s1 : stations ) {
        if ( fix.hasName( s1.getFullName() ) ) { found = true; break; }
      }
      if ( found ) { // skip fixed stations that are already included in the model
        // TDLog.v( "found fix " + fix.name );
        continue; // go to next fix
      }
      // TDLog.v( "start station " + fix.name + " N " + fix.y + " E " + fix.x + " Z " + fix.z );
      stations.add( new Cave3DStation( fix.getFullName(), fix.x, fix.y, fix.z ) );
      // sh.from_station = s0;
    
      boolean repeat = true;
      while ( repeat ) {
        // TDLog.v( "scanning the t_shots");
        repeat = false;
        for ( Cave3DShot sh : t_shots ) {
          if ( sh.isUsed() ) continue; // go to next sh
          // TDLog.v( "check shot " + sh.from + " " + sh.to );
          // Cave3DStation sf = sh.from_station;
          // Cave3DStation st = sh.to_station;
          Cave3DStation sf = null;
          Cave3DStation st = null;
          for ( Cave3DStation s : stations ) {
            if ( sh.from.equals(s.getFullName() ) ) {
              sf = s;
              if (  sh.from_station == null ) sh.from_station = s;
              else if ( sh.from_station != s ) TDLog.e( "shot " + sh.from + " " + sh.to + " from-station mismatch ");
            } 
            if ( sh.to.equals( s.getFullName() ) )   {
              st = s;
              if (  sh.to_station == null ) sh.to_station = s;
              else if ( sh.to_station != s ) TDLog.e( "shot " + sh.from + " " + sh.to + " to-station mismatch ");
            }
            if ( sf != null && st != null ) break;
          }
          if ( sf != null && st != null ) {
            // TDLog.v( "unused shot " + sh.from + " " + sh.to + " : " + sf.name + " " + st.name );
            sh.setUsed( ); // LOOP
            if (!sh.isDuplicate() && !sh.isSurface()) {
              mCaveLength += sh.length();
            } else if ( sh.isSurface() ) {
              mSurfaceLength += sh.length();
            }
            // make a fake station
            Cave3DStation s = sh.getStationFromStation( sf );
            stations.add( s );
            s.addToName( mLoopCnt ); // s.name = s.name + "-" + mLoopCnt;
            ++ mLoopCnt;
            sh.to_station = s;
          } else if ( sf != null && st == null ) {
            // TDLog.v( "unused shot " + sh.from + " " + sh.to + " : " + sf.name + " null" );
            Cave3DStation s = sh.getStationFromStation( sf );
            stations.add( s );
            sh.to_station = s;
            // TDLog.v( "add station " + sh.to_station.name + " N " + sh.to_station.n + " E " + sh.to_station.e + " Z " + sh.to_station.z );
            sh.setUsed( );
            if (!sh.isDuplicate() && !sh.isSurface()) {
              mCaveLength += sh.length();
            } else if ( sh.isSurface() ) {
              mSurfaceLength += sh.length();
            }
            repeat = true;
          } else if ( sf == null && st != null ) { // always true
            // TDLog.v( "unused shot " + sh.from + " " + sh.to + " : null " + st.name );
            Cave3DStation s = sh.getStationFromStation( st );
            stations.add( s );
            sh.from_station = s;
            // TDLog.v( "add station " + sh.from_station.name + " N " + sh.from_station.n + " E " + sh.from_station.e + " Z " + sh.from_station.z );
            sh.setUsed( );
            if (!sh.isDuplicate() && !sh.isSurface()) {
              mCaveLength += sh.length();
            } else if ( sh.isSurface() ) {
              mSurfaceLength += sh.length();
            }
            repeat = true;
          } else {
            // TDLog.v( "unused shot " + sh.from + " " + sh.to + " : null null" );
          }
        }
      }
    } // for ( Cave3DFix fix : fixes )

    // 3D splay shots
    if ( mSplayUse > SPLAY_USE_SKIP ) {
      for ( Cave3DShot sh : t_splays ) {
        if ( sh.isUsed() || sh.from_station != null ) continue; // go to next sh
        // TDLog.v( "check shot " + sh.from + " " + sh.to );
        for ( Cave3DStation s : stations ) {
          if ( sh.from.equals( s.getFullName() ) ) { // s.name
            sh.from_station = s;
            sh.setUsed( );
            sh.to_station = sh.getStationFromStation( s );
            break;
          }
        }
      }
    }

    computeBoundingBox();
    // // bounding box
    // emin = emax = stations.get(0).e;
    // nmin = nmax = stations.get(0).n;
    // zmin = zmax = stations.get(0).z;
    // for ( Cave3DStation s : stations ) {
    //   if ( nmin > s.n )      nmin = s.n;
    //   else if ( nmax < s.n ) nmax = s.n;
    //   if ( emin > s.e )      emin = s.e;
    //   else if ( emax < s.e ) emax = s.e;
    //   if ( zmin > s.z )      zmin = s.z;
    //   else if ( zmax < s.z ) zmax = s.z;
    // }
  }

}
