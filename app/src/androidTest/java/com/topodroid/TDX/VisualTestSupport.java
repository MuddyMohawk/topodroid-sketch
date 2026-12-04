package com.topodroid.TDX;

import static androidx.test.espresso.Espresso.closeSoftKeyboard;
import static androidx.test.espresso.Espresso.onData;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.longClick;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.matcher.RootMatchers.isPlatformPopup;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.res.ColorStateList;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Paint.FontMetrics;
import android.graphics.Point;
import android.graphics.PointF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.NoActivityResumedException;
import androidx.test.espresso.NoMatchingViewException;
import androidx.test.espresso.PerformException;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.UiObjectNotFoundException;
import androidx.test.uiautomator.UiScrollable;
import androidx.test.uiautomator.UiSelector;
import androidx.test.uiautomator.StaleObjectException;
import androidx.test.uiautomator.Until;

import com.topodroid.prefs.TDSetting;
import com.topodroid.prefs.TDPrefHelper;
import com.topodroid.types.PointScale;
import com.topodroid.types.BlockType;
import com.topodroid.util.TDStatus;
import com.topodroid.util.TDUtil;
import com.topodroid.ui.ItemButton;
import com.topodroid.ui.MotionEventWrap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import junit.framework.AssertionFailedError;

final class VisualTestSupport
{
  private static final double SCREEN_MAX_DIFF_RATIO = 0.005;
  private static final int SCREEN_MAX_CHANNEL_DELTA = 8;
  private static final double PNG_MAX_DIFF_RATIO = 0.005;
  private static final int PNG_MAX_CHANNEL_DELTA = 8;
  private static final long SKETCH_ACTION_IDLE_MS = 500;

  interface TextNormalizer
  {
    String normalize( String text );
  }

  private interface MainThreadAction
  {
    void run() throws Throwable;
  }

  static final class ReferenceSnapshot
  {
    final String sourceName;
    final float sceneWidth;
    final float sceneHeight;
    final double orientation;
    final int alphaPercent;
    final boolean visible;

    ReferenceSnapshot( String source_name, float scene_width, float scene_height,
                       double orientation_degrees, int alpha_percent, boolean is_visible )
    {
      sourceName = source_name;
      sceneWidth = scene_width;
      sceneHeight = scene_height;
      orientation = orientation_degrees;
      alphaPercent = alpha_percent;
      visible = is_visible;
    }
  }

  static final class SurveyArchiveSnapshot
  {
    final String canonical;

    SurveyArchiveSnapshot( String value )
    {
      canonical = value;
    }
  }

  static final String PACKAGE_NAME = "com.topodroid.TDX.sketch";
  static final String TEST_PACKAGE = "com.topodroid.TDX.sketch.test";
  static final String DOCUMENTS_UI_PACKAGE = "com.android.documentsui";
  static final String GOOGLE_DOCUMENTS_UI_PACKAGE = "com.google.android.documentsui";
  static final String GOLDEN_PROFILE_DIR = "goldens/emulator_2560x1600_320dpi_font1.0";
  static final String RECORDED_GOLDENS_DIR = "recorded-goldens/emulator_2560x1600_320dpi_font1.0";
  static final String TEST_ARTIFACTS_DIR = "test-artifacts";
  static final long UI_TIMEOUT_MS = 10000L;
  static final long FILE_TIMEOUT_MS = 45000L;

  static final TextNormalizer COMPASS_NORMALIZER = new TextNormalizer() {
    @Override
    public String normalize( String text )
    {
      String normalized = text.replace( "\r\n", "\n" ).replace( '\r', '\n' );
      normalized = normalized.replaceAll( "(?m)^SURVEY DATE: .* COMMENT:(.*)$", "SURVEY DATE: <DATE> COMMENT:$1" );
      normalized = normalized.replaceAll( "[ \t]+\n", "\n" );
      return normalized.trim() + "\n";
    }
  };

  private final Instrumentation mInstrumentation;
  private final Context mTargetContext;
  private final Context mTestContext;
  private final UiDevice mDevice;
  private final boolean mRecordMode;
  private final String mCaseName;
  private static boolean sRecordedGoldensCleared;

  private ActivityScenario< MainWindow > mScenario;
  private boolean mShellIdentityAdopted;
  private boolean mDemoModeEnabled;
  private boolean mSeededShots;

  VisualTestSupport( String caseName )
  {
    mInstrumentation = InstrumentationRegistry.getInstrumentation();
    mTargetContext   = mInstrumentation.getTargetContext();
    mTestContext     = mInstrumentation.getContext();
    mDevice          = UiDevice.getInstance( mInstrumentation );
    mCaseName        = sanitizeName( caseName ) + "-" + Long.toString(System.nanoTime(),36);
    String baselineMode = InstrumentationRegistry.getArguments().getString( "visual_baseline_mode", "" );
    mRecordMode = "record".equalsIgnoreCase( baselineMode );
  }

  String string( int resId )
  {
    return mTargetContext.getString( resId );
  }

  void reportStep( String message )
  {
    Bundle bundle = new Bundle();
    bundle.putString( Instrumentation.REPORT_KEY_STREAMRESULT,
      "VISUAL_STEP " + mCaseName + " " + message + "\n" );
    mInstrumentation.sendStatus( 0, bundle );
  }

  void prepareForCase( List< String > surveyNames ) throws Exception
  {
    adoptShellPermissions();
    closeScenario();
    clearCaseArtifacts();
    configureStablePreferences();
    configureStableRuntimeState();
    disableDialogRExit();
    ensureDataHelperReady();
    // A fresh method-owned CWD is established by QaFixtureRule before @Before.
    // Never enumerate or delete surveys belonging to another run.
    resetSelectedSurveyState();
    configureStablePreferences();
    configureStableRuntimeState();
    disableDialogRExit();
    waitForIdle();
  }

  void prepareForPhysicalCompatCase() throws Exception
  {
    adoptShellPermissions();
    closeScenario();
    clearCaseArtifacts();
    configureStablePreferences();
    configureStableRuntimeState();
    disableDialogRExit();
    resetSelectedSurveyState();
    waitForIdle();
  }

  private void ensureDataHelperReady() throws Exception
  {
    if ( TopoDroidApp.mData != null ) return;
    // bootstrap launch only needs the DB handle: skip the golden-profile
    // check so device-agnostic tests (perf timings) can prepare on physical
    // hardware; golden tests verify the profile via their own launchMainWindow()
    launchMainWindowOnAnyDevice();
    closeScenario();
  }

  void launchMainWindow() throws Exception
  {
    launchMainWindow( true );
  }

  void launchMainWindowOnAnyDevice() throws Exception
  {
    launchMainWindow( false );
  }

