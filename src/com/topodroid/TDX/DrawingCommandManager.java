/* @file DrawingCommandManager.java
 *
 * @author marco corvi
 * @date nov 2011
 *
 * @brief TopoDroid drawing: commands manager
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.TDX;

import com.topodroid.util.TDLog;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchPersistence;
import com.topodroid.util.TDVersion;
import com.topodroid.util.TDMath;
import com.topodroid.util.TDUtil;
import com.topodroid.ui.TDGreenDot;
import com.topodroid.num.TDNum;
import com.topodroid.math.TDVector;
import com.topodroid.prefs.TDSetting;
import com.topodroid.types.PlotType;
// import com.topodroid.math.Point2D; // intersection point

// import android.content.res.Configuration;
import android.app.Activity;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Display;

import java.util.List;
import java.util.Set;
import java.util.HashSet;
import java.util.Collections;
import java.util.ArrayList;
import java.io.BufferedWriter;
import java.io.PrintWriter;
import java.io.DataOutputStream;

// import java.util.Locale;

public class DrawingCommandManager
{
  private final static Object mSyncScrap = new Object();
  private final static Object mSyncOutline = new Object();


  // FIXED_ZOOM 
  private int mFixedZoom = 0;

  static final int BITMAP_PADDING = 20;
  private static final int SCREEN_REFERENCE_MARGIN = 20;
  private static final float EXPORT_BITMAP_SCALE = 10.0f;
  private static final float MIN_EXPORT_BITMAP_SCALE = 0.125f;
  private static final float EXPORT_DECORATION_GAP = 24.0f;
  private static final int EXPORT_RASTER_CLIP_LIMIT = 16383;
  private static final int EXPORT_TILE_SIZE = 2048;
  private int mMode = 0;  // command manager mode type (PLAN PROFILE SECTION OVERVIEW)

  static private volatile int mDisplayMode = DisplayMode.DISPLAY_PLOT; // this display mode is shared among command managers
  private RectF mBBox;
  boolean mIsExtended = false;

  private DrawingMeasureStartPath mFirstReference;
  private DrawingMeasureEndPath   mSecondReference;

  private DrawingPath mNorthLine;
  private DrawingScaleReference      mScaleRef; /*[AR] this is the instance of scale reference line*/
  private List< DrawingPath >        mGridStack1;
  private List< DrawingPath >        mGridStack10;
  private List< DrawingPath >        mGridStack100;
  private List< DrawingPath >        mLegsStack;
  private List< DrawingSplayPath >   mSplaysStack;
  // private List< DrawingPath >     mHighlight;  // highlighted path
  private List< DrawingStationName > mStations;    // survey stations
  // private List< DrawingFixedName >   mFixeds;      // survey stations

  private List< DrawingLinePath >    mPlotOutline; // scrap outline
  private List< DrawingOutlinePath > mXSectionOutlines;  // xsections outlines

  // buffer references
  private List< DrawingPath >        mTmpGridStack1   = null;
  private List< DrawingPath >        mTmpGridStack10  = null;
  private List< DrawingPath >        mTmpGridStack100 = null;
  private List< DrawingPath >        mTmpLegsStack    = null;
  private List< DrawingSplayPath >   mTmpSplaysStack  = null;
  private List< DrawingStationName > mTmpStations     = null;    // survey stations
  // private List< DrawingLinePath >    mTmpPlotOutline; // scrap outline
  // private List< DrawingOutlinePath > mTmpXSectionOutlines;  // xsections outlines

  float mOffx = 0;
  float mOffy = 0;

  // private int mScrapIdx = 0; // scrap index
  private List< Scrap > mScraps;
  private Scrap mCurrentScrap; // mScraps[ mScrapIdx ]
  private Scrap mSavedScrap = null;

  // final private List< ICanvasCommand >     mCurrentStack;
  // final private List< DrawingStationUser > mUserStations;  // user-inserted stations
  // final private List< ICanvasCommand >     mRedoStack;
  private Selection mSelectionFixed;
  // private SelectionSet mSelected;

  private boolean mDisplayPoints;

  private Matrix  mMatrix;
  private float   mScale; // current zoom: value of 1 pl in scene space
  private boolean mLandscape = false;
  private String  mPlotName;

  private int mMaxAreaIndex = 0; // index for area borders is managed here for all scraps in the drawing


  /** cstr
   * @param mode        command manager type
   * @param plot_name   plot name
   */
  DrawingCommandManager( int mode, String plot_name )
  {
    // TDLog.v(plot_name + " command manager mode " + mode );
    mMode = mode;
    mIsExtended  = false;
    mBBox = new RectF();
    mNorthLine       = null;
    mFirstReference  = null;
    mSecondReference = null;

    mGridStack1   = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mGridStack10  = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mGridStack100 = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mLegsStack    = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mSplaysStack  = Collections.synchronizedList(new ArrayList< DrawingSplayPath >());
    mStations     = Collections.synchronizedList(new ArrayList< DrawingStationName >());
    mPlotOutline  = Collections.synchronizedList(new ArrayList< DrawingLinePath >());
    mXSectionOutlines = Collections.synchronizedList(new ArrayList< DrawingOutlinePath >());

    mPlotName     = plot_name;
    mScraps       = Collections.synchronizedList(new ArrayList< Scrap >());
    mCurrentScrap = new Scrap( 0, mPlotName );
    mScraps.add( mCurrentScrap );

    // mCurrentStack = Collections.synchronizedList(new ArrayList< ICanvasCommand >());
    // mUserStations = Collections.synchronizedList(new ArrayList< DrawingStationUser >());
    // mRedoStack    = Collections.synchronizedList(new ArrayList< ICanvasCommand >());
    // // mHighlight = Collections.synchronizedList(new ArrayList< DrawingPath >());
    // // PATH_MULTISELECT
    // mMultiselected = Collections.synchronizedList( new ArrayList< DrawingPath >());
    mSelectionFixed = new Selection();
    // mSelected     = new SelectionSet();

    mMatrix       = new Matrix(); // identity
  }

  // ----------------------------------------------------------------
  // display MODE
  
  /** set the mode of display
   * @param mode  ...
   */
  static void setDisplayMode( int mode ) { mDisplayMode = mode; }

  /** @return the mode of display
   */
  static int getDisplayMode( ) { return mDisplayMode; }

  // FIXED_ZOOM
  /** set whether the zoom is fixed
   * @param fixed_zoom whether the zoom is fixed
   * @note called by DrawingWindow
   */
  void setFixedZoom( int fixed_zoom ) { mFixedZoom = fixed_zoom; }

  /** @return the value of fixed-zoom (0 = non-fixed)
   */
  int getFixedZoom( ) { return mFixedZoom; }

  /** @return true if the zoom is fixed
   */
  boolean isFixedZoom() { return mFixedZoom > 0; }

  /** @return the display scale
   */
  float getScale() { return mScale; }

  // ----------------------------------------------------------------
  // SCRAPS management

  int scrapIndex() { return ( mCurrentScrap == null )? -1 : mCurrentScrap.mScrapIdx; }

  /** @return the scrap number (in the list) for a given scap index, or -1 if not found
   * @param idx   scrap index
   */
  private int getScrapNr( int idx )
  {
    int nr = 0;
    for ( Scrap s : mScraps ) {
      if ( s.mScrapIdx == idx ) return nr;
      ++ nr;
    }
    return -1;
  }

  /** @return the maximum scrap index, or -1 if the scrap list is empty
   */
  private int getMaxScrapIdx()
  { 
    int max = -1;
    for ( Scrap s : mScraps ) {
      if ( s.mScrapIdx > max ) max = s.mScrapIdx;
    }
    return max;
    // int size = mScraps.size();
    // return ( size == 0 )? -1 : mScraps.get( size-1 ).mScrapIdx; 
  }

  /** set the current scrap
   * @param s  scrap that us set to current
   */
  private void setCurrentScrapByScrap( Scrap s )
  { 
    mCurrentScrap = s;
    // mScrapIdx = mCurrentScrap.mScrapIdx;
    // TDLog.v("set current scrap by scrap " + mCurrentScrap.mScrapIdx );
  }

  /** set the current scrap
   * @param nr   order-number of the scrap in the list (neg: first, more than size: last)
   */
  private void setCurrentScrapByNr( int nr )
  {
    if ( mMode >= 3 ) return;
    int size = mScraps.size();
    if ( size == 0 ) return;
    if ( nr >= size ) { nr = 0; } 
    else if ( nr < 0 ) { nr = size - 1; }
    mCurrentScrap = mScraps.get( nr );
    // mScrapIdx = mCurrentScrap.mScrapIdx;
    // TDLog.v("set current scrap by nr " + nr + " idx " + mCurrentScrap.mScrapIdx );
  }

  /** set the current scrap by the index
   * @param idx   index of the current scrap
   */
  private void setCurrentScrapByIdx( int idx ) // force = false // TH2EDIT no force
  {
    // TDLog.v("set current scrap by idx " + idx + " current scrap idx " + ( (mCurrentScrap==null)? "undef." : mCurrentScrap.mScrapIdx ) );
    if ( idx < 0 ) return; // -1;
    if ( mCurrentScrap != null && idx == mCurrentScrap.mScrapIdx ) return;
    // if ( mMode >= 3 && idx > 0 ) { // TODO CHECK
    //   TDLog.v("Xsection scrap idx " + idx );
    //   return;
    // }
    for ( Scrap s : mScraps ) {
      if ( s.mScrapIdx == idx ) {
        setCurrentScrapByScrap( s );
        return;
      }
    }
    // if ( idx >= getMaxScrapIdx() ) newScrapIndex( false ); // TH2EDIT no false
    // TDLog.v("add scrap - idx " + idx );
    addScrap( idx ); // TH2EDIT no false // this sets the new scrap as current scrap
    // mScrapIdx = idx;
    // mCurrentScrap = mScraps.get( idx );
    // TDLog.v("set current scrap by idx " + mScrapIdx );
  }

  /** change current scrap
   * @param force  ...
   * @param k   advance step (in the list)
   * @return the cuurent scrap index
   */
  int toggleScrapIndex( boolean force, int k ) // TH2EDIT no force
  { 
    if ( force || mMode < 3 ) { // TH2EDIT no force
      if ( isMultiselection() ) { // implicit multiselection store
        mSavedScrap = mCurrentScrap;
        // TDLog.v("set saved scrap " + mSavedScrap.mScrapIdx );
      }
      int nr = getScrapNr( mCurrentScrap.mScrapIdx ) + k;
      // TDLog.v("toggle scrap nr " + nr + " (current index " + mCurrentScrap.mScrapIdx + ")" );
      setCurrentScrapByNr( nr );
    }
    return mCurrentScrap.mScrapIdx;
  }

  /** delete the current scrap
   * @param force  ...
   * @return true if the scrap has been deleted
   */
  boolean deleteCurrentScrap( boolean force ) // TH2EDIT no force
  { 
    if ( ( ! force ) && mMode >= 3 ) return false; // TH2EDIT no force
    if ( mScraps.size() <= 1 ) return false;
    int idx = mCurrentScrap.mScrapIdx;
    for ( Scrap s : mScraps ) {
      if ( s.mScrapIdx == idx ) {
        mScraps.remove( s );
        setCurrentScrapByNr( 0 );
        sketchChanged();
        return true;
      }    
    }
    return false;
  }
  
  /** get a new scrap index
   * @param force  ...
   * @return the new scrap index
   */
  int newScrapIndex( boolean force )  // TH2EDIT no force
  { 
    if ( force || mMode < 3 ) { // TH2EDIT no force
      if ( isMultiselection() ) { // implicit multiselection store
        mSavedScrap = mCurrentScrap;
        // TDLog.v("set saved scrap " + mSavedScrap.mScrapIdx );
      }
      int idx = getMaxScrapIdx() + 1;
      // TDLog.v( "plot " + mPlotName + " scrap idx " + idx + ": current nr " + mScraps.size() );
      addScrap( idx ); // this sets the new scrap as current scrap
      // mScrapIdx = idx;
      // FIXME-HIDE addShotsToScrapSelection( mCurrentScrap );
    }
    return mCurrentScrap.mScrapIdx;
  }

  /** move multiselection from the saved scrap to the current scrap
   * @return true if the multiselection has been moved (or self-moved)
   */
  boolean restoreMultiselection()
  {
    if ( mSavedScrap == null ) return false;
    if ( mCurrentScrap == mSavedScrap ) {
      mCurrentScrap.resetMultiselection();
      return true;
    }
    if ( mCurrentScrap.moveMultiselection( mSavedScrap ) ) {
      mSavedScrap = null;
      return true;
    }
    return false;
  }

  /** @return true if there is a saved scrap
   */
  boolean hasStoredMultiselection() { return mSavedScrap != null; }

  /** add a new scrap with a specified index, and set it as the current scrap
   * @param idx   scrap index
   * @return the new scrap 
   */
  private Scrap addScrap( int idx )
  {
    mCurrentScrap = new Scrap( idx, mPlotName );
    mScraps.add( mCurrentScrap ); 
    return mCurrentScrap;
  }

  /** @return the maximum scrap index plus one (this was the list.size() when the scrap indices were consecutive)
   * @note used by DXF export
   */
  public int scrapMaxIndex() 
  { 
    int max = -1;
    for ( Scrap s : mScraps ) if ( s.mScrapIdx > max ) max = s.mScrapIdx;
    return max + 1;
  }

  /** @return the number of scraps in the list
   */
  public int scrapNumber() { return mScraps.size(); }

  /** @return the number of the current scrap in the list, or -1 if the current scrap is not in the list
   */
  public int currentScrapNumber() 
  { 
    int idx = mCurrentScrap.mScrapIdx;
    int nr = 0;
    for ( Scrap s : mScraps ) {
      if ( s.mScrapIdx == idx ) return nr;
      ++ nr;
    }
    return -1;
  }

  /** @return the list of scraps
   * @note for export classes
   */
  public List< Scrap > getScraps() { return mScraps; }

  /** rebind line paints after the line library has been reloaded
   */
  void refreshLinePaints()
  {
    refreshLinePaints( null );
  }

  /** rebind line paints after the line library has been reloaded
   * @param indexMap old line index to new line index map
   */
  void refreshLinePaints( int[] indexMap )
  {
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.refreshLinePaints( indexMap );
    }
    synchronized( mSyncOutline ) {
      for ( DrawingLinePath path : mPlotOutline ) {
        if ( path != null ) path.setLineType( DrawingWindow.mapSymbolIndex( indexMap, path.mLineType ) );
      }
    }
    synchronized( TDPath.mXSectionsLock ) {
      for ( DrawingOutlinePath path : mXSectionOutlines ) {
        if ( path != null && path.mPath != null ) path.mPath.setLineType( DrawingWindow.mapSymbolIndex( indexMap, path.mPath.mLineType ) );
      }
    }
  }

  /** rebind point paints after the point library has been reloaded
   * @param indexMap old point index to new point index map
   */
  void refreshPointPaints( int[] indexMap )
  {
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.refreshPointPaints( indexMap );
    }
  }

  /** rebind area paints after the area library has been reloaded
   * @param indexMap old area index to new area index map
   */
  void refreshAreaPaints( int[] indexMap )
  {
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.refreshAreaPaints( indexMap );
    }
  }
  
  // TH2EDIT scrap options are used only for TH2EDIT
  public boolean setScrapOptions( int idx, String options )
  {
    for ( Scrap s : mScraps ) {
      if ( idx == s.mScrapIdx ) {
        s.mScrapOptions = options;
        return true;
      }
    }
    return false;
  }

  // /** @return the scrap with given index
  //  * @param idx   scrap index
  //  */
  // private Scrap getScrapByIndex( int idx ) 
  // {
  //   for ( Scrap s : mScraps ) {
  //     if ( idx == s.mScrapIdx ) return s;
  //   }
  //   return null;
  // }

  // ----------------------------------------------------------------
  // PATH_MULTISELECT

  /** @return true if the current scrap has a multiselection
   */
  boolean isMultiselection() { return mCurrentScrap.isMultiselection; }

  /** @return the type of the multiselection of the current scrap (-1 if none)
   */
  int getMultiselectionType() { return mCurrentScrap.getMultiselectionType(); }

  /** clear the multiselction of the current scrap
   */
  void resetMultiselection() 
  { 
    mCurrentScrap.resetMultiselection();
    mSavedScrap = null;
  }

  /** store the multiselction of the current scrap
   * (for later restore in another scrap)
   */
  void storeMultiselection() 
  { 
    if ( mCurrentScrap.isMultiselection ) {
      mSavedScrap = mCurrentScrap;
    }
  }

  /** start the multiselection in the current scrap
   */
  void startMultiselection() { mCurrentScrap.startMultiselection(); }

  /** delete the items in the multiselction of the current scrap
   */
  void deleteMultiselection() { mCurrentScrap.deleteMultiselection(); }

  /** decimate the lines in the multiselction of the current scrap
   */
  void decimateMultiselection() { mCurrentScrap.decimateMultiselection(); }

  /** join the lines in the multiselction of the current scrap
   */
  void joinMultiselection( float dmin ) { mCurrentScrap.joinMultiselection( dmin ); }

  // ----------------------------------------------------------------
  // the CURRENT STATION is displayed green
  private DrawingStationName mCurrentStationName = null;

  /** set the current station
   * @param st   current station
   */
  void setCurrentStationName( DrawingStationName st ) { mCurrentStationName = st; }

  /** @return the current station
   */
  DrawingStationName getCurrentStationName( ) { return mCurrentStationName; }

  // /** @return true if the current station is set
  //  */
  // boolean hasCurrentStation() { return mCurrentStationName != null; }

  // ----------------------------------------------------------------

  /** @return a list (copy) of the drawing objects
   * @note used by DrawingDxf and DrawingSvg, and exportAsCsx
   */
  public List< DrawingPath > getCommands()
  { 
    ArrayList< DrawingPath > ret = new ArrayList<>();
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.addCommandsToList( ret );
    }
    return ret;
  }

  /**
   * @return an immutable inventory of canonical symbols in every scrap of this plot.
   * Drawing objects are copied under the normal scrap/command lock order; symbol
   * names are resolved only after those locks have been released.
   */
  PlotSymbolUsageSnapshot plotSymbolUsageSnapshot()
  {
    for ( int attempt = 0; attempt < 3; ++attempt ) {
      int generation = BrushManager.symbolLibraryGeneration();
      List< DrawingPath > commands = getCommands();
      ArrayList< PlotSymbolUsageSnapshot.RawOccurrence > raw = new ArrayList<>();
      for ( DrawingPath path : commands ) {
        if ( path instanceof DrawingPointPath ) {
          if ( path instanceof DrawingLabelPath ) continue;
          DrawingPointPath point = (DrawingPointPath)path;
          int type = point.mPointType;
          if ( BrushManager.isPointMedia( type ) || BrushManager.isPointSection( type )
            || BrushManager.isPointReference( type ) || BrushManager.isPointPicture( type ) ) continue;
          raw.add( new PlotSymbolUsageSnapshot.RawOccurrence(
            PlotSymbolUsageSnapshot.Kind.POINT, type, point.cx, point.cy, point.mScrap ) );
        } else if ( path instanceof DrawingLinePath ) {
          DrawingLinePath line = (DrawingLinePath)path;
          raw.add( new PlotSymbolUsageSnapshot.RawOccurrence(
            PlotSymbolUsageSnapshot.Kind.LINE, line.mLineType,
            ( line.left + line.right ) * 0.5f, ( line.top + line.bottom ) * 0.5f, line.mScrap ) );
        } else if ( path instanceof DrawingAreaPath ) {
          DrawingAreaPath area = (DrawingAreaPath)path;
          raw.add( new PlotSymbolUsageSnapshot.RawOccurrence(
            PlotSymbolUsageSnapshot.Kind.AREA, area.mAreaType,
            ( area.left + area.right ) * 0.5f, ( area.top + area.bottom ) * 0.5f, area.mScrap ) );
        }
      }
      PlotSymbolUsageSnapshot resolved = PlotSymbolUsageSnapshot.resolve( raw );
      if ( generation == BrushManager.symbolLibraryGeneration() ) return resolved;
    }
    return PlotSymbolUsageSnapshot.empty();
  }

  void refreshSpecialPointLayouts()
  {
    for ( DrawingPath path : getCommands() ) {
      if ( path instanceof DrawingSemanticPointPath ) {
        ((DrawingSemanticPointPath)path).refreshPreparedSpecialState();
      }
    }
  }

  // accessors used by DrawingDxf and DrawingSvg
  /** @return the list of legs
   */
  public List< DrawingPath >        getLegs()         { return mLegsStack;    } 

  /** @return the list of splays
   */
  public List< DrawingSplayPath >   getSplays()       { return mSplaysStack;  }

  /** @return the list of station names
   */
  public List< DrawingStationName > getStations()     { return mStations;     } 

  // List< DrawingFixedName >   getFixeds()       { return mFixeds;     } 
  // List< DrawingStationUser > getUserStations() { return mUserStations; }

  /** @return the list of user stations
   */
  public List< DrawingStationUser > getUserStations() 
  {
    ArrayList< DrawingStationUser > ret = new ArrayList<>();
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.addUserStationsToList( ret ); 
    }
    return ret;
  }

  /** @return true if there are user stations
   */
  public boolean hasUserStations() 
  {
    boolean ret = false;
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) if ( scrap.hasUserStations() ) { ret = true; break; }
    }
    return ret;
  }

  // accessor for DrawingSvg
  /** @return the 1-cell grid
   */
  public List< DrawingPath > getGrid1()   { return mGridStack1; }

  /** @return the 10-cell grid
   */
  public List< DrawingPath > getGrid10()  { return mGridStack10; }

  /** @return the 100-cell grid
   */
  public List< DrawingPath > getGrid100() { return mGridStack100; }

  private int mSelectMode = Drawing.FILTER_ALL;
  void setSelectMode( int mode ) { mSelectMode = mode; }

  // ------------------------------------------------------------
  // ERASER
  private boolean hasEraser = false;
  private float mEraserX = 0; // eraser (x,y) canvas coords
  private float mEraserY = 0;
  private float mEraserR = 0; // eraser radius

  /** set the eraser circle
   * @param x    X canvas coords
   * @param y    Y canvas coords
   * @param r    circle radius
   */
  void setEraser( float x, float y, float r )
  {
    // TDLog.v("set eraser " + x + " " + y + " " + r );
    mEraserX = x;
    mEraserY = y;
    mEraserR = r;
    hasEraser = true;
  }

  /** finish an erase command
   */
  void endEraser() { hasEraser = false; }

  /** draw the erased circle
   * @param canvas   canvas
   * @note called only if hasEraser is true
   */
  private void drawEraser( Canvas canvas )
  {
    Path path = new Path();
    path.addCircle( mEraserX, mEraserY, mEraserR, Path.Direction.CCW );
    // path.transform( mMatrix );
    canvas.drawPath( path, BrushManager.highlightPaint2 );
  }

  /** draw the side-drag rectangles
   * @param canvas   canvas
   */ 
  private void drawSideDrag( Canvas canvas )
  {
    Path path = new Path();
    float xl = TopoDroidApp.mBorderLeft;
    float xr = TopoDroidApp.mBorderRight;
    float ww = TopoDroidApp.mDisplayWidth;
    float hh = TopoDroidApp.mDisplayHeight;
    float h8 = TopoDroidApp.mBorderTop;    // hh / 8;
    float h7 = TopoDroidApp.mBorderBottom; // hh - h8;
    path.moveTo(  0,  0);
    path.lineTo( xl,  0);
    path.lineTo( xl, h8);
    path.lineTo(  0, h8);
    path.lineTo(  0,  0);
    path.moveTo(  0, h7);
    path.lineTo( xl, h7);
    path.lineTo( xl, hh);
    path.lineTo(  0, hh);
    path.lineTo(  0, h7);
    path.moveTo( xr,  0);
    path.lineTo( ww,  0);
    path.lineTo( ww, h8);
    path.lineTo( xr, h8);
    path.lineTo( xr,  0);
    path.moveTo( xr, h7);
    path.lineTo( ww, h7);
    path.lineTo( ww, hh);
    path.lineTo( xr, hh);
    path.lineTo( xr, h7);
    canvas.drawPath( path, BrushManager.sideDragPaint );
  }

  // ------------------------------------------------------------

  /* FIXME_HIGHLIGHT
  void highlights( TopoDroidApp app ) 
  {
    synchronized( TDPath.mShotsLock ) {
      highlightsSplays( app );
      highlightsLegs( app );
    }
  }

  private void highlightsSplays( TopoDroidApp app )
  {
    for ( DrawingSplayPath path : mSplaysStack ) {
      if ( app.hasHighlightedId( path.mBlock.mId ) ) { 
        path.setPathPaint( BrushManager.errorPaint );
      }
    }
  }

  private void highlightsLegs( TopoDroidApp app )
  {
    for ( DrawingPath path : mLegsStack ) {
      if ( app.hasHighlightedId( path.mBlock.mId ) ) { 
        path.setPathPaint( BrushManager.errorPaint );
      }
    }
  }
  */

  /** set the alpha flag for the splays
   * @param on   whether to set the flag
   * the alpha flag is set only if the angle falls off the interval [ SectionSplay, 180-SectionSplay ]
   */
  void setSplayAlpha( boolean on ) 
  {
    for ( DrawingSplayPath p : mSplaysStack ) {
      if ( p.getCosine() > TDSetting.mCosSectionSplay || p.getCosine() < -TDSetting.mCosSectionSplay ) p.setPaintAlpha( on );
    }
  }

  // UNUSED
  // /** Check if any line overlaps another of the same type - in the current scrap
  //  * @note in case of overlap the overlapped line is removed 
  //  * this is a FIX method: it fixes "double" drawings which should not occur anyways
  //  */
  // void checkLines() { mCurrentScrap.checkLines(); }

  /** Flip the X-axis: flip the sketch horizontally)
   * @param paths    list of sketch items
   */
  private void flipXAxes( List< DrawingPath > paths )
  {
    final float z = 1/mScale;
    for ( DrawingPath path : paths ) {
      path.flipXAxis( z );
    }
  }

  /** flip splays horizontally
   * @param paths    list of splays
   */
  private void flipSplayXAxes( List< DrawingSplayPath > paths )
  {
    final float z = 1/mScale;
    for ( DrawingSplayPath path : paths ) {
      ((DrawingPath)path).flipXAxis( z ); // IS THIS OK ???
    }
  }

  /** flip the sketch horizontally
   * @param z   current zoom
   * @param flip_scrap  whether to flip only current scrap
   * @note from ICanvasCommand
   */
  public void flipXAxis( float z, boolean flip_scrap )
  {
    synchronized( TDPath.mGridsLock ) {
      flipXAxes( mGridStack1 );
      if ( mNorthLine != null ) mNorthLine.flipXAxis(z);
      flipXAxes( mGridStack10 );
      flipXAxes( mGridStack100 );
    }
    synchronized( TDPath.mShotsLock ) { 
      flipXAxes( mLegsStack );
      flipSplayXAxes( mSplaysStack );
    }
    // FIXME 
    synchronized( mSyncOutline ) { mPlotOutline.clear(); }
    synchronized( TDPath.mXSectionsLock ) { mXSectionOutlines.clear(); }
 
    synchronized( TDPath.mStationsLock ) {
      for ( DrawingStationName st : mStations ) st.flipXAxis(z);
      // for ( DrawingFixedName   fx : mFixeds )   fx.flipXAxis(z);
    }
    synchronized( mSyncScrap ) {
      if ( flip_scrap ) {
        if ( mCurrentScrap != null ) mCurrentScrap.flipXAxis( z );
      } else {
        for ( Scrap scrap : mScraps ) scrap.flipXAxis( z );
      }
    }
  }

  /** shift the drawing: translate the drawing by (x,y)
   * @param x   X shift
   * @param y   Y shift
   * @param shift_scrap whether to shift only the current scrap
   */
  void shiftDrawing( float x, float y, boolean shift_scrap )
  {
    // if ( mStations != null ) {
    //   synchronized( TDPath.mStationsLock ) {
    //     for ( DrawingStationName st : mStations ) st.shiftBy( x, y );
    //     for ( DrawingFixedName fx : mFixeds ) fx.shiftBy( x, y );
    //   }
    // }
    synchronized( mSyncScrap ) {
      if ( shift_scrap ) {
        if ( mCurrentScrap != null ) mCurrentScrap.shiftDrawing( x, y );
      } else {
        for ( Scrap scrap : mScraps ) scrap.shiftDrawing( x, y );
      }
    }
  }

  // /** scale the drawing (by z)
  //  * @param z    scale factor
  //  * @param shift_scrap whether to scale only the current scrap
  //  */
  // void scaleDrawing( float z, boolean scale_scrap )
  // {
  //   // if ( mStations != null ) {
  //   //   synchronized( TDPath.mStationsLock ) {
  //   //     for ( DrawingStationName st : mStations ) st.scaleBy( z );
  //   //     for ( DrawingFixedName fx : mFixeds ) fx.scaleBy( z );
  //   //   }
  //   // }
  //   Matrix m = new Matrix();
  //   m.postScale(z,z);
  //   synchronized( mSyncScrap ) {
  //     if ( scale_scrap ) {
  //       if ( mCurrentScrap != null ) mCurrentScrap.scaleDrawing(z, m );
  //     } else {
  //       for ( Scrap scrap : mScraps ) scrap.scaleDrawing( z, m );
  //     }
  //   }
  // }

  /** affine transform the drawing
   * @param a    transform A coeff
   * @param b    transform B coeff
   * @param c    transform C coeff
   * @param d    transform D coeff
   * @param e    transform E coeff
   * @param f    transform F coeff
   * @param affine_scrap whether to transform only the current scrap
   *
   * the transformation is
   *   x' = a x + b y + c
   *   y' = d x + e y + f
   */
  void affineTransformDrawing( float a, float b, float c, float d, float e, float f, boolean affine_scrap ) 
  {
    Matrix m = new Matrix();
    float[] mm = new float[9];
    mm[0] = a; mm[1] = b; mm[2] = c;
    mm[3] = d; mm[4] = e; mm[5] = f;
    mm[6] = 0; mm[7] = 0; mm[8] = 1;
    m.setValues( mm );
    synchronized( mSyncScrap ) {
      if ( affine_scrap ) {
        if ( mCurrentScrap != null ) mCurrentScrap.affineTransformDrawing( mm, m );
      } else {
        for ( Scrap scrap : mScraps ) scrap.affineTransformDrawing( mm, m );
      }
    }
  }


  /** add the scalebar
   * @param decl   declination [degrees]
   * @note this is the only place DrawingScaleReference is instantiated
   */
  void addScaleRef( float decl ) // boolean with_azimuth
  {
    DrawingScaleReference scale_ref = new DrawingScaleReference( BrushManager.referencePaint, 
      new Point(20,-(int)(20+40*Float.parseFloat( TDInstance.getResources().getString( R.string.dimmy ) ) )),
      0.33f,
      decl ); // with_azimuth
    synchronized ( TDPath.mGridsLock ) { mScaleRef = scale_ref; }
  }

  // void debug()
  // {
  //   // TDLog.v("CMD Manager grid " + mGridStack1.toArray().length + " " 
  //                                   + mGridStack10.toArray().length + " " 
  //                                   + mGridStack100.toArray().length + " legs "
  //                                   + mLegsStack.toArray().length + " "
  //                                   + mSplaysStack.toArray().length + " items "
  //                                   + mCurrentStack.toArray().length );
  // }

  /** clear the selected set: forward to the scraps
   */
  void syncClearSelected()
  { 
    synchronized( TDPath.mSelectionLock ) { 
      synchronized( mSyncScrap ) {
        for ( Scrap scrap : mScraps ) scrap.clearSelected();
      }
   }
  }

  /** clear the shots/stations - only for extended profile
   */
  void clearShotsAndStations( )
  {
    synchronized( TDPath.mSelectionLock ) { 
      mSelectionFixed.clearReferencePoints();
      // FIXME-HIDE synchronized( mSyncScrap ) for ( Scrap scrap : mScraps ) scrap.clearShotsAndStations();
    }
  }

  /** clear the sketch references
   */
  void clearReferences()
  {
    // TDLog.v( "clear references");
    synchronized( TDPath.mGridsLock ) {
      mNorthLine       = null;
      mFirstReference  = null;
      mSecondReference = null;
      mGridStack1.clear();
      mGridStack10.clear();
      mGridStack100.clear();
      mScaleRef = null;
    }

    synchronized( TDPath.mShotsLock ) {
      mLegsStack.clear();
      mSplaysStack.clear();
      
    }
    synchronized( mSyncOutline )            { mPlotOutline.clear(); }
    synchronized( TDPath.mXSectionsLock   ) { mXSectionOutlines.clear(); }
    synchronized( TDPath.mStationsLock )    { mStations.clear(); }
    // synchronized( TDPath.mFixedsLock   )    { mFixeds.clear(); }
    syncClearSelected();
  }

  /** clear the sketch temporary references
   */
  void clearTmpReferences()
  {
    // TDLog.v( "clear references");
    synchronized( TDPath.mGridsLock ) {
      mNorthLine       = null;
      mFirstReference  = null;
      mSecondReference = null;
      mScaleRef = null;
    }
    mTmpGridStack1   = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mTmpGridStack10  = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mTmpGridStack100 = Collections.synchronizedList(new ArrayList< DrawingPath >());

    mTmpLegsStack    = Collections.synchronizedList(new ArrayList< DrawingPath >());
    mTmpSplaysStack  = Collections.synchronizedList(new ArrayList< DrawingSplayPath >());

    mTmpStations     = Collections.synchronizedList(new ArrayList< DrawingStationName >());

    // mTmpPlotOutline  = Collections.synchronizedList(new ArrayList< DrawingLinePath >());
    // mTmpXSectionOutlines = Collections.synchronizedList(new ArrayList< DrawingOutlinePath >());
    // mFixeds       = Collections.synchronizedList(new ArrayList< DrawingFixedName >());

    synchronized( mSyncOutline )            { mPlotOutline.clear(); }
    synchronized( TDPath.mXSectionsLock   ) { mXSectionOutlines.clear(); }
    // synchronized( TDPath.mFixedsLock   )    { mTmpFixeds.clear(); }

    syncClearSelected();
  }

  /** start to create a new sketch reference-set (clear the temporary reference-set)
   */
  void newReferences()
  {
    clearTmpReferences();
  }

  /** commit the sketch references 
   */
  void commitReferences()
  {
    synchronized( TDPath.mGridsLock ) {
      mGridStack1   = mTmpGridStack1;
      mGridStack10  = mTmpGridStack10;
      mGridStack100 = mTmpGridStack100;
    }
    synchronized( TDPath.mShotsLock ) {
      mLegsStack   = mTmpLegsStack;
      mSplaysStack = mTmpSplaysStack;
      // TDLog.v("commit refs: legs " + mLegsStack.size() + " splays " + mSplaysStack.size() );
    }
    synchronized( TDPath.mStationsLock ) { 
      mStations = mTmpStations;
    }
    mTmpGridStack1   = null;
    mTmpGridStack10  = null;
    mTmpGridStack100 = null;
    mTmpLegsStack    = null;
    mTmpSplaysStack  = null;
    mTmpStations     = null;
  }

  /** clear the sketch items: forward the clear to the scraps
   * @note called only by clearDrawing
   */
  private void clearSketchItems()
  {
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.clearSketchItems();
    }
    // FIXME: two lines added 20220916
    mScraps.clear();      // TH2EDIT added
    mScraps.add( mCurrentScrap );
    syncClearSelected();
    mDisplayPoints = false;
  }

  /** clear the drawing: clear the references and the sketch items
   * @note called only for th2 drawing import 
   */
  void clearDrawing()
  {
    // TDLog.v("COMMAND clear drawing");
    clearReferences();
    clearSketchItems();
    // mMatrix = new Matrix(); // identity
  }


  /** set the path for the first point of a measurement
   * @param path   path for the first point
   * @note first and second references are used only by the OverviewWindow
   */
  void setFirstReference( DrawingMeasureStartPath path ) { synchronized( TDPath.mGridsLock ) { mFirstReference = path; } }

  /** set the path for the second point of a measurement
   * @param path   path for the second point
   * @note first and second references are used only by the OverviewWindow
   */
  void setSecondReference( DrawingMeasureEndPath path ) { synchronized( TDPath.mGridsLock ) { mSecondReference = path; } }

  /** add the path for the second point of a measurement
   * @param x  X coord of the point added to the second reference
   * @param y  Y coord of the point added to the second reference
   * @note first and second references are used only by the OverviewWindow
   */
  void addSecondReference( float x, float y ) 
  {
    synchronized( TDPath.mGridsLock ) { 
      // if ( mSecondReference != null ) mSecondReference.pathAddLineTo(x,y); 
      if ( mSecondReference != null ) mSecondReference.setEndPath(x,y); 
    }
  }

  /** @return the next index for the ID of the area border
   */
  int getNextAreaIndex() 
  {
    ++mMaxAreaIndex;
    return mMaxAreaIndex;
  }

  /** get the shots that intersect a line portion
   * @param p1 first point of the line portion
   * @param p2 second point of the line portion
   * @return the list of shots that intersects the segment (p1--p2)
   */
  List< DrawingPathIntersection > getIntersectionShot( LinePoint p1, LinePoint p2 )
  {
    List< DrawingPathIntersection > ret = new ArrayList<>();
    // Float pt = Float.valueOf( 0 );
    for ( DrawingPath p : mLegsStack ) {
      if ( p.mType == DrawingPath.DRAWING_PATH_FIXED ) {
        float t = p.intersectSegment( p1.x, p1.y, p2.x, p2.y );
        if ( t >= 0 && t <= 1 ) {
          ret.add( new DrawingPathIntersection( p, t ) );
        }
      }
    }
    return ret;
  }

  /** @return the station at the point (x,y)
   * @param x    X coord of the point
   * @param y    Y coord of the point
   * @param size half-side of search square
   * Return the station inside the square centered at (x,y) of side 2*size
   */
  DrawingStationName getStationAt( float x, float y, float size ) // x,y canvas coords
  {
    // TDLog.v( "get station at " + x + " " + y );
    for ( DrawingStationName st : mStations ) {
      // TDLog.v( "station at " + st.cx + " " + st.cy );
      if ( Math.abs( x - st.cx ) < size && Math.abs( y - st.cy ) < size ) return st;
    }
    return null;
  }

  /** Return the nearest plotted station, without a distance cutoff. */
  DrawingStationName getNearestStation( float x, float y )
  {
    DrawingStationName nearest = null;
    double best = Double.POSITIVE_INFINITY;
    for ( DrawingStationName station : mStations ) {
      double dx = x - station.cx;
      double dy = y - station.cy;
      double distance = dx * dx + dy * dy;
      if ( distance < best ) {
        best = distance;
        nearest = station;
      }
    }
    return nearest;
  }

  /** @return a station name by the name
   * @param name   name of the station
   */
  public DrawingStationName getStation( String name ) 
  {
    for ( DrawingStationName st : mStations ) {
      if ( name.equals( st.getName() ) ) return st;
    }
    return null;
  }

  void setDisplayPoints( boolean display ) { mDisplayPoints = display; }

  boolean isSelectable() { return mCurrentScrap.isSelectable(); }

  // public void clearHighlight()
  // {
  //   for ( DrawingPath p : mHighlight ) {
  //     if ( p.mType == DrawingPath.DRAWING_PATH_FIXED ) {
  //       p.mPaint = BrushManager.fixedShotPaint;
  //     } else {
  //       p.mPaint = BrushManager.paintSplayXB;
  //     }
  //   }
  //   mHighlight.clear();
  // }

  // public DBlock setHighlight( int plot_type, float x, float y )
  // {
  //   clearHighlight();
  //   if ( ! PlotType.isSketch2d( plot_type ) ) return null;
  //   boolean legs   = (mDisplayMode & DisplayMode.DISPLAY_LEG) != 0;
  //   boolean splays = (mDisplayMode & DisplayMode.DISPLAY_SPLAY) != 0;
  //   boolean latest = (mDisplayMode & DisplayMode.DISPLAY_LATEST) != 0;
  //   if ( mHighlight.size() == 1 ) {
  //     return mHighlight.get(0).mBlock;
  //   }
  //   return null;
  // }

  /* Set the transform matrix for the canvas rendering of the drawing
   * @param act    activity
   * @param dx     X shift
   * @param dy     Y shift
   * @param s      zoom
   * @param landscape whether landscape-presentation
   * 
   * The matrix is diag(s*dx, s*dy)
   *  X -> (x+dx)*s = x*s + dx*s
   *  Y -> (y+dy)*s = y*s + dy*s
   * 
   * @note the clipping rectangle is updated, according to the set presentation
   */
  void setTransform( Activity act, float dx, float dy, float s, boolean landscape )
  {
    // int orientation = TDInstance.getResources().getConfiguration().orientation;
    // float hh = TopoDroidApp.mDisplayHeight;
    // float ww = TopoDroidApp.mDisplayWidth;
    // if ( orientation == Configuration.ORIENTATION_LANDSCAPE ) {
    //   ww = TopoDroidApp.mDisplayHeight;
    //   hh = TopoDroidApp.mDisplayWidth;
    // }
    // if ( ww < hh ) { ww = hh; } else { hh = ww; }

    Display d = act.getWindowManager().getDefaultDisplay();
    int r = d.getRotation();
    float ww, hh;
    // if ( TDandroid.BELOW_API_13 ) { // HONEYCOMB_MR2
    //   hh = d.getHeight();
    //   ww = d.getWidth();
    // } else {
      Point pt = new Point();
      d.getSize( pt );
      hh = pt.y;
      ww = pt.x;
    // }
    // TDLog.v( "R " + r + " W " + ww + " H " + hh );

    mLandscape = landscape;
    mScale  = 1 / s;
    mMatrix = new Matrix();
    if ( landscape ) {
      mBBox.left   = - mScale * hh + dy;      // scene coords
      mBBox.right  =   dy; 
      mBBox.top    = - dx;
      mBBox.bottom =   mScale * ww - dx;
      mMatrix.postRotate(-90,0,0);
      mMatrix.postTranslate( dx, dy );
    } else {
      mBBox.left   = - dx;      // scene coords
      mBBox.right  = mScale * ww - dx; 
      mBBox.top    = - dy;
      mBBox.bottom = mScale * hh - dy;
      mMatrix.postTranslate( dx, dy );
    }
    mMatrix.postScale( s, s );
    mOffx = dx * s;
    mOffy = dy * s;

    // NOTE items' mLandscape is stamped inside Scrap.drawAll on the render
    // thread: iterating every item here on each touch sample took
    // TDPath.mCommandsLock against the render loop and was O(items) per event.

    // FIXME 
    // TUNING this is to see how many buckets are on the canvas and how many points they contain
    //
    // if ( mSelection != null ) {
    //   int cnt = 0;
    //   float pts = 0;
    //   for ( SelectionBucket bucket : mSelection.mBuckets ) {
    //     if ( bucket.intersects( mBBox ) ) { ++ cnt; pts += bucket.size(); }
    //   }
    //   pts /= cnt;
    //   // TDLog.v("CMD visible buckets " + cnt + " avg pts/bucket " + pts );
    // }
  }

  // -----------------------------------------------------------

  /** add an erase command in the current scrap
   * @param cmd   erase command
   */
  void addEraseCommand( EraseCommand cmd ) { mCurrentScrap.addEraseCommand( cmd ); }

  final static String remove_line = "remove line completely";
  final static String remove_line_first = "remove line first point";
  final static String remove_line_second = "remove line second point";
  final static String remove_line_middle = "remove line middle point";
  final static String remove_line_last = "remove line last points";
  final static String remove_area_point = "remove area point";
  final static String remove_area = "remove area completely";

  /** erase along the swept segment from the previous to the current eraser position, in the current scrap
   * @param x0   previous X scene coords (its disk was handled by the previous call)
   * @param y0   previous Y scene coords
   * @param x1   current X scene coords
   * @param y1   current Y scene coords
   * @param zoom current canvas display zoom
   * @param eraseCmd  erase command
   * @param erase_mode  erasing mode
   * @param erase_size  eraser size
   * @return true if anything was erased or modified
   */
  boolean eraseAt( float x0, float y0, float x1, float y1, float zoom, EraseCommand eraseCmd, int erase_mode, float erase_size )
  {
    return mCurrentScrap.eraseAt( x0, y0, x1, y1, zoom, eraseCmd, erase_mode, erase_size );
  }

  void refreshReferencePath( DrawingReferencePath path )
  {
    if ( path == null ) return;
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) {
        if ( scrap.mScrapIdx == path.mScrap ) {
          scrap.refreshReferencePath( path );
          break;
        }
      }
    }
  }

  void refreshDrawingPath( DrawingPath path )
  {
    if ( path == null ) return;
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) {
        if ( scrap.mScrapIdx == path.mScrap ) {
          scrap.refreshDrawingPath( path );
          break;
        }
      }
    }
  }

  DrawingLinePath findSectionLine( String id )
  {
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) {
        DrawingLinePath line = scrap.findSectionLine( id );
        if ( line != null ) return line;
      }
    }
    return null;
  }

  /** split a line at a point
   * @param line   line
   * @param lp     line point where to split
   * 
   * The erase command is updated with the removal of the original line and the insert of the two new pieces
   *
   * @note called from synchronized( CurrentStack ) context
   *       called only by eraseAt
   */
  void splitLine( DrawingLinePath line, LinePoint lp ) { mCurrentScrap.splitLine( line, lp ); }

  /** remove a line point, in the current scrap
   * @param line   line
   * @param point  line point
   * @param sp     selection point
   * @return true if the point was removed
   */
  boolean removeLinePoint( DrawingPointLinePath line, LinePoint point, SelectionPoint sp ) { return mCurrentScrap.removeLinePoint( line, point, sp ); }

  /** remove a line point from the selection, in the current scrap 
   * @param line   line
   * @param point  line point
   * @return true if the point was removed
   */
  boolean removeLinePointFromSelection( DrawingLinePath line, LinePoint point ) { return mCurrentScrap.removeLinePointFromSelection( line, point ); }

  /** split the plot, in the current scrap
   * @param border    splitting border
   * @param remove    whether to remove split items
   * @return the list of (a copy of the) split items
   */
  List< DrawingPath > splitPaths( ArrayList< PointF > border, boolean remove ) { return mCurrentScrap.splitPaths( border, remove ); }

  /** remove a splay path
   * @param p   splay path (this is the path of the selection point)
   * @param sp  selection point for the path p
   */
  void deleteSplay( DrawingSplayPath p, SelectionPoint sp )
  {
    synchronized( TDPath.mShotsLock ) {
      mSplaysStack.remove( p );
    }
    synchronized( TDPath.mSelectionLock ) {
      mSelectionFixed.removePoint( sp );
      // FIXME-HIDE synchronized( mSyncScrap ) for ( Scrap scrap : mScraps ) scrap.deleteSplay( sp );
    }
  }

  /** remove a path, from the current scrap
   * @param path   path to remove
   */
  void deletePath( DrawingPath path, EraseCommand eraseCmd ) { mCurrentScrap.deletePath( path, eraseCmd ); }

  /** delete a section line and automatically delete the associated section point(s)
   * @param line    section line
   * @param scrap   section scrap
   * @param cmd     erase command
   */
  void deleteSectionLine( DrawingPath line, String scrap, EraseCommand cmd ) { mCurrentScrap.deleteSectionLine( line, scrap, cmd ); }

  /** sharpen a line, in the current scrap
   * @param line   line
   */
  void sharpenPointLine( DrawingPointLinePath line ) { mCurrentScrap.sharpenPointLine( line ); }

  /** decimate a line, in the current scrap
   * @param line   line
   * @param decimation   log-decimation 
   */
  void reducePointLine( DrawingPointLinePath line, int decimation ) { mCurrentScrap.reducePointLine( line, decimation ); }

  /** make a line rock-like, in the current scrap
   * @param line   line
   * @note called by drawing surface, forward to scrap
   */
  void rockPointLine( DrawingPointLinePath line ) { mCurrentScrap.rockPointLine( line ); }

  /** close a line, in the current scrap
   * @param line   line
   */
  void closePointLine( DrawingPointLinePath line ) { mCurrentScrap.closePointLine( line ); }

  // ----------------------------------------------------------

  // FIXME LEGS_SPLAYS
  void resetFixedPaint( TopoDroidApp app, boolean profile, Paint paint )
  {
    if( mLegsStack != null ) { 
      synchronized( TDPath.mShotsLock ) {
        for ( DrawingPath path : mLegsStack ) {
          if ( path.mBlock == null || ( ! path.mBlock.isMultiBad() ) ) {
            path.setPathPaint( paint );
          }
        }
	// highlightsLegs( app ); // FIXME_HIGHLIGHT
      }
    }
    if( mSplaysStack != null ) { 
      synchronized( TDPath.mShotsLock ) {
        long type = profile ? PlotType.PLOT_EXTENDED : PlotType.PLOT_PLAN; // if profile it can be either EXTENDED or PROJECTED
        for ( DrawingSplayPath path : mSplaysStack ) {
          path.setSplayPathPaint( type, path.mBlock );
        }
	// highlightsSplays( app ); // FIXME_HIGHLIGHT
      }
    }
  }

  // FIXME-HIDE shots and station selection set could be managed by the CommandManager
  //      and shared among the scraps
  // private void addShotsToScrapSelection( Scrap scrap )
  // {
  //   for ( DrawingPath leg : mLegsStack ) {
  //     scrap.insertPathInSelection( leg );
  //   }
  //   for ( DrawingSplayPath splay : mSplaysStack ) {
  //     scrap.insertPathInSelection( splay );
  //   }
  //   for ( DrawingStationName station : mStations ) {
  //     scrap.addStationToSelection( station );
  //   }
  // }

  void addTmpLegPath( DrawingPath path, boolean selectable )
  { 
    // if ( mTmpLegsStack == null ) return;
    mTmpLegsStack.add( path );
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertPath( path );
        // FIXME-HIDE synchronized( mSyncScrap ) for ( Scrap scrap : mScraps ) scrap.insertPathInSelection( path );
      }
    }
  }  

  void addTmpSplayPath( DrawingSplayPath path, boolean selectable )
  {
    // if ( mTmpSplaysStack == null ) return;
    mTmpSplaysStack.add( path );
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertPath( path );
        // FIXME-HIDE synchronized( mSyncScrap ) for ( Scrap scrap : mScraps ) scrap.insertPathInSelection( path );
      }
    }
  }  
 
  // called by DrawingSurface.addDrawingStationName
  void addTmpStation( DrawingStationName st, boolean selectable ) 
  {
    // if ( mTmpStations == null ) return;
    mTmpStations.add( st );
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertStationName( st );
        // FIXME-HIDE synchronized( mSyncScrap ) for ( Scrap scrap : mScraps ) scrap.addStationToSelection( st );
      }
    }
  }

  // incremental insert
  void appendStation( DrawingStationName st, boolean selectable )
  {
    synchronized( TDPath.mStationsLock ) {
      mStations.add( st );
    }
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertStationName( st );
      }
    }
  }

  void appendSplayPath( DrawingSplayPath path, boolean selectable )
  {
    synchronized( TDPath.mShotsLock ) {
      mSplaysStack.add( path );
    }
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertPath( path );
      }
    }
  }

  void appendLegPath( DrawingPath path, boolean selectable )
  {
    synchronized( TDPath.mShotsLock ) {
      mLegsStack.add( path );
    }
    if ( selectable ) {
      synchronized( TDPath.mSelectionLock ) {
        mSelectionFixed.insertPath( path );
      }
    }
  }

  void dropLastSplayPath( )
  {
    synchronized( TDPath.mShotsLock ) {
      int sz = mSplaysStack.size() - 1;
      if ( sz >= 0 ) {
        DrawingPath path = mSplaysStack.get( sz );
        synchronized( TDPath.mSelectionLock ) {
          mSelectionFixed.removeSplayPath( path );
        }
        mSplaysStack.remove( sz );
      }
    }
  }
 
  // called by DrawingSurface.addDrawingFixedName
  // void addStation( DrawingFixedName fx )
  // {
  //   synchronized( TDPath.mFixedsLock ) {
  //     mFixeds.add( fx );
  //   }
  // }
 
  /** set the north line
   * @param path  new north line 
   * @note used only by H-Sections
   */
  void setNorthLine( DrawingPath path )
  { 
    // TDLog.v("Set North line");
    synchronized( TDPath.mGridsLock ) { mNorthLine = path; }
  }

  void addTmpGrid( DrawingPath path, int k )
  { 
    if ( mTmpGridStack1 == null ) return;
    switch (k) {
      case 1:   mTmpGridStack1.add( path );   break;
      case 10:  mTmpGridStack10.add( path );  break;
      case 100: mTmpGridStack100.add( path ); break;
    }
  }

  // void setScaleBar( float x0, float y0 ) 
  // {
  //   if ( mCurrentStack.size() > 0 ) return;
  //   DrawingLinePath scale_bar = new DrawingLinePath( BrushManager.mLineLib.mLineSectionIndex, mScrapIdx );
  //   scale_bar.addStartPoint( x0 - 50, y0 );
  //   scale_bar.addPoint( x0 + 50, y0 );  // 5 meters
  //   synchronized( TDPath.mCommandsLock ) {
  //     mCurrentStack.add( scale_bar );
  //   }
  // }

  /** @return the user station (in the current scrap) for a given station name (or ull)
   * @param name    station name
   */
  DrawingStationUser getUserStation( String name ) { return mCurrentScrap.getUserStation( name ); }

  /** remove the user station (from the current scrap) for a given station name (or ull)
   * @param path    station name
   */
  void removeUserStation( DrawingStationUser path ) { mCurrentScrap.removeUserStation( path ); }

  // boolean hasUserStation( String name ) { return mCurrentScrap.hasUserStation( name ); }

  /** add a user station point (and set the current scrap)
   * @param path   user station
   */
  void addUserStation( DrawingStationUser path ) 
  { 
    // TDLog.v("USER STATION " + path.name() );
    setCurrentScrapByIdx( path.mScrap );
    mCurrentScrap.addUserStation( path );
  }

  /** add a drawing item (and set the current scrap)
   * @param path    item
   */
  void addCommand( DrawingPath path ) 
  { 
    if ( path instanceof DrawingAreaPath ) {
      DrawingAreaPath area = (DrawingAreaPath)path;
      if ( area.mAreaCnt > mMaxAreaIndex ) {
        mMaxAreaIndex = area.mAreaCnt;
      }
    }
    setCurrentScrapByIdx( path.mScrap );
    mCurrentScrap.addCommand( path ); 
  }

  /** add a drawing special item (and set the current scrap)
   * @param path    item
   */
  void addDotCommand( DrawingPath path ) 
  { 
    if ( path instanceof DrawingSpecialPath ) { 
      // TDLog.v("add dot command special");
      setCurrentScrapByIdx( path.mScrap );
      mCurrentScrap.addSpecialCommand( (DrawingSpecialPath)path ); 
    } else {
      // TDLog.v("add dot command normal");
      addCommand( path );
    }
  }

  /** delete a point "section"
   * @param scrap_name  name of the scrap (?)
   * @param cmd         erase command
   */
  void deleteSectionPoint( String scrap_name, EraseCommand cmd ) { mCurrentScrap.deleteSectionPoint( scrap_name, cmd ); }

  // called by DrawingSurface.getBitmap()
  public RectF getBitmapBounds( float scale )
  {
    // TDLog.v( "get bitmap bounds. splays " + mSplaysStack.size() 
    //               + " legs " + mLegsStack.size() 
    //               + " cmds " + mCurrentStack.size() );
    RectF bounds = new RectF(-1,-1,1,1);
    RectF b = new RectF();
    synchronized( TDPath.mShotsLock ) {
      if( mSplaysStack != null ) { 
        for ( DrawingSplayPath path : mSplaysStack ) {
          path.computeBounds( b, true );
          // bounds.union( b );
          Scrap.union( bounds, b );
        }
      }
      if( mLegsStack != null ) { 
        for ( DrawingPath path : mLegsStack ) {
          path.computeBounds( b, true );
          // bounds.union( b );
          Scrap.union( bounds, b );
        }
      }
    }
    // TDLog.v( "Before scraps bounds " + bounds.left + " " + bounds.top + " " + bounds.right + " " + bounds.bottom );
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.getBitmapBounds( bounds, mLandscape );
    }
    bounds.left   *= scale;
    bounds.top    *= scale;
    bounds.right  *= scale;
    bounds.bottom *= scale;
    // TDLog.v( "After scraps bounds " + bounds.left + " " + bounds.top + " " + bounds.right + " " + bounds.bottom );
    return bounds;
  }

  Bitmap renderExportBitmap( DrawingStationSplay station_splay, SketchPngExportOptions options )
  {
    if ( options == null ) return null;
    // Section references are already filtered by their saved station/splay choices.
    // The parent sketch's per-station visibility must not hide them again.
    if ( mMode == DrawingSurface.DRAWING_SECTION ) station_splay = null;

    RectF bounds = getExportBitmapBounds( options.includeLegs, options.includeSplays, options.includeStations, station_splay );
    RectF scene_bounds = new RectF( bounds.left - BITMAP_PADDING, bounds.top - BITMAP_PADDING,
                                    bounds.right + BITMAP_PADDING, bounds.bottom + BITMAP_PADDING );
    float export_bitmap_scale = EXPORT_BITMAP_SCALE * options.bitmapScaleFactor;

    for ( float bitmap_scale = export_bitmap_scale; bitmap_scale >= MIN_EXPORT_BITMAP_SCALE; bitmap_scale /= 2.0f ) {
      int width  = Math.max( 1, (int)Math.ceil( scene_bounds.width() * bitmap_scale ) );
      int height = Math.max( 1, (int)Math.ceil( scene_bounds.height() * bitmap_scale ) );
      Bitmap bitmap = null;
      try {
        bitmap = Bitmap.createBitmap( width, height, Bitmap.Config.ARGB_8888 );
        Canvas canvas = new Canvas( bitmap );
        if ( options.transparentBackground ) {
          // A new ARGB bitmap is already cleared to transparent black.
        } else {
          canvas.drawColor( 0xff000000 );
          // Allows the PNG writer to omit the redundant alpha channel.
          bitmap.setHasAlpha( false );
        }

        Matrix mm = new Matrix();
        mm.postTranslate( BITMAP_PADDING - bounds.left, BITMAP_PADDING - bounds.top );
        mm.postScale( bitmap_scale, bitmap_scale );

        float padding = BITMAP_PADDING * bitmap_scale;
        float decoration_gap = EXPORT_DECORATION_GAP * bitmap_scale;
        try {
          // thread-confined: exports render with unscaled labels without
          // flipping the global setting under concurrent live/cache renders
          sExportUnscaledLabels.set( Boolean.TRUE );
          sExportTextScale.set( bitmap_scale / EXPORT_BITMAP_SCALE );
          drawExportScene( canvas, mm, 1.0f / bitmap_scale, scene_bounds, station_splay, options );
        } finally {
          sExportUnscaledLabels.set( Boolean.FALSE );
          sExportTextScale.set( 1.0f );
        }
        drawExportDecorations( canvas, bitmap_scale, options, padding, height - padding, decoration_gap );
        return bitmap;
      } catch ( OutOfMemoryError e ) {
        if ( bitmap != null ) bitmap.recycle();
      } catch ( IllegalArgumentException e ) {
        if ( bitmap != null ) bitmap.recycle();
        TDLog.e( "create export bitmap illegal arg " + e.getMessage() );
      }
    }
    return null;
  }

  private void drawExportScene( Canvas canvas, Matrix matrix, float scale, RectF bbox,
                                DrawingStationSplay station_splay, SketchPngExportOptions options )
  {
    if ( canvas.getWidth() <= EXPORT_RASTER_CLIP_LIMIT && canvas.getHeight() <= EXPORT_RASTER_CLIP_LIMIT ) {
      drawExportSceneContent( canvas, matrix, scale, bbox, station_splay, options );
      return;
    }

    // Older Android software canvases truncate clipPath masks at 16383 device
    // pixels. A rectangular clip alone does not move that limit: saveLayer gives
    // each tile its own small raster device, with an origin local to the tile.
    // Keep the full scene bounds and area unions so strokes, patterns and fades
    // crossing a tile edge render exactly as they do inside a tile.
    for ( int top = 0; top < canvas.getHeight(); top += EXPORT_TILE_SIZE ) {
      int bottom = Math.min( top + EXPORT_TILE_SIZE, canvas.getHeight() );
      for ( int left = 0; left < canvas.getWidth(); left += EXPORT_TILE_SIZE ) {
        int right = Math.min( left + EXPORT_TILE_SIZE, canvas.getWidth() );
        int save = canvas.save();
        try {
          canvas.clipRect( left, top, right, bottom );
          canvas.saveLayer( left, top, right, bottom, null );
          if ( ! options.transparentBackground ) canvas.drawColor( 0xff000000 );
          drawExportSceneContent( canvas, matrix, scale, bbox, station_splay, options );
        } finally {
          canvas.restoreToCount( save );
        }
      }
    }
  }

  private void drawExportSceneContent( Canvas canvas, Matrix matrix, float scale, RectF bbox,
                                       DrawingStationSplay station_splay, SketchPngExportOptions options )
  {
    if ( mCurrentScrap != null ) {
      synchronized( mSyncScrap ) {
        mCurrentScrap.drawReferenceUnderlays( canvas, matrix, bbox );
      }
    }
    if ( mMode < DrawingSurface.DRAWING_SECTION && mXSectionOutlines != null && mXSectionOutlines.size() > 0 && mCurrentScrap != null ) {
      synchronized( TDPath.mXSectionsLock ) {
        for ( DrawingOutlinePath path : mXSectionOutlines ) {
          if ( path.isScrapId( mCurrentScrap.mScrapIdx ) ) path.drawUnderlay( canvas, matrix, bbox );
        }
      }
    }

    synchronized( TDPath.mGridsLock ) {
      if ( options.includeGrid && mGridStack1 != null ) {
        if ( scale < 1 ) {
          for ( DrawingPath p1 : mGridStack1 ) p1.draw( canvas, matrix, bbox );
        }
        if ( scale < 10 ) {
          for ( DrawingPath p10 : mGridStack10 ) p10.draw( canvas, matrix, bbox );
        }
        for ( DrawingPath p100 : mGridStack100 ) p100.draw( canvas, matrix, bbox );
      }
      if ( mNorthLine != null ) {
        mNorthLine.draw( canvas, matrix, bbox );
      }
    }

    synchronized( TDPath.mShotsLock ) {
      if ( options.includeLegs && mLegsStack != null ) {
        for ( DrawingPath leg : mLegsStack ) leg.draw( canvas, matrix, bbox );
      }
      if ( options.includeSplays && mSplaysStack != null ) {
        if ( station_splay == null ) {
          for ( DrawingSplayPath path : mSplaysStack ) path.draw( canvas, matrix, scale, bbox, ! mDisplayPoints );
        } else {
          for ( DrawingSplayPath path : mSplaysStack ) {
            if ( ! station_splay.isStationOFF( path ) ) path.draw( canvas, matrix, scale, bbox, ! mDisplayPoints );
          }
        }
      }
    }

    if ( mMode < DrawingSurface.DRAWING_SECTION ) {
      if ( mPlotOutline != null && mPlotOutline.size() > 0 ) {
        synchronized( mSyncOutline ) {
          for ( DrawingLinePath path : mPlotOutline ) path.draw( canvas, matrix, null );
        }
      }
      if ( mXSectionOutlines != null && mXSectionOutlines.size() > 0 && mCurrentScrap != null ) {
        synchronized( TDPath.mXSectionsLock ) {
          for ( DrawingOutlinePath path : mXSectionOutlines ) {
            if ( path.isScrapId( mCurrentScrap.mScrapIdx ) ) {
              path.draw( canvas, matrix, scale, bbox, false );
            }
          }
        }
      }
    }

    if ( options.includeStations ) {
      if ( mStations != null ) {
        synchronized( TDPath.mStationsLock ) {
          for ( DrawingStationName st : mStations ) st.draw( canvas, matrix, bbox );
        }
      }
      if ( ! TDSetting.mAutoStations && mCurrentScrap != null ) {
        mCurrentScrap.drawUserStations( canvas, matrix, bbox );
      }
    }

    if ( mMode == DrawingSurface.DRAWING_OVERVIEW ) {
      boolean outline = (mDisplayMode & DisplayMode.DISPLAY_OUTLINE ) != 0;
      if ( outline ) {
        synchronized( mSyncScrap ) {
          for ( Scrap scrap : mScraps ) scrap.drawOutline( canvas, matrix, bbox );
        }
      } else {
        synchronized( mSyncScrap ) {
          for ( Scrap scrap : mScraps ) scrap.drawAll( canvas, matrix, scale, bbox, mLandscape );
          for ( Scrap scrap : mScraps ) scrap.drawTextOverlays( canvas, matrix, scale, bbox, mLandscape );
        }
      }
    } else if ( mCurrentScrap != null ) {
      synchronized( mSyncScrap ) {
        for ( Scrap scrap : mScraps ) {
          if ( scrap == mCurrentScrap ) continue;
          scrap.drawGreyOutline( canvas, matrix, bbox );
        }
        mCurrentScrap.drawAll( canvas, matrix, scale, bbox, mLandscape );
        mCurrentScrap.drawTextOverlays( canvas, matrix, scale, bbox, mLandscape );
      }
    }
  }

  private void drawExportDecorations( Canvas canvas, float bitmap_scale, SketchPngExportOptions options,
                                      float scale_ref_x, float scale_ref_y, float decoration_gap )
  {
    if ( canvas == null || mScaleRef == null ) return;
    float sketch_unit = isFixedZoom() ? 1.0f : TDSetting.mUnitGrid;
    float north_x = scale_ref_x;
    if ( options.includeScaleBar ) {
      float scale_bar_len = mScaleRef.drawScaleBar( canvas, bitmap_scale, scale_ref_x, scale_ref_y, sketch_unit );
      if ( scale_bar_len > 0 ) north_x += scale_bar_len + decoration_gap;
    }
    if ( options.includeNorthArrow ) {
      mScaleRef.drawNorthArrow( canvas, north_x, scale_ref_y );
    }
  }

  private RectF getExportBitmapBounds( boolean legs, boolean splays, boolean stations, DrawingStationSplay station_splay )
  {
    RectF bounds = new RectF( -1, -1, 1, 1 );
    RectF b = new RectF();

    synchronized( TDPath.mShotsLock ) {
      if ( splays && mSplaysStack != null ) {
        if ( station_splay == null ) {
          for ( DrawingSplayPath path : mSplaysStack ) {
            path.computeBounds( b, true );
            Scrap.union( bounds, b );
          }
        } else {
          for ( DrawingSplayPath path : mSplaysStack ) {
            if ( station_splay.isStationOFF( path ) ) continue;
            path.computeBounds( b, true );
            Scrap.union( bounds, b );
          }
        }
      }
      if ( legs && mLegsStack != null ) {
        for ( DrawingPath path : mLegsStack ) {
          path.computeBounds( b, true );
          Scrap.union( bounds, b );
        }
      }
    }

    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) scrap.getBitmapBounds( bounds, mLandscape );
      if ( stations && ! TDSetting.mAutoStations && mCurrentScrap != null ) {
        ArrayList< DrawingStationUser > user_stations = new ArrayList<>();
        mCurrentScrap.addUserStationsToList( user_stations );
        for ( DrawingStationUser station : user_stations ) {
          station.computeBounds( b, true );
          Scrap.union( bounds, b );
        }
      }
    }

    if ( stations && mStations != null ) {
      synchronized( TDPath.mStationsLock ) {
        for ( DrawingStationName station : mStations ) {
          station.computeBounds( b, true );
          Scrap.union( bounds, b );
        }
      }
    }

    synchronized( TDPath.mGridsLock ) {
      if ( mNorthLine != null ) {
        mNorthLine.computeBounds( b, true );
        Scrap.union( bounds, b );
      }
    }

    if ( mMode < DrawingSurface.DRAWING_SECTION ) {
      synchronized( mSyncOutline ) {
        for ( DrawingLinePath path : mPlotOutline ) {
          if ( path == null ) continue;
          path.computeBounds( b, true );
          Scrap.union( bounds, b );
        }
      }
      synchronized( TDPath.mXSectionsLock ) {
        for ( DrawingOutlinePath path : mXSectionOutlines ) {
          if ( path == null || mCurrentScrap == null || ! path.isScrapId( mCurrentScrap.mScrapIdx ) ) continue;
          if ( path.isPlaced() ) {
            RectF box = path.getBox();
            if ( box != null ) Scrap.union( bounds, box );
          } else if ( path.mPath != null ) {
            path.mPath.computeBounds( b, true );
            Scrap.union( bounds, b );
          }
        }
      }
    }

    return bounds;
  }

  // NO_PNG
  // private float mBitmapScale = 1;

  // NO_PNG
  // /** @return the last used bitmap scale
  //  */
  // float getBitmapScale() { return mBitmapScale; }

  // NO_PNG
  // public Bitmap getBitmap()
  // {
  //   RectF bounds = getBitmapBounds();
  //   // TDLog.Log( TDLog.LOG_PLOT, "getBitmap Bounds " + bounds.left + " " + bounds.top + " " + bounds.right + " " + bounds.bottom );
  //   mBitmapScale = TDSetting.mBitmapScale;
  //   int width  = (int)((bounds.right - bounds.left + 2 * BORDER) );
  //   int height = (int)((bounds.bottom - bounds.top + 2 * BORDER) );
  //   int max = (int)( 8 * 1024 * 1024 / (mBitmapScale * mBitmapScale) );  // 16 MB 2 B/pixel
  //   while ( width*height > max ) {
  //     mBitmapScale /= 2;
  //     max *= 4;
  //   }
  //   width  = (int)((bounds.right - bounds.left + 2 * BORDER) * mBitmapScale );
  //   height = (int)((bounds.bottom - bounds.top + 2 * BORDER) * mBitmapScale );
  //  
  //   Bitmap bitmap = null;
  //   while ( bitmap == null && mBitmapScale > 0.05 ) {
  //     if ( width <= 0 || height <= 0 ) return null; 
  //     try {
  //       // bitmap =  Bitmap.createBitmap (width, height, Bitmap.Config.ARGB_8888);
  //       bitmap =  Bitmap.createBitmap (width, height, Bitmap.Config.RGB_565);
  //     } catch ( OutOfMemoryError e ) {
  //       mBitmapScale /= 2;
  //       width  = (int)((bounds.right - bounds.left + 2 * BORDER) * mBitmapScale );
  //       height = (int)((bounds.bottom - bounds.top + 2 * BORDER) * mBitmapScale );
  //     } catch ( IllegalArgumentException e ) {
  //       TDLog.e("create bitmap illegal arg " + e.getMessage() );
  //       return null;
  //     }
  //   }
  //   if ( bitmap == null ) return null;
  //   if ( mBitmapScale <= 0.05 ) {
  //     bitmap.recycle();
  //     return null;
  //   }
  //   // TDLog.v( "PNG mBitmapScale " + mBitmapScale + "/" + TDSetting.mBitmapScale + " " + width + "x" + height );
  //   Canvas c = new Canvas (bitmap);
  //   // c.drawColor(TDSetting.mBitmapBgcolor, PorterDuff.Mode.CLEAR);
  //   c.drawColor( TDSetting.mBitmapBgcolor );
  // 
  //   // commandManager.execute All(c,previewDoneHandler);
  //   c.drawBitmap (bitmap, 0, 0, null);
  // 
  //   Matrix mat = new Matrix();
  //   float scale = 1 / mBitmapScale;
  //   mat.postTranslate( BORDER - bounds.left, BORDER - bounds.top );
  //   mat.postScale( mBitmapScale, mBitmapScale );
  //   if ( TDSetting.mSvgGrid ) {
  //     if ( mGridStack1 != null ) {
  //       synchronized( TDPath.mGridsLock ) {
  //         for ( DrawingPath p1 : mGridStack1 ) {
  //           p1.draw( c, mat, null );
  //         }
  //         for ( DrawingPath p10 : mGridStack10 ) {
  //           p10.draw( c, mat, null );
  //         }
  //         for ( DrawingPath p100 : mGridStack100 ) {
  //           p100.draw( c, mat, null );
  //         }
  //         if ( mNorthLine != null ) mNorthLine.draw( c, mat, null );
  //         // no extend line for bitmap
  //       }
  //     }
  //   }
  //   synchronized( TDPath.mShotsLock ) {
  //     if ( TDSetting.mTherionSplays ) {
  //       if ( mSplaysStack != null ) {
  //         for ( DrawingSplayPath path : mSplaysStack ) {
  //           path.draw( c, mat, scale, null, true ); // true = not_edit
  //         }
  //       }
  //     }
  //     if ( mLegsStack != null ) {
  //       for ( DrawingPath path : mLegsStack ) {
  //         path.draw( c, mat, null );
  //       }
  //     }
  //   }
  //   if ( TDSetting.mAutoStations ) {
  //     if ( mStations != null ) {  
  //       synchronized( TDPath.mStationsLock ) {
  //         for ( DrawingStationName st : mStations ) {
  //           st.draw( c, mat, null );
  //         }
  //       }
  //       // synchronized( TDPath.mFixedsLock ) {
  //       //   for ( DrawingFixedName fx : mFixeds ) {
  //       //     fx.draw( c, mat, null );
  //       //   }
  //       // }
  //     }
  //   }
  //   synchronized( mSyncScrap ) {
  //     for ( Scrap scrap : mScraps ) scrap.draw( c, mat, scale );
  //   }
  //   // checkLines();
  //   return bitmap;
  // }

  // static final String actionName[] = { "remove", "insert", "modify" }; // DEBUG LOG

  public void undo () { mCurrentScrap.undo(); }

  boolean reverseLastLine() { return mCurrentScrap.reverseLastLine(); }

  /** try to continue an area
   * @param ap   area path
   * @param lp1  first point
   * @param lp2  last point
   * @param type area type
   * @param zoom canvas zoom (the larger the zoom, the bigger the sketch on the display)
   * @param size ???
   * @return true if the area ap1 has been added to the sketch
   * @note line points are scene-coords
   *           continuation is checked in canvas-coords: canvas = offset + scene * zoom
   */
  boolean getAreaToContinue( DrawingAreaPath ap, LinePoint lp1, LinePoint lp2,  int type, float zoom, float size ) 
  {
    return mCurrentScrap.getAreaToContinue( ap, lp1, lp2, type, zoom, size );
  }

  /** try to continue a line
   * @param lp   line path
   * @param lp1  first point
   * @param lp2  last point
   * @param type line type
   * @param zoom canvas zoom (the larger the zoom, the bigger the sketch on the display)
   * @param size ???
   * @return true if the line lp1 has been added to a line in the sketch
   */
  boolean getLineToContinue( DrawingLinePath lp, LinePoint lp1, LinePoint lp2,  int type, float zoom, float size ) 
  {
    return mCurrentScrap.getLineToContinue( lp, lp1, lp2, type, zoom, size );
  }

  /** get the line to continue
   * @param lp   point
   * @param type line type
   * @param zoom canvas zoom (the larger the zoom, the bigger the sketch on the display)
   * @param size ???
   * @return the line to continue or null
   * @note line points are scene-coords
   *           continuation is checked in canvas-coords: canvas = offset + scene * zoom
   */
  DrawingLinePath getLineToContinue( LinePoint lp, int type, float zoom, float size ) { return mCurrentScrap.getLineToContinue( lp, type, zoom, size ); }

  /** @return true if the line has been modified
   * @param line  line to modify
   * @param line2 modification
   * @param zoom  current zoom (the larger the zoom, the bigger the sketch on the display)
   * @param size  selection size
   */
  boolean modifyLine( DrawingLinePath line, DrawingLinePath line2, float zoom, float size ) { return mCurrentScrap.modifyLine( line, line2, zoom, size ); }

  /** add the points of the first line to the second line
   */
  void addLineToLine( DrawingLinePath line, DrawingLinePath line0 ) { mCurrentScrap.addLineToLine( line, line0 ); }

  /** draw the sketch on the canvas (display)
   * N.B. doneHandler is not used
   * @param canvas where to draw
   * @param zoom   used for scalebar and selection points (use negative zoom for pdf print)
   * @param station_splay ??? whether to draw splays as dots
   * @param inverted_colors   whether colors must be inverted
   */
  void executeAll( Canvas canvas, float zoom, DrawingStationSplay station_splay, boolean inverted_colors )
  {
    executeAll( canvas, zoom, station_splay, inverted_colors, mMatrix, mScale, mBBox, true, -1 );
  }

  /** draw the sketch on a live surface with a bottom screen obstruction
   * @param bottom_obstruction height [px] occupied by bottom overlay controls
   */
  void executeAll( Canvas canvas, float zoom, DrawingStationSplay station_splay, boolean inverted_colors,
                   int bottom_obstruction )
  {
    executeAll( canvas, zoom, station_splay, inverted_colors, mMatrix, mScale, mBBox, true,
                bottom_obstruction );
  }

  /** draw the scene with an explicit transform - used by the scene cache to
   *  render off-screen at a margin-shifted transform without touching the
   *  live manager state (same concurrency model as the export renders)
   * @param mm           scene-to-target transform
   * @param scale        scene units per target pixel (1/zoom of the transform)
   * @param bbox         scene clipping rectangle for the target
   * @param screen_decos whether to draw the screen-anchored decorations
   *                     (side-drag zones, scalebar, eraser): the scene cache
   *                     excludes them and draws them live over the blit
   */
  void executeAll( Canvas canvas, float zoom, DrawingStationSplay station_splay, boolean inverted_colors,
                   Matrix mm, float scale, RectF bbox, boolean screen_decos )
  {
    executeAll( canvas, zoom, station_splay, inverted_colors, mm, scale, bbox, screen_decos, -1 );
  }

  private void executeAll( Canvas canvas, float zoom, DrawingStationSplay station_splay, boolean inverted_colors,
                           Matrix mm, float scale, RectF bbox, boolean screen_decos, int bottom_obstruction )
  {
    if ( canvas == null ) {
      TDLog.e( "drawing execute all: null canvas");
      return;
    }

    boolean sidebars = true;
    boolean isPDFpage = false; // HBX
    Path scratch = new Path(); // per-invocation scratch for screen-space item draws (legs, splays, grid, stations)

    boolean legs     = (mDisplayMode & DisplayMode.DISPLAY_LEG     ) != 0;
    boolean sectionSplays = mMode == DrawingSurface.DRAWING_SECTION;
    boolean splays   = sectionSplays || (mDisplayMode & DisplayMode.DISPLAY_SPLAY) != 0;
    // DISPLAY_SECTION omits the legacy global splay bit. The section builder,
    // rather than the parent sketch's visibility rules, now selects its splays.
    if ( sectionSplays ) station_splay = null;
    boolean latest   = ( (mDisplayMode & DisplayMode.DISPLAY_LATEST  ) != 0 ) && TDSetting.mShotRecent;
    boolean stations = (mDisplayMode & DisplayMode.DISPLAY_STATION ) != 0;
    boolean grids    = (mDisplayMode & DisplayMode.DISPLAY_GRID    ) != 0;
    boolean outline  = (mDisplayMode & DisplayMode.DISPLAY_OUTLINE ) != 0;
    boolean scaleRef = (mDisplayMode & DisplayMode.DISPLAY_SCALEBAR ) != 0;

    boolean spoints   = false;
    boolean slines    = false;
    boolean sareas    = false;
    boolean sshots    = false;
    boolean sstations = false;

    switch (mSelectMode) {
      case Drawing.FILTER_ALL:
        sshots = true;
        sstations = stations;
        spoints = slines = sareas = true;
        break;
      case Drawing.FILTER_POINT:
        spoints = true;
        break;
      case Drawing.FILTER_LINE:
        slines = true;
        break;
      case Drawing.FILTER_AREA:
        sareas = true;
        break;
      case Drawing.FILTER_SHOT:
        sshots = true;
        break;
      case Drawing.FILTER_STATION:
        sstations = true;
        break;
    }

    float pdf_scale = 1.0f;
    if ( zoom < 0 ) { // PDF print
      isPDFpage = true; // HBX
      // scale = TDSetting.mToPdf;
      pdf_scale = TDSetting.mToPdf; // HBX scale conflict width grid
      int margin = ItemDrawer.PDF_MARGIN;
      mm = new Matrix();
      // scale = 1.0f; // getBitmapScale();
      bbox  = getBitmapBounds( pdf_scale ); // HBX
      // float sca = 1 / scale
      mm.postTranslate( margin - bbox.left/pdf_scale, margin - bbox.top/pdf_scale ); // HBX
      mm.postScale( pdf_scale, pdf_scale ); // HBX
      zoom = -zoom * pdf_scale; // HBX
      bbox = new  RectF( bbox.left/pdf_scale  - margin, bbox.top/pdf_scale - margin,
                         bbox.right/pdf_scale + margin, bbox.bottom/pdf_scale + margin); // HBX
      sidebars = false; // do not draw sidebars
      // TDLog.v("scale " + scale + " bbox " + bbox.left + " " + bbox.top + " " + bbox.right + " " + bbox.bottom + " zoom " + zoom );
    }

    if ( sidebars && screen_decos && TDSetting.mSideDrag ) {
      drawSideDrag( canvas );
    }

    if ( mCurrentScrap != null ) {
      synchronized( mSyncScrap ) {
        mCurrentScrap.drawReferenceUnderlays( canvas, mm, bbox );
      }
    }
    if ( mMode < DrawingSurface.DRAWING_SECTION && mCurrentScrap != null ) {
      if ( mXSectionOutlines != null && mXSectionOutlines.size() > 0 ) {
        synchronized( TDPath.mXSectionsLock )  {
          for ( DrawingOutlinePath path : mXSectionOutlines ) {
            if ( path.isScrapId( mCurrentScrap.mScrapIdx ) ) {
              path.drawUnderlay( canvas, mm, bbox );
            }
          }
        }
      }
    }
    RenderPerf.section( RenderPerf.SECTION_REFS );

    synchronized( TDPath.mGridsLock ) {
      if( grids && mGridStack1 != null ) {
        Paint paint_grid    = BrushManager.fixedGridPaint;
        Paint paint_grid100 = BrushManager.fixedGrid100Paint;
        if ( inverted_colors ) {
          paint_grid    = DrawingPath.xorPaint( paint_grid, 1 );
          paint_grid100 = DrawingPath.xorPaint( paint_grid100, 1 );
        }
        if ( isFixedZoom() ) {
          // the sketch is scaled with zoom computed in DrawingWindow

          // 1 m --> 20 dp
          // 2 dp --> 0.1 m that at scale 1:100 is 1 mm
          float step = 2 * zoom * mFixedZoom;

          // grid lines are rebuilt into the per-invocation scratch path: the
          // former per-line DrawingPath + Path allocations were per frame
          int i = - (int)( mOffx / step );
          float x = mOffx + i * step;
          for ( ; x<TopoDroidApp.mDisplayWidth; x += step ) {
            scratch.rewind();
            scratch.moveTo( x, 0 );
            scratch.lineTo( x, TopoDroidApp.mDisplayHeight );
            canvas.drawPath( scratch, ( i % 10 == 0 )? paint_grid100 : paint_grid );
            ++i;
          }
          int j = - (int)( mOffy / step );
          float y = mOffy + j * step;
          for ( ; y<TopoDroidApp.mDisplayHeight; y += step ) {
            scratch.rewind();
            scratch.moveTo( 0, y );
            scratch.lineTo( TopoDroidApp.mDisplayWidth, y );
            canvas.drawPath( scratch, ( j % 10 == 0 )? paint_grid100 : paint_grid );
            ++j;
          }
        } else {
          if ( isPDFpage ) {
            if ( pdf_scale > 1.41729f ) { // PDF_SCALE - eps
              for ( DrawingPath p1 : mGridStack1 ) p1.draw( canvas, mm, bbox, 1 );
            }
            for ( DrawingPath p10 : mGridStack10 ) p10.draw( canvas, mm, bbox, 1 );
            for ( DrawingPath p100 : mGridStack100 ) p100.draw( canvas, mm, bbox, 1 );
          } else {
            if ( scale < 1 ) {
              for ( DrawingPath p1 : mGridStack1 ) p1.draw( canvas, mm, bbox, scratch );
            }
            if ( scale < 10 ) {
              for ( DrawingPath p10 : mGridStack10 ) p10.draw( canvas, mm, bbox, scratch );
            }
            for ( DrawingPath p100 : mGridStack100 ) p100.draw( canvas, mm, bbox, scratch );
          }
        }
      }
      if ( mNorthLine != null ) {
        if ( inverted_colors ) {
          mNorthLine.draw( canvas, mm, bbox, 1 );
        } else {
          mNorthLine.draw( canvas, mm, bbox, scratch );
        }
      }
      if ( scaleRef && (mScaleRef != null) && screen_decos ) {
        float sketch_unit = isFixedZoom()? 1.0f : TDSetting.mUnitGrid;
        if ( inverted_colors ) {
          if ( sidebars ) {
            drawLiveScaleReference( canvas, zoom, sketch_unit, bottom_obstruction, true );
          } else {
            if ( isPDFpage ) { // HBX 20-> PDF 1/72 inch
              mScaleRef.draw(canvas, zoom, mLandscape, 20, (bbox.bottom - bbox.top)*pdf_scale-20, sketch_unit, 1 );
            } else {
              mScaleRef.draw(canvas, zoom, mLandscape, 20, bbox.bottom - bbox.top, sketch_unit, 1 );
            }
          }
        } else {
          if ( sidebars ) {
            drawLiveScaleReference( canvas, zoom, sketch_unit, bottom_obstruction, false );
          } else {
            if ( isPDFpage ) {
              mScaleRef.draw(canvas, zoom, mLandscape, 20, (bbox.bottom - bbox.top)*pdf_scale-20, sketch_unit );
            } else {
              mScaleRef.draw(canvas, zoom, mLandscape, 20, bbox.bottom - bbox.top, sketch_unit );
            }
          }
        }
      }
    }
    RenderPerf.section( RenderPerf.SECTION_GRID );

    synchronized( TDPath.mShotsLock ) {
      if ( legs && mLegsStack != null ) {
        if ( inverted_colors ) {
          for ( DrawingPath leg: mLegsStack ) leg.draw( canvas, mm, bbox, 1 );
        } else {
          for ( DrawingPath leg: mLegsStack ) leg.draw( canvas, mm, bbox, scratch );
        }
      }
      if ( mSplaysStack != null ) {
        if ( station_splay == null ) {
          if ( splays ) {
            if ( inverted_colors ) {
              for ( DrawingSplayPath path : mSplaysStack ) path.draw( canvas, mm, scale, bbox, ! mDisplayPoints, 1 );
            } else {
              for ( DrawingSplayPath path : mSplaysStack ) path.draw( canvas, mm, scale, bbox, ! mDisplayPoints, scratch );
            }
          }
        } else {
          if ( splays ) { // draw all splays except the splays-off
            for ( DrawingSplayPath path : mSplaysStack ) {
	      if ( ! station_splay.isStationOFF( path ) ) path.draw( canvas, mm, scale, bbox, ! mDisplayPoints, scratch );
	    }
          } else if ( latest || station_splay.hasSplaysON() ) { // draw the splays-on and/or the latest
            for ( DrawingSplayPath path : mSplaysStack ) {
              if ( station_splay.isStationON( path ) || path.isBlockRecent() ) path.draw( canvas, mm, scale, bbox, ! mDisplayPoints, scratch );
	    }
	  }
        }
      // } else {
      //   TDLog.v("empty splay stack");
      }
    }
    if ( mMode < DrawingSurface.DRAWING_SECTION ) {
      if ( mPlotOutline != null && mPlotOutline.size() > 0 ) {
        synchronized( mSyncOutline )  {
          for (DrawingLinePath path : mPlotOutline ) path.draw( canvas, mm, null /* bbox */ );
        }
      }
      if ( mXSectionOutlines != null && mXSectionOutlines.size() > 0 ) {
        synchronized( TDPath.mXSectionsLock )  {
          for ( DrawingOutlinePath path : mXSectionOutlines ) {
            if ( path.isScrapId( mCurrentScrap.mScrapIdx ) ) {
              path.draw( canvas, mm, scale, bbox, mDisplayPoints );
            }
          }
        }
      }
    }
    RenderPerf.section( RenderPerf.SECTION_SHOTS );

    if ( stations ) {
      if ( mStations != null ) {
        synchronized( TDPath.mStationsLock ) {
          if ( inverted_colors ) {
            for ( DrawingStationName st : mStations ) st.draw( canvas, mm, bbox, 1 );
          } else {
            for ( DrawingStationName st : mStations ) st.draw( canvas, mm, bbox, scratch );
          }
        }
      }
      // if ( mFixeds != null ) {  
      //   synchronized( TDPath.mFixedsLock ) {
      //     for ( DrawingFixedName fx : mFixeds ) fx.draw( canvas, mm, bbox );
      //   }
      // }
    }
    
    if ( ! TDSetting.mAutoStations ) {
      if ( mCurrentScrap != null ) mCurrentScrap.drawUserStations( canvas, mm, bbox );
    }
    RenderPerf.section( RenderPerf.SECTION_STATIONS );

    if ( mMode == DrawingSurface.DRAWING_OVERVIEW ) {
      if ( outline ) {
        synchronized( mSyncScrap ) {
          for ( Scrap scrap : mScraps ) scrap.drawOutline( canvas, mm, bbox );
        }
      } else {
        synchronized( mSyncScrap ) {
          if ( inverted_colors ) {
            for ( Scrap scrap : mScraps ) scrap.drawAll( canvas, mm, scale, bbox, mLandscape, 1 );
            for ( Scrap scrap : mScraps ) scrap.drawTextOverlays( canvas, mm, scale, bbox, mLandscape, 1 );
          } else {
            for ( Scrap scrap : mScraps ) scrap.drawAll( canvas, mm, scale, bbox, mLandscape );
            for ( Scrap scrap : mScraps ) scrap.drawTextOverlays( canvas, mm, scale, bbox, mLandscape );
          }
        }
      }
      RenderPerf.section( RenderPerf.SECTION_SCRAPS );
    } else { // not DRAWING_OVERVIEW
      if ( mCurrentScrap != null ) {
        synchronized( mSyncScrap ) {
          for ( Scrap scrap : mScraps ) {
            if ( scrap == mCurrentScrap ) continue;
            scrap.drawGreyOutline( canvas, mm, bbox );
          }
          if ( inverted_colors ) {
            mCurrentScrap.drawAll( canvas, mm, scale, bbox, mLandscape, 1 );
            mCurrentScrap.drawTextOverlays( canvas, mm, scale, bbox, mLandscape, 1 );
          } else {
            mCurrentScrap.drawAll( canvas, mm, scale, bbox, mLandscape );
            mCurrentScrap.drawTextOverlays( canvas, mm, scale, bbox, mLandscape );
          }
        }
        RenderPerf.section( RenderPerf.SECTION_SCRAPS );
        if ( sidebars && mDisplayPoints ) {
          float dot_radius = TDSetting.mDotRadius/zoom;
          synchronized( TDPath.mSelectionLock ) {
            displayFixedPoints( canvas, mm, bbox, dot_radius, splays, (legs && sshots), sstations, station_splay );
            mCurrentScrap.displayPoints( canvas, mm, bbox, dot_radius, spoints, slines, sareas, splays, (legs && sshots), sstations /* , station_splay */ );

            // for ( SelectionPoint pt : mSelection.mPoints ) { // FIXME SELECTION
            //   float x, y;
            //   if ( pt.mPoint != null ) { // line-point
            //     x = pt.mPoint.x;
            //     y = pt.mPoint.y;
            //   } else {  
            //     x = pt.mItem.cx;
            //     y = pt.mItem.cy;
            //   }
            //   Path path = new Path();
            //   path.addCircle( x, y, dot_radius, Path.Direction.CCW );
            //   path.transform( mm );
            //   canvas.drawPath( path, BrushManager.highlightPaint2 );
            // }

            mCurrentScrap.drawSelection( canvas, mm, zoom, scale, mIsExtended );

          }  // synch( mSelectedLock ) mSelectionLock
        }
        RenderPerf.section( RenderPerf.SECTION_DOTS );
      }
    }

    if ( mGridStack1 != null ) {
      synchronized (TDPath.mGridsLock) {
        if (mFirstReference != null) {
          mFirstReference.draw(canvas, mm, zoom, null);
          if (mSecondReference != null) mSecondReference.draw(canvas, mm, zoom, null);
        }
      }
    }

    if ( screen_decos && hasEraser ) {
      drawEraser( canvas );
    }
  }

  // -------------------------------------------------------------------
  // SCENE CACHE SUPPORT

  /** export renders force unscaled labels for their own thread only (see
   *  renderExportBitmap and DrawingLabelPath.draw) */
  static final ThreadLocal< Boolean > sExportUnscaledLabels =
    ThreadLocal.withInitial( () -> Boolean.FALSE );

  static void setBackgroundExportScale(float scale) {
    sExportUnscaledLabels.set(scale>0);
    sExportTextScale.set(scale>0?scale:1f);
  }

  private static final ThreadLocal< Float > sExportTextScale =
    ThreadLocal.withInitial( () -> 1.0f );

  static float getExportTextScale()
  {
    Float value = sExportTextScale.get();
    return ( value == null || ! ( value > 0.0f ) ) ? 1.0f : value;
  }

  /** @return the live view matrix reference (reference-swapped by setTransform, safe to read cross-thread) */
  Matrix getMatrixRef() { return mMatrix; }

  /** draw the under-content screen decoration (side-drag zones) - blit path */
  void drawUnderDecos( Canvas canvas )
  {
    if ( TDSetting.mSideDrag ) drawSideDrag( canvas );
  }

  private void drawLiveScaleReference( Canvas canvas, float zoom, float sketch_unit,
                                       int bottom_obstruction, boolean inverted_colors )
  {
    if ( bottom_obstruction >= 0 ) {
      float locy = - ( SCREEN_REFERENCE_MARGIN + bottom_obstruction );
      if ( inverted_colors ) {
        mScaleRef.draw( canvas, zoom, mLandscape, SCREEN_REFERENCE_MARGIN, locy, sketch_unit, 1 );
      } else {
        mScaleRef.draw( canvas, zoom, mLandscape, SCREEN_REFERENCE_MARGIN, locy, sketch_unit );
      }
    } else if ( inverted_colors ) {
      mScaleRef.draw( canvas, zoom, mLandscape, sketch_unit, 1 );
    } else {
      mScaleRef.draw( canvas, zoom, mLandscape, sketch_unit );
    }
  }

  /** draw the over-content screen decorations (scalebar, eraser) - blit path */
  void drawOverDecos( Canvas canvas, float zoom, int bottom_obstruction )
  {
    if ( ( (mDisplayMode & DisplayMode.DISPLAY_SCALEBAR) != 0 ) && mScaleRef != null ) {
      float sketch_unit = isFixedZoom()? 1.0f : TDSetting.mUnitGrid;
      drawLiveScaleReference( canvas, zoom, sketch_unit, bottom_obstruction, false );
    }
    if ( hasEraser ) drawEraser( canvas );
  }

  /** build the scene-to-cache transform and scene clipping rect for an
   *  off-screen cache canvas, mirroring setTransform's conventions
   * @param dx,dy      view offset (DrawingWindow mOffset)
   * @param s          view zoom
   * @param landscape  landscape presentation
   * @param ww,hh      cache canvas size [px]
   * @param mx,my      cache margins [px]: cache pixel (mx,my) coincides with viewport pixel (0,0)
   * @param out_matrix receives the transform
   * @param out_bbox   receives the scene clipping rect
   */
  static void buildSceneTransform( float dx, float dy, float s, boolean landscape,
                                   int ww, int hh, float mx, float my,
                                   Matrix out_matrix, RectF out_bbox )
  {
    float cdx = dx + mx / s; // margin shift happens in the translate stage,
    float cdy = dy + my / s; // before scaling, for portrait and landscape alike
    float cscale = 1 / s;
    out_matrix.reset();
    if ( landscape ) {
      out_bbox.left   = - cscale * hh + cdy;   // scene coords
      out_bbox.right  =   cdy;
      out_bbox.top    = - cdx;
      out_bbox.bottom =   cscale * ww - cdx;
      out_matrix.postRotate( -90, 0, 0 );
      out_matrix.postTranslate( cdx, cdy );
    } else {
      out_bbox.left   = - cdx;                 // scene coords
      out_bbox.right  =   cscale * ww - cdx;
      out_bbox.top    = - cdy;
      out_bbox.bottom =   cscale * hh - cdy;
      out_matrix.postTranslate( cdx, cdy );
    }
    out_matrix.postScale( s, s );
  }

  // FIXME-HIDE
  private void displayFixedPoints( Canvas canvas, Matrix matrix, RectF bbox, float dot_radius,
                      boolean splays, boolean legs_sshots, boolean sstations, DrawingStationSplay station_splay )
  {
    Path scratch = new Path(); // dot scratch path, confined to this call
    int save = canvas.save();
    canvas.concat( matrix ); // one canvas transform for all dots instead of one path transform per dot
    try {
    if ( TDSetting.mWithLevels == 0 ) { // treat no-levels case by itself
      for ( SelectionBucket bucket: mSelectionFixed.mBuckets ) {
        if ( bucket.intersects( bbox ) ) {
          for ( SelectionPoint pt : bucket.mPoints ) {
            int type = pt.type();
            if ( type == DrawingPath.DRAWING_PATH_FIXED ) {
              if ( ! legs_sshots ) continue;
            } else if ( type == DrawingPath.DRAWING_PATH_NAME ) {
              if ( ! sstations ) continue;
            } else if ( type == DrawingPath.DRAWING_PATH_SPLAY ) {
              // FIXME_LATEST latest splays
              if ( station_splay == null ) {
                if ( ! splays ) continue;
              } else {
                if ( splays ) {
                  if ( station_splay.isStationOFF( pt.mItem ) ) continue;
                } else {
                  if ( ! station_splay.isStationON( pt.mItem ) ) continue;
                }
              }
            } else if ( DrawingPath.isDrawingType( type ) ) { // FIXME-HIDE should not happen
              // TDLog.v("Hide: drawing type in selection fixed" );
              continue;
            }
            TDGreenDot.drawScene( canvas, pt, bbox, dot_radius, scratch );
          }
        }
      }
    } else {
      for ( SelectionBucket bucket: mSelectionFixed.mBuckets ) {
        if ( bucket.intersects( bbox ) ) {
          for ( SelectionPoint pt : bucket.mPoints ) {
            int type = pt.type();
            if ( type == DrawingPath.DRAWING_PATH_FIXED ) {
              if ( ! legs_sshots ) continue;
            } else if ( type == DrawingPath.DRAWING_PATH_NAME ) {
              if ( ! (sstations) ) continue;
            } else if ( type == DrawingPath.DRAWING_PATH_SPLAY ) {
              // FIXME_LATEST latest splays
              if ( station_splay == null ) {
                if ( ! splays ) continue;
              } else {
                if ( splays ) {
                  if ( station_splay.isStationOFF( pt.mItem ) ) continue;
                } else {
                  if ( ! station_splay.isStationON( pt.mItem ) ) continue;
                }
              }
            } else if ( DrawingPath.isDrawingType( type ) ) { // FIXME-HIDE should not happen
              // TDLog.v("Hide: drawing type in selection fixed" );
              continue;
            }
            TDGreenDot.drawScene( canvas, pt, bbox, dot_radius, scratch );
          }
        }
      }
    }
    } finally {
      canvas.restoreToCount( save );
    }
  }

  // boolean hasStationName( String name )
  // {
  //   if ( name == null ) return false;
  //   synchronized( TDPath.mCommandsLock ) {
  //     final Iterator i = mCurrentStack.iterator();
  //     while ( i.hasNext() ){
  //       final ICanvasCommand cmd = (ICanvasCommand) i.next();
  //       if ( cmd.commandType() == 0 ) {
  //         DrawingPath p = (DrawingPath) cmd;
  //         if ( p.mType == DrawingPath.DRAWING_PATH_STATION ) {
  //           DrawingStationUser sp = (DrawingStationUser)p;
  //           if ( name.equals( sp.mName ) ) return true;
  //         }
  //       }
  //     }
  //   }
  //   return false;
  // }

  boolean hasMoreRedo() { return mCurrentScrap.hasMoreRedo(); }
  boolean hasMoreUndo() { return mCurrentScrap.hasMoreUndo(); }

  public void redo() { mCurrentScrap.redo(); }

  boolean setRangeAt( float x, float y, float zoom, int type, float size ) { return mCurrentScrap.setRangeAt( x, y, zoom, type, size ); }

  SelectionSet getItemsAt( float x, float y, float zoom, int mode, float size, DrawingStationSplay station_splay )
  {
    float radius = TDSetting.mCloseCutoff + size/zoom; // TDSetting.mSelectness / zoom;
    boolean legs   = (mDisplayMode & DisplayMode.DISPLAY_LEG) != 0;
    boolean splays = (mDisplayMode & DisplayMode.DISPLAY_SPLAY ) != 0;
    // boolean latest = (mDisplayMode & DisplayMode.DISPLAY_LATEST ) != 0;
    boolean stations = (mDisplayMode & DisplayMode.DISPLAY_STATION ) != 0;
    // TDLog.v( "DCM get items at " + x + " " + y + " mode " + mode );
    float scene_per_pixel = ( zoom > 0.0f ) ? 1.0f / zoom : 1.0f;
    return mCurrentScrap.getItemsAt( x, y, radius, mode, legs, splays, stations,
                                     station_splay, mSelectionFixed, scene_per_pixel, mLandscape ); // FIXME-HIDE
  }
    
  void addItemAt( float x, float y, float zoom, float size ) { 
    float radius = TDSetting.mCloseCutoff + size/zoom; // TDSetting.mSelectness / zoom;
    float scene_per_pixel = ( zoom > 0.0f ) ? 1.0f / zoom : 1.0f;
    mCurrentScrap.addItemAt( x, y, radius, scene_per_pixel, mLandscape );
  }

  void splitPointHotItem() { mCurrentScrap.splitPointHotItem(); }

  /** insert points in the range of the selected point
   */
  void insertPointsHotItem() { mCurrentScrap.insertPointsHotItem(); }

  // moved to methods of LinePoint
  // private float orthoProject( LinePoint q, LinePoint p0, LinePoint p1 )
  // {
  //   float x01 = p1.x - p0.x;
  //   float y01 = p1.y - p0.y;
  //   return ((q.x-p0.x)*x01 + (q.y-p0.y)*y01) / ( x01*x01 + y01*y01 );
  // }
  // private float orthoDistance( LinePoint q, LinePoint p0, LinePoint p1 )
  // {
  //   float x01 = p1.x - p0.x;
  //   float y01 = p1.y - p0.y;
  //   return TDMath.abs( (q.x-p0.x)*y01 - (q.y-p0.y)*x01 ) / TDMath.sqrt( x01*x01 + y01*y01 );
  // }
      
  boolean moveHotItemToNearestPoint( float dmin ) { return mCurrentScrap.moveHotItemToNearestPoint( dmin ); }

  boolean appendHotItemToNearestLine() { return mCurrentScrap.appendHotItemToNearestLine(); }

  // return 0 ok
  //       -1 no hot item
  //       -2 not line
  //       -3 no splay
  int snapHotItemToNearestSplays( float dthr, DrawingStationSplay station_splay )
  {
    boolean splays = (mDisplayMode & DisplayMode.DISPLAY_SPLAY  ) != 0;
    boolean latest = (mDisplayMode & DisplayMode.DISPLAY_LATEST ) != 0;
    return mCurrentScrap.snapHotItemToNearestSplays( dthr, station_splay, mSplaysStack, splays, latest );
  }

  // return error codes
  //  -1   no selected point
  //  -2   selected point not on area border
  //  -3   no close line
  //  +1   only a point: nothing to follow
  //
  int snapHotItemToNearestLine() { return mCurrentScrap.snapHotItemToNearestLine(); }

  /** @return the hot item of the selection
   */
  SelectionPoint hotItem() { return mCurrentScrap.hotItem(); }

  SelectionPoint selectPathPoint( DrawingPointLinePath path, LinePoint point )
  {
    return mCurrentScrap.selectPathPoint( path, point );
  }

  /** @return true if there are selected points in the current scrap
   */
  boolean hasSelected() { return mCurrentScrap.hasSelected(); }

  /** rotate the hot item 
   * @param dy   amount of rotation [degrees]
   */
  void rotateHotItem( float dy ) { mCurrentScrap.rotateHotItem( dy ); }

  // void shiftHotItem( float dx, float dy, float range ) 
  void shiftHotItem( float dx, float dy ) { mCurrentScrap.shiftHotItem( dx, dy, mXSectionOutlines, mSelectionFixed ); }

  SelectionPoint nextHotItem() { return mCurrentScrap.nextHotItem(); }
  SelectionPoint prevHotItem() { return mCurrentScrap.prevHotItem(); }

  // used by flipProfile
  // void rebuildSelection()
  // {
  //   Selection selection = new Selection();
  //   synchronized ( TDPath.mCommandsLock ) {
  //     final Iterator i = mCurrentStack.iterator();
  //     while ( i.hasNext() ) {
  //       final ICanvasCommand cmd = (ICanvasCommand) i.next();
  //       if ( cmd.commandType() != 0 ) continue;
  //       DrawingPath path = (DrawingPath) cmd;
  //       selection.insertPath( path );
  //       // switch ( path.mType ) {
  //       //   case DrawingPath.DRAWING_PATH_POINT:
  //       //   case DrawingPath.DRAWING_PATH_LINE;
  //       //   case DrawingPath.DRAWING_PATH_AREA:
  //       //     selection.insertPath( path );
  //       //     break;
  //       // }
  //     }
  //   }
  //   mSelection = selection;
  // }

  // get the bounding box and have scraps save their bbox
  public RectF getBoundingBox( )
  {
    RectF bbox = new RectF( 0, 0, 0, 0 );
    synchronized( mSyncScrap ) {
      for ( Scrap scrap : mScraps ) bbox.union( scrap.computeBBox() );
    }
    return bbox;
  }

  // FIXME DataHelper and SID are necessary to export splays by the station
  // @param type        sketch type
  // @param out         output writer
  // @param full_name   file name without extension, which is also scrap_name for single scrap 
  // @param proj_name   
  // @param proj_dir    direction of projected profile (if applicable)
  // @param oblique     oblique projection angle (projected profile only)
  // @param multiscrap  whether the sketch has several scraps
  // @param th2_edit    therion th2 editing TH2EDIT
  void exportTherion( int type, BufferedWriter out, String full_name, String proj_name, int proj_dir, int oblique, boolean multisketch, boolean th2_edit ) 
  {
    // TDLog.v("Export Therion " + full_name + " splays " + mSplaysStack.size() );
    RectF bbox = getBoundingBox( );
    if ( multisketch ) {
      // TDLog.v( "multi scrap export stack size " + mCurrentStack.size() );
      // BBox computed by export multiscrap
      DrawingIO.exportTherionMultiPlots( type, out, full_name, proj_name, proj_dir, oblique, /* bbox, mNorthLine, */ mScraps, mStations, mSplaysStack );
                                         // mCurrentStack, mUserStations, mStations, mSplaysStack 
    } else { 
      DrawingIO.exportTherion( type, out, full_name, proj_name, proj_dir, oblique, bbox, mNorthLine, mScraps, mStations, mSplaysStack, th2_edit );
                                 // scrap, mCurrentStack, mUserStations, mStations, mSplaysStack 
    }
  }
   
  /** export plot to data stream
   * @param type     plot type
   * @param dos      output data stream
   * @param info     plot info
   * @param fullname output fullname
   * @param proj_dir  direction, for projection profile 
   * @param oblique   oblique angle [degrees] for oblique projection profile
   */
  void exportDataStream( int type, DataOutputStream dos, PlotInfo info, String fullname, int proj_dir, int oblique )
  {
    RectF bbox = getBoundingBox( ); // global bbox
    DrawingIO.exportDataStream( type, dos, info, fullname, proj_dir, oblique, bbox, mNorthLine, mScraps, mStations /* , mFixeds */ );
                                // mCurrentStack, mUserStations, mStations 
  }

  private SketchPersistence sketchRows;

  private com.topodroid.store.SketchSaveQueue.Session saveSession;

  void openSketch(ProjectStore store, long plot, String survey) {
    closeSketch();
    store.sketchSaves().flush();
    loadSketchRows(store,plot,survey);
    saveSession = store.sketchSaves().open(plot, () -> saveSketchRows(store));
  }

  void sketchChanged() { if (saveSession != null) saveSession.changed(); }
  void flushSketch() { if (saveSession != null) saveSession.flush(); }
  void closeSketch() {
    if (saveSession != null) { saveSession.close(); saveSession = null; }
  }

  void loadSketchRows(ProjectStore store, long plot, String survey) {
    List<DrawingPath> paths = new ArrayList<>();
    SymbolsPalette palette = BrushManager.preparePalette();
    SketchPersistence loaded = SketchPersistence.load(store, plot, TDVersion.compatCode(), (id, item, referenceAsset) -> {
      DrawingPath path = DrawingIO.decodeItem(item, 0, 0, null);
      if (path instanceof DrawingReferencePath) {
        java.io.File file = referenceAsset == 0 ? null : new com.topodroid.store.AssetStore(store).file(referenceAsset);
        ((DrawingReferencePath)path).bindAsset(file);
      }
      if (path.mScrap != item.scrap) throw new java.io.IOException("Drawing scrap differs from saved item");
      path.setItemId(id);
      paths.add(path);
      if (item.symbol != null) {
        if (item.kind == 'L') palette.addLineFilename(item.symbol);
        else if (item.kind == 'A') palette.addAreaFilename(item.symbol);
        else palette.addPointFilename(item.symbol);
      }
      return DrawingIO.captureItem(path, -1);
    });
    for (DrawingPath path : paths) {
      if (path instanceof DrawingStationUser) addUserStation((DrawingStationUser)path);
      else {
        addCommand(path);
        if (path instanceof DrawingPhotoPath) {
          DrawingPicturePath picture = ((DrawingPhotoPath)path).getPicture();
          if (picture != null) addCommand(picture);
        }
      }
    }
    BrushManager.makeEnabledListFromPalette(palette,false);
    sketchRows = loaded;
  }

  List<SketchPersistence.Capture> captureSketch() throws java.io.IOException {
    List<SketchPersistence.Capture> result = new ArrayList<>();
    DrawingIO.CaptureBuffer buffer=new DrawingIO.CaptureBuffer();
    synchronized (mScraps) {
      for (Scrap scrap : mScraps) {
        synchronized (TDPath.mCommandsLock) {
          for (ICanvasCommand cmd : scrap.mCurrentStack) {
            if (cmd.commandType() != 0) continue;
            DrawingPath path = (DrawingPath)cmd;
            // A picture is part of its owning photo's Y record.
            if (path.mType == DrawingPath.DRAWING_PATH_STATION || path instanceof DrawingPicturePath) continue;
            long mediaId = path instanceof DrawingPhotoPath ? ((DrawingPhotoPath)path).getId()
                : path instanceof DrawingAudioPath ? ((DrawingAudioPath)path).getId() : 0;
            result.add(new SketchPersistence.Capture(path, scrap.mScrapIdx, buffer.capture(path,-1), mediaId));
          }
        }
        synchronized (TDPath.mStationsLock) {
          for (DrawingStationUser station : scrap.mUserStations)
            result.add(new SketchPersistence.Capture(station, scrap.mScrapIdx, buffer.capture(station,-1)));
        }
      }
    }
    return result;
  }

  void saveSketchRows(ProjectStore store) throws java.io.IOException {
    if (sketchRows == null) throw new java.io.IOException("Sketch has no loaded baseline");
    com.topodroid.store.BackupTrace trace=store.backupTrace();
    long start=android.os.SystemClock.elapsedRealtime();
    List<SketchPersistence.Capture> rows=captureSketch();
    if (trace!=null) trace.event("sketch_capture",start,"items="+rows.size());
    sketchRows.reconcile(store, rows);
  }

  void exportAsTCsx( PrintWriter pw, String survey, String cave, String branch, /* String session, */
                    List< PlotInfo > all_sections, List< PlotInfo > sections )
  {
    DrawingIO.doExportAsTCsx( pw, survey, cave, branch, /* session, */ null, getCommands(), all_sections, sections ); // bind=null
  }

  // void exportAsCsx( PrintWriter pw, String survey, String cave, String branch, /* String session, */
  //                   List< PlotInfo > all_sections, List< PlotInfo > sections )
  // {
  //   DrawingIO.doExportAsCsx( pw, survey, cave, branch, /* session, */ null, getCommands(), all_sections, sections ); // bind=null
  // }

  DrawingAudioPath getAudioPoint( long bid ) { return mCurrentScrap.getAudioPoint( bid ); }

  /** assign xsections to station names
   * @param xsections   set of xsections
   * @param type   type of the plot
   * @note this is not efficient: the station names should be stored in a tree (key = name) for log-time search
   */
  void setStationXSections( List< PlotInfo > xsections, long type )
  {
    for ( DrawingStationName st : mStations ) {
      String name = st.getName();
      // TDLog.v( "Station <" + name + ">" );
      for ( PlotInfo plot : xsections ) {
        if ( name.equals( plot.start ) ) {
          st.setXSection( plot.azimuth, plot.clino, type );
          break;
        }
      }
    }
  }

  /** @return the section point of a given x-section
   * @param scrap_name    X-section fullname
   */
  DrawingPointPath findSectionPoint( String scrap_name )
  {
    return mCurrentScrap.findSectionPoint( scrap_name );
  }

  /** compute the area of the xsection
   * @return the computed area
   */
  float computeSectionArea() { return mCurrentScrap.computeSectionArea(); }

  /** link the xsections to the station names
   // * @param stations station names
   * @param name     name of parent plot of the xsections
   */
  void linkSections( String name ) 
  { 
    // mCurrentScrap.linkSections( mStations, name );
    for ( Scrap scrap : mScraps ) {
      scrap.linkSections( mStations, name );
    }
  }

  // -------------------------------------------------------------------
  // OUTLINE

  /** clear the scrap outlines
   */
  void clearPlotOutline() { synchronized( mSyncOutline ) { mPlotOutline.clear(); } }

  /** @return true if there is a plot outline
   */
  boolean hasPlotOutline() { return ( mPlotOutline != null && mPlotOutline.size() > 0 ); }

  /** add an outline path to the set of outlines
   * @param path    outline path
   */
  void addScrapOutlinePath( DrawingLinePath path ) { synchronized( mSyncOutline ) { mPlotOutline.add( path ); } }

  // void addScrapDataStream( String tdr, float xdelta, float ydelta )
  // {
  //   synchronized( mPlotOutline ) {
  //     mPlotOutline.clear();
  //   }
  // }

  /** clear te set of xsection outlines
   */
  void clearXSectionsOutline()
  {
    synchronized( TDPath.mXSectionsLock ) {
      synchronized( TDPath.mSelectionLock ) {
        for ( DrawingOutlinePath path : mXSectionOutlines ) {
          if ( path != null && path.isPlaced() ) mSelectionFixed.removePath( path.getPoint() );
        }
      }
      mXSectionOutlines.clear();
    }
  }

  /** @return true if the specified scrap is contained in the xsection outlines
   * @param name   scrap name
   */
  boolean hasXSectionOutline( String name ) 
  { 
    if ( TDUtil.isEmpty(mXSectionOutlines) ) return false;
    synchronized( TDPath.mXSectionsLock )  {
      for ( DrawingOutlinePath path : mXSectionOutlines ) {
        if ( path.isScrapName( name ) ) return true;
      }
    }
    return false;
  }

  /** add an outline path to the set of xsection outlines
   * @param path    xsection outline path
   */
  void addXSectionOutlinePath( DrawingOutlinePath path )
  {
    synchronized( TDPath.mXSectionsLock ) {
      mXSectionOutlines.add( path );
    }
    if ( path != null && path.isPlaced() ) {
      DrawingPointPath point = path.getPoint();
      RectF box = path.getBox();
      if ( point != null && box != null ) {
        synchronized( TDPath.mSelectionLock ) {
          float width = box.width();
          float height = box.height();
          int nx = Math.max( 2, (int)Math.ceil( width / 60.0f ) );
          int ny = Math.max( 2, (int)Math.ceil( height / 60.0f ) );
          for ( int ix = 0; ix <= nx; ++ix ) {
            float xx = box.left + width * ix / nx;
            for ( int iy = 0; iy <= ny; ++iy ) {
              float yy = box.top + height * iy / ny;
              mSelectionFixed.insertPseudoPoint( point, xx, yy );
            }
          }
        }
      }
    }
    // TDLog.v("sections outline " + mXSectionOutlines.size() );
  }

  /** remove a xsection outline from the set of xsection outlines
   * @param name   name of the xsection outline to remove
   */
  void clearXSectionOutline( String name )
  {
    List< DrawingOutlinePath > xsection_outlines = Collections.synchronizedList(new ArrayList< DrawingOutlinePath >());
    synchronized( TDPath.mXSectionsLock ) {
      synchronized( TDPath.mSelectionLock ) {
        for ( DrawingOutlinePath path : mXSectionOutlines ) {
          if ( path != null && path.isPlaced() && path.isScrapName( name ) ) {
            mSelectionFixed.removePath( path.getPoint() );
          }
        }
      }
      for ( DrawingOutlinePath path : mXSectionOutlines  ) {
        if ( ! path.isScrapName( name ) ) {
          xsection_outlines.add( path );
        }
      }
      mXSectionOutlines.clear(); // not necessary
    }
    mXSectionOutlines = xsection_outlines;
  }

  // -----------------------------------------------------------------------

  void prepareCave3Dlegs() 
  {
    for ( DrawingPath p : mLegsStack ) {
      if ( p.mType == DrawingPath.DRAWING_PATH_FIXED ) {
        p.prepareCave3D();
      }
    }
  }


  // @pre must have called prepareCave3Dlegs() before
  // given a point (x,y) find the closest leg and return it (=best)
  // and the abscissa (smin) of the closest point on the leg 
  TDVector getCave3Dv( float x, float y, TDNum num )
  {
    float min2 = Float.MAX_VALUE;
    float smin = 0;
    DrawingPath best = null;
    for ( DrawingPath p : mLegsStack ) {
      if ( p.mType == DrawingPath.DRAWING_PATH_FIXED && p.len2 > 0 ) {
        float s = (x-p.x1)*p.deltaX + (y-p.y1)*p.deltaY;
        float d2 = Float.MAX_VALUE;
        if ( s <= 0 ) {
          d2 = (x-p.x1)*(x-p.x1) + (y-p.y1)*(y-p.y1);
          s = 0;
        } else if ( s >= p.len2 ) {
          d2 = (x-p.x2)*(x-p.x2) + (y-p.y2)*(y-p.y2);
          s = 1;
        } else {
          d2 = (y-p.y1) * p.deltaX - (x-p.x1) * p.deltaY; 
          d2 = d2 * d2 / p.len2;
          s = s / p.len2;
        }
        if ( d2 < min2 ) {
          min2 = d2;
          best = p;
          smin = s;
        }
      }
    }
    // now get V for smin abscissa of the best leg
    if ( best == null ) return null;
    return num.getCave3Dz( smin, best.mBlock );
  }

  void exportCave3D( int type, PrintWriter pw, TDNum num, String scrap_name, int proj_dir, int oblique, float xoff, float yoff, float zoff )
  {
    prepareCave3Dlegs();
    DrawingIO.exportCave3D( type, pw, this, num, scrap_name, proj_dir, oblique, mScraps, xoff, yoff, zoff );
  }

  boolean exportCave3DXSection( int type, PrintWriter pw, String scrap_name, int azimuth, int clino, 
    TDVector center, TDVector V1, TDVector V2, TDVector viewed, float ratio )
  {
    Scrap scrap = null;
    // TDLog.v( "[1] center " + center.x + " " + center.y + " " + center.z + " ratio " + ratio );
    // TDLog.v( "V0 " + V0.x + " " + V0.y + " " + V0.z );
    // TDLog.v( "V1 " + V1.x + " " + V1.y + " " + V1.z );
    // TDLog.v( "V2 " + V2.x + " " + V2.y + " " + V2.z );
    if ( PlotType.isStationSection( type ) ) { // station-XSection center at (xoff, yoff, zoff )
      scrap = mScraps.get( 0 );
    } else { // leg XSection 
      DrawingSpecialPath dot = null;
      for ( Scrap scrap1 : mScraps ) {
        dot = scrap1.getDrawingSpecialPath( DrawingSpecialPath.SPECIAL_DOT );
        if ( dot != null ) {
          TDVector vv = dot.getCave3D( V1, V2 ); // (x,y,-z)
          // center.minusEqual( vv );
          center.x -= vv.x;
          center.y -= vv.y;
          // TDLog.v( "VV " + vv.x + " " + vv.y + " " + vv.z );
          // TDLog.v( "[2] center " + center.x + " " + center.y + " " + center.z );
          scrap = scrap1;
          break;
        }
      }
      if ( dot == null ) return false;
      float x = dot.cx - DrawingUtil.CENTER_X;
      float y = dot.cy - DrawingUtil.CENTER_Y;
      float dist = TDMath.sqrt( x*x + y*y )/DrawingUtil.SCALE_FIX; // world coords
      // TDLog.v( "dot dist " + dist + " --> " + (dist/ratio) );
      TDVector dv = viewed.times( dist/ratio );
      // center.plusEqual( dv );
      center.x += dv.x;
      center.y += dv.y;
      // TDLog.v( "[3] center " + center.x + " " + center.y + " " + center.z );
    }
    if ( scrap == null ) return false;
    DrawingIO.exportCave3DXSection( type, pw, scrap_name, azimuth, clino, scrap, center, V1, V2 );
    return true;
  }

  void shiftXSections( float x, float y )
  {
    for ( Scrap scrap : mScraps ) scrap.shiftXSections( x, y );
  }

  // STATION HIGHLIGHT
  private DrawingStationName highlightedStation = null;

  /** highlight a station name
   * @param name   name to highlight, or null
   * @note if the name does not correspond to any station no station is highlighted
   */
  void highlightStation( String name ) 
  {
    if ( name == null ) {
      if ( highlightedStation != null ) {
        highlightedStation.highlightName( false );
        highlightedStation = null;
      }
    } else {
      if ( highlightedStation != null ) {
        if ( highlightedStation.getName().equals( name ) ) return;
        highlightedStation.highlightName( false );
      }
      highlightedStation = getStation( name );
      if ( highlightedStation != null ) {
        highlightedStation.highlightName( true );
      }
    }
  }

  /** @return the set of point symbols used in the drawing
   */
  public Set<SymbolPoint> getPointSymbols()
  {
    Set<SymbolPoint> ret = new HashSet<>();
    for ( Scrap scrap : mScraps ) scrap.getPointSymbols( ret );
    return ret;
  }

  /** @return the set of line symbols used in the drawing
   */
  public Set<SymbolLine> getLineSymbols()
  {
    Set<SymbolLine> ret = new HashSet<>();
    for ( Scrap scrap : mScraps ) scrap.getLineSymbols( ret );
    return ret;
  }

  /** @return the set of area symbols used in the drawing
   */
  public Set<SymbolArea> getAreaSymbols()
  {
    Set<SymbolArea> ret = new HashSet<>();
    for ( Scrap scrap : mScraps ) scrap.getAreaSymbols( ret );
    return ret;
  }

  List< DrawingPointPath > getSectionPoints()
  {
    ArrayList< DrawingPointPath > ret = new ArrayList<>();
    for ( Scrap scrap : mScraps ) scrap.addSectionPoints( ret );
    return ret;
  }

  
}
