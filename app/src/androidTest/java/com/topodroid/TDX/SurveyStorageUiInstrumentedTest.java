package com.topodroid.TDX;

import android.view.View;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.platform.view.inspector.WindowInspectorCompat;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import com.topodroid.types.PlotType;
import java.io.File;
import java.util.Collections;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.topodroid.TDX.FoundationFolderInstrumentedTest.number;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.UI)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.DRAWING})
public class SurveyStorageUiInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private void openPlan(VisualTestSupport ui,ActivityScenario<MainWindow> main) throws Exception {
    QaFixtureRule.awaitPaletteLoad();
    new ProjectDumpFixtures().importAsset("Kitchen");
    main.onActivity(activity -> activity.doOpenSurvey("Kitchen"));
    ui.waitForShotWindow();
    ui.openPlanForMeasurement("main");
  }

  private java.util.Set<String> liveStrokeIds(ProjectStore store) {
    java.util.Set<String> ids = new java.util.HashSet<>();
    try (android.database.Cursor cursor = store.db().rawQuery("SELECT hex(uuid) FROM sketch_item_live",null)) {
      while (cursor.moveToNext()) ids.add(cursor.getString(0));
    }
    return ids;
  }

  @Test public void drawingAStrokeAutosavesBeforeLeavingTheSketch() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("autosave-live-stroke");
    ui.prepareForCase(Collections.emptyList());
    try (ActivityScenario<MainWindow> main = ActivityScenario.launch(MainWindow.class)) {
      openPlan(ui,main);
      try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(TDInstance.sid)) {
        long plot = TopoDroidApp.mData.getPlotId(TDInstance.sid,"mainp");
        String lines = "SELECT count(*) FROM sketch_item_live WHERE kind=76 AND plot_id="+plot;
        long before = number(p.database,lines);
        ui.enterDrawMode();
        ui.clickRecentLineByThName(SymbolLibrary.USER);
        ui.drawCurveStrokeNormalized(0.25,0.4,0.72,0.44,0.07,12,14);
        long deadline = android.os.SystemClock.uptimeMillis()+4000;
        while (number(p.database,lines)==before && android.os.SystemClock.uptimeMillis()<deadline)
          android.os.SystemClock.sleep(50);
        assertEquals(before+1,number(p.database,lines));
      }
    } finally { ui.finish(); }
  }

  @Test public void closingAfterDeletingASavedScrapPersistsTheTombstone() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("saved-scrap-delete");
    ui.prepareForCase(Collections.emptyList());
    try (ActivityScenario<MainWindow> main = ActivityScenario.launch(MainWindow.class)) {
      openPlan(ui,main);
      try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(TDInstance.sid)) {
        java.util.Set<String> originalStrokes = liveStrokeIds(p.store);
        long[] id = new long[1];
        ui.onDrawing(window -> {
          window.scrapNew();
          DrawingSurface surface = window.findViewById(R.id.drawingSurface);
          DrawingCommandManager manager = surface.getManager(PlotType.PLOT_PLAN);
          DrawingLinePath stroke = new DrawingLinePath(BrushManager.getLineWallIndex(),manager.scrapIndex());
          stroke.addStartPoint(1,2);
          stroke.addPoint(3,4);
          manager.addCommand(stroke);
          manager.sketchChanged();
          manager.flushSketch();
          id[0] = stroke.itemId();
          window.scrapDelete();
        });
        assertEquals(originalStrokes.size()+1,number(p.database,"SELECT count(*) FROM sketch_item_live"));
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        UiObject2 confirm = device.wait(Until.findObject(By.res("android","button1")),5000);
        assertNotNull("Scrap deletion confirmation",confirm);
        assertEquals(InstrumentationRegistry.getInstrumentation().getTargetContext().getString(R.string.button_ok),
            confirm.getText());
        confirm.click();
        assertTrue(device.wait(Until.gone(By.res("android","button1")),5000));
        String deleted = "SELECT deleted FROM sketch_item WHERE id="+id[0];
        File snapshot = new File(ProjectRegistry.workFolder(),"after-delete.sqlite");
        p.store.snapshotTo(snapshot);
        try (ProjectStore copy = ProjectStore.open(snapshot)) {
          assertEquals(1,number(copy.db(),deleted));
          assertEquals(originalStrokes,liveStrokeIds(copy));
        }
        ui.pressBackToShotWindow();
        ui.openPlanForMeasurement("main");
        assertEquals(1,number(p.database,deleted));
        assertEquals(originalStrokes,liveStrokeIds(p.store));
      }
    } finally { ui.finish(); }
  }

  @Test public void panZoomPauseAndReopenRememberTheTabletViewWithoutStampingThePlot() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("local-plot-view");
    ui.prepareForCase(Collections.emptyList());
    try (ActivityScenario<MainWindow> main = ActivityScenario.launch(MainWindow.class)) {
      openPlan(ui,main);
      DataHelper data = TopoDroidApp.mData;
      long sid = TDInstance.sid;
      try (ProjectRegistry.Connection p = data.db(sid)) {
        PlotInfo plot = data.getPlotInfo(sid,"mainp");
        long revision = p.store.revision();
        String seq = "SELECT value FROM meta WHERE key='local_seq'";
        long sequence = number(p.database,seq);
        float[] opened = ui.currentPlotViewForRenderHash();
        UiDevice device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        int x = device.getDisplayWidth()/2, y = device.getDisplayHeight()/2;
        assertTrue(device.swipe(x,y,x+100,y+52,12));
        float[] panned = ui.currentPlotViewForRenderHash();
        assertTrue("Pan changed the offset",opened[0]!=panned[0] || opened[1]!=panned[1]);
        ui.onDrawing(DrawingWindow::zoomIn);
        float[] changed = ui.currentPlotViewForRenderHash();
        assertNotEquals(opened[2],changed[2],0.01f);
        ui.pressBackToShotWindow();
        ui.openPlanForMeasurement("main");
        assertArrayEquals(changed,ui.currentPlotViewForRenderHash(),0.011f);
        ui.onDrawing(window -> window.openExistingXSection(null,"xx0",null));
        ui.onDrawing(DrawingWindow::zoomIn);
        ui.onDrawing(DrawingWindow::onBackPressed); // A section returns to its parent inside the same activity.
        ui.pressBackToShotWindow();
        ui.openPlotForMeasurement("main",data.getPlotInfo(sid,"mains").type);
        ui.onDrawing(DrawingWindow::zoomIn);
        ui.pressBackToShotWindow();
        assertEquals("Navigation changed the shared revision",revision,p.store.revision());
        assertEquals(sequence,number(p.database,seq));
        PlotInfo shared = data.getPlotInfo(sid,"mainp");
        assertEquals(plot.xoffset,shared.xoffset,0);
        assertEquals(plot.yoffset,shared.yoffset,0);
        assertEquals(plot.zoom,shared.zoom,0);
      }
    } finally { ui.finish(); }
  }

  private boolean pressSplitButton(ActivityScenario<MainWindow> main,long sid,long first,String name,int button) {
    main.onActivity(activity -> activity.startSplitSurvey(sid,first));
    boolean[] closed = new boolean[1];
    main.onActivity(activity -> {
      java.util.List<View> windows;
      try { windows = WindowInspectorCompat.getGlobalWindowViews(); }
      catch (WindowInspectorCompat.ViewRetrievalException e) { throw new AssertionError(e); }
      for (View root : windows) {
        EditText nameField = root.findViewById(R.id.survey_name);
        if (nameField == null) continue;
        nameField.setText(name);
        ((EditText)root.findViewById(R.id.survey_team)).setText("QA");
        root.findViewById(button).performClick();
        closed[0] = !nameField.isAttachedToWindow();
        if (!closed[0]) root.findViewById(R.id.surveyCancel).performClick();
        return;
      }
      fail("Split dialog did not open");
    });
    return closed[0];
  }

  @Test public void splitDialogCanRetryAfterFailureBeforeAnyShotsWereCopied() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("retry-empty-split");
    try {
      ui.prepareForCase(Collections.emptyList());
      try (ActivityScenario<MainWindow> main = ActivityScenario.launch(MainWindow.class)) {
        QaFixtureRule.awaitPaletteLoad();
        long source = new ProjectDumpFixtures().activate("Source");
        DataHelper data = TopoDroidApp.mData;
        try (ProjectRegistry.Connection p = data.db(source)) {
          FixtureRows.insert(p.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",7,"A","B",1,2,3,"A");
          // The copy cannot find the requested start shot after the destination was published.
          assertFalse(pressSplitButton(main,source,8,"Target",R.id.surveySave));
          long target = data.getSurveyId("Target");
          assertTrue(SurveyTransfer.pendingSplit(data,source,target,8));
          assertFalse(pressSplitButton(main,source,7,"Target",R.id.surveySave));
          try (ProjectRegistry.Connection dest = data.db(target)) {
            assertEquals(0,number(dest.database,"SELECT count(*) FROM shot_live"));
            FixtureRows.insert(p.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",8,"B","C",4,5,6,"B");
            assertTrue(pressSplitButton(main,source,8,"Target",R.id.surveySave));
            assertEquals(1,number(dest.database,"SELECT count(*) FROM shot_live WHERE fStation='B' AND tStation='C'"));
            assertEquals(1,number(p.database,"SELECT count(*) FROM shot_live WHERE id=7"));
            assertFalse(SurveyTransfer.pendingSplit(data,source,target,8));
          }
        }
      }
    } finally { ui.finish(); }
  }

  @Test public void splitDialogResumesOnlyTheMatchingDestinationAfterCleanupFailure() throws Exception {
    VisualTestSupport ui = new VisualTestSupport("retry-survey-split");
    try {
      ui.prepareForCase(Collections.emptyList());
      try (ActivityScenario<MainWindow> main = ActivityScenario.launch(MainWindow.class)) {
        QaFixtureRule.awaitPaletteLoad();
        DataHelper data = TopoDroidApp.mData;
        long source = new ProjectDumpFixtures().activate("Source");
        try (ProjectRegistry.Connection p = data.db(source)) {
          FixtureRows.insert(p.store,"shot","id,fStation,tStation,distance,bearing,clino,ord",40,"A","B",1,2,3,"A");
          p.database.execSQL("CREATE TRIGGER fail_cleanup BEFORE UPDATE OF deleted ON shot WHEN NEW.deleted=1 "
              +"BEGIN SELECT RAISE(ABORT,'injected source cleanup failure'); END");
          assertFalse(pressSplitButton(main,source,40,"Target",R.id.surveySave));
          long target = data.getSurveyId("Target");
          assertTrue(target>0 && target!=source);
          assertTrue(SurveyTransfer.pendingSplit(data,source,target,40));
          assertNotEquals(target,TDInstance.sid);
          try (ProjectRegistry.Connection dest = data.db(target)) {
            assertEquals(1,number(dest.database,"SELECT count(*) FROM shot_live"));
            long copiedId = number(dest.database,"SELECT id FROM shot_live");
            p.database.execSQL("DROP TRIGGER fail_cleanup");
            assertTrue(pressSplitButton(main,source,40,"Target",R.id.surveyCancel));
            assertTrue(SurveyTransfer.pendingSplit(data,source,target,40));
            assertFalse(pressSplitButton(main,source,41,"Target",R.id.surveySave));
            assertEquals(1,number(p.database,"SELECT count(*) FROM shot_live"));
            assertTrue(pressSplitButton(main,source,40,"Target",R.id.surveySave));
            assertEquals(target,TDInstance.sid);
            assertFalse(SurveyTransfer.pendingSplit(data,source,target,40));
            assertEquals(0,number(p.database,"SELECT count(*) FROM shot_live"));
            assertEquals(1,number(dest.database,"SELECT count(*) FROM shot_live WHERE id="+copiedId));
            assertEquals(1,number(dest.database,"SELECT count(*) FROM shot_live"));
          }
        }
      }
    } finally { ui.finish(); }
  }
}