  private void launchMainWindow( boolean verifyGoldenEmulatorProfile ) throws Exception
  {
    Intent intent = new Intent( mTargetContext, MainWindow.class );
    intent.setAction( Intent.ACTION_VIEW );
    intent.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK );
    mScenario = ActivityScenario.launch( intent );
    configureStableRuntimeState();
    disableDialogRExit();
    waitForMainWindow();
    ensureDefaultSymbolsReady();
    if ( verifyGoldenEmulatorProfile ) verifyEmulatorProfile();
  }

  void relaunchMainWindow() throws Exception
  {
    closeScenario();
    launchMainWindow();
  }

  void finish()
  {
    try {
      disableDemoMode();
    } catch ( Exception e ) {
      QaFixtureRule.cleanupError(e);
    }
    try {
      if(areDocumentsUiVisible()) {
        mDevice.pressBack();
        assertTrue("External document picker did not close during cleanup",waitForDocumentsUiToClose(10000));
      }
    } catch ( Throwable t ) {
      QaFixtureRule.cleanupError(t);
    }
    try { closeScenario(); } catch ( Throwable error ) { QaFixtureRule.cleanupError( error ); }
    if ( mShellIdentityAdopted ) {
      mInstrumentation.getUiAutomation().dropShellPermissionIdentity();
      mShellIdentityAdopted = false;
    }
  }

  void waitForMainWindow()
  {
    waitForMainWindow( UI_TIMEOUT_MS );
  }

  void waitForMainWindow( long timeoutMs )
  {
    long deadline=SystemClock.uptimeMillis()+timeoutMs;
    while(SystemClock.uptimeMillis()<deadline) {
      if(dismissStartupDialogsIfPresent())continue;
      if(isFocusedActivityView(R.id.td_list))return;
      SystemClock.sleep(50);
    }
    fail("Main survey list not visible within navigation deadline");
  }

  void waitForSurveyWindow()
  {
    waitForFocusedActivityView(R.id.survey_team);
  }

  void waitForShotWindow()
  {
    waitForFocusedActivityView(R.id.list);
  }

  void waitForDrawingWindow()
  {
    waitForFocusedActivityView(R.id.drawingSurface);
  }

  private boolean isFocusedActivityView(int id)
  {
    final boolean[] ready={false};
    mInstrumentation.runOnMainSync(() -> {
      for(android.app.Activity activity:androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)) {
        View view=activity.findViewById(id);
        if(view!=null && view.isShown() && view.hasWindowFocus() && view.getWidth()>0 && view.getHeight()>0)ready[0]=true;
      }
    });
    return ready[0];
  }

  private void waitForFocusedActivityView(int id)
  {
    long deadline=SystemClock.uptimeMillis()+10000;
    while(SystemClock.uptimeMillis()<deadline) {
      if(isFocusedActivityView(id))return;
      SystemClock.sleep(50);
    }
    try{captureActualScreen(new File(getCaseArtifactsDir(),"navigation-failure.png"));}catch(Exception ex){reportStep("Navigation screenshot: "+ex);}
    fail("Focused activity view not ready within 10 seconds: "+mTargetContext.getResources().getResourceEntryName(id));
  }

  void waitForSurveyOnMainList( String surveyName )
  {
    long deadline=SystemClock.uptimeMillis()+FILE_TIMEOUT_MS;
    waitForMainWindow(UI_TIMEOUT_MS);
    while(SystemClock.uptimeMillis()<deadline) {
      UiObject2 row=mDevice.findObject(By.text(surveyName));
      if(row!=null) {QaFixtureRule.recordSurvey(surveyName,TopoDroidApp.mData.getSurveyId(surveyName));return;}
      SystemClock.sleep(100);
    }
    fail("Imported survey not visible within 45 seconds: "+surveyName);
  }

  void openSurveyWindowFromMainListLongPress( String surveyName )
  {
    UiObject2 row=requireSurveyOnMainList(surveyName);
    longClickObject(row);
    waitForSurveyWindow();
  }

  void openSurveyFromMainList( String surveyName )
  {
    UiObject2 row = requireSurveyOnMainList( surveyName );
    clickObject( row );
    waitForShotWindow();
  }

  void openMainImportDialogFromToolbar()
  {
    tapToolbarChild( "listview", 2 );
    waitForDisplayedView( R.id.spin );
  }

  void openNewSurveyDialogFromToolbar()
  {
    tapToolbarChild( "listview", 1 );
    waitForDisplayedView( R.id.survey_name );
  }

  void openPlotListFromShotToolbar()
  {
    tapToolbarChild( "listview", 3 );
    waitForDisplayedView( R.id.sketch_manager_list );
  }

  void openManualShotDialogFromShotToolbar()
  {
    if ( isObjectPresent( By.res( PACKAGE_NAME, "shot_from" ), 500 ) ) return;
    tapToolbarChild( "listview", 5 );
    waitForDisplayedView( R.id.shot_from );
  }

  void enterDrawMode()
  {
    // The DrawingWindow toolbar's index-0 button is a mode toggle: in MOVE it
    // enters DRAW, in DRAW it returns to MOVE. If two callers both "defensively"
    // invoke this (e.g. open-sketch setup and the draw helper), the second call
    // flips the mode back to MOVE and every subsequent swipe pans the canvas
    // instead of drawing. Check the active window's mode before tapping.
    if ( isInDrawMode() ) return;
    tapToolbarChild( "listview", 0 );
    waitForIdle();
    long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      if ( isInDrawMode() ) return;
      SystemClock.sleep( 100 );
    }
    fail( "Failed to enter DRAW mode; last title=" + getDrawingWindowTitleText() );
  }

  void enterMoveMode()
  {
    if ( ! isInDrawMode() ) return;
    tapToolbarChild( "listview", 0 );
    waitForIdle();
    long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      if ( ! isInDrawMode() ) return;
      SystemClock.sleep( 100 );
    }
    fail( "Failed to enter MOVE mode; last title=" + getDrawingWindowTitleText() );
  }

  private boolean isInDrawMode()
  {
    final boolean[] drawing = {false};
    runOnMainChecked("read drawing mode", () -> {
      DrawingWindow window = findCurrentDrawingWindow();
      drawing[0] = window != null && (int)getPrivateField(window,"mMode") == DrawingWindow.MODE_DRAW;
    });
    return drawing[0];
  }

  private String getDrawingWindowTitleText()
  {
    // Pull the title straight off the currently-resumed DrawingWindow. This is
    // more reliable than UI scraping since the ActionBar TextView has no stable
    // resource id on AppCompat themes and the plot-name prefix varies.
    final String[] out = new String[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = findCurrentDrawingWindow();
      if ( window == null ) return;
      CharSequence title = window.getTitle();
      out[0] = ( title != null ) ? title.toString() : null;
    } );
    return out[0];
  }

  void waitForCurrentLineThName( String expectedThName )
  {
    String lastLine = null;
    long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      final String[] out = new String[2];
      mInstrumentation.runOnMainSync( () -> {
        DrawingWindow window = findCurrentDrawingWindow();
        if ( window == null ) return;
        Symbol symbol = BrushManager.getLineByIndex( window.mCurrentLine );
        if ( symbol != null ) {
          out[0] = symbol.getThName();
          out[1] = symbol.getFullThName();
        }
      } );
      lastLine = out[0];
      if ( expectedThName.equals( out[0] ) || expectedThName.equals( out[1] ) ) return;
      SystemClock.sleep( 100 );
    }
    fail( "Expected current line " + expectedThName + " but was " + lastLine
      + "; title=" + getDrawingWindowTitleText() );
  }

  void waitForToolbarConfigValue( String key, String expectedValue )
  {
    String lastValue = null;
    long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      if ( TopoDroidApp.mData != null ) {
        lastValue = TopoDroidApp.mData.getValue( key );
        if ( expectedValue.equals( lastValue ) ) return;
      }
      SystemClock.sleep( 100 );
    }
    fail( "Expected config " + key + "=" + expectedValue + " but was " + lastValue );
  }

  void onDrawing(java.util.function.Consumer<DrawingWindow> action)
  {
    runOnMainChecked("active drawing", () -> action.accept(requireCurrentDrawingWindow()));
  }

  private DrawingWindow requireCurrentDrawingWindow()
  {
    DrawingWindow window = findCurrentDrawingWindow();
    if ( window != null ) return window;
    fail( "No active DrawingWindow found; currentPackage=" + mDevice.getCurrentPackageName() );
    return null;
  }

  private DrawingWindow findCurrentDrawingWindow()
  {
    DrawingWindow window = findDrawingWindowInStage( androidx.test.runner.lifecycle.Stage.RESUMED );
    if ( window != null ) return window;
    window = findDrawingWindowInStage( androidx.test.runner.lifecycle.Stage.STARTED );
    if ( window != null ) return window;
    window = findDrawingWindowInStage( androidx.test.runner.lifecycle.Stage.PAUSED );
    if ( window != null ) return window;
    return TopoDroidApp.mDrawingWindow;
  }

  private android.app.Activity findCurrentActivity()
  {
    android.app.Activity activity = findActivityInStage( androidx.test.runner.lifecycle.Stage.RESUMED );
    if ( activity != null ) return activity;
    activity = findActivityInStage( androidx.test.runner.lifecycle.Stage.STARTED );
    if ( activity != null ) return activity;
    return findActivityInStage( androidx.test.runner.lifecycle.Stage.PAUSED );
  }

  private android.app.Activity findActivityInStage( androidx.test.runner.lifecycle.Stage stage )
  {
    java.util.Collection< android.app.Activity > activities =
      androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage( stage );
    for ( android.app.Activity activity : activities ) {
      return activity;
    }
    return null;
  }

  private DrawingWindow findDrawingWindowInStage( androidx.test.runner.lifecycle.Stage stage )
  {
    java.util.Collection< android.app.Activity > activities =
      androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
        .getActivitiesInStage( stage );
    for ( android.app.Activity activity : activities ) {
      if ( activity instanceof DrawingWindow ) return (DrawingWindow)activity;
    }
    return null;
  }

  private void runOnMainChecked( String label, MainThreadAction action )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        action.run();
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] == null ) return;
    if ( error[0] instanceof AssertionFailedError ) throw (AssertionFailedError)error[0];
    if ( error[0] instanceof AssertionError ) throw (AssertionError)error[0];
    if ( error[0] instanceof RuntimeException ) throw (RuntimeException)error[0];
    throw new AssertionFailedError( label + ": " + error[0].getMessage() );
  }

  private View requireDrawingWindowView( int viewId, String label )
  {
    DrawingWindow window = requireCurrentDrawingWindow();
    View view = window.findViewById( viewId );
    assertNotNull( "Missing " + label, view );
    return view;
  }

  private View requireCurrentActivityView( int viewId, String label )
  {
    android.app.Activity activity = findCurrentActivity();
    assertNotNull( "No active activity found; currentPackage=" + mDevice.getCurrentPackageName(), activity );
    View view = activity.findViewById( viewId );
    assertNotNull( "Missing " + label, view );
    return view;
  }

  private Object getPrivateField( Object target, String name ) throws Exception
  {
    Field field = target.getClass().getDeclaredField( name );
    field.setAccessible( true );
    return field.get( target );
  }

  private float getPrivateFloat( Object target, String name ) throws Exception
  {
    Field field = target.getClass().getDeclaredField( name );
    field.setAccessible( true );
    return field.getFloat( target );
  }

  private void setPrivateField( Object target, String name, Object value ) throws Exception
  {
    Field field = target.getClass().getDeclaredField( name );
    field.setAccessible( true );
    field.set( target, value );
  }

  private DrawingSurface requireCurrentDrawingSurface( DrawingWindow window )
  {
    try {
      DrawingSurface surface = (DrawingSurface)getPrivateField( window, "mDrawingSurface" );
      assertNotNull( "DrawingWindow surface is null", surface );
      return surface;
    } catch ( Exception e ) {
      throw new AssertionFailedError( "Unable to access DrawingWindow surface: " + e.getMessage() );
    }
  }

  private DrawingCommandManager requireCurrentDrawingManager( DrawingWindow window )
  {
    DrawingSurface surface = requireCurrentDrawingSurface( window );
    DrawingCommandManager manager = surface.getManager( window.getPlotType() );
    assertNotNull( "Drawing manager is null for plot type " + window.getPlotType(), manager );
    return manager;
  }

  void setDrawingViewTransform( float offsetX, float offsetY, float zoom )
  {
    waitForDrawingWindow();
    runOnMainChecked( "set drawing view transform", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      PointF offset = (PointF)getPrivateField( window, "mOffset" );
      offset.x = offsetX;
      offset.y = offsetY;
      setPrivateField( window, "mZoom", zoom );
      requireCurrentDrawingSurface( window ).setTransform(
        window, offsetX, offsetY, zoom, window.isLandscape() );
    } );
    waitForIdle();
  }

  float[] getDrawingViewTransform()
  {
    waitForDrawingWindow();
    final float[][] transform = new float[1][];
    runOnMainChecked( "read drawing view transform", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      PointF offset = (PointF)getPrivateField( window, "mOffset" );
      transform[0] = new float[]{ offset.x, offset.y, getPrivateFloat( window, "mZoom" ) };
    } );
    return transform[0];
  }

  private DrawingReferencePath requireFirstReferencePoint( DrawingWindow window )
  {
    DrawingCommandManager manager = requireCurrentDrawingManager( window );
    for ( Scrap scrap : manager.getScraps() ) {
      synchronized ( TDPath.mCommandsLock ) {
        for ( ICanvasCommand command : scrap.mCurrentStack ) {
          if ( command instanceof DrawingReferencePath ) return (DrawingReferencePath)command;
        }
      }
    }
    fail( "No reference point found in current drawing" );
    return null;
  }

  private PointF getReferenceHandlePoint( DrawingReferencePath reference, int handleRole )
  {
    switch ( handleRole ) {
      case ReferencePointHelper.HANDLE_SCALE_NW:
        return ReferencePointHelper.getSelectionPoint( reference, handleRole, -0.5f, -0.5f );
      case ReferencePointHelper.HANDLE_SCALE_NE:
        return ReferencePointHelper.getSelectionPoint( reference, handleRole, 0.5f, -0.5f );
      case ReferencePointHelper.HANDLE_SCALE_SE:
        return ReferencePointHelper.getSelectionPoint( reference, handleRole, 0.5f, 0.5f );
      case ReferencePointHelper.HANDLE_SCALE_SW:
        return ReferencePointHelper.getSelectionPoint( reference, handleRole, -0.5f, 0.5f );
      case ReferencePointHelper.HANDLE_ROTATE:
        return ReferencePointHelper.getSelectionPoint( reference, handleRole, 0.0f, 0.0f );
      default:
        fail( "Unsupported reference handle role " + handleRole );
        return new PointF( reference.cx, reference.cy );
    }
  }

  void tapToolbarChild( String containerResName, int childIndex )
  {
    int containerId = mTargetContext.getResources().getIdentifier( containerResName, "id", PACKAGE_NAME );
    assertTrue( "Unknown toolbar container " + containerResName, containerId != 0 );
    tapChildInContainer( containerId, childIndex, containerResName );
  }

  /** Tap a line tool by stable symbol name in the active mixed-type profile. */
  void clickRecentLineByThName( String thName )
  {
    final int[] location = { -1, -1 };
    final String[] contents = { "[]" };
    runOnMainChecked( "find toolbar line " + thName, () -> {
      ToolsetProfile profile = ToolsetRepository.activeProfile( TopoDroidApp.mData, TDInstance.sid );
      String target = Symbol.deprefix_u( thName );
      StringBuilder sb = new StringBuilder( "[" );
      for ( int viewRow = 0; viewRow < profile.mOnCanvas.size(); ++viewRow ) {
        int row = profile.mOnCanvas.get( viewRow );
        for ( int slot = 0; slot < profile.mVisibleSlots; ++slot ) {
          ToolsetProfile.Slot ref = profile.mRows[row][slot];
          if ( sb.length() > 1 ) sb.append( "," );
          sb.append( ref == null ? "null" : ToolsetProfile.typeName( ref.mType ) + ":" + ref.mFullThName );
          if ( ref == null || ref.mType != com.topodroid.types.SymbolType.LINE ) continue;
          if ( ref.mFullThName.equals( thName )
            || ( target != null && target.equals( Symbol.deprefix_u( ref.mFullThName ) ) ) ) {
            location[0] = viewRow;
            location[1] = slot;
          }
        }
      }
      contents[0] = sb.append( "]" ).toString();
    } );
    assertTrue( "Line is not present in the active toolbar profile: " + thName
      + "; current=" + contents[0], location[0] >= 0 );
    tapManualToolbarChild( location[0], location[1] );
  }

  void tapPresetButton( int preset )
  {
    tapChildInContainer( R.id.layout_tool_preset, preset - 1, "preset bar" );
  }

  void tapStyleButton( int style )
  {
    tapChildInContainer( R.id.layout_tool_style, style - 1, "style bar" );
  }

  void tapPresetSettingsButton()
  {
    tapChildInContainer( R.id.layout_tool_preset, TDSetting.getSketchPresetSlotCount(), "preset bar settings" );
  }

  void tapStyleSettingsButton()
  {
    tapChildInContainer( R.id.layout_tool_style, TDSetting.getSketchStyleSlotCount(), "style bar settings" );
  }

  void assertPreferencePageVisible( int expectedTitle )
  {
    UiObject2 title = waitForObject( By.res( PACKAGE_NAME, "title_text" ) );
    assertEquals( "Unexpected preference page title", string( expectedTitle ), title.getText() );
  }

  void pressBackToDrawingWindow()
  {
    mDevice.pressBack();
    waitForDrawingWindow();
  }

  void assertDefaultSketchToolbarVisible()
  {
    assertPresetBarVisible( "Fine", "Smooth", "Straight", "Snap" );
    assertStyleBarVisible( "Thin", "Standard", "Thick" );
    assertManualToolbarVisible( 8 );
  }

  float[] assertSketchToggleLabelsFit()
  {
    final float[] firstPresetMetrics = { -1.0f, -1.0f, -1.0f, -1.0f };
    runOnMainChecked( "sketch toggle label fit", () -> {
      int[] bars = { R.id.layout_tool_preset, R.id.layout_tool_style };
      int[] counts = { TDSetting.getSketchPresetSlotCount(), TDSetting.getSketchStyleSlotCount() };
      for ( int bar = 0; bar < bars.length; ++bar ) {
        View view = requireDrawingWindowView( bars[bar], "Sketch toggle bar" );
        assertTrue( "Sketch toggle bar is not a ViewGroup", view instanceof ViewGroup );
        ViewGroup group = (ViewGroup)view;
        for ( int index = 0; index < counts[bar]; ++index ) {
          View child = group.getChildAt( index );
          assertTrue( "Sketch toggle is not a TextView", child instanceof TextView );
          TextView label = (TextView)child;
          int availableWidth = label.getWidth() - label.getPaddingLeft() - label.getPaddingRight();
          int availableHeight = label.getHeight() - label.getPaddingTop() - label.getPaddingBottom();
          Paint paint = label.getPaint();
          FontMetrics metrics = paint.getFontMetrics();
          assertTrue( "Sketch toggle label exceeds available width: " + label.getText(),
            paint.measureText( label.getText().toString() ) <= availableWidth + 1 );
          assertTrue( "Sketch toggle label exceeds available height: " + label.getText(),
            metrics.descent - metrics.ascent <= availableHeight + 1 );
          if ( bar == 0 && index == 0 ) {
            firstPresetMetrics[0] = label.getTextSize();
            firstPresetMetrics[1] = availableWidth;
            firstPresetMetrics[2] = availableHeight;
            firstPresetMetrics[3] = group.getHeight();
          }
        }
      }
    } );
    assertTrue( "Preset text size was not measured", firstPresetMetrics[0] > 0.0f );
    return firstPresetMetrics;
  }

  void configureDrawingToolbarForTest( int rows, float size )
  {
    runOnMainChecked( "configure drawing toolbar", () -> {
      ToolsetProfile profile = ToolsetRepository.activeProfile( TopoDroidApp.mData, TDInstance.sid );
      int count = Math.max( 1, Math.min( ToolsetProfile.ROW_COUNT, rows ) );
      profile.mOnCanvas.clear();
      for ( int row = 0; row < count; ++row ) profile.mOnCanvas.add( row );
      assertTrue( "Unable to persist toolbar test profile",
        ToolsetRepository.saveProfile( TopoDroidApp.mData, profile ) );
      TDSetting.mItemButtonSize = size;
      requireCurrentDrawingWindow().resetRecentTools();
    } );
    waitForIdle();
  }

  void showLatestPointScaleToolbarForTest()
  {
    runOnMainChecked( "show point scale toolbar", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingPointPath point = findLatestOrdinaryPointPath();
      assertNotNull( "No ordinary point path found", point );
      Method method = DrawingWindow.class.getDeclaredMethod( "setScaleToolbar", DrawingPointPath.class );
      method.setAccessible( true );
      method.invoke( window, point );
    } );
    waitForIdle();
  }

  void assertScaleReferenceClearsBottomTools( boolean toolsVisible ) throws Exception
  {
    final int[] geometry = new int[4]; // surface width/height, obstruction, tools height
    long deadline = SystemClock.uptimeMillis() + UI_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      runOnMainChecked( "read scale reference obstruction", () -> {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        View tools = requireDrawingWindowView( R.id.layout_tools, "tools container" );
        geometry[0] = surface.getWidth();
        geometry[1] = surface.getHeight();
        geometry[2] = surface.getScaleReferenceBottomObstruction();
        geometry[3] = ( tools.getVisibility() == View.VISIBLE ) ? tools.getHeight() : 0;
      } );
      int expected = toolsVisible ? geometry[3] : 0;
      if ( geometry[0] > 0 && geometry[1] > 0 && geometry[2] == expected
        && ( ! toolsVisible || expected > 0 ) ) break;
      SystemClock.sleep( 100 );
    }

    int expectedObstruction = toolsVisible ? geometry[3] : 0;
    assertTrue( "Drawing surface has no measured size", geometry[0] > 0 && geometry[1] > 0 );
    assertTrue( "Expected visible tools to have a measured height", ! toolsVisible || geometry[3] > 0 );
    assertEquals( "Scale-reference obstruction does not match the visible tool height",
      expectedObstruction, geometry[2] );

    final Bitmap bitmap = Bitmap.createBitmap( geometry[0], geometry[1], Bitmap.Config.ARGB_8888 );
    final boolean[] rendered = new boolean[1];
    runOnMainChecked( "pause scale-reference render", () ->
      requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( false )
    );
    SystemClock.sleep( 250 );
    try {
      runOnMainChecked( "render scale reference", () -> {
        DrawingSurface surface = requireCurrentDrawingSurface( requireCurrentDrawingWindow() );
        int savedMode = DrawingCommandManager.getDisplayMode();
        int savedColor = BrushManager.referencePaint.getColor();
        try {
          DrawingCommandManager.setDisplayMode( DisplayMode.DISPLAY_SCALEBAR );
          BrushManager.referencePaint.setColor( 0xffff00ff );
          rendered[0] = surface.drawCanvas( new Canvas( bitmap ) );
        } finally {
          BrushManager.referencePaint.setColor( savedColor );
          DrawingCommandManager.setDisplayMode( savedMode );
        }
      } );
    } finally {
      runOnMainChecked( "resume scale-reference render", () ->
        requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( true )
      );
    }
    assertTrue( "Scale-reference render failed", rendered[0] );

    int minY = bitmap.getHeight();
    int maxY = -1;
    int pixels = 0;
    for ( int y = 0; y < bitmap.getHeight(); ++y ) {
      for ( int x = 0; x < bitmap.getWidth(); ++x ) {
        int color = bitmap.getPixel( x, y );
        int alpha = ( color >>> 24 ) & 0xff;
        int red = ( color >>> 16 ) & 0xff;
        int green = ( color >>> 8 ) & 0xff;
        int blue = color & 0xff;
        if ( alpha > 200 && red > 240 && green < 20 && blue > 240 ) {
          minY = Math.min( minY, y );
          maxY = Math.max( maxY, y );
          ++pixels;
        }
      }
    }
    bitmap.recycle();

    assertTrue( "Scale reference did not render in the probe color", pixels > 20 );
    int baseline = geometry[1] - 20 - expectedObstruction;
    int expectedArrowTop = baseline - 24 - geometry[0] / 10;
    int toolbarTop = geometry[1] - expectedObstruction;
    assertTrue( "Configured toolbars leave no room for the complete north arrow", expectedArrowTop >= 0 );
    assertTrue( "North arrow top was clipped: expected=" + expectedArrowTop + " actual=" + minY,
      Math.abs( minY - expectedArrowTop ) <= 3 );
    assertTrue( "Scale baseline was not rendered at the expected height: expected=" + baseline + " actual=" + maxY,
      Math.abs( maxY - baseline ) <= 3 );
    assertTrue( "Scale reference overlaps the tool container: maxY=" + maxY + " toolbarTop=" + toolbarTop,
      maxY < toolbarTop );
  }

  void assertStyleBarVisible( String... expectedLabels )
  {
    assertButtonBarVisible( R.id.layout_tool_style, "Style", expectedLabels );
  }

  void assertSketchToggleBarColors( int activePreset, int activeStyle )
  {
    runOnMainChecked( "Toolbar top divider", () -> {
      View divider = requireDrawingWindowView( R.id.layout_tool_top_divider, "Toolbar top divider" );
      assertTrue( "Toolbar top divider is not visible",
        divider.getVisibility() == View.VISIBLE && divider.getWidth() > 0 && divider.getHeight() > 0 );
      assertEquals( "Toolbar top divider color", toolbarColor( R.color.toolbar_grid_line ),
        getBackgroundColor( divider, "Toolbar top divider" ) );
    } );
    assertSketchToggleBarColors( R.id.layout_tool_preset, "Preset", activePreset - 1, TDSetting.getSketchPresetSlotCount() );
    assertSketchToggleBarColors( R.id.layout_tool_style, "Style", activeStyle - 1, TDSetting.getSketchStyleSlotCount() );
  }

  private void assertPresetBarVisible( String... expectedLabels )
  {
    assertButtonBarVisible( R.id.layout_tool_preset, "Preset", expectedLabels );
  }

  private void assertSketchToggleBarColors( int barId, String label, int activeIndex, int toggleCount )
  {
    runOnMainChecked( label + " toggle bar", () -> {
      View view = requireDrawingWindowView( barId, label + " bar" );
      assertTrue( label + " bar is not a ViewGroup", view instanceof ViewGroup );
      assertTrue( label + " bar is not visible",
        view.getVisibility() == View.VISIBLE && view.getWidth() > 0 && view.getHeight() > 0 );
      assertEquals( label + " bar grid background", toolbarColor( R.color.toolbar_grid_line ),
        getBackgroundColor( view, label + " bar" ) );
      ViewGroup group = (ViewGroup)view;
      assertEquals( "Unexpected " + label + " child count", toggleCount + 1, group.getChildCount() );
      assertTrue( label + " active index " + activeIndex + " is outside toggle count " + toggleCount,
        activeIndex >= 0 && activeIndex < toggleCount );
      for ( int index = 0; index < toggleCount; ++index ) {
        View child = group.getChildAt( index );
        boolean active = index == activeIndex;
        assertTrue( label + " button " + index + " is not visible",
          child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0 );
        assertTrue( label + " button " + index + " has no text", child instanceof TextView );
        assertEquals( label + " button " + index + " background",
          toolbarColor( active ? R.color.toolbar_accent : R.color.toolbar_black ),
          getGradientBackgroundColor( child, label + " button " + index ) );
        assertEquals( label + " button " + index + " text color",
          toolbarColor( active ? R.color.toolbar_active_ink : R.color.toolbar_ink ),
          ((TextView)child).getCurrentTextColor() );
      }
      assertToolbarSettingsButton( group.getChildAt( toggleCount ), label );
    } );
  }

  private int getBackgroundColor( View view, String label )
  {
    assertTrue( label + " background is not a ColorDrawable", view.getBackground() instanceof ColorDrawable );
    return ((ColorDrawable)view.getBackground()).getColor();
  }

  private int getGradientBackgroundColor( View view, String label )
  {
    assertTrue( label + " background is not a GradientDrawable", view.getBackground() instanceof GradientDrawable );
    ColorStateList colors = ((GradientDrawable)view.getBackground()).getColor();
    assertNotNull( label + " background has no fill color", colors );
    return colors.getDefaultColor();
  }

  private int toolbarColor( int resource )
  {
    return InstrumentationRegistry.getInstrumentation().getTargetContext().getResources().getColor( resource );
  }

  private void assertButtonBarVisible( int barId, String label, String... expectedLabels )
  {
    runOnMainChecked( label + " bar", () -> {
      View view = requireDrawingWindowView( barId, label + " bar" );
      assertTrue( label + " bar is not a ViewGroup", view instanceof ViewGroup );
      assertTrue( label + " bar is not visible",
        view.getVisibility() == View.VISIBLE && view.getWidth() > 0 && view.getHeight() > 0 );
      ViewGroup group = (ViewGroup)view;
      assertEquals( "Unexpected " + label + " button count", expectedLabels.length + 1, group.getChildCount() );
      for ( int index = 0; index < expectedLabels.length; ++index ) {
        View child = group.getChildAt( index );
        assertTrue( label + " button " + index + " is not visible",
          child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0 );
        assertTrue( label + " button " + index + " has no text", child instanceof TextView );
        assertEquals( label + " button " + index + " label",
          expectedLabels[index], ((TextView)child).getText().toString() );
      }
      assertToolbarSettingsButton( group.getChildAt( expectedLabels.length ), label );
    } );
  }

  private void assertToolbarSettingsButton( View child, String label )
  {
    assertTrue( label + " settings button is not visible",
      child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0 );
    assertTrue( label + " settings button does not use the toolbar arrow control", child instanceof ItemButton );
    int description = label.equals( "Preset" ) ? R.string.desc_preset_settings : R.string.desc_style_settings;
    assertEquals( label + " settings accessibility label", string( description ), child.getContentDescription() );
    assertTrue( label + " settings button does not use linear-layout parameters",
      child.getLayoutParams() instanceof LinearLayout.LayoutParams );
    LinearLayout.LayoutParams params = (LinearLayout.LayoutParams)child.getLayoutParams();
    assertEquals( label + " settings button must use the symbol-slot width", 0, params.width );
    assertEquals( label + " settings button must use the symbol-slot weight", 16.0f, params.weight, 0.0f );
    ViewGroup parent = (ViewGroup)child.getParent();
    assertEquals( label + " settings button is not locked to the right edge",
      parent.getWidth() - parent.getPaddingRight(), child.getRight() );
    View toolsView = requireDrawingWindowView( R.id.layout_tools, "tools container" );
    assertTrue( "Tools container is not a ViewGroup", toolsView instanceof ViewGroup );
    ViewGroup symbolRow = findManualToolbarRow( (ViewGroup)toolsView, 0 );
    assertNotNull( "No visible symbol toolbar row", symbolRow );
    int profileSlots = ToolsetRepository.activeProfile( TopoDroidApp.mData, TDInstance.sid ).mVisibleSlots;
    View symbolSettings = symbolRow.getChildAt( profileSlots );
    assertEquals( "Symbol toolbar editor accessibility label", "Edit toolbars", symbolSettings.getContentDescription() );
    int tolerance = Math.max( 1, Math.round( mTargetContext.getResources().getDisplayMetrics().density ) );
    assertTrue( label + " settings button width " + child.getWidth()
        + " does not match symbol settings width " + symbolSettings.getWidth(),
      Math.abs( child.getWidth() - symbolSettings.getWidth() ) <= tolerance );
  }

  private void assertManualToolbarVisible( int expectedSlots )
  {
    runOnMainChecked( "manual toolbar", () -> {
      View view = requireDrawingWindowView( R.id.layout_tools, "tools container" );
      assertTrue( "Tools container is not a ViewGroup", view instanceof ViewGroup );
      int rows = ToolsetRepository.activeProfile( TopoDroidApp.mData, TDInstance.sid ).mOnCanvas.size();
      for ( int rowIndex = 0; rowIndex < rows; ++rowIndex ) {
        ViewGroup row = findManualToolbarRow( (ViewGroup)view, rowIndex );
        assertNotNull( "Manual toolbar row " + rowIndex + " is not visible", row );
        assertTrue( "Manual toolbar row " + rowIndex + " has too few children",
          row.getChildCount() >= expectedSlots + 1 );
        for ( int slot = 0; slot < expectedSlots; ++slot ) {
          View child = row.getChildAt( slot );
          assertTrue( "Manual toolbar row " + rowIndex + " slot " + slot + " is not visible",
            child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0 );
        }
        View editor = row.getChildAt( expectedSlots );
        assertTrue( "Manual toolbar row " + rowIndex + " editor shortcut is not visible",
          editor.getVisibility() == View.VISIBLE && editor.getWidth() > 0 && editor.getHeight() > 0 );
        assertEquals( "Manual toolbar row " + rowIndex + " editor accessibility label",
          "Edit toolbars", editor.getContentDescription() );
      }
    } );
  }

  void selectReferencePointTool()
  {
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      window.pointSelected( BrushManager.getPointReferenceIndex(), true );
    } );
    waitForIdle();
  }

  void tapDrawingSurfaceNormalized( double x, double y )
  {
    UiObject2 surface = waitForObject( By.res( PACKAGE_NAME, "drawingSurface" ) );
    assertNotNull( "Missing drawing surface", surface );
    int tapX = surface.getVisibleBounds().left + (int)Math.round( surface.getVisibleBounds().width() * x );
    int tapY = surface.getVisibleBounds().top + (int)Math.round( surface.getVisibleBounds().height() * y );
    mDevice.click( tapX, tapY );
    waitForIdle();
  }

  void insertReferenceFromFile( File sourceFile, double x, double y ) throws Exception
  {
    assertNotNull( "Reference source file is null", sourceFile );
    assertTrue( "Reference source file does not exist: " + sourceFile.getAbsolutePath(), sourceFile.exists() );
    int before = countReferencePoints();
    final Throwable[] error = new Throwable[1];
    final Uri sourceUri = Uri.fromFile( sourceFile );
    final float normalizedX = (float)x;
    final float normalizedY = (float)y;
    waitForDrawingWindow();
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        int scrap = surface.scrapIndex();
        assertTrue( "Invalid current scrap index", scrap >= 0 );

        float zoom = getPrivateFloat( window, "mZoom" );
        PointF offset = (PointF)getPrivateField( window, "mOffset" );
        assertNotNull( "DrawingWindow offset is null", offset );

        float xCanvas = surface.getWidth() * normalizedX;
        float yCanvas = surface.getHeight() * normalizedY;
        setPrivateField( window, "mPendingReferenceX", xCanvas / zoom - offset.x );
        setPrivateField( window, "mPendingReferenceY", yCanvas / zoom - offset.y );
        setPrivateField( window, "mPendingReferenceScrap", scrap );
        setPrivateField( window, "mPendingReferenceReplace", null );

        Method method = DrawingWindow.class.getDeclaredMethod( "handleReferenceImageResult", Uri.class );
        method.setAccessible( true );
        method.invoke( window, sourceUri );
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      Throwable cause = error[0].getCause();
      if ( cause != null ) error[0] = cause;
      throw new AssertionFailedError( "Unable to insert reference image: " + error[0].getMessage() );
    }
    waitForReferenceCount( before + 1 );
  }

  void transformFirstReference( float scaleFactor, double rotationDelta,
                                float alpha, boolean visible, float shiftX, float shiftY )
  {
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingReferencePath reference = requireFirstReferencePoint( window );
      if ( shiftX != 0.0f || shiftY != 0.0f ) {
        reference.shiftBy( shiftX, shiftY );
      }
      if ( scaleFactor != 1.0f ) {
        reference.setSceneSize( reference.getSceneWidth() * scaleFactor,
                                reference.getSceneHeight() * scaleFactor );
      }
      if ( rotationDelta != 0.0 ) {
        reference.setOrientation( reference.mOrientation + rotationDelta );
      }
      reference.setReferenceAlpha( alpha );
      reference.setReferenceVisible( visible );
      window.notifyReferencePointChanged( reference );
    } );
    waitForIdle();
  }

  // ----------------------------------------------------------------
  // RENDER-IDENTITY SUPPORT (RenderIdentityInstrumentedTest)
  // Renders the current plot off-screen at a fixed canvas size and transform
  // and hashes the raw pixels. Hashes are compared across builds on the same
  // device to prove renderer changes are pixel-identical.

  static final int RENDER_HASH_WIDTH  = 1920; // Tab Active 3 panel size
  static final int RENDER_HASH_HEIGHT = 1200;

  /** @return { offset.x, offset.y, zoom } of the current plot view, rounded for run-to-run stability */
  float[] currentPlotViewForRenderHash()
  {
    final float[] view = new float[3];
    waitForDrawingWindow();
    runOnMainChecked( "read plot view", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      float zoom = getPrivateFloat( window, "mZoom" );
      PointF offset = (PointF)getPrivateField( window, "mOffset" );
      assertNotNull( "DrawingWindow offset is null", offset );
      view[0] = Math.round( offset.x * 100f ) / 100f;
      view[1] = Math.round( offset.y * 100f ) / 100f;
      view[2] = Math.round( zoom * 100f ) / 100f;
    } );
    return view;
  }

  /** insert a closed square area item into the current scrap, for the render-identity "areas" variant
   * @param centerX   square center X [scene]
   * @param centerY   square center Y [scene]
   * @param half      half side [scene]
   * @return the inserted area (usable with removeTestAreaForRenderHash)
   */
  DrawingAreaPath addTestAreaForRenderHash( float centerX, float centerY, float half )
  {
    int areaType = ( BrushManager.getAreaLibSize() > 1 )? 1 : 0;
    return addTestAreaForRenderHash( areaType, centerX, centerY, half );
  }

  /** insert a closed square area of a specific symbol into the current scrap
   * @param thName    area symbol th_name (e.g. "water")
   * @param centerX   square center X [scene]
   * @param centerY   square center Y [scene]
   * @param half      half side [scene]
   * @return the inserted area (usable with removeTestAreaForRenderHash)
   */
  DrawingAreaPath addTestAreaForRenderHash( String thName, float centerX, float centerY, float half )
  {
    int areaType = BrushManager.getAreaIndexByThName( thName );
    assertTrue( "area symbol not in library: " + thName, areaType >= 0 );
    return addTestAreaForRenderHash( areaType, centerX, centerY, half );
  }

  private DrawingAreaPath addTestAreaForRenderHash( int areaType, float centerX, float centerY, float half )
  {
    waitForDrawingWindow();
    final DrawingAreaPath[] created = new DrawingAreaPath[1];
    runOnMainChecked( "add test area", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      DrawingAreaPath area = new DrawingAreaPath( areaType, surface.getNextAreaIndex(), "renderhash-a",
                                                  TDSetting.mAreaBorder, surface.scrapIndex() );
      area.addPoint( centerX - half, centerY - half );
      area.addPoint( centerX + half, centerY - half );
      area.addPoint( centerX + half, centerY + half );
      area.addPoint( centerX - half, centerY + half );
      area.closePath();
      surface.addDrawingPath( area );
      created[0] = area;
    } );
    waitForIdle();
    return created[0];
  }

  /** apply a Sketch brush weight to a test area (scales its stripe/dash pattern)
   * @param area    the area
   * @param weight  brush weight (standard = 2.0)
   */
  void applyTestAreaBrushWeight( DrawingAreaPath area, float weight )
  {
    if ( area == null ) return;
    runOnMainChecked( "set test area weight", () ->
      area.setSketchBrushStyle( SketchBrushStyle.of( weight, 1.0f, 1.0f ) ) );
    waitForIdle();
  }

  /** remove an area previously inserted with addTestAreaForRenderHash
   * @param area   the area to remove
   */
  void removeTestAreaForRenderHash( DrawingAreaPath area )
  {
    if ( area == null ) return;
    waitForDrawingWindow();
    runOnMainChecked( "remove test area", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      surface.deletePath( area );
    } );
    waitForIdle();
  }

  /** render the current plot off-screen and return the SHA-256 hex digest of the raw pixels
   * @param variant       short name; the frame is also saved as render_<variant>.png in case artifacts
   * @param offsetX       canvas offset X (DrawingWindow.mOffset.x)
   * @param offsetY       canvas offset Y
   * @param zoom          canvas zoom
   * @param landscape     landscape presentation flag for setTransform
   * @param displayPoints edit-mode selection dots on/off
   * @param gridVisible   grid display bit on/off
   * @param splayMode     DrawingSplayPath display mode (SPLAY_MODE_LINE / SPLAY_MODE_POINT)
   * @note the live render loop is paused during the capture so the off-screen
   *       executeAll is the only renderer (avoids races on shared draw state)
   */
  String captureRenderHash( String variant, float offsetX, float offsetY, float zoom, boolean landscape,
                            boolean displayPoints, boolean gridVisible, int splayMode ) throws Exception
  {
    return captureRenderHash( variant, offsetX, offsetY, zoom, landscape, displayPoints, gridVisible, splayMode, false );
  }

  /** @param mipCache whether the reference-image downscale cache is active during the
   *                  capture. Hash-compared variants pass false (the cache is deliberately
   *                  not byte-identical when the image is minified); review captures pass
   *                  true to produce side-by-side material.
   */
  String captureRenderHash( String variant, float offsetX, float offsetY, float zoom, boolean landscape,
                            boolean displayPoints, boolean gridVisible, int splayMode, boolean mipCache ) throws Exception
  {
    waitForDrawingWindow();
    final Bitmap bitmap = Bitmap.createBitmap( RENDER_HASH_WIDTH, RENDER_HASH_HEIGHT, Bitmap.Config.ARGB_8888 );
    final boolean[] ok = new boolean[1];
    runOnMainChecked( "pause render loop", () ->
      requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( false )
    );
    SystemClock.sleep( 250 ); // let any in-flight frame complete (idle poll is 100ms)
    runOnMainChecked( "render " + variant, () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      int savedMode      = DrawingCommandManager.getDisplayMode();
      int savedSplayMode = DrawingSplayPath.mSplayMode;
      boolean savedMip   = DrawingReferencePath.sMipCacheEnabled;
      try {
        int mode = gridVisible ? ( savedMode | DisplayMode.DISPLAY_GRID ) : ( savedMode & ~DisplayMode.DISPLAY_GRID );
        DrawingCommandManager.setDisplayMode( mode );
        DrawingSplayPath.mSplayMode = splayMode;
        DrawingReferencePath.sMipCacheEnabled = mipCache;
        surface.setDisplayPoints( displayPoints );
        setPrivateField( window, "mZoom", zoom );
        PointF offset = (PointF)getPrivateField( window, "mOffset" );
        assertNotNull( "DrawingWindow offset is null", offset );
        offset.x = offsetX;
        offset.y = offsetY;
        surface.setTransform( window, offsetX, offsetY, zoom, landscape );
        if ( mipCache ) {
          // first draw kicks the async mip build; wait for it, then capture
          surface.drawCanvas( new Canvas( bitmap ) );
          SystemClock.sleep( 800 );
        }
        ok[0] = surface.drawCanvas( new Canvas( bitmap ) );
      } catch ( Exception e ) {
        throw new RuntimeException( e );
      } finally {
        DrawingCommandManager.setDisplayMode( savedMode );
        DrawingSplayPath.mSplayMode = savedSplayMode;
        DrawingReferencePath.sMipCacheEnabled = savedMip;
        surface.setDisplayPoints( false );
      }
    } );
    runOnMainChecked( "resume render loop", () ->
      requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( true )
    );
    assertTrue( "drawCanvas failed for variant " + variant, ok[0] );
    saveBitmap( bitmap, new File( getCaseArtifactsDir(), "render_" + variant + ".png" ) );
    java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate( bitmap.getByteCount() );
    bitmap.copyPixelsToBuffer( buffer );
    bitmap.recycle();
    java.security.MessageDigest digest = java.security.MessageDigest.getInstance( "SHA-256" );
    digest.update( buffer.array(), 0, buffer.position() );
    StringBuilder hex = new StringBuilder();
    for ( byte b : digest.digest() ) hex.append( String.format( Locale.US, "%02x", b ) );
    return hex.toString();
  }

  /** write the render-identity hash report to the case artifacts dir */
  void writeRenderHashReport( List< String > lines ) throws Exception
  {
    writeLinesReport( "render_hashes.txt", lines );
  }

  /** write the mip-cache review hashes to a separate file so the main
   *  render_hashes.txt stays byte-comparable across builds */
  void writeRenderMipReport( List< String > lines ) throws Exception
  {
    writeLinesReport( "render_hashes_mip.txt", lines );
  }

  /** write the render-perf timing report to the case artifacts dir */
  void writeRenderPerfReport( List< String > lines ) throws Exception
  {
    writeLinesReport( "render_perf.txt", lines );
  }

  private void writeLinesReport( String name, List< String > lines ) throws Exception
  {
    File file = new File( getCaseArtifactsDir(), name );
    ensureParentDir( file );
    OutputStream out = new FileOutputStream( file );
    try {
      for ( String line : lines ) out.write( ( line + "\n" ).getBytes( StandardCharsets.UTF_8 ) );
    } finally {
      out.close();
    }
  }

  /** time repeated off-screen renders of the current plot (RenderPerfInstrumentedTest)
   * @param variant       name (for error messages)
   * @param offsetX       canvas offset X
   * @param offsetY       canvas offset Y
   * @param zoom          canvas zoom
   * @param displayPoints edit-mode selection dots on/off
   * @param warmup        untimed warm-up renders
   * @param frames        timed renders
   * @return per-frame durations [ns]
   * @note the live render loop is paused during the measurement
   */
  long[] timeOffscreenRenders( String variant, float offsetX, float offsetY, float zoom,
                               boolean displayPoints, int warmup, int frames, boolean mipCache ) throws Exception
  {
    waitForDrawingWindow();
    final Bitmap bitmap = Bitmap.createBitmap( RENDER_HASH_WIDTH, RENDER_HASH_HEIGHT, Bitmap.Config.ARGB_8888 );
    final long[] ns = new long[ frames ];
    final boolean[] ok = new boolean[]{ true };
    runOnMainChecked( "pause render loop", () ->
      requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( false )
    );
    SystemClock.sleep( 250 );
    final boolean savedMip = DrawingReferencePath.sMipCacheEnabled;
    runOnMainChecked( "time renders " + variant, () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      try {
        DrawingReferencePath.sMipCacheEnabled = mipCache;
        surface.setDisplayPoints( displayPoints );
        setPrivateField( window, "mZoom", zoom );
        PointF offset = (PointF)getPrivateField( window, "mOffset" );
        offset.x = offsetX;
        offset.y = offsetY;
        surface.setTransform( window, offsetX, offsetY, zoom, false );
        Canvas canvas = new Canvas( bitmap );
        for ( int k = 0; k < warmup; ++k ) ok[0] = ok[0] && surface.drawCanvas( canvas );
        // let the async reference-image mip build finish so the timed frames
        // measure the steady-state (production) render path
        SystemClock.sleep( 800 );
        for ( int k = 0; k < 3; ++k ) ok[0] = ok[0] && surface.drawCanvas( canvas );
        for ( int k = 0; k < ns.length; ++k ) {
          long t0 = System.nanoTime();
          ok[0] = ok[0] && surface.drawCanvas( canvas );
          ns[k] = System.nanoTime() - t0;
        }
      } catch ( Exception e ) {
        throw new RuntimeException( e );
      } finally {
        DrawingReferencePath.sMipCacheEnabled = savedMip;
        surface.setDisplayPoints( false );
      }
    } );
    runOnMainChecked( "resume render loop", () ->
      requireCurrentDrawingSurface( requireCurrentDrawingWindow() ).setDrawing( true )
    );
    bitmap.recycle();
    assertTrue( "drawCanvas failed during timing " + variant, ok[0] );
    return ns;
  }

  void selectFirstOrdinaryPointTool()
  {
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      for ( int index = 0; index < BrushManager.getPointLibSize(); ++index ) {
        if ( isOrdinaryPointIndex( index ) && ! BrushManager.isPointOrientable( index ) ) {
          window.pointSelected( index, true );
          return;
        }
      }
      for ( int index = 0; index < BrushManager.getPointLibSize(); ++index ) {
        if ( ! isOrdinaryPointIndex( index ) ) continue;
        window.pointSelected( index, true );
        return;
      }
      fail( "No ordinary point symbol found" );
    } );
    waitForIdle();
  }

  void addOrdinaryPointWithActiveStyle( float x, float y )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        int pointIndex = findOrdinaryPointIndex();
        DrawingPointPath point = new DrawingPointPath( pointIndex, x, y, PointScale.SCALE_M, surface.scrapIndex() );
        Method applyStyle = DrawingWindow.class.getDeclaredMethod( "applySketchBrushStyle", DrawingPointPath.class );
        applyStyle.setAccessible( true );
        applyStyle.invoke( window, point );
        surface.addDrawingPath( point );
        window.modified();
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      throw new AssertionFailedError( "Unable to add styled ordinary point: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  void setLatestPointExactScaleForTest( float scale )
  {
    runOnMainChecked( "set exact point scale", () -> {
      DrawingPointPath point = findLatestOrdinaryPointPath();
      assertNotNull( "No ordinary point path found", point );
      assertTrue( "Exact point scale was rejected", point.setExactPointScale( scale ) );
      requireCurrentDrawingWindow().modified();
    } );
    waitForIdle();
  }

  void addStyledLabelForRoundTrip( String text, float x, float y, SketchTextStyle style )
  {
    runOnMainChecked( "add styled label", () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      DrawingLabelPath label = new DrawingLabelPath(
        text, x, y, PointScale.SCALE_M, null, surface.scrapIndex(), style );
      label.setOrientation( 23.0 );
      surface.addDrawingPath( label );
      window.modified();
    } );
    waitForIdle();
  }

  void assertLatestLabelStyle( SketchTextStyle expected )
  {
    runOnMainChecked( "assert styled label", () -> {
      DrawingLabelPath label = findLatestLabelPath();
      assertNotNull( "No label path found", label );
      assertTrue( "Label formatting changed; expected " + expected + " actual " + label.getTextStyle(),
        expected.formattingEquals( label.getTextStyle() ) );
      assertEquals( 23.0f, (float)label.mOrientation, 0.001f );
    } );
  }

  void dragPlaceOrdinaryPointWithActiveStyle( boolean orientable, double startX, double startY, float dx, float dy )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        int pointIndex = findOrdinaryPointIndex( orientable );
        window.pointSelected( pointIndex, true );

        float zoom = getPrivateFloat( window, "mZoom" );
        PointF offset = (PointF)getPrivateField( window, "mOffset" );
        assertNotNull( "DrawingWindow offset is null", offset );

        float x0 = (float)( surface.getWidth() * startX );
        float y0 = (float)( surface.getHeight() * startY );
        float x1 = x0 + dx;
        float y1 = y0 + dy;
        float xs0 = x0 / zoom - offset.x;
        float ys0 = y0 / zoom - offset.y;
        float xs1 = x1 / zoom - offset.x;
        float ys1 = y1 / zoom - offset.y;

        Method down = DrawingWindow.class.getDeclaredMethod( "onTouchDown", float.class, float.class, float.class, float.class );
        Method move = DrawingWindow.class.getDeclaredMethod( "onTouchMove", float.class, float.class, float.class, float.class, MotionEventWrap.class );
        Method up = DrawingWindow.class.getDeclaredMethod( "onTouchUp", float.class, float.class, float.class, float.class );
        down.setAccessible( true );
        move.setAccessible( true );
        up.setAccessible( true );
        down.invoke( window, x0, y0, xs0, ys0 );
        move.invoke( window, x1, y1, xs1, ys1, null );
        up.invoke( window, x1, y1, xs1, ys1 );
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      Throwable cause = error[0].getCause();
      if ( cause != null ) error[0] = cause;
      throw new AssertionFailedError( "Unable to drag-place ordinary point: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  private boolean isOrdinaryPointIndex( int index )
  {
    return ! BrushManager.isPointLabel( index ) && ! BrushManager.isPointPhoto( index )
      && ! BrushManager.isPointAudio( index ) && ! BrushManager.isPointSection( index )
      && ! BrushManager.isPointPicture( index ) && ! BrushManager.isPointReference( index )
      && ! BrushManager.pointHasTextOrValue( index );
  }

  private int findOrdinaryPointIndex()
  {
    return findOrdinaryPointIndex( false );
  }

  private int findOrdinaryPointIndex( boolean orientable )
  {
    for ( int index = 0; index < BrushManager.getPointLibSize(); ++index ) {
      if ( isOrdinaryPointIndex( index ) && BrushManager.isPointOrientable( index ) == orientable ) return index;
    }
    for ( int index = 0; index < BrushManager.getPointLibSize(); ++index ) {
      if ( isOrdinaryPointIndex( index ) ) return index;
    }
    fail( "No ordinary point symbol found" );
    return -1;
  }

  void assertLatestLineBrushWeight( float expectedWeight )
  {
    final SketchBrushStyle[] style = new SketchBrushStyle[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingLinePath line = findLatestLinePath();
      assertNotNull( "No line path found", line );
      style[0] = SketchBrushStyleCodec.fromOptions( line.getOptions() );
    } );
    assertNotNull( "Latest line does not have a sketch brush style", style[0] );
    assertEquals( expectedWeight, style[0].weightOr( 0.0f ), 0.0001f );
  }

  void assertLatestPointBrushWeight( float expectedWeight )
  {
    final SketchBrushStyle[] style = new SketchBrushStyle[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingPointPath point = findLatestOrdinaryPointPath();
      assertNotNull( "No ordinary point path found", point );
      style[0] = SketchBrushStyleCodec.fromOptions( point.getOptions() );
    } );
    assertNotNull( "Latest point does not have a sketch brush style", style[0] );
    assertEquals( expectedWeight, style[0].weightOr( 0.0f ), 0.0001f );
  }

  void assertLatestPointBrushScale( float expectedScale, float delta )
  {
    final SketchBrushStyle[] style = new SketchBrushStyle[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingPointPath point = findLatestOrdinaryPointPath();
      assertNotNull( "No ordinary point path found", point );
      style[0] = SketchBrushStyleCodec.fromOptions( point.getOptions() );
    } );
    assertNotNull( "Latest point does not have a sketch brush style", style[0] );
    assertEquals( expectedScale, style[0].pointScaleOr( 0.0f ), delta );
  }

  void assertLatestPointOrientation( float expectedOrientation, float delta )
  {
    final double[] orientation = new double[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingPointPath point = findLatestOrdinaryPointPath();
      assertNotNull( "No ordinary point path found", point );
      orientation[0] = point.mOrientation;
    } );
    assertEquals( expectedOrientation, (float)orientation[0], delta );
  }

  void setLatestPointEditScaleProgress( int progress )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingPointPath point = findLatestOrdinaryPointPath();
        assertNotNull( "No ordinary point path found", point );
        setPrivateField( window, "mHotPath", point );
        window.setPointScaleProgress( progress );
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      Throwable cause = error[0].getCause();
      if ( cause != null ) error[0] = cause;
      throw new AssertionFailedError( "Unable to set latest point scale progress: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  private DrawingLinePath findLatestLinePath()
  {
    DrawingWindow window = requireCurrentDrawingWindow();
    DrawingCommandManager manager = requireCurrentDrawingManager( window );
    DrawingLinePath latest = null;
    for ( Scrap scrap : manager.getScraps() ) {
      synchronized ( TDPath.mCommandsLock ) {
        for ( ICanvasCommand command : scrap.mCurrentStack ) {
          if ( command instanceof DrawingLinePath ) latest = (DrawingLinePath)command;
        }
      }
    }
    return latest;
  }

  private DrawingPointPath findLatestOrdinaryPointPath()
  {
    DrawingWindow window = requireCurrentDrawingWindow();
    DrawingCommandManager manager = requireCurrentDrawingManager( window );
    DrawingPointPath latest = null;
    for ( Scrap scrap : manager.getScraps() ) {
      synchronized ( TDPath.mCommandsLock ) {
        for ( ICanvasCommand command : scrap.mCurrentStack ) {
          if ( command instanceof DrawingPointPath && ! ( command instanceof DrawingReferencePath ) ) {
            DrawingPointPath point = (DrawingPointPath)command;
            if ( BrushManager.isPointLabel( point.mPointType ) || BrushManager.isPointPhoto( point.mPointType )
              || BrushManager.isPointAudio( point.mPointType ) || BrushManager.isPointSection( point.mPointType )
              || BrushManager.isPointPicture( point.mPointType ) || BrushManager.isPointReference( point.mPointType )
              || BrushManager.pointHasTextOrValue( point.mPointType ) ) {
              continue;
            }
            latest = point;
          }
        }
      }
    }
    return latest;
  }

  private DrawingLabelPath findLatestLabelPath()
  {
    DrawingWindow window = requireCurrentDrawingWindow();
    DrawingCommandManager manager = requireCurrentDrawingManager( window );
    DrawingLabelPath latest = null;
    for ( Scrap scrap : manager.getScraps() ) {
      synchronized ( TDPath.mCommandsLock ) {
        for ( ICanvasCommand command : scrap.mCurrentStack ) {
          if ( command instanceof DrawingLabelPath ) latest = (DrawingLabelPath)command;
        }
      }
    }
    return latest;
  }

  void dragFirstReferenceHandle( int handleRole, float dx, float dy )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingCommandManager manager = requireCurrentDrawingManager( window );
        DrawingReferencePath reference = requireFirstReferencePoint( window );
        PointF handlePoint = getReferenceHandlePoint( reference, handleRole );
        float zoom = getPrivateFloat( window, "mZoom" );

        SelectionSet selection = manager.getItemsAt( handlePoint.x, handlePoint.y, zoom, Drawing.FILTER_POINT, 40.0f, 
null );
        assertNotNull( "Selection set is null for reference handle drag", selection );
        assertNotNull( "Reference handle drag did not select a hot item", selection.mHotItem );
        assertEquals( "Unexpected handle role selected for reference drag", handleRole, 
selection.mHotItem.getHandleRole() );

        manager.shiftHotItem( dx, dy );
        window.notifyReferencePointChanged( reference );
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      throw new AssertionFailedError( "Unable to drag reference handle: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  ReferenceSnapshot getFirstReferenceSnapshot()
  {
    final ReferenceSnapshot[] snapshot = new ReferenceSnapshot[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingReferencePath reference = requireFirstReferencePoint( requireCurrentDrawingWindow() );
      snapshot[0] = new ReferenceSnapshot(
        reference.getSourceName(),
        reference.getSceneWidth(),
        reference.getSceneHeight(),
        reference.mOrientation,
        reference.getAlphaPercent(),
        reference.isReferenceVisible()
      );
    } );
    return snapshot[0];
  }

  void waitForVisibleReferenceFrame() throws Exception
  {
    ReferenceSnapshot metadata=getFirstReferenceSnapshot();
    assertTrue("Reference metadata must be visible, finite, and nonempty",metadata.visible && metadata.alphaPercent>0 && metadata.alphaPercent<=100 && metadata.sourceName!=null && !metadata.sourceName.isEmpty() && metadata.sceneWidth>0 && metadata.sceneHeight>0 && Double.isFinite(metadata.orientation));
    File source=getSurveyPhotoFile(TDInstance.survey,metadata.sourceName);
    assertTrue("Reference asset must belong to the current survey fixture: "+source,QaFixtureRule.owns(source) && source.isFile() && source.length()>0);
    BitmapFactory.Options imageBounds=new BitmapFactory.Options();imageBounds.inJustDecodeBounds=true;
    BitmapFactory.decodeFile(source.getAbsolutePath(),imageBounds);
    assertTrue("Reference asset must decode to valid dimensions",imageBounds.outWidth>0 && imageBounds.outHeight>0);
    runOnMainChecked("reference must intersect the visible canvas",() -> {
      DrawingWindow window=requireCurrentDrawingWindow();
      DrawingReferencePath reference=requireFirstReferencePoint(window);
      DrawingSurface surface=requireCurrentDrawingSurface(window);
      PointF offset=(PointF)getPrivateField(window,"mOffset");
      float zoom=getPrivateFloat(window,"mZoom");
      android.graphics.RectF bounds=new android.graphics.RectF(); reference.computeBounds(bounds,false);
      bounds.set((bounds.left+offset.x)*zoom,(bounds.top+offset.y)*zoom,(bounds.right+offset.x)*zoom,(bounds.bottom+offset.y)*zoom);
      assertTrue("Reference is offscreen: " + bounds,android.graphics.RectF.intersects(bounds,new android.graphics.RectF(0,0,surface.getWidth(),surface.getHeight())));
    });
    enableDemoMode();
    long deadline=SystemClock.uptimeMillis()+10000;
    int[] counts=new int[3];
    int captureFailures=0;
    File probe=new File(getCaseArtifactsDir(),"reference-readiness.png"); ensureParentDir(probe);
    while(SystemClock.uptimeMillis()<deadline) {
      if(!captureActualScreen(probe)) {
        captureFailures++; reportStep("live frame capture unavailable; count="+captureFailures);
        SystemClock.sleep(100);continue;
      }
      Bitmap frame=BitmapFactory.decodeFile(probe.getAbsolutePath());
      counts=new int[3];
      int[] row=new int[frame.getWidth()];
      int[] targets={0xffff00ff,0xff00ffff,0xffffff00};
      for(int y=0;y<frame.getHeight();y++) {
        frame.getPixels(row,0,row.length,0,y,row.length,1);
        for(int pixel:row)for(int k=0;k<3;k++)if(pixelsWithinTolerance(targets[k],pixel,30))counts[k]++;
      }
      frame.recycle();
      if(counts[0]>=80 && counts[1]>=80 && counts[2]>=80)return;
      SystemClock.sleep(100);
    }
    fail("Live reference fixture colors absent after 10 seconds: magenta/cyan/yellow="+java.util.Arrays.toString(counts)+" unavailable captures="+captureFailures);
  }

  int countReferencePoints()
  {
    final int[] count = new int[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingCommandManager manager = requireCurrentDrawingManager( window );
      int total = 0;
      if ( manager != null ) {
        for ( Scrap scrap : manager.getScraps() ) {
          synchronized ( TDPath.mCommandsLock ) {
            for ( ICanvasCommand command : scrap.mCurrentStack ) {
              if ( command instanceof DrawingReferencePath ) ++ total;
            }
          }
        }
      }
      count[0] = total;
    } );
    return count[0];
  }

  int countSketchLinePaths()
  {
    final int[] count = new int[1];
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingCommandManager manager = requireCurrentDrawingManager( window );
      int total = 0;
      if ( manager != null ) {
        for ( Scrap scrap : manager.getScraps() ) {
          synchronized ( TDPath.mCommandsLock ) {
            for ( ICanvasCommand command : scrap.mCurrentStack ) {
              if ( command instanceof DrawingLinePath && ! BrushManager.isLineSection( ((DrawingLinePath)command).mLineType ) ) {
                ++ total;
              }
            }
          }
        }
      }
      count[0] = total;
    } );
    return count[0];
  }

  void waitForReferenceCount( int expected )
  {
    long deadline = SystemClock.uptimeMillis() + FILE_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      if ( countReferencePoints() == expected ) return;
      SystemClock.sleep( 200 );
    }
    fail( "Timed out waiting for reference count " + expected + "; actual=" + countReferencePoints() );
  }

  void addStraightLineAcrossFirstReference()
  {
    mInstrumentation.runOnMainSync( () -> {
      DrawingWindow window = requireCurrentDrawingWindow();
      DrawingSurface surface = requireCurrentDrawingSurface( window );
      DrawingReferencePath reference = requireFirstReferencePoint( window );
      float halfWidth = reference.getSceneWidth() * 0.35f;

      DrawingLinePath line = new DrawingLinePath( BrushManager.getLineWallIndex(), surface.scrapIndex() );
      line.addStartPoint( reference.cx - halfWidth, reference.cy );
      line.addPoint( reference.cx, reference.cy );
      line.addPoint( reference.cx + halfWidth, reference.cy );
      line.computeUnitNormal();
      surface.addDrawingPath( line );
    } );
    waitForIdle();
  }

  void eraseAtFirstReferenceCenter( int eraseMode, float eraseSize )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        DrawingReferencePath reference = requireFirstReferencePoint( window );
        float zoom = getPrivateFloat( window, "mZoom" );

        EraseCommand command = new EraseCommand();
        surface.eraseAt( reference.cx, reference.cy, reference.cx, reference.cy, zoom, command, eraseMode, eraseSize );
        if ( command.size() > 0 ) {
          command.completeCommand();
          surface.addEraseCommand( command );
        }
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      throw new AssertionFailedError( "Unable to erase at reference center: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  void replaceTextInField( int viewId, String value )
  {
    String name=mTargetContext.getResources().getResourceEntryName(viewId);
    UiObject2 field=mDevice.wait(Until.findObject(By.res(PACKAGE_NAME,name)),5000);
    assertNotNull("Editable field missing: " + name,field);
    field.setText(value);
    assertEquals("Field did not accept text: " + name,value,field.getText());
  }

  void tapView( int viewId )
  {
    tapViewByDevice(viewId);
  }

  void tapViewByDevice( int viewId )
  {
    String resourceName = mTargetContext.getResources().getResourceEntryName( viewId );
    UiObject2 object = waitForObject( By.res( PACKAGE_NAME, resourceName ) );
    clickObject( object );
  }

  void setCheckboxChecked( int viewId, boolean checked )
  {
    String name=mTargetContext.getResources().getResourceEntryName(viewId);
    UiObject2 box=mDevice.wait(Until.findObject(By.res(PACKAGE_NAME,name)),5000);
    assertNotNull("Checkbox missing: " + name,box);
    if(box.isChecked()!=checked)box.click();
    long deadline=SystemClock.uptimeMillis()+5000;
    while(box.isChecked()!=checked && SystemClock.uptimeMillis()<deadline)SystemClock.sleep(50);
    assertEquals("Checkbox did not change: " + name,checked,box.isChecked());
  }

  void setReferenceEraseEnabled( boolean enabled )
  {
    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences( mTargetContext );
    SharedPreferences.Editor editor = prefs.edit();
    editor.putBoolean( "DISTOX_ERASE_REFERENCE", enabled );
    editor.apply();
    TDPrefHelper.update( "DISTOX_ERASE_REFERENCE", enabled );
    TDSetting.mEraseReferenceImages = enabled;
  }

  void tapText( String value )
  {
    UiObject2 control=mDevice.wait(Until.findObject(By.text(value)),5000);
    assertNotNull("Text control missing: " + value,control); control.click();
  }

  void chooseSpinnerValue( int spinnerId, String value )
  {
    try {
      chooseSpinnerValue(mDevice,PACKAGE_NAME,mTargetContext.getResources().getResourceEntryName(spinnerId),value);
    } catch ( RuntimeException | AssertionError failure ) {
      try {
        mDevice.dumpWindowHierarchy(new File(getCaseArtifactsDir(),"format-picker-failure.xml"));
        captureActualScreen(new File(getCaseArtifactsDir(),"format-picker-failure.png"));
      } catch ( Throwable diagnostics ) { failure.addSuppressed(diagnostics); }
      throw failure;
    }
  }

  /** A focused window snapshot avoids matching a cached list in another window. */
  private static android.view.accessibility.AccessibilityNodeInfo activeNode(String packageName,String id)
  {
    android.view.accessibility.AccessibilityNodeInfo root=InstrumentationRegistry.getInstrumentation().getUiAutomation().getRootInActiveWindow();
    if(root==null)return null;
    try {
      if(!android.text.TextUtils.equals(packageName,root.getPackageName()))return null;
      List<android.view.accessibility.AccessibilityNodeInfo> nodes=root.findAccessibilityNodeInfosByViewId(id);
      android.view.accessibility.AccessibilityNodeInfo found=null;
      for(android.view.accessibility.AccessibilityNodeInfo node:nodes) {
        android.graphics.Rect bounds=new android.graphics.Rect();node.getBoundsInScreen(bounds);
        if(found==null && node.isVisibleToUser() && !bounds.isEmpty())found=node;
        else node.recycle();
      }
      return found;
    } finally {root.recycle();}
  }

  static android.view.accessibility.AccessibilityNodeInfo waitForActiveNode(String packageName,String id)
  {
    long deadline=SystemClock.uptimeMillis()+5000;
    while(SystemClock.uptimeMillis()<deadline) {
      android.view.accessibility.AccessibilityNodeInfo node=activeNode(packageName,id);
      if(node!=null)return node;
      SystemClock.sleep(50);
    }
    return null;
  }

  private static android.view.accessibility.AccessibilityNodeInfo activeDocumentsNode(String resourceName)
  {
    android.view.accessibility.AccessibilityNodeInfo node=activeNode(GOOGLE_DOCUMENTS_UI_PACKAGE,GOOGLE_DOCUMENTS_UI_PACKAGE+":id/"+resourceName);
    return node!=null ? node : activeNode(DOCUMENTS_UI_PACKAGE,DOCUMENTS_UI_PACKAGE+":id/"+resourceName);
  }

  private static boolean nodeShowsText(android.view.accessibility.AccessibilityNodeInfo node,String value)
  {
    if(android.text.TextUtils.equals(value,node.getText()))return true;
    List<android.view.accessibility.AccessibilityNodeInfo> children=node.findAccessibilityNodeInfosByText(value);
    boolean matches=false;
    for(android.view.accessibility.AccessibilityNodeInfo child:children) {
      if(child.isVisibleToUser() && android.text.TextUtils.equals(value,child.getText()))matches=true;
      child.recycle();
    }
    return matches;
  }

  static void chooseSpinnerValue(UiDevice device,String packageName,String resourceName,String value)
  {
    String pickerId=packageName+":id/"+resourceName;
    String listId="android:id/select_dialog_listview";
    android.view.accessibility.AccessibilityNodeInfo picker=waitForActiveNode(packageName,pickerId);
    assertNotNull("Format picker missing",picker);
    try {
      android.graphics.Rect bounds=new android.graphics.Rect();picker.getBoundsInScreen(bounds);
      assertTrue("Format picker is disabled",picker.isEnabled());
      assertTrue("Format picker touch was not injected",device.click(bounds.centerX(),bounds.centerY()));
    } finally {picker.recycle();}
    long deadline=SystemClock.uptimeMillis()+5000;
    android.graphics.Rect previous=null,choiceBounds=null;
    while(SystemClock.uptimeMillis()<deadline) {
      android.view.accessibility.AccessibilityNodeInfo list=activeNode(packageName,listId);
      if(list!=null) {
        try {
          android.graphics.Rect listBounds=new android.graphics.Rect();list.getBoundsInScreen(listBounds);
          List<android.view.accessibility.AccessibilityNodeInfo> choices=list.findAccessibilityNodeInfosByText(value);
          android.graphics.Rect current=null;
          for(android.view.accessibility.AccessibilityNodeInfo choice:choices) {
            android.graphics.Rect bounds=new android.graphics.Rect();choice.getBoundsInScreen(bounds);
            if(android.text.TextUtils.equals(value,choice.getText()) && choice.isVisibleToUser() && choice.isEnabled() && !bounds.isEmpty() && listBounds.contains(bounds))current=new android.graphics.Rect(bounds);
            choice.recycle();
          }
          if(current!=null && current.equals(previous)){choiceBounds=current;break;}
          previous=current;
        } finally {list.recycle();}
      } else {previous=null;}
      SystemClock.sleep(50);
    }
    assertNotNull("Format choice did not become visible and stable in the active dialog: "+value,choiceBounds);
    assertTrue("Format choice touch was not injected",device.click(choiceBounds.centerX(),choiceBounds.centerY()));
    deadline=SystemClock.uptimeMillis()+5000;
    while(SystemClock.uptimeMillis()<deadline) {
      android.view.accessibility.AccessibilityNodeInfo list=activeNode(packageName,listId);
      if(list!=null)list.recycle();
      else {
        android.view.accessibility.AccessibilityNodeInfo selected=activeNode(packageName,pickerId);
        if(selected!=null) {
          try {if(nodeShowsText(selected,value))return;}finally{selected.recycle();}
        }
      }
      SystemClock.sleep(50);
    }
    fail("Active format dialog did not dismiss with selected value: "+value);
  }

  void confirmAlertOk()
  {
    UiObject2 okButton = waitForAnyObject(
      By.res( "android", "button1" ),
      By.text( string( R.string.button_ok ) )
    );
    assertNotNull( "OK button not visible in alert dialog", okButton );
    clickObject( okButton );
  }

  void openCurrentMenuAndClickText( String menuText )
  {
    tapView( R.id.handle );
    waitForObject( By.text( menuText ) );
    tapText( menuText );
  }

  void createSurveyAndOpenShots( String surveyName, String team, String startStation, String comment )
  {
    seedSurveyAndOpenShots(surveyName, team, startStation, comment);
  }

  void seedSurveyData( String surveyName, String team, String startStation, String comment )
  {
    long sid=TopoDroidApp.mData.setSurvey(surveyName,0);
    assertTrue("Could not seed survey",sid>0);
    QaFixtureRule.recordSurvey(surveyName,sid);
    // Match the production survey dialog's canonical yyyy.MM.dd representation.
    TopoDroidApp.mData.updateSurveyInfo(sid,"2026.11.03",team,0,comment,startStation,0);
    ((TopoDroidApp)mTargetContext.getApplicationContext()).setSurveyFromName(surveyName,0,false,true);
    mSeededShots=true;
  }

  void seedSurveyAndOpenShots( String surveyName, String team, String startStation, String comment )
  {
    seedSurveyData(surveyName,team,startStation,comment);
    assertNotNull("Main scenario required for seeded survey",mScenario);
    mScenario.onActivity(activity -> {activity.updateDisplay();activity.startShowWindow(surveyName);});
    waitForShotWindow();
    reportStep("seeded survey opened: "+surveyName);
  }

  File exportCurrentSurveyData(boolean csv)
  {
    File file=csv ? getCsvExportFile(TDInstance.survey) : getCompassExportFile(TDInstance.survey);
    ensureParentDir(file);
    SurveyInfo info=TopoDroidApp.mData.selectSurveyInfo(TDInstance.sid);
    try(java.io.BufferedWriter writer=new java.io.BufferedWriter(new java.io.OutputStreamWriter(new FileOutputStream(file),StandardCharsets.UTF_8))) {
      int result=csv ? TDExporter.exportSurveyAsCsv(writer,TDInstance.sid,TopoDroidApp.mData,info,TDInstance.survey)
        : TDExporter.exportSurveyAsDat(writer,TDInstance.sid,TopoDroidApp.mData,info,TDInstance.survey,"");
      assertEquals("Production survey export failed",1,result);
    }catch(IOException ex){throw new AssertionError("Production export could not be written",ex);}
    return file;
  }

  void createSurveyThroughUiAndOpenShots( String surveyName, String team, String startStation, String comment )
  {
    mSeededShots = false;
    openNewSurveyDialogFromToolbar();
    replaceTextInField( R.id.survey_name, surveyName );
    replaceTextInField( R.id.survey_team, team );
    replaceTextInField( R.id.survey_station, startStation );
    replaceTextInField( R.id.survey_decl, "0" );
    replaceTextInField( R.id.survey_comment, comment );
    tapView( R.id.surveyOpen );
    waitForShotWindow();
    QaFixtureRule.recordSurvey(surveyName,TopoDroidApp.mData.getSurveyId(surveyName));
  }

  void addManualShot( String from, String to, String distance, String bearing, String clino, boolean closeAfterSave )
  {
    if (mSeededShots) {
      DBlock inserted=((TopoDroidApp)mTargetContext.getApplicationContext()).insertManualShot(-1,from,to,
        Float.parseFloat(distance),Float.parseFloat(bearing),Float.parseFloat(clino),1,DBlock.FLAG_SURVEY,
        null,null,null,null,null);
      assertNotNull("Production manual-shot API could not seed shot",inserted);
      long id=inserted.mId;
      mInstrumentation.runOnMainSync(() -> {
        for (android.app.Activity activity : androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED))
          if (activity instanceof ShotWindow) ((ShotWindow)activity).updateDisplay();
      });
      DBlock persisted=TopoDroidApp.mData.selectShot(id,TDInstance.sid);
      assertNotNull("Seeded shot did not persist",persisted);
      assertEquals("Seeded FROM station",from,persisted.mFrom);
      assertEquals("Seeded TO station",to,persisted.mTo);
      return;
    }
    openManualShotDialogFromShotToolbar();
    replaceTextInField( R.id.shot_from, from );
    replaceTextInField( R.id.shot_to, to );
    replaceTextInField( R.id.shot_distance, distance );
    replaceTextInField( R.id.shot_bearing, bearing );
    replaceTextInField( R.id.shot_clino, clino );
    tapView( closeAfterSave ? R.id.button_ok_shot_name : R.id.button_save_shot_name );
    if ( closeAfterSave ) {
      waitForShotWindow();
    } else {
      waitForObject( By.res( PACKAGE_NAME, "shot_from" ) );
    }
  }

  void openNewPlotFromShotWindow( String plotName, String startStation )
  {
    openPlotListFromShotToolbar();
    tapView( R.id.plot_new );
    UiObject2 plotNameField = mDevice.wait( Until.findObject( By.res( PACKAGE_NAME, "edit_plot_name" ) ), UI_TIMEOUT_MS );
    if ( plotNameField == null ) {
      try {
        mDevice.dumpWindowHierarchy( new File( getCaseArtifactsDir(), "new-plot-dialog-failure.xml" ) );
        captureActualScreen( new File( getCaseArtifactsDir(), "new-plot-dialog-failure.png" ) );
      } catch ( Exception diagnostics ) { reportStep( "New-plot dialog diagnostics: " + diagnostics ); }
      fail( "New-plot dialog did not open within ten seconds" );
    }
    replaceTextInField( R.id.edit_plot_name, plotName );
    replaceTextInField( R.id.edit_plot_start, startStation );
    tapView( R.id.btn_ok );
    waitForDrawingWindow();
    reportStep("new plot ready: "+plotName);
  }

  /** Production plot-creation callback; a file-content fixture need not exercise its dialog. */
  void createPlotThroughProductionApi(String plotName,String startStation)
  {
    runOnMainChecked("seed plot through production API", () -> {
      android.app.Activity current=findCurrentActivity();
      assertTrue("Plot fixture requires the shot window",current instanceof ShotWindow);
      ((ShotWindow)current).makeNewPlot(plotName,startStation,true,0,0);
    });
    waitForDrawingWindow();
    reportStep("production plot ready: "+plotName);
  }

  File exportPngThroughProductionApi(SketchPngExportOptions options) throws Exception
  {
    File target=getPngExportFile(TDInstance.survey,options.filename);
    assertFalse("PNG fixture must use a fresh output filename: "+target,target.exists());
    runOnMainChecked("production PNG export", () -> requireCurrentDrawingWindow().doExportPng(options));
    reportStep("production PNG export submitted: "+options.filename);
    return waitForFile(target,FILE_TIMEOUT_MS);
  }

  File exportPngThroughProductionApi(String filename) throws Exception
  {
    return exportPngThroughProductionApi(new SketchPngExportOptions(true,true,false,true,true,true,true,true,1.0f,filename));
  }

  void openExistingPlanPlot( String plotName )
  {
    openPlotListFromShotToolbar();
    UiObject2 plotRow = waitForObject( By.desc( "Open Plan: " + plotName ) );
    clickObject( plotRow );
    waitForDrawingWindow();
  }

  void openPlanForMeasurement(String name) {
    openPlotForMeasurement(name,com.topodroid.types.PlotType.PLOT_PLAN);
  }

  void openPlotForMeasurement(String name,long type) {
    runOnMainChecked("open benchmark drawing", () -> {
      android.app.Activity activity = findCurrentActivity();
      assertTrue("Expected the shot list",activity instanceof ShotWindow);
      ((ShotWindow)activity).startExistingPlot(name,type,null);
    });
    waitForDrawingWindow();
  }

  void pressBackToShotWindow()
  {
    backToWindow(R.id.list,"shot");
  }

  void pressBackToMainWindow()
  {
    backToWindow(R.id.td_list,"main");
  }

  private void backToWindow(int target,String label)
  {
    for(int level=0;level<4;level++) {
      if(isFocusedActivityView(target))return;
      final android.app.Activity[] before={null};final boolean[] focused={false};
      mInstrumentation.runOnMainSync(() -> {before[0]=findCurrentActivity();focused[0]=before[0]!=null && before[0].hasWindowFocus();});
      mDevice.pressBack();
      long deadline=SystemClock.uptimeMillis()+10000;boolean changed=false;
      while(SystemClock.uptimeMillis()<deadline) {
        if(isFocusedActivityView(target))return;
        final boolean[] next={false};
        mInstrumentation.runOnMainSync(() -> {
          android.app.Activity activity=findActivityInStage(androidx.test.runner.lifecycle.Stage.RESUMED);
          next[0]=activity!=null && activity.hasWindowFocus() && (activity!=before[0] || !focused[0]);
        });
        if(next[0]){changed=true;break;}
        SystemClock.sleep(50);
      }
      assertTrue("Back navigation toward "+label+" did not change the focused activity within 10 seconds; before="+before[0],changed);
    }
    fail("More than four activity transitions while navigating to "+label);
  }

  /** Draw a curved stroke on the sketch surface. The path is a quadratic
   * bezier sampled at `samples` points; the control point sits `curveOffset`
   * (in normalized canvas units) perpendicular to the start->end chord. A
   * curved input is required to visually distinguish preset 1 (tight,
   * segment-1 rendering) from preset 2 (smoothed, segment-10 rendering); a
   * straight swipe renders identically under both presets.
   */
  void drawCurveStrokeNormalized( double startX, double startY, double endX, double endY,
                                  double curveOffset, int samples, int segmentSteps )
  {
    UiObject2 surface = waitForObject( By.res( PACKAGE_NAME, "drawingSurface" ) );
    assertNotNull( "Missing drawing surface", surface );
    int left   = surface.getVisibleBounds().left;
    int top    = surface.getVisibleBounds().top;
    int width  = surface.getVisibleBounds().width();
    int height = surface.getVisibleBounds().height();

    double midX  = 0.5 * ( startX + endX );
    double midY  = 0.5 * ( startY + endY );
    double dx    = endX - startX;
    double dy    = endY - startY;
    double len   = Math.sqrt( dx * dx + dy * dy );
    double perpX = ( len == 0 ) ? 0.0 : ( -dy / len );
    double perpY = ( len == 0 ) ? 0.0 : (  dx / len );
    double ctrlX = midX + perpX * curveOffset;
    double ctrlY = midY + perpY * curveOffset;

    int n = Math.max( 3, samples );
    Point[] path = new Point[ n ];
    for ( int i = 0; i < n; ++i ) {
      double t = (double)i / (double)( n - 1 );
      double u = 1.0 - t;
      double x = u * u * startX + 2.0 * u * t * ctrlX + t * t * endX;
      double y = u * u * startY + 2.0 * u * t * ctrlY + t * t * endY;
      path[i] = new Point(
        left + (int)Math.round( width  * x ),
        top  + (int)Math.round( height * y )
      );
    }
    int before = countSketchLinePaths();
    assertTrue("Input injection failed", mDevice.swipe( path, Math.max( 1, segmentSteps ) ));
    SystemClock.sleep( 500 );
    waitForDeviceIdle();
    long deadline = SystemClock.uptimeMillis() + 5000;
    while (countSketchLinePaths() == before && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(50);
    assertEquals("Dispatched stroke must commit exactly one line", before + 1, countSketchLinePaths());
  }

  void tapUndo() { tapToolbarChild("listview", 3); }
  void tapRedo() { tapToolbarChild("listview", 4); }

  void addUserLineCurveWithActiveStyle( double startX, double startY, double endX, double endY,
                                        double curveOffset, int samples )
  {
    final Throwable[] error = new Throwable[1];
    mInstrumentation.runOnMainSync( () -> {
      try {
        DrawingWindow window = requireCurrentDrawingWindow();
        DrawingSurface surface = requireCurrentDrawingSurface( window );
        int lineType = BrushManager.getLineIndexByThName( SymbolLibrary.USER );
        assertTrue( "Missing user line symbol", lineType >= 0 );

        float zoom = getPrivateFloat( window, "mZoom" );
        PointF offset = (PointF)getPrivateField( window, "mOffset" );
        int width = Math.max( 1, surface.getWidth() );
        int height = Math.max( 1, surface.getHeight() );

        double midX  = 0.5 * ( startX + endX );
        double midY  = 0.5 * ( startY + endY );
        double dx    = endX - startX;
        double dy    = endY - startY;
        double len   = Math.sqrt( dx * dx + dy * dy );
        double perpX = ( len == 0 ) ? 0.0 : ( -dy / len );
        double perpY = ( len == 0 ) ? 0.0 : (  dx / len );
        double ctrlX = midX + perpX * curveOffset;
        double ctrlY = midY + perpY * curveOffset;

        DrawingLinePath line = new DrawingLinePath( lineType, surface.scrapIndex() );
        line.setOptions( BrushManager.getLineDefaultOptions( lineType ) );
        line.setSketchBrushStyle( TDSetting.getSketchStyle( TDSetting.getActiveSketchStyle() ) );

        int n = Math.max( 3, samples );
        for ( int i = 0; i < n; ++i ) {
          double t = (double)i / (double)( n - 1 );
          double u = 1.0 - t;
          double xCanvas = width  * ( u * u * startX + 2.0 * u * t * ctrlX + t * t * endX );
          double yCanvas = height * ( u * u * startY + 2.0 * u * t * ctrlY + t * t * endY );
          float sceneX = (float)( xCanvas / zoom - offset.x );
          float sceneY = (float)( yCanvas / zoom - offset.y );
          if ( i == 0 ) {
            line.addStartPoint( sceneX, sceneY );
          } else {
            line.addPoint( sceneX, sceneY );
          }
        }
        line.computeUnitNormal();
        surface.addDrawingPath( line );
        window.modified();
        surface.invalidate();
      } catch ( Throwable t ) {
        error[0] = t;
      }
    } );
    if ( error[0] != null ) {
      Throwable cause = error[0].getCause();
      if ( cause != null ) error[0] = cause;
      throw new AssertionFailedError( "Unable to add styled user line: " + error[0].getMessage() );
    }
    waitForIdle();
  }

  void setCanonicalToolbarState()
  {
    enterDrawMode();
    tapPresetButton( 1 );
    tapStyleButton( 2 );
    // Resolve by th_name so the active-line highlight sits on the normal user
    // line regardless of where it lives in the manual toolbar on this install.
    clickRecentLineByThName( SymbolLibrary.USER );
  }

  File getPublicRoot()
  {
    return QaFixtureRule.root();
  }

  File getSurveyDir( String surveyName )
  {
    return new File( getPublicRoot(), surveyName );
  }

  File getSurveyOutDir( String surveyName )
  {
    return new File( getSurveyDir( surveyName ), "out" );
  }

  File getZipFile( String surveyName )
  {
    return new File( new File( getPublicRoot(), "zip" ), surveyName + ".zip" );
  }

  File getCaseArtifactsDirectory()
  {
    return getCaseArtifactsDir();
  }

  void deleteGeneratedSurveyAndArtifacts( String surveyName )
  {
    List< String > surveyNames = allSurveyNames( surveyName );
    cleanupNamedSurveysInDatabase( surveyNames );
    cleanupNamedSurveyArtifacts( surveyNames );
    resetSelectedSurveyState();
  }

  File getDownloadFile( String filename )
  {
    return new File( Environment.getExternalStoragePublicDirectory( Environment.DIRECTORY_DOWNLOADS ),
      "qa-" + Integer.toHexString(QaFixtureRule.root().getAbsolutePath().hashCode()) + "-" + filename );
  }

  File getSurveyPhotoFile( String surveyName, String sourceName )
  {
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(TopoDroidApp.mData.getSurveyId(surveyName))) {
      long asset = com.topodroid.store.AssetStore.namedAsset(project.database,sourceName,com.topodroid.store.AssetStore.REFERENCE_IMAGE);
      return new com.topodroid.store.AssetStore(project.store).file(asset);
    }
  }

  File createReferenceFixtureInDownloads( String filename, boolean jpeg ) throws Exception
  {
    File target = getDownloadFile( filename );
    assertFalse("Refusing to replace an existing reference fixture", target.exists());
    QaFixtureRule.record(target);
    ensureParentDir( target );
    Bitmap bitmap = Bitmap.createBitmap( 160, 100, Bitmap.Config.ARGB_8888 );
    for ( int y = 0; y < bitmap.getHeight(); ++y ) {
      for ( int x = 0; x < bitmap.getWidth(); ++x ) {
        int color;
        if ( y < 50 ) {
          color = ( x < 80 ) ? 0xffff00ff : 0xff00ffff;
        } else {
          color = ( x < 80 ) ? 0xffffff00 : 0xffff8800;
        }
        bitmap.setPixel( x, y, color );
      }
    }
    FileOutputStream output = new FileOutputStream( target );
    try {
      Bitmap.CompressFormat format = jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG;
      int quality = jpeg ? 95 : 100;
      assertTrue( "Failed to write reference fixture " + target.getAbsolutePath(),
        bitmap.compress( format, quality, output ) );
    } finally {
      output.close();
      bitmap.recycle();
    }
    return target;
  }

  File getCompassExportFile( String surveyName )
  {
    return new File( getSurveyOutDir( surveyName ), surveyName + ".dat" );
  }

  File getCsvExportFile( String surveyName )
  {
    return new File( getSurveyOutDir( surveyName ), surveyName + ".csv" );
  }

  void addCsvContractMetadata()
  {
    runOnMainChecked( "add CSV contract metadata", () -> {
      long sid = TDInstance.sid;
      List< DBlock > shots = TopoDroidApp.mData.selectAllShots( sid, TDStatus.NORMAL );
      assertTrue( "CSV fixture has no shots", shots.size() > 0 );
      TopoDroidApp.mData.updateShotComment( shots.get( 0 ).mId, sid, "lead, \"quoted\" note" );
      assertTrue( "Could not insert CSV station metadata",
        TopoDroidApp.mData.insertStation( sid, "1", "station, \"fixed\"", 1, "Entrance", "ENT" ) );
      assertTrue( "Could not insert CSV fixed point",
        TopoDroidApp.mData.insertFixed( sid, -1L, "1", -78.1234567, 38.7654321,
          321.25, 287.50, "gps, \"checked\"", TDStatus.NORMAL, FixedInfo.SRC_MANUAL,
          1.2, 2.3 ) >= 0 );
      TDSetting.mCsvRaw = false;
      TDSetting.mCsvSeparator = ',';
      TDSetting.mSurvexEol = "\n";
    } );
  }

  void addArchiveContractMetadata()
  {
    runOnMainChecked( "add archive contract metadata", () -> {
      long sid = TDInstance.sid;
      List< DBlock > shots = TopoDroidApp.mData.selectAllShots( sid, TDStatus.NORMAL );
      assertTrue( "Archive fixture has no shots", shots.size() > 0 );
      TopoDroidApp.mData.updateShotComment( shots.get( 0 ).mId, sid,
        "archive, \"quoted\" shot" );
      assertTrue( "Could not insert archive station metadata",
        TopoDroidApp.mData.insertStation( sid, "1", "archive station", 1,
          "Archive Entrance", "ARC" ) );
      assertTrue( "Could not insert archive fixed point",
        TopoDroidApp.mData.insertFixed( sid, -1L, "1", -78.1234567, 38.7654321,
          321.25, 287.50, "archive fixed", TDStatus.NORMAL, FixedInfo.SRC_MANUAL,
          1.2, 2.3 ) >= 0 );
    } );
  }

  SurveyArchiveSnapshot captureSurveyArchiveSnapshot()
  {
    final SurveyArchiveSnapshot[] snapshot = new SurveyArchiveSnapshot[1];
    runOnMainChecked( "capture archive semantic snapshot", () -> {
      long sid = TDInstance.sid;
      SurveyInfo info = TopoDroidApp.mData.selectSurveyInfo( sid );
      assertNotNull( "Survey metadata missing", info );
      StringBuilder canonical = new StringBuilder();
      canonical.append( "survey:" ).append( record(
        info.name, info.date, info.team, decimal( info.declination, 4 ), info.comment,
        info.initStation, info.xsections, info.datamode, info.mExtend ) ).append( '\n' );

      ArrayList< String > rows = new ArrayList<>();
      for ( DBlock shot : TopoDroidApp.mData.selectAllShots( sid, TDStatus.NORMAL ) ) {
        rows.add( record( shot.mFrom, shot.mTo, decimal( shot.mLength, 3 ),
          decimal( shot.mBearing, 2 ), decimal( shot.mClino, 2 ), decimal( shot.mRoll, 2 ),
          decimal( shot.mAcceleration, 2 ), decimal( shot.mMagnetic, 2 ), decimal( shot.mDip, 2 ),
          shot.getIntExtend(), decimal( shot.getStretch(), 2 ), shot.getFlagFully(),
          shot.getLegType(), shot.getShotType(), shot.mComment ) );
      }
      appendSortedRows( canonical, "shot", rows );

      rows.clear();
      for ( PlotInfo plot : TopoDroidApp.mData.selectAllPlots( sid ) ) {
        rows.add( record( plot.name, plot.type, plot.start, plot.view,
          decimal( plot.xoffset, 2 ), decimal( plot.yoffset, 2 ), decimal( plot.zoom, 2 ),
          decimal( plot.azimuth, 2 ), decimal( plot.clino, 2 ), plot.hide, plot.nick,
          plot.orientation, plot.maxscrap, decimal( plot.intercept, 2 ),
          decimal( plot.center.x, 2 ), decimal( plot.center.y, 2 ), decimal( plot.center.z, 2 ) ) );
      }
      appendSortedRows( canonical, "plot", rows );

      rows.clear();
      for ( StationInfo station : TopoDroidApp.mData.getStations( sid ) ) {
        rows.add( record( station.mName, station.mComment, station.getFlagCode(),
          station.mPresentation, station.mGeoCode, station.mPhotoId ) );
      }
      appendSortedRows( canonical, "station", rows );

      rows.clear();
      for ( FixedInfo fixed : TopoDroidApp.mData.selectAllFixed( sid, TDStatus.NORMAL ) ) {
        rows.add( record( fixed.name, decimal( fixed.lng, 7 ), decimal( fixed.lat, 7 ),
          decimal( fixed.h_ell, 2 ), decimal( fixed.h_geo, 2 ), fixed.comment, fixed.source,
          fixed.cs, decimal( fixed.cs_lng, 7 ), decimal( fixed.cs_lat, 7 ),
          decimal( fixed.cs_h_geo, 1 ), fixed.cs_n_dec, decimal( fixed.convergence, 4 ),
          decimal( fixed.accuracy, 1 ), decimal( fixed.accuracy_v, 1 ),
          decimal( fixed.mToUnits, 6 ), decimal( fixed.mToVUnits, 6 ) ) );
      }
      appendSortedRows( canonical, "fixed", rows );
      snapshot[0] = new SurveyArchiveSnapshot( canonical.toString() );
    } );
    return snapshot[0];
  }

  void assertSurveyArchiveSnapshotEquals( SurveyArchiveSnapshot expected )
  {
    SurveyArchiveSnapshot actual = captureSurveyArchiveSnapshot();
    assertEquals( "Survey semantics changed across ZIP export/import",
      expected.canonical, actual.canonical );
  }

  private static String decimal( double value, int places )
  {
    return String.format( Locale.US, "%." + places + "f", value );
  }

  private static String record( Object... fields )
  {
    StringBuilder row = new StringBuilder();
    for ( Object field : fields ) {
      String value = String.valueOf( field );
      row.append( value.length() ).append( ':' ).append( value ).append( '|' );
    }
    return row.toString();
  }

  private static void appendSortedRows( StringBuilder output, String kind, List< String > rows )
  {
    Collections.sort( rows );
    output.append( kind ).append( "-count:" ).append( rows.size() ).append( '\n' );
    for ( String row : rows ) output.append( kind ).append( ':' ).append( row ).append( '\n' );
  }

  void addNamedBacksightForExport( String from, String to, float distance, float bearing, float clino )
  {
    runOnMainChecked( "add named backsight", () -> {
      DBlock back = new DBlock( from, to, distance, bearing, clino, 0.0f,
                                1, BlockType.BACK_LEG, 1 );
      assertTrue( "Could not insert named backsight",
        TopoDroidApp.mData.insertDBlockShot( TDInstance.sid, back ) >= 0 );
    } );
  }

  void assertCompassNamedBacksightContract( File datFile ) throws Exception
  {
    final float[] expected = new float[3];
    runOnMainChecked( "read named backsight fixture", () -> {
      List< DBlock > shots = TopoDroidApp.mData.selectAllExportShots( TDInstance.sid, TDStatus.NORMAL );
      assertEquals( "Compass backsight fixture must contain exactly two shots", 2, shots.size() );
      DBlock forward = shots.get( 0 );
      DBlock reverse = shots.get( 1 );
      assertTrue( "Compass backsight fixture is not a named reverse pair",
        SurveyShotPairing.isNamedBacksightPair( forward.mFrom, forward.mTo,
          reverse.mFrom, reverse.mTo, reverse.isBackLeg() ) );
      AverageLeg pair = new AverageLeg( 0.0f );
      pair.set( forward.mLength, forward.mBearing, forward.mClino );
      pair.add( reverse.mLength, SurveyShotPairing.forwardBearing( reverse.mBearing ),
                SurveyShotPairing.forwardClino( reverse.mClino ) );
      expected[0] = pair.length() * TDUtil.M2FT;
      expected[1] = pair.bearing();
      expected[2] = pair.clino();
    } );
    assertTrue( "Compass export does not exist", datFile.exists() );
    String text = readFileText( datFile ).replace( "\r\n", "\n" ).replace( '\r', '\n' );
    writeTextFile( new File( getCaseArtifactsDir(), datFile.getName() ), text );
    List< String > shotRows = new ArrayList<>();
    for ( String line : text.split( "\n" ) ) {
      String trimmed = line.trim();
      if ( trimmed.matches( "[A-Za-z0-9_.-]+\\s+[A-Za-z0-9_.-]+\\s+-?\\d+(?:\\.\\d+)?(?:\\s+.*)?" ) ) {
        shotRows.add( trimmed );
      }
    }
    assertEquals( "Named foresight/backsight pair must export as one Compass leg", 1, shotRows.size() );
    String[] fields = shotRows.get( 0 ).split( "\\s+" );
    assertEquals( "1", fields[0] );
    assertEquals( "2", fields[1] );
    assertEquals( expected[0], Float.parseFloat( fields[2] ), 0.01f );
    assertEquals( expected[1], Float.parseFloat( fields[3] ), 0.1f );
    assertEquals( expected[2], Float.parseFloat( fields[4] ), 0.1f );
  }

  void assertPngScaleAndTransparencyContract( File halfTransparentFile, File fullOpaqueFile )
  {
    assertTrue( "Transparent PNG export does not exist", halfTransparentFile.exists() );
    assertTrue( "Opaque PNG export does not exist", fullOpaqueFile.exists() );
    Bitmap halfTransparent = BitmapFactory.decodeFile( halfTransparentFile.getAbsolutePath() );
    Bitmap fullOpaque = BitmapFactory.decodeFile( fullOpaqueFile.getAbsolutePath() );
    assertNotNull( "Transparent PNG could not be decoded", halfTransparent );
    assertNotNull( "Opaque PNG could not be decoded", fullOpaque );
    try {
      assertEquals( "PNG width does not track export scale",
        halfTransparent.getWidth() * 2, fullOpaque.getWidth(), 1 );
      assertEquals( "PNG height does not track export scale",
        halfTransparent.getHeight() * 2, fullOpaque.getHeight(), 1 );
      assertTrue( "Transparent PNG lost its transparent padding",
        android.graphics.Color.alpha( halfTransparent.getPixel( 0, 0 ) ) < 255 );
      assertEquals( "Opaque PNG background contains alpha",
        255, android.graphics.Color.alpha( fullOpaque.getPixel( 0, 0 ) ) );
    } finally {
      halfTransparent.recycle();
      fullOpaque.recycle();
    }
  }

  void assertCsvExportContract( File csvFile ) throws Exception
  {
    assertTrue( "CSV export does not exist", csvFile.exists() );
    String text = readFileText( csvFile );
    writeTextFile( new File( getCaseArtifactsDir(), csvFile.getName() ), text );

    assertTrue( "CSV shot comment was not escaped", text.contains( "\"lead, \"\"quoted\"\" note\"" ) );
    assertTrue( "CSV station comment was not escaped", text.contains( "\"station, \"\"fixed\"\"\"" ) );
    assertTrue( "CSV fixed comment was not escaped", text.contains( "\"gps, \"\"checked\"\"\"" ) );

    String[] lines = text.replace( "\r\n", "\n" ).replace( '\r', '\n' ).split( "\n" );
    int surveyRows = 0;
    for ( String line : lines ) {
      if ( line.length() == 0 || line.startsWith( "#" ) ) continue;
      List< String > fields = parseDelimitedLine( line, ',' );
      assertTrue( "CSV record has too few fields: " + line, fields.size() >= 3 );
      if ( fields.size() == 8 && fields.get( 0 ).contains( "@" ) ) ++surveyRows;
    }
    assertEquals( "Unexpected number of canonical CSV shot rows", 3, surveyRows );
  }

  private static List< String > parseDelimitedLine( String line, char separator )
  {
    List< String > fields = new ArrayList<>();
    StringBuilder field = new StringBuilder();
    boolean quoted = false;
    for ( int i = 0; i < line.length(); ++i ) {
      char ch = line.charAt( i );
      if ( ch == '"' ) {
        if ( quoted && i + 1 < line.length() && line.charAt( i + 1 ) == '"' ) {
          field.append( '"' );
          ++i;
        } else {
          quoted = ! quoted;
        }
      } else if ( ch == separator && ! quoted ) {
        fields.add( field.toString() );
        field.setLength( 0 );
      } else {
        field.append( ch );
      }
    }
    assertFalse( "Unterminated quoted CSV field: " + line, quoted );
    fields.add( field.toString() );
    return fields;
  }

  File getPngExportFile( String surveyName, String filename )
  {
    return new File( getSurveyOutDir( surveyName ), filename );
  }

  File waitForFile( File file, long timeoutMs )
  {
    long deadline = SystemClock.uptimeMillis() + Math.min(timeoutMs,FILE_TIMEOUT_MS);
    long previousLength=-1,previousModified=-1,stableSince=0;
    while ( SystemClock.uptimeMillis() < deadline ) {
      long length=file.length(),modified=file.lastModified();
      if(file.isFile() && length>0) {
        if(length==previousLength && modified==previousModified) {
          boolean complete=SystemClock.uptimeMillis()-stableSince>=200;
          String name=file.getName().toLowerCase(Locale.US);
          try {
            if(complete && name.endsWith(".zip"))try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(file)){complete=zip.size()>0;}
            if(complete && name.endsWith(".png"))try(java.io.RandomAccessFile png=new java.io.RandomAccessFile(file,"r")) {
              complete=length>=12;
              if(complete){png.seek(length-12);complete=png.readInt()==0 && png.readInt()==0x49454e44 && png.readInt()==0xae426082;}
            }
          } catch(IOException pendingWrite) {complete=false;}
          if(complete)return file;
        } else {stableSince=SystemClock.uptimeMillis();previousLength=length;previousModified=modified;}
      }
      SystemClock.sleep(50);
    }
    fail( "Export did not finish within its deadline: " + file.getAbsolutePath()+" bytes="+file.length() );
    return file;
  }

  void assertZipContainsSurveyCore( File zipFile ) throws Exception
  {
    assertTrue( "ZIP export does not exist: " + zipFile.getAbsolutePath(), zipFile.exists() );
    File artifactCopy = new File( getCaseArtifactsDir(), zipFile.getName() );
    copyFile( zipFile, artifactCopy );

    int manifestCount = 0;
    int surveySqlCount = 0;
    int plotTdrCount = 0;
    boolean foundSymbolBundle = false;
    Set< String > names = new HashSet<>();
    byte[] buffer = new byte[8192];
    int entryIndex = 0;
    ZipInputStream zip = new ZipInputStream( new FileInputStream( zipFile ) );
    try {
      ZipEntry entry;
      while ( (entry = zip.getNextEntry()) != null ) {
        String name = entry.getName();
        assertTrue( "Unsafe ZIP entry name: " + name, ArchiveEntryPolicy.isSafeName( name ) );
        assertTrue( "Duplicate ZIP entry: " + name, names.add( name ) );
        if ( entryIndex == 0 ) assertEquals( "Manifest must be the first ZIP entry", "manifest", name );

        int size = 0;
        int count;
        while ( (count = zip.read( buffer )) != -1 ) size += count;

        if ( name.equals( "manifest" ) ) {
          ++manifestCount;
          assertTrue( "ZIP manifest is empty", size > 0 );
        }
        if ( name.equals( "survey.sql" ) ) {
          ++surveySqlCount;
          assertTrue( "ZIP survey.sql is empty", size > 0 );
        }
        if ( name.endsWith( ".tdr" ) ) {
          ++plotTdrCount;
          assertTrue( "ZIP plot TDR is empty: " + name, size > 0 );
        }
        if ( Archiver.isEmbeddedSymbolBundle( name ) ) foundSymbolBundle = true;
        ++entryIndex;
      }
    } finally {
      zip.close();
    }

    assertEquals( "ZIP export must contain exactly one manifest", 1, manifestCount );
    assertEquals( "ZIP export must contain exactly one survey.sql", 1, surveySqlCount );
    assertTrue( "ZIP export is missing plot TDR", plotTdrCount > 0 );
    assertFalse( "ZIP export must not contain embedded symbol bundles", foundSymbolBundle );
  }

  File copyFileToDownloads( File sourceFile ) throws Exception
  {
    File targetFile = getDownloadFile( sourceFile.getName() );
    assertFalse("Refusing to replace an existing download", targetFile.exists());
    QaFixtureRule.record(targetFile);
    copyFile( sourceFile, targetFile );
    assertTrue( "Failed to copy import fixture to Downloads: " + targetFile.getAbsolutePath(), targetFile.exists() );
    // Make freshly copied imports show up in DocumentsUI immediately instead
    // of relying on the downloads provider to infer metadata lazily.
    //noinspection ResultOfMethodCallIgnored
    targetFile.setLastModified( System.currentTimeMillis() );
    scanFileForDocumentsUi( targetFile, getMimeTypeForPicker( targetFile ) );
    return targetFile;
  }

  void importArchiveThroughProductionApi(File archive,String surveyName) throws Exception
  {
    assertTrue("Production archive fixture is missing: "+archive,archive.isFile());
    reportStep("production archive import started: "+surveyName);
    QaFixtureRule.closeActivities();
    DrawingSurface.clearManagersCache();
    TopoDroidApp app=(TopoDroidApp)mTargetContext.getApplicationContext();
    int result=new Archiver().unArchive(app,archive.getAbsolutePath(),false);
    assertTrue("Production archive import failed: "+result,result>=0);
    reportStep("production archive import complete: "+surveyName);
    long sid=TopoDroidApp.mData.getSurveyId(surveyName);
    assertTrue("Imported survey missing from production database",sid>0);
    QaFixtureRule.recordSurvey(surveyName,sid);
    assertNotNull("Main scenario required for imported survey fixture",mScenario);
    mScenario.onActivity(activity -> {activity.updateDisplay();activity.startShowWindow(surveyName);});
    waitForShotWindow();
  }

  File exportCurrentArchiveThroughProductionApi() throws Exception
  {
    File archive=getZipFile(TDInstance.survey);ensureParentDir(archive);
    reportStep("production archive export started: "+TDInstance.survey);
    assertTrue("Production archive export failed",new Archiver().archiveSurvey((TopoDroidApp)mTargetContext.getApplicationContext(),Uri.fromFile(archive)));
    return waitForFile(archive,FILE_TIMEOUT_MS);
  }

  File copyArchiveForProductionImport(File source) throws Exception
  {
    File target=new File(QaFixtureRule.root(),"incoming/"+source.getName());
    assertFalse("Import copy must be new",target.exists());
    QaFixtureRule.record(target);ensureParentDir(target);copyFile(source,target);
    return target;
  }

  File copyAssetForProductionImport(String assetName,String filename) throws Exception
  {
    File target=new File(QaFixtureRule.root(),"incoming/"+filename);
    assertFalse("Import fixture must be new",target.exists());
    QaFixtureRule.record(target);ensureParentDir(target);
    try(InputStream input=mTestContext.getAssets().open(assetName);OutputStream output=new FileOutputStream(target)) {
      copyStream(input,output);
    }
    return target;
  }

  File copyAssetToDownloads( String assetName, String targetFilename ) throws Exception
  {
    File targetFile = getDownloadFile( targetFilename );
    assertFalse("Refusing to replace an existing download", targetFile.exists());
    QaFixtureRule.record(targetFile);
    ensureParentDir( targetFile );
    InputStream input = mTestContext.getAssets().open( assetName );
    try {
      OutputStream output = new FileOutputStream( targetFile );
      try {
        copyStream( input, output );
      } finally {
        output.close();
      }
    } finally {
      input.close();
    }
    assertTrue( "Failed to copy import fixture to Downloads: " + targetFile.getAbsolutePath(), targetFile.exists() );
    // Make freshly copied imports show up in DocumentsUI immediately instead
    // of relying on the downloads provider to infer metadata lazily.
    //noinspection ResultOfMethodCallIgnored
    targetFile.setLastModified( System.currentTimeMillis() );
    scanFileForDocumentsUi( targetFile, getMimeTypeForPicker( targetFile ) );
    return targetFile;
  }

  private String getMimeTypeForPicker( File file )
  {
    String name = file.getName().toLowerCase( Locale.US );
    if ( name.endsWith( ".zip" ) ) return "application/zip";
    if ( name.endsWith( ".jpg" ) || name.endsWith( ".jpeg" ) ) return "image/jpeg";
    if ( name.endsWith( ".png" ) ) return "image/png";
    return "application/octet-stream";
  }

  private void scanFileForDocumentsUi( File file, String mimeType ) throws Exception
  {
    final CountDownLatch latch = new CountDownLatch( 1 );
    MediaScannerConnection.scanFile(
      mTargetContext,
      new String[] { file.getAbsolutePath() },
      new String[] { mimeType },
      new MediaScannerConnection.OnScanCompletedListener() {
        @Override public void onScanCompleted( String path, Uri uri )
        {
          latch.countDown();
        }
      }
    );
    assertTrue( "Timed out scanning file for DocumentsUI: " + file.getAbsolutePath(),
      latch.await( 5000, TimeUnit.MILLISECONDS ) );
  }

  void captureAndAssertScreen( String assetName ) throws Exception
  {
    enableDemoMode();
    // Startup and import can queue several system toasts. Capture as soon as the last one leaves.
    long toastDeadline = SystemClock.uptimeMillis() + 30000;
    while (runShellCommand("dumpsys window Toast").contains("Window #")) {
      assertTrue("A toast still covers the screenshot", SystemClock.uptimeMillis() < toastDeadline);
      SystemClock.sleep(100);
    }
    File actualFile = new File( getCaseArtifactsDir(), assetName );
    assertTrue( "Failed to capture screenshot", takeScreenshotWithRetry( actualFile ) );
    Bitmap actual=BitmapFactory.decodeFile(actualFile.getAbsolutePath());
    Bitmap expected=mRecordMode ? null : decodeGoldenBitmap(assetName,1);
    try {
      java.util.Map<String,android.graphics.Rect> regions=screenRegions();
      if (assetName.equals("sketch_screen.png") || assetName.equals("zip_roundtrip_screen.png")) {
        regions.putAll(QaBitmapChecks.canonicalStrokeRegions());
        for (android.graphics.Rect region : QaBitmapChecks.canonicalStrokeRegions().values())
          assertTrue("Canonical stroke has no foreground ink: " + region, QaBitmapChecks.foreground(actual,region)>80);
        assertEquals("Canonical rendering fixture must retain all three committed lines",3,countSketchLinePaths());
      }
      if(mRecordMode) {
        copyFile(actualFile,getRecordedGoldenFile(assetName));
        Bundle authored=new Bundle();authored.putString("stream","QA_BASELINE|"+assetName+"|"+mCaseName+"\n");
        mInstrumentation.sendStatus(0,authored);
        return;
      }
      QaBitmapChecks.assertRegions(expected,actual,regions);
    } catch (AssertionError failure) {
      if(expected==null)throw failure;
      saveBitmap(expected,new File(getCaseArtifactsDir(),"expected-"+assetName));
      if(expected.getWidth()==actual.getWidth() && expected.getHeight()==actual.getHeight())saveBitmap(createDiffBitmap(expected,actual),new File(getCaseArtifactsDir(),"diff-"+assetName));
      throw failure;
    } finally {actual.recycle();if(expected!=null)expected.recycle();}
  }

  File captureScreen( String assetName ) throws Exception
  {
    enableDemoMode();
    File actualFile = new File( getCaseArtifactsDir(), assetName );
    assertTrue( "Failed to capture screenshot", takeScreenshotWithRetry( actualFile ) );
    return actualFile;
  }

  void assertPngFileMatchesGolden( File actualFile, String assetName ) throws Exception
  {
    assertPngFileMatchesGolden( actualFile, assetName, PNG_MAX_DIFF_RATIO );
  }

  void assertPngFileMatchesGolden( File actualFile, String assetName, double maxDiffRatio ) throws Exception
  {
    assertPngFileMatchesGolden( actualFile, assetName, maxDiffRatio, 1 );
  }

  void assertPngFileMatchesGolden( File actualFile, String assetName, double maxDiffRatio, int sampleSize ) throws Exception
  {
    File artifactCopy = new File( getCaseArtifactsDir(), assetName );
    copyFile( actualFile, artifactCopy );
    if ( mRecordMode ) {
      copyFile( actualFile, getRecordedGoldenFile( assetName ) );
      return;
    }
    compareBitmapFileToGolden( actualFile, assetName, maxDiffRatio, PNG_MAX_CHANNEL_DELTA, sampleSize );
  }

  boolean isBaselineAuthoring() {return mRecordMode;}

  void configureCanonicalExportInk()
  {
    SharedPreferences.Editor editor=PreferenceManager.getDefaultSharedPreferences(mTargetContext).edit();
    editor.putString("DISTOX_LINE_THICKNESS","1.0");
    for(int style=1;style<=3;style++) {
      editor.putString(TDSetting.sketchStyleWeightKey(style),style==1?"1.0":style==2?"2.0":"5.0");
      editor.putString(TDSetting.sketchStyleOpacityKey(style),"1.0");
      editor.putBoolean(TDSetting.sketchStyleColorEnabledKey(style),false);
    }
    assertTrue("Could not set canonical export preferences",editor.commit());
    TDSetting.loadSecondaryPreferences(new TDPrefHelper(mTargetContext));
    assertEquals("Canonical line width",1.0f,TDSetting.mLineThickness,0.0001f);
    assertEquals("Approved July 7 ink recenter",0.3f,TDSetting.inkUnit(),0.0001f);
  }

  void assertCanonicalPngGolden(File actualFile,String asset,int capture) throws Exception
  {
    Bitmap image=decodeBitmapFile(actualFile,1);
    assertNotNull("Canonical export must decode",image);
    try {
      assertEquals("Canonical export width",2530,image.getWidth());
      assertEquals("Canonical export height",1915,image.getHeight());
      // The unchanged survey geometry puts all three curves across this clear
      // vertical slice. Gray grid and station labels cannot supply white ink.
      int[][] bands={{804,996},{1034,1244},{1398,1589}};
      int[] expected={3,6,15}; // 10 export pixels/scene unit * 0.3 ink * weights 1/2/5.
      for(int stroke=0;stroke<3;stroke++) {
        int white=0;
        for(int y=bands[stroke][0];y<bands[stroke][1];y++) {
          int pixel=image.getPixel(700,y);
          if(((pixel>>>24)&255)>220 && ((pixel>>>16)&255)>220 && ((pixel>>>8)&255)>220 && (pixel&255)>220)white++;
        }
        assertTrue("Canonical PNG stroke "+stroke+" has wrong/missing ink width: actual="+white+" expected="+expected[stroke],Math.abs(white-expected[stroke])<=1);
      }
      stageStablePngBitmap(image,asset,capture);
      if(!mRecordMode) {
        Bitmap approved=decodeGoldenBitmap(asset,1);
        try{QaBitmapChecks.assertRegions(approved,image,QaBitmapChecks.canonicalPngStrokeRegions());}
        finally{approved.recycle();}
      }
    } finally {image.recycle();}
    if(!mRecordMode)compareBitmapFileToGolden(actualFile,asset,PNG_MAX_DIFF_RATIO,PNG_MAX_CHANNEL_DELTA,1);
  }

  private void stageStablePngBitmap(Bitmap image,String asset,int capture) throws Exception
  {
    if(!mRecordMode)return;
    assertTrue("Authoring capture must be one of three actual exports",capture>=1 && capture<=3);
    File stable=new File(getCaseArtifactsDir(),asset+".stable-"+capture+".png");
    saveBitmap(image,stable);
    if(capture>1) {
      Bitmap first=BitmapFactory.decodeFile(new File(getCaseArtifactsDir(),asset+".stable-1.png").getAbsolutePath());
      try{assertTrue("Three independent full PNG exports must have identical sampled pixels",first!=null && first.sameAs(image));}
      finally{if(first!=null)first.recycle();}
    }
    if(capture==3) {
      copyFile(stable,getRecordedGoldenFile(asset));
      Bundle authored=new Bundle();authored.putString("stream","QA_BASELINE|"+asset+"|"+mCaseName+"\n");
      mInstrumentation.sendStatus(0,authored);
    }
  }

  /** Exercise the complete large export, but store its lossless sampled comparison image. */
  void assertCompleteSampledPngGolden(File actualFile,String asset,double ratio,int sample,int capture) throws Exception
  {
    Bitmap image=decodeBitmapFile(actualFile,sample);
    assertNotNull("Complete export must decode",image);
    try {
      // Grid/background ink alone cannot qualify a truncated drawing as a baseline.
      int[] row=new int[image.getWidth()];
      for(int band=0;band<3;band++) {
        long bright=0;
        for(int y=band*image.getHeight()/3;y<(band+1)*image.getHeight()/3;y++) {
          image.getPixels(row,0,row.length,0,y,row.length,1);
          for(int color:row)if(((color>>>16)&255)>180 && ((color>>>8)&255)>180 && (color&255)>180 && ((color>>>24)&255)>180)bright++;
        }
        assertTrue("Export must contain drawing strokes in vertical third "+band+"; bright pixels="+bright,bright>100);
      }
      stageStablePngBitmap(image,asset,capture);
    } finally {image.recycle();}
    if(!mRecordMode)compareBitmapFileToGolden(actualFile,asset,ratio,PNG_MAX_CHANNEL_DELTA,sample,1);
  }

  void assertBitmapContainsColor( File actualFile, int expectedColor, int tolerance, int minCount )
  {
    Bitmap bitmap = BitmapFactory.decodeFile( actualFile.getAbsolutePath() );
    assertNotNull( "Unable to decode bitmap " + actualFile.getAbsolutePath(), bitmap );
    int matches = 0;
    int er = ( expectedColor >> 16 ) & 0xff;
    int eg = ( expectedColor >> 8 ) & 0xff;
    int eb = expectedColor & 0xff;
    try {
      for ( int y = 0; y < bitmap.getHeight(); ++y ) {
        for ( int x = 0; x < bitmap.getWidth(); ++x ) {
          int pixel = bitmap.getPixel( x, y );
          int pr = ( pixel >> 16 ) & 0xff;
          int pg = ( pixel >> 8 ) & 0xff;
          int pb = pixel & 0xff;
          if ( Math.abs( pr - er ) <= tolerance
            && Math.abs( pg - eg ) <= tolerance
            && Math.abs( pb - eb ) <= tolerance ) {
            ++ matches;
            if ( matches >= minCount ) return;
          }
        }
      }
    } finally {
      bitmap.recycle();
    }
    fail( "Bitmap " + actualFile.getAbsolutePath() + " does not contain color 0x"
      + Integer.toHexString( expectedColor ) + " at least " + minCount + " times; found " + matches );
  }

  void assertBitmapDoesNotContainColor( File actualFile, int expectedColor, int tolerance, int maxCount )
  {
    Bitmap bitmap = BitmapFactory.decodeFile( actualFile.getAbsolutePath() );
    assertNotNull( "Unable to decode bitmap " + actualFile.getAbsolutePath(), bitmap );
    int matches = 0;
    int er = ( expectedColor >> 16 ) & 0xff;
    int eg = ( expectedColor >> 8 ) & 0xff;
    int eb = expectedColor & 0xff;
    try {
      for ( int y = 0; y < bitmap.getHeight(); ++y ) {
        for ( int x = 0; x < bitmap.getWidth(); ++x ) {
          int pixel = bitmap.getPixel( x, y );
          int pr = ( pixel >> 16 ) & 0xff;
          int pg = ( pixel >> 8 ) & 0xff;
          int pb = pixel & 0xff;
          if ( Math.abs( pr - er ) <= tolerance
            && Math.abs( pg - eg ) <= tolerance
            && Math.abs( pb - eb ) <= tolerance ) {
            ++ matches;
            if ( matches > maxCount ) {
              fail( "Bitmap " + actualFile.getAbsolutePath() + " unexpectedly contains color 0x"
                + Integer.toHexString( expectedColor ) + " more than " + maxCount + " times" );
            }
          }
        }
      }
    } finally {
      bitmap.recycle();
    }
  }

  void assertTextFileMatchesGolden( File actualFile, String assetName, TextNormalizer normalizer ) throws Exception
  {
    String actualText = readFileText( actualFile );
    String normalizedActual = ( normalizer == null ) ? actualText : normalizer.normalize( actualText );
    writeTextFile( new File( getCaseArtifactsDir(), assetName ), normalizedActual );

    if ( mRecordMode ) {
      writeTextFile( getRecordedGoldenFile( assetName ), normalizedActual );
      return;
    }

    String expectedText = readAssetText( assetName );
    assertEquals( "Text export differs from golden fixture " + assetName, expectedText, normalizedActual );
  }

  void pickDocumentByFileName( String fileName ) throws Exception
  {
    long started=SystemClock.uptimeMillis(),deadline=started+10000;
    String phase="initial document navigation";
    boolean rootsOpened=false,downloadsOpened=false,drawerDismissRequested=false,searchOpened=false,queryEntered=false,picked=false,confirmed=false;
    android.graphics.Rect previousDownloads=null;
    android.graphics.Rect previousFile=null;
    while(true) {
      // A click can synchronously close DocumentsUI before it returns. Observe
      // that result before checking whether another waiting iteration is allowed.
      // Otherwise a successful final action at the deadline is reported as a
      // timeout without ever inspecting its result. No extra wait is granted.
      if(picked && !areDocumentsUiVisible()) {
        reportStep("document picker closed: "+fileName+" elapsedMs="+(SystemClock.uptimeMillis()-started));
        return;
      }
      if(SystemClock.uptimeMillis()>=deadline)break;
      if(picked) {
        UiObject2 open=mDevice.findObject(By.res(java.util.regex.Pattern.compile("(?:com\\.google\\.android\\.documentsui|com\\.android\\.documentsui):id/action_menu_(?:select|open)")));
        if(open==null)open=mDevice.findObject(By.text(java.util.regex.Pattern.compile("(?i)(?:SELECT|OPEN)")));
        if(open!=null && !confirmed){
          UiObject2 selected=mDevice.findObject(By.text(fileName));
          while(selected!=null && !selected.isSelected())selected=selected.getParent();
          assertNotNull("Document confirmation requires the requested filename to be selected: "+fileName,selected);
          assertTrue("Document confirmation is disabled",open.isEnabled());
          open.click();confirmed=true;
          deadline=SystemClock.uptimeMillis()+10000;phase="document picker dismissal";
          reportStep("document selection confirmed: "+fileName);continue;
        }
        SystemClock.sleep(50);continue;
      }
      if(!areDocumentsUiVisible()) {SystemClock.sleep(50);continue;}
      android.view.accessibility.AccessibilityNodeInfo rootsList=activeDocumentsNode("roots_list");
      if(rootsList!=null) {
        // DocumentsUI exposes files behind its open drawer as visible nodes.
        // Resolve Downloads within the drawer, then observe its dismissal
        // before considering any filename coordinates behind it.
        try {
          android.graphics.Rect drawer=new android.graphics.Rect();rootsList.getBoundsInScreen(drawer);
          if(!downloadsOpened) {
            List<android.view.accessibility.AccessibilityNodeInfo> entries=rootsList.findAccessibilityNodeInfosByText("Download");
            android.graphics.Rect downloads=null;
            for(android.view.accessibility.AccessibilityNodeInfo entry:entries) {
              android.graphics.Rect bounds=new android.graphics.Rect();entry.getBoundsInScreen(bounds);
              if(entry.isVisibleToUser() && entry.isEnabled() && (android.text.TextUtils.equals("Downloads",entry.getText()) || android.text.TextUtils.equals("Download",entry.getText())) && !bounds.isEmpty() && drawer.contains(bounds))downloads=new android.graphics.Rect(bounds);
              entry.recycle();
            }
            assertNotNull("Downloads root missing from active document drawer",downloads);
            if(downloads.equals(previousDownloads)) {
              assertTrue("Downloads root touch was not injected",mDevice.click(downloads.centerX(),downloads.centerY()));
              downloadsOpened=true;rootsOpened=true;
              deadline=SystemClock.uptimeMillis()+10000;phase="Downloads navigation";
              reportStep("Downloads root selected");
            } else {previousDownloads=downloads;}
          } else if(!drawerDismissRequested) {
            // Selecting the already-active root can leave the drawer open.
            // This outside tap is above the file grid, so a stale drawer
            // snapshot cannot accidentally open another archive.
            int x=drawer.right+Math.min(100,(mDevice.getDisplayWidth()-drawer.right)/2);
            int y=Math.max(1,drawer.top+10);
            assertTrue("No safe outside-drawer point",x>drawer.right && x<mDevice.getDisplayWidth() && y<mDevice.getDisplayHeight() && !drawer.contains(x,y));
            assertTrue("Drawer dismissal touch was not injected",mDevice.click(x,y));
            drawerDismissRequested=true;
            deadline=SystemClock.uptimeMillis()+10000;phase="roots drawer dismissal";
            reportStep("outside drawer tap: "+x+","+y+" drawer="+drawer);
          }
        } finally {rootsList.recycle();}
        SystemClock.sleep(50);continue;
      }
      // Search input/history can contain the exact filename too. Only a title
      // inside the active directory's real file listing is a selectable file.
      android.view.accessibility.AccessibilityNodeInfo directory=activeDocumentsNode("dir_list");
      android.graphics.Rect fileBounds=null;
      if(directory!=null) {
        try {
          android.graphics.Rect directoryBounds=new android.graphics.Rect();directory.getBoundsInScreen(directoryBounds);
          List<android.view.accessibility.AccessibilityNodeInfo> titles=directory.findAccessibilityNodeInfosByViewId("android:id/title");
          for(android.view.accessibility.AccessibilityNodeInfo title:titles) {
            android.graphics.Rect bounds=new android.graphics.Rect();title.getBoundsInScreen(bounds);
            if(android.text.TextUtils.equals(fileName,title.getText()) && title.isVisibleToUser() && title.isEnabled() && !bounds.isEmpty() && directoryBounds.contains(bounds))fileBounds=new android.graphics.Rect(bounds);
            title.recycle();
          }
        } finally {directory.recycle();}
      }
      if(fileBounds!=null) {
        if(!fileBounds.equals(previousFile)) {previousFile=fileBounds;SystemClock.sleep(50);continue;}
        assertTrue("Archive file touch was not injected",mDevice.click(fileBounds.centerX(),fileBounds.centerY()));picked=true;
        deadline=SystemClock.uptimeMillis()+5000;phase="file selection and confirmation control";
        reportStep("document filename selected: "+fileName);continue;
      }
      previousFile=null;
      UiObject2 roots=mDevice.findObject(By.descContains("Show roots"));
      if(roots==null)roots=mDevice.findObject(By.descContains("Open roots"));
      if(!rootsOpened && roots!=null) {roots.click();rootsOpened=true;deadline=SystemClock.uptimeMillis()+10000;phase="roots drawer navigation";continue;}
      if(downloadsOpened && directory==null && !searchOpened) {SystemClock.sleep(50);continue;}
      UiObject2 query=mDevice.findObject(By.res(java.util.regex.Pattern.compile("(?:android|com\\.google\\.android\\.documentsui|com\\.android\\.documentsui):id/search_src_text")));
      if(query!=null && !queryEntered) {query.setText(fileName);assertEquals("Document search did not accept the exact filename",fileName,query.getText());mDevice.pressEnter();queryEntered=true;deadline=SystemClock.uptimeMillis()+10000;phase="document search results navigation";continue;}
      UiObject2 search=mDevice.findObject(By.descContains("Search"));
      if(search!=null && !searchOpened) {search.click();searchOpened=true;deadline=SystemClock.uptimeMillis()+10000;phase="document search navigation";continue;}
      SystemClock.sleep(50);
    }
    captureDocumentPickerFailure(fileName);
    fail("Document picker timed out during "+phase+": "+fileName+"; picked="+picked+" confirmed="+confirmed+" elapsedMs="+(SystemClock.uptimeMillis()-started));
  }

  void waitForIdle()
  {
    // Drain already queued UI work; each caller verifies its own observable result.
    mInstrumentation.runOnMainSync(() -> {});
  }

  private boolean waitForDocumentsUiToClose(long timeoutMs)
  {
    long deadline=SystemClock.uptimeMillis()+timeoutMs;
    while(SystemClock.uptimeMillis()<deadline) {
      if(!areDocumentsUiVisible())return true;
      SystemClock.sleep(50);
    }
    return false;
  }

  private void captureDocumentPickerFailure(String fileName)
  {
    try {
      File directory=getCaseArtifactsDir();ensureDir(directory);
      mDevice.dumpWindowHierarchy(new File(directory,"document-picker-failure.xml"));
      captureActualScreen(new File(directory,"document-picker-failure.png"));
    } catch(Exception ex) {reportStep("Picker diagnostics failed for "+fileName+": "+ex);}
  }

  private void waitForDeviceIdle()
  {
    mDevice.waitForIdle( SKETCH_ACTION_IDLE_MS );
  }

  private void waitForDisplayedView( int viewId )
  {
    String name=mTargetContext.getResources().getResourceEntryName(viewId);
    long timeout=(viewId==R.id.list || viewId==R.id.td_list || viewId==R.id.drawingSurface || viewId==R.id.survey_team)?10000:5000;
    UiObject2 object=mDevice.wait(Until.findObject(By.res(PACKAGE_NAME,name)),timeout);
    if(object!=null && !object.getVisibleBounds().isEmpty()) return;
    try {mDevice.dumpWindowHierarchy(new File(getCaseArtifactsDir(),"missing-"+name+".xml"));}catch(Exception ignored){}
    fail("View not visible within " + timeout + "ms: " + name);
  }

  private boolean isViewDisplayed( int viewId )
  {
    UiObject2 view=mDevice.findObject(By.res(PACKAGE_NAME,mTargetContext.getResources().getResourceEntryName(viewId)));
    return view!=null && !view.getVisibleBounds().isEmpty();
  }

  private boolean isViewPresent( int viewId )
  {
    try {
      onView( withId( viewId ) ).check( ( View view, NoMatchingViewException error ) -> {
        if ( error != null ) throw error;
        assertNotNull( view );
      } );
      return true;
    } catch ( NoMatchingViewException | AssertionFailedError e ) {
      return false;
    }
  }

  private boolean isObjectPresent( BySelector selector, long timeoutMs )
  {
    return mDevice.wait( Until.findObject( selector ), timeoutMs ) != null;
  }

  private boolean tapViewIfPresent( int viewId )
  {
    try {
      tapViewCenter( viewId, "optional view " + viewId );
      return true;
    } catch ( NoMatchingViewException | NoActivityResumedException | AssertionFailedError | PerformException e ) {
      return false;
    }
  }

  private boolean dismissStartupDialogsIfPresent()
  {
    UiObject2 dialogButton = mDevice.findObject( By.res( PACKAGE_NAME, "btn_skip" ) );
    if ( dialogButton == null ) dialogButton = mDevice.findObject( By.res( PACKAGE_NAME, "btn_ok" ) );
    if ( dialogButton == null ) dialogButton = mDevice.findObject( By.res( PACKAGE_NAME, "btn_next" ) );
    if ( dialogButton != null ) {
      clickObject( dialogButton );
      return true;
    }
    return false;
  }

  private void tapViewCenter( int viewId, String label )
  {
    final int[] center = new int[2];
    onView( withId( viewId ) ).check( ( View view, NoMatchingViewException error ) -> {
      if ( error != null ) throw error;
      assertNotNull( "Missing " + label, view );
      assertTrue( label + " is not visible",
        view.getVisibility() == View.VISIBLE && view.getWidth() > 0 && view.getHeight() > 0 );
      int[] location = new int[2];
      view.getLocationOnScreen( location );
      center[0] = location[0] + view.getWidth() / 2;
      center[1] = location[1] + view.getHeight() / 2;
    } );
    assertTrue( "Failed to tap " + label, mDevice.click( center[0], center[1] ) );
    waitForIdle();
  }

  private void tapChildInContainer( int containerId, int childIndex, String containerName )
  {
    int[] center={-1,-1}; int[] previous={-2,-2}; boolean[] ready={false}; boolean stable=false;
    String[] state={"not observed"};
    long deadline=SystemClock.uptimeMillis()+5000;
    while(SystemClock.uptimeMillis()<deadline) {
      ready[0]=false;
      runOnMainChecked(containerName,() -> {
        View view=requireCurrentActivityView(containerId,"container "+containerName);
        if(!(view instanceof ViewGroup))return;
        ViewGroup group=(ViewGroup)view;
        if(childIndex<0 || childIndex>=group.getChildCount())return;
        View child=group.getChildAt(childIndex);
        state[0]="activity="+findCurrentActivity()+" child="+child+" shown="+(child!=null && child.isShown())+" focus="+(child!=null && child.hasWindowFocus())+" layout="+view.getRootView().isLayoutRequested();
        if(child==null || !child.isShown() || !child.hasWindowFocus() || child.getWidth()<=0 || child.getHeight()<=0 || child.getRootView().isLayoutRequested())return;
        int[] position=new int[2];child.getLocationOnScreen(position);
        center[0]=position[0]+child.getWidth()/2;center[1]=position[1]+child.getHeight()/2;ready[0]=true;
      });
      if(ready[0] && center[0]==previous[0] && center[1]==previous[1]){stable=true;break;}
      previous[0]=ready[0]?center[0]:-2;previous[1]=ready[0]?center[1]:-2;
      SystemClock.sleep(50);
    }
    if(!stable)try{captureActualScreen(new File(getCaseArtifactsDir(),"toolbar-readiness-failure.png"));}catch(Exception ex){reportStep("Toolbar screenshot: "+ex);}
    assertTrue("Toolbar control was not focused and stable within five seconds: "+containerName+" child="+childIndex+" "+state[0],stable);
    assertTrue("Failed to inject toolbar tap",mDevice.click(center[0],center[1]));
    waitForDeviceIdle();
  }

  private void tapManualToolbarChild( int rowIndex, int childIndex )
  {
    final int[] center = new int[2];
    runOnMainChecked( "manual toolbar row " + rowIndex, () -> {
      View view = requireCurrentActivityView( R.id.layout_tools, "tools container" );
      assertTrue( "Tools container is not a ViewGroup", view instanceof ViewGroup );
      ViewGroup row = findManualToolbarRow( (ViewGroup)view, rowIndex );
      assertNotNull( "Manual toolbar row " + rowIndex + " is not visible", row );
      assertTrue( "Manual toolbar row " + rowIndex + " does not have child index " + childIndex,
        childIndex >= 0 && childIndex < row.getChildCount() );
      View child = row.getChildAt( childIndex );
      assertTrue( "Manual toolbar child " + childIndex + " is not visible",
        child.getVisibility() == View.VISIBLE && child.getWidth() > 0 && child.getHeight() > 0 );
      int[] location = new int[2];
      child.getLocationOnScreen( location );
      center[0] = location[0] + child.getWidth() / 2;
      center[1] = location[1] + child.getHeight() / 2;
    } );
    assertTrue( "Failed to inject tap into manual toolbar row " + rowIndex + " child " + childIndex,
      mDevice.click( center[0], center[1] ) );
    waitForDeviceIdle();
  }

  private ViewGroup findManualToolbarRow( ViewGroup tools, int rowIndex )
  {
    int found = 0;
    for ( int index = 0; index < tools.getChildCount(); ++index ) {
      View child = tools.getChildAt( index );
      if ( ! ( child instanceof ViewGroup ) ) continue;
      if ( child.getId() != View.NO_ID ) continue;
      if ( child.getVisibility() != View.VISIBLE || child.getWidth() <= 0 || child.getHeight() <= 0 ) continue;
      ViewGroup row = (ViewGroup)child;
      int profileSlots = ToolsetRepository.activeProfile( TopoDroidApp.mData, TDInstance.sid ).mVisibleSlots;
      if ( row.getChildCount() < profileSlots + 1 ) continue;
      if ( found == rowIndex ) return row;
      ++found;
    }
    return null;
  }

  private void compareBitmapFileToGolden( File actualFile, String assetName, double maxDiffRatio, int maxChannelDelta ) throws Exception
  {
    compareBitmapFileToGolden( actualFile, assetName, maxDiffRatio, maxChannelDelta, 1 );
  }

  private void compareBitmapFileToGolden( File actualFile, String assetName,
    double maxDiffRatio, int maxChannelDelta, int sampleSize ) throws Exception
  {
    compareBitmapFileToGolden(actualFile,assetName,maxDiffRatio,maxChannelDelta,sampleSize,sampleSize);
  }

  private void compareBitmapFileToGolden(File actualFile,String assetName,double maxDiffRatio,int maxChannelDelta,int sampleSize,int expectedSampleSize) throws Exception
  {
    int effectiveSampleSize = Math.max( 1, sampleSize );
    Bitmap actual = decodeBitmapFile( actualFile, effectiveSampleSize );
    assertNotNull( "Unable to decode bitmap " + actualFile.getAbsolutePath(), actual );
    Bitmap expected=null;
    try {
    expected = decodeGoldenBitmap( assetName, Math.max(1,expectedSampleSize) );
    assertNotNull( "Unable to decode golden bitmap " + assetName, expected );

    boolean sameSize = expected.getWidth() == actual.getWidth() && expected.getHeight() == actual.getHeight();
    double diffRatio = sameSize ? bitmapDifferenceRatio( expected, actual, maxChannelDelta ) : 1.0;
    if ( sameSize && diffRatio <= maxDiffRatio ) {
      return;
    }

    File expectedCopy = new File( getCaseArtifactsDir(), "expected-" + assetName );
    File diffCopy = new File( getCaseArtifactsDir(), "diff-" + assetName );
    saveBitmap( expected, expectedCopy );
    if ( sameSize ) {
      Bitmap difference=createDiffBitmap(expected,actual);
      try{saveBitmap(difference,diffCopy);}finally{difference.recycle();}
    }
    fail(
      "Bitmap golden mismatch for " + assetName
        + " expected=" + expectedCopy.getAbsolutePath()
        + " actual=" + actualFile.getAbsolutePath()
        + (sameSize ? " diff=" + diffCopy.getAbsolutePath() + " diffRatio=" + diffRatio : " (size mismatch)")
        + (effectiveSampleSize > 1 ? " sampleSize=" + effectiveSampleSize : "")
    );
    } finally {actual.recycle();if(expected!=null)expected.recycle();}
  }

  private Bitmap decodeBitmapFile( File file, int sampleSize )
  {
    if ( sampleSize <= 1 ) return BitmapFactory.decodeFile( file.getAbsolutePath() );
    BitmapFactory.Options options = new BitmapFactory.Options();
    options.inSampleSize = sampleSize;
    return BitmapFactory.decodeFile( file.getAbsolutePath(), options );
  }

  private Bitmap decodeGoldenBitmap( String assetName, int sampleSize ) throws Exception
  {
    byte[] bytes;
    try(InputStream input=mTestContext.getAssets().open(getGoldenAssetPath(assetName));java.io.ByteArrayOutputStream encoded=new java.io.ByteArrayOutputStream()) {
      copyStream(input,encoded);bytes=encoded.toByteArray();
    }
    byte[] end={0,0,0,0,73,69,78,68,(byte)174,66,96,(byte)130};
    assertTrue("Approved PNG is incomplete (missing IEND): "+assetName,bytes.length>=12 && java.util.Arrays.equals(end,java.util.Arrays.copyOfRange(bytes,bytes.length-12,bytes.length)));
    BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=Math.max(1,sampleSize);
    return BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
  }

  private double bitmapDifferenceRatio( Bitmap expected, Bitmap actual, int maxChannelDelta )
  {
    if ( expected.getWidth() != actual.getWidth() || expected.getHeight() != actual.getHeight() ) return 1.0;
    int width = expected.getWidth();
    int height = expected.getHeight();
    int[] expectedPixels = new int[ width ];
    int[] actualPixels   = new int[ width ];
    long diffCount = 0L;
    for ( int y = 0; y < height; ++y ) {
      expected.getPixels( expectedPixels, 0, width, 0, y, width, 1 );
      actual.getPixels( actualPixels, 0, width, 0, y, width, 1 );
      for ( int x = 0; x < width; ++x ) {
        if ( ! pixelsWithinTolerance( expectedPixels[x], actualPixels[x], maxChannelDelta ) ) {
          ++ diffCount;
        }
      }
    }
    return diffCount / (double)( width * height );
  }

  private boolean pixelsWithinTolerance( int expectedPixel, int actualPixel, int maxChannelDelta )
  {
    if ( expectedPixel == actualPixel ) return true;
    if ( maxChannelDelta <= 0 ) return false;

    int expectedA = ( expectedPixel >>> 24 ) & 0xff;
    int expectedR = ( expectedPixel >>> 16 ) & 0xff;
    int expectedG = ( expectedPixel >>> 8 ) & 0xff;
    int expectedB = expectedPixel & 0xff;

    int actualA = ( actualPixel >>> 24 ) & 0xff;
    int actualR = ( actualPixel >>> 16 ) & 0xff;
    int actualG = ( actualPixel >>> 8 ) & 0xff;
    int actualB = actualPixel & 0xff;

    return Math.abs( expectedA - actualA ) <= maxChannelDelta
      && Math.abs( expectedR - actualR ) <= maxChannelDelta
      && Math.abs( expectedG - actualG ) <= maxChannelDelta
      && Math.abs( expectedB - actualB ) <= maxChannelDelta;
  }

  private Bitmap createDiffBitmap( Bitmap expected, Bitmap actual )
  {
    int width = expected.getWidth();
    int height = expected.getHeight();
    Bitmap diff = Bitmap.createBitmap( width, height, Bitmap.Config.ARGB_8888 );
    int[] expectedPixels = new int[ width ];
    int[] actualPixels   = new int[ width ];
    int[] diffPixels     = new int[ width ];
    for ( int y = 0; y < height; ++y ) {
      expected.getPixels( expectedPixels, 0, width, 0, y, width, 1 );
      actual.getPixels( actualPixels, 0, width, 0, y, width, 1 );
      for ( int x = 0; x < width; ++x ) {
        diffPixels[x] = ( expectedPixels[x] == actualPixels[x] ) ? actualPixels[x] : 0xffff00ff;
      }
      diff.setPixels( diffPixels, 0, width, 0, y, width, 1 );
    }
    return diff;
  }

  private void saveBitmap( Bitmap bitmap, File file ) throws Exception
  {
    ensureParentDir( file );
    OutputStream output = new FileOutputStream( file );
    try {
      assertTrue( "Failed to write bitmap " + file.getAbsolutePath(), bitmap.compress( Bitmap.CompressFormat.PNG, 100, output ) );
    } finally {
      output.close();
    }
  }

  private void resolveDocumentPickerChooserIfPresent() throws Exception
  {
    UiObject2 resolverList = mDevice.wait( Until.findObject( By.res( "android", "resolver_list" ) ), 2000 );
    if ( resolverList == null ) return;

    UiObject2 filesOption = waitForAnyObject(
      By.textContains( "Files" ),
      By.textContains( "Documents" ),
      By.textContains( "Files by Google" )
    );
    if ( filesOption != null ) {
      clickObject( filesOption );
      return;
    }

    List< UiObject2 > children = resolverList.getChildren();
    assertFalse( "Resolver chooser is visible but has no options", children == null || children.isEmpty() );
    clickObject( children.get( 0 ) );
  }

  private String waitForDocumentsUi()
  {
    UiObject2 documentRoot = waitForAnyObject(
      By.pkg( DOCUMENTS_UI_PACKAGE ),
      By.pkg( GOOGLE_DOCUMENTS_UI_PACKAGE ),
      By.res( DOCUMENTS_UI_PACKAGE, "container_directory" ),
      By.res( DOCUMENTS_UI_PACKAGE, "roots_list" ),
      By.res( GOOGLE_DOCUMENTS_UI_PACKAGE, "container_directory" ),
      By.res( GOOGLE_DOCUMENTS_UI_PACKAGE, "roots_list" )
    );
    assertNotNull( "DocumentsUI did not open", documentRoot );
    String packageName = documentRoot.getApplicationPackage();
    if ( GOOGLE_DOCUMENTS_UI_PACKAGE.equals( packageName ) ) return GOOGLE_DOCUMENTS_UI_PACKAGE;
    return DOCUMENTS_UI_PACKAGE;
  }

  private void waitForDocumentsUiToClose()
  {
    if ( waitForDocumentsUiToClose( UI_TIMEOUT_MS ) ) return;
    fail( "DocumentsUI did not close after selecting the import file" );
  }

  private boolean areDocumentsUiVisible()
  {
    // Search APIs can retain background provider roots. Check the focused
    // application window rather than its last package event or any cached root.
    for(android.view.accessibility.AccessibilityWindowInfo window:mInstrumentation.getUiAutomation().getWindows()) {
      if(window.getType()!=android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION || (!window.isActive() && !window.isFocused()))continue;
      android.view.accessibility.AccessibilityNodeInfo root=window.getRoot();
      if(root==null)continue;
      try {if(root.isVisibleToUser())return isDocumentsUiPackage(String.valueOf(root.getPackageName()));}
      finally {root.recycle();}
    }
    android.view.accessibility.AccessibilityNodeInfo root=mInstrumentation.getUiAutomation().getRootInActiveWindow();
    if(root==null)return true;
    try{return root.isVisibleToUser() && isDocumentsUiPackage(String.valueOf(root.getPackageName()));}
    finally{root.recycle();}
  }

  private boolean isDocumentsUiPackage( String packageName )
  {
    return DOCUMENTS_UI_PACKAGE.equals( packageName ) || GOOGLE_DOCUMENTS_UI_PACKAGE.equals( packageName );
  }

  private void verifyEmulatorProfile() throws Exception
  {
    String wmSize = runShellCommand( "wm size" );
    String wmDensity = runShellCommand( "wm density" );
    String fontScale = runShellCommand( "settings get system font_scale" );
    String language = Locale.getDefault().getLanguage();

    assertTrue( "Unexpected emulator size: " + wmSize, wmSize.contains( "2560x1600" ) );
    assertTrue( "Unexpected emulator density: " + wmDensity, wmDensity.contains( "320" ) );
    assertTrue( "Unexpected font scale: " + fontScale, fontScale.startsWith( "1.0" ) );
    assertEquals( "Tests expect an English emulator locale", "en", language );
  }

  private void enableDemoMode() throws Exception
  {
    if("true".equals(InstrumentationRegistry.getArguments().getString("qa_physical")))return;
    if ( mDemoModeEnabled ) return;
    runShellCommand( "settings put global sysui_demo_allowed 1" );
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command enter" );
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0900" );
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false" );
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e mobile show -e nosim true" );
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command notifications -e visible false" );
    mDemoModeEnabled = true;
  }

  private void disableDemoMode() throws Exception
  {
    if ( ! mDemoModeEnabled ) return;
    runShellCommand( "am broadcast -a com.android.systemui.demo -e command exit" );
    mDemoModeEnabled = false;
  }

  private void adoptShellPermissions()
  {
    // Android 9 runs these cases with the package's granted permissions.
    if ( mShellIdentityAdopted || android.os.Build.VERSION.SDK_INT < 29 ) return;
    UiAutomation automation = mInstrumentation.getUiAutomation();
    automation.adoptShellPermissionIdentity();
    mShellIdentityAdopted = true;
  }

  private void configureStablePreferences()
  {
    SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences( mTargetContext );
    SharedPreferences.Editor editor = prefs.edit();
    // Existing visual fixtures explicitly choose their global tool settings.
    // Symbol-memory tests enable recall after preparing their isolated survey.
    editor.putBoolean( TDSetting.REMEMBER_SYMBOL_STYLE_KEY, false );
    editor.putBoolean( TDSetting.REMEMBER_SYMBOL_PRESET_KEY, false );
    editor.putString( "DISTOX_EXTRA_BUTTONS", "3" );
    editor.putBoolean( "DISTOX_MKEYBOARD", false );
    editor.putBoolean( "DISTOX_SETUP_SCREEN", false );
    editor.putBoolean( "DISTOX_WELCOME_SCREEN", false );
    editor.putBoolean( "DISTOX_SINGLE_BACK", true );
    editor.putString( "DISTOX_WITH_LEVELS", "0" );
    editor.putString( "DISTOX_TOOLBAR_UPDATE", Integer.toString( TDSetting.TOOLBAR_UPDATE_MANUAL ) );
    editor.putString( "DISTOX_TOOLBAR_SLOTS", "8" );
    editor.putString( "DISTOX_TOOLBAR_ROWS", "2" );
    editor.putString( "DISTOX_PRESET_SLOTS", "4" );
    editor.putString( "DISTOX_PRESET_DEFAULTS_VERSION", "2" );
    editor.putString( "DISTOX_PRESET_1_NAME", "Fine" );
    editor.putString( "DISTOX_PRESET_1_LINE_STYLE", "1" );
    editor.putString( "DISTOX_PRESET_1_LINE_SEGMENT", "1" );
    editor.putString( "DISTOX_PRESET_2_NAME", "Smooth" );
    editor.putString( "DISTOX_PRESET_2_LINE_STYLE", "0" );
    editor.putString( "DISTOX_PRESET_2_LINE_SEGMENT", "10" );
    editor.putString( "DISTOX_PRESET_3_NAME", "Straight" );
    editor.putString( "DISTOX_PRESET_3_LINE_STYLE", "5" );
    editor.putString( "DISTOX_PRESET_3_LINE_SEGMENT", "5" );
    editor.putString( "DISTOX_PRESET_4_NAME", "Snap" );
    editor.putString( "DISTOX_PRESET_4_LINE_STYLE", "6" );
    editor.putString( "DISTOX_PRESET_4_LINE_SEGMENT", "10" );
    editor.putString( "DISTOX_ACTIVE_SKETCH_PRESET", "1" );
    editor.putString( "DISTOX_STYLE_SLOTS", "3" );
    editor.putString( "DISTOX_STYLE_DEFAULTS_VERSION", "1" );
    editor.putString( "DISTOX_ACTIVE_SKETCH_STYLE", "2" );
    editor.putBoolean( "DISTOX_ERASE_REFERENCE", false );
    editor.apply();
    TDSetting.loadSecondaryPreferences( new TDPrefHelper( mTargetContext ) );
  }

  private void configureStableRuntimeState()
  {
    // Existing approved survey fixtures describe manual input in feet/degrees.
    TDSetting.mUnitLength=TDUtil.M2FT;TDSetting.mUnitLengthStr="ft";
    TDSetting.mUnitAngle=1.0f;TDSetting.mUnitAngleStr="deg";
    TDSetting.mSingleBack = true;
    TDSetting.mEraseReferenceImages = false;
    TDSetting.mExportDataShare = false;
    Context appContext = mTargetContext.getApplicationContext();
    if ( appContext instanceof TopoDroidApp ) {
      TopoDroidApp app = (TopoDroidApp)appContext;
      app.mWelcomeScreen = false;
      app.mSetupScreen = false;
    }
  }

  private void ensureDefaultSymbolsReady()
  {
    if ( BrushManager.getLineIndexByThName( SymbolLibrary.USER ) < 0 ) {
      QaFixtureRule.ensureSymbols();
      BrushManager.reloadPointLibrary( mTargetContext, mTargetContext.getResources() );
      BrushManager.reloadLineLibrary( mTargetContext.getResources() );
      BrushManager.reloadAreaLibrary( mTargetContext.getResources() );
    }
    assertTrue( "Missing default user line symbol", BrushManager.getLineIndexByThName( SymbolLibrary.USER ) >= 0 );
  }

  private void bringMainWindowToForeground()
  {
    Intent intent = new Intent( mTargetContext, MainWindow.class );
    intent.setAction( Intent.ACTION_VIEW );
    intent.addFlags( Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP );
    mTargetContext.startActivity( intent );
    waitForIdle();
  }

  void waitForSurveyAbsentInDatabase( String surveyName )
  {
    long deadline = SystemClock.uptimeMillis() + FILE_TIMEOUT_MS;
    while ( SystemClock.uptimeMillis() < deadline ) {
      if ( surveyName == null || TopoDroidApp.mData == null || TopoDroidApp.mData.getSurveyId( surveyName ) <= 0L ) {
        return;
      }
      SystemClock.sleep( 250 );
    }
    fail( "Survey still exists in database after delete: " + surveyName );
  }

  private void cleanupNamedSurveyArtifacts( List< String > surveyNames )
  {
    if ( surveyNames == null ) return;
    for ( String surveyName : surveyNames ) {
      deleteRecursively( getSurveyDir( surveyName ) );
      File zipFile = getZipFile( surveyName );
      if ( zipFile.exists() ) {
        //noinspection ResultOfMethodCallIgnored
        zipFile.delete();
      }
      // Import copies remain owned by the fixture and are removed only after
      // the case; deleting a source survey must not delete its round-trip input.
    }
  }

  private void cleanupNamedSurveysInDatabase( List< String > surveyNames )
  {
    if ( surveyNames == null || TopoDroidApp.mData == null ) return;
    for ( String surveyName : surveyNames ) {
      long sid = TopoDroidApp.mData.getSurveyId( surveyName );
      if ( sid > 0L ) {
        QaFixtureRule.requireSurvey(surveyName,sid);
        TopoDroidApp.mData.doDeleteSurvey( sid );
      }
    }
  }

  private void resetSelectedSurveyState()
  {
    TDInstance.sid = -1L;
    TDInstance.survey = null;
    TDInstance.datamode = 0;
  }

  private void disableDialogRExit()
  {
    if ( TopoDroidApp.mDData == null ) {
      TopoDroidApp.mDData = new DeviceHelper( mTargetContext );
    }
    TopoDroidApp.mDData.setValue( "say_dialogR", "NO" );
    String rawValue = TopoDroidApp.mDData.getValue( "say_dialogR" );
    boolean enabled = TopoDroidApp.sayDialogR();
    Log.i( "VisualTestSupport", "sayDialogR raw value = " + rawValue + " enabled = " + enabled );
    assertEquals( "NO", rawValue );
    assertFalse( "MainWindow would still kill the process on destroy", enabled );
  }

  private void clearCaseArtifacts()
  {
    deleteRecursively( getCaseArtifactsDir() );

  }

  private File getExternalFilesDir()
  {
    File dir = mTargetContext.getExternalFilesDir( null );
    assertNotNull( "Target external files directory is null", dir );
    return dir;
  }

  private File getCaseArtifactsDir()
  {
    File dir = new File( getArtifactsRootDir(), mCaseName );
    ensureDir( dir );
    return dir;
  }

  private File getRecordedGoldenFile( String assetName )
  {
    File file = new File( getArtifactsRootDir(), RECORDED_GOLDENS_DIR + File.separator + assetName );
    ensureParentDir( file );
    return file;
  }

  private File getArtifactsRootDir()
  {
    File dir = new File( getExternalFilesDir(), TEST_ARTIFACTS_DIR );
    ensureDir( dir );
    return dir;
  }

  private String getGoldenAssetPath( String assetName )
  {
    return GOLDEN_PROFILE_DIR + "/" + assetName;
  }

  private UiObject2 waitForObject( BySelector selector )
  {
    UiObject2 object = mDevice.wait( Until.findObject( selector ), 5000 );
    assertNotNull( "Timed out waiting for " + selector, object );
    return object;
  }

  private UiObject2 waitForAnyObject( BySelector... selectors )
  {
    return findAnyObject( 5000, selectors );
  }

  private UiObject2 findAnyObject( long timeoutMs, BySelector... selectors )
  {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while ( System.currentTimeMillis() < deadline ) {
      for ( BySelector selector : selectors ) {
        UiObject2 object = mDevice.findObject( selector );
        if ( object != null ) return object;
      }
      SystemClock.sleep( 250 );
    }
    return null;
  }

  private void waitUntilGone( BySelector selector )
  {
    mDevice.wait( Until.gone( selector ), 5000 );
  }

  private UiObject2 findSurveyOnMainList( String surveyName )
  {
    // Method-owned databases contain only this case's deliberately seeded surveys.
    return mDevice.findObject(By.text(surveyName));
  }

  private UiObject2 requireSurveyOnMainList( String surveyName )
  {
    waitForSurveyOnMainList( surveyName );
    UiObject2 row = findSurveyOnMainList( surveyName );
    assertNotNull( "Survey not visible on the main list: " + surveyName, row );
    return row;
  }

  private void clickObject( UiObject2 object )
  {
    assertTrue( "Failed to click object", tryClickObject( object ) );
  }

  private java.util.Map<String,android.graphics.Rect> screenRegions()
  {
    java.util.Map<String,android.graphics.Rect> regions=new java.util.LinkedHashMap<>();
    mInstrumentation.runOnMainSync(() -> {
      DrawingWindow window=findCurrentDrawingWindow();
      if(window==null) {regions.put("screen",new android.graphics.Rect(0,0,mDevice.getDisplayWidth(),mDevice.getDisplayHeight()));return;}
      android.graphics.Rect canvas=new android.graphics.Rect();
      window.findViewById(R.id.drawingSurface).getGlobalVisibleRect(canvas);
      android.graphics.Rect tools=new android.graphics.Rect();
      assertTrue("Toolbar container missing",window.findViewById(R.id.layout_tools).getGlobalVisibleRect(tools));
      canvas.bottom=Math.min(canvas.bottom,tools.top);
      for(int id:new int[]{R.id.layout_tool_p,R.id.layout_tool_l,R.id.layout_tool_a,R.id.layout_tool_preset,R.id.layout_tool_style}) {
        View row=window.findViewById(id); android.graphics.Rect bounds=new android.graphics.Rect();
        boolean visible=row!=null && row.getGlobalVisibleRect(bounds) && !bounds.isEmpty();
        if(id==R.id.layout_tool_preset || id==R.id.layout_tool_style)assertTrue("Required toolbar region is missing: " + id,visible);
        if(!visible)continue;
        regions.put(mTargetContext.getResources().getResourceEntryName(id),bounds);
        canvas.bottom=Math.min(canvas.bottom,bounds.top);
      }
      regions.put("canvas",canvas);
    });
    return regions;
  }

  private boolean takeScreenshotWithRetry( File file ) throws Exception
  {
    // Observe stable actual frames within one deadline. No offscreen render or test retry.
    long deadline=SystemClock.uptimeMillis()+10000;
    Bitmap previous=null; int stable=0;
    ensureParentDir(file);
    try {
      while(SystemClock.uptimeMillis()<deadline) {
        // A system toast can cover the toolbar for several otherwise identical frames.
        if (runShellCommand("dumpsys window windows").contains("ty=TOAST")) {
          stable = 0;
          SystemClock.sleep(100);
          continue;
        }
        if(!captureActualScreen(file)) {stable=0;reportStep("stable-frame capture unavailable");SystemClock.sleep(100);continue;}
        Bitmap frame=BitmapFactory.decodeFile(file.getAbsolutePath());
        assertNotNull("Undecodable screen capture",frame);
        stable=previous!=null && previous.sameAs(frame) ? stable+1 : 1;
        if(previous!=null)previous.recycle(); previous=frame;
        if(mRecordMode) copyFile(file,new File(getCaseArtifactsDir(),file.getName()+".stable-"+stable+".png"));
        if(stable>=3)return true;
        SystemClock.sleep(100);
      }
      fail("Actual screen did not produce three stable frames within 10 seconds: " + file);
      return false;
    } finally {if(previous!=null)previous.recycle();}
  }

  private boolean captureActualScreen(File file) throws Exception
  {
    // Android's native screen capture reads the actual display. UiAutomation's
    // bitmap capture intermittently returns null on this emulator; never replace
    // a live frame with DrawingSurface.drawCanvas or an offscreen model render.
    ensureParentDir(file);
    try(InputStream input=new ParcelFileDescriptor.AutoCloseInputStream(mInstrumentation.getUiAutomation().executeShellCommand("screencap -p"));
        OutputStream output=new FileOutputStream(file)) {
      copyStream(input,output);
    }
    BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
    BitmapFactory.decodeFile(file.getAbsolutePath(),bounds);
    return bounds.outWidth>0 && bounds.outHeight>0;
  }

  void captureFailureEvidence(String label) throws Exception
  {
    File directory=getCaseArtifactsDir();
    mDevice.dumpWindowHierarchy(new File(directory,label+".xml"));
    assertTrue("Failure screen capture unavailable",captureActualScreen(new File(directory,label+".png")));
  }

  private void longClickObject( UiObject2 object )
  {
    assertTrue( "Failed to long-click object", tryLongClickObject( object ) );
  }

  private UiObject2 getInteractiveObject( UiObject2 object )
  {
    UiObject2 current = object;
    while ( current != null ) {
      try {
        if ( current.isClickable() || current.isLongClickable() ) return current;
        current = current.getParent();
      } catch ( StaleObjectException e ) {
        return null;
      }
    }
    return object;
  }

  private boolean tryClickObject( UiObject2 object )
  {
    assertNotNull( "Cannot click a null object", object );
    try {
      UiObject2 target=getInteractiveObject(object);
      if(target==null)return false;
      target.click();waitForIdle();return true;
    } catch(StaleObjectException ex) {return false;}
  }

  private boolean tryLongClickObject( UiObject2 object )
  {
    assertNotNull( "Cannot long-click a null object", object );
    try {
        UiObject2 target=getInteractiveObject(object);
        if(target==null)return false;
        int centerX = target.getVisibleBounds().centerX();
        int centerY = target.getVisibleBounds().centerY();
        mDevice.swipe( centerX, centerY, centerX, centerY, 120 );
        waitForIdle();
        return true;
    } catch(StaleObjectException ex) {return false;}
  }

  private String runShellCommand( String command ) throws Exception
  {
    ParcelFileDescriptor descriptor = mInstrumentation.getUiAutomation().executeShellCommand( command );
    try {
      return readAllText( descriptor );
    } finally {
      descriptor.close();
    }
  }

  private String readAllText( ParcelFileDescriptor descriptor ) throws Exception
  {
    InputStream input = new FileInputStream( descriptor.getFileDescriptor() );
    try {
      Reader reader = new InputStreamReader( input, StandardCharsets.UTF_8 );
      char[] buffer = new char[ 4096 ];
      StringBuilder builder = new StringBuilder();
      int read;
      while ( (read = reader.read( buffer )) >= 0 ) {
        builder.append( buffer, 0, read );
      }
      return builder.toString().trim();
    } finally {
      input.close();
    }
  }

  private String readAssetText( String assetName ) throws Exception
  {
    InputStream input = mTestContext.getAssets().open( getGoldenAssetPath( assetName ) );
    try {
      return readStreamText( input );
    } finally {
      input.close();
    }
  }

  private String readFileText( File file ) throws Exception
  {
    InputStream input = new FileInputStream( file );
    try {
      return readStreamText( input );
    } finally {
      input.close();
    }
  }

  private String readStreamText( InputStream input ) throws Exception
  {
    Reader reader = new InputStreamReader( input, StandardCharsets.UTF_8 );
    char[] buffer = new char[ 4096 ];
    StringBuilder builder = new StringBuilder();
    int read;
    while ( (read = reader.read( buffer )) >= 0 ) {
      builder.append( buffer, 0, read );
    }
    return builder.toString();
  }

  private void writeTextFile( File file, String content ) throws Exception
  {
    ensureParentDir( file );
    OutputStream output = new FileOutputStream( file );
    try {
      output.write( content.getBytes( StandardCharsets.UTF_8 ) );
    } finally {
      output.close();
    }
  }

  private void copyFile( File source, File target ) throws Exception
  {
    ensureParentDir( target );
    InputStream input = new FileInputStream( source );
    try {
      OutputStream output = new FileOutputStream( target );
      try {
        copyStream( input, output );
      } finally {
        output.close();
      }
    } finally {
      input.close();
    }
  }

  private void copyStream( InputStream input, OutputStream output ) throws IOException
  {
    byte[] buffer = new byte[ 8192 ];
    int read;
    while ( (read = input.read( buffer )) >= 0 ) {
      output.write( buffer, 0, read );
    }
  }

  private void ensureDir( File dir )
  {
    if ( dir.exists() ) return;
    assertTrue( "Failed to create directory " + dir.getAbsolutePath(), dir.mkdirs() );
  }

  private void ensureParentDir( File file )
  {
    File parent = file.getParentFile();
    if ( parent != null ) ensureDir( parent );
  }

  private void deleteRecursively( File file )
  {
    if ( file == null || ! file.exists() ) return;
    File privateRoot = mTargetContext.getExternalFilesDir( null );
    try {
      String canonical = file.getCanonicalPath();
      if ( !QaFixtureRule.owns(file) && (privateRoot == null || !canonical.startsWith(privateRoot.getCanonicalPath() + File.separator)) )
        throw new SecurityException("Refusing to remove unowned path " + file);
    } catch ( IOException ex ) { throw new IllegalStateException(ex); }
    if ( file.isDirectory() ) {
      File[] children = file.listFiles();
      if ( children != null ) {
        for ( File child : children ) deleteRecursively( child );
      }
    }
    //noinspection ResultOfMethodCallIgnored
    file.delete();
  }

  private void closeScenario()
  {
    if ( mScenario != null ) {
      QaFixtureRule.closeActivities();
      mScenario.close();
      mScenario = null;
      waitForIdle();
    }
  }

  private String sanitizeName( String raw )
  {
    if ( raw == null ) return "visual-test";
    return raw.replaceAll( "[^A-Za-z0-9._-]", "_" );
  }

  static List< String > allSurveyNames( String... surveyNames )
  {
    ArrayList< String > surveys = new ArrayList<>();
    if ( surveyNames != null ) {
      for ( String surveyName : surveyNames ) {
        if ( surveyName != null && surveyName.length() > 0 ) surveys.add( surveyName );
      }
    }
    return surveys;
  }
}
