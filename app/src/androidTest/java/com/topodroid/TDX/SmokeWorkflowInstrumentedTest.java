package com.topodroid.TDX;

import com.topodroid.TDX.qa.TestTier;
import org.junit.*;
import static org.junit.Assert.*;
import org.junit.runner.RunWith;
import java.io.File;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.SMOKE)
@QaFixtureRule.Database
@com.topodroid.qa.TestFeatures({com.topodroid.qa.TestFeatures.Feature.DRAWING, com.topodroid.qa.TestFeatures.Feature.DATA, com.topodroid.qa.TestFeatures.Feature.EXCHANGE})
public class SmokeWorkflowInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private VisualTestSupport support;
  @After public void finish() { if (support != null) support.finish(); }

  @Test public void fieldSession_preservesEnteredDataAndDrawingAcrossColdReloadAndPng() throws Throwable {
    String crashDatabase = androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("qa_reopen_crash");
    if (crashDatabase != null) {
      reopenCrashedDrawing(crashDatabase);
      return;
    }
    java.util.List<Throwable> failures = new java.util.ArrayList<>();
    try {
      support = new VisualTestSupport("field-session-integrity");
      support.prepareForCase(VisualTestSupport.allSurveyNames("qa_field_session"));
      support.configureCanonicalExportInk();
      support.launchMainWindow();
      support.createSurveyThroughUiAndOpenShots("qa_field_session","QA","1","real field-session persistence");
      QaFieldSession session = new QaFieldSession(support);
      session.enterShotsThroughUi();
      checkStoredShots(session,failures);
      support.createPlotThroughProductionApi("1","1");
      session.drawObjectsThroughInput();
      // Optional host crash drill on a disposable emulator. No activity is paused or closed.
      if ("true".equals(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("qa_crash_drill"))) {
        File database = new File(TDPath.getSurveyDir("qa_field_session"),com.topodroid.store.ProjectStore.FILE_NAME);
        assertTrue(QaFixtureRule.owns(database));
        assertTrue(android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish"));
        support.reportStep("QA_CRASH_DATABASE=" + database.getCanonicalPath());
        android.os.SystemClock.sleep(1000);
        android.os.Process.killProcess(android.os.Process.myPid());
        throw new AssertionError("Process survived process-death drill");
      }
      QaFieldSession.Snapshot before = session.snapshot();
      session.coldReload("qa_field_session","1");
      checkStoredShots(session,failures);
      session.assertSameSnapshot(before,session.snapshot());
      File png = support.exportPngThroughProductionApi(new SketchPngExportOptions(false,false,false,false,false,false,true,true,1f,"field-session.png"));
      session.assertPngObjects(before,png);
      compareAutomaticPng(session,before,png);
    } catch(Throwable failure) {
      if(support!=null)try {support.captureFailureEvidence("field-session-failure");}catch(Throwable diagnostic){failure.addSuppressed(diagnostic);}
      failures.add(failure);
    }
    org.junit.runners.model.MultipleFailureException.assertEmpty(failures);
  }
  private static void compareAutomaticPng(QaFieldSession session,QaFieldSession.Snapshot before,File manual) throws Exception {
    File root=new File(QaFixtureRule.root(),"field-png");
    assertTrue(QaFixtureRule.owns(root) && root.mkdir());
    BackupJobs jobs=new BackupJobs(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext(),
        TopoDroidApp.mData,TDInstance.sid,loc->new com.topodroid.store.FileBackupTarget(root));
    try {
      BackupPlan plan=new BackupPlan();
      BackupPlan.Trigger save=plan.find(BackupPlan.MANUAL);
      for (String key : new String[]{"stations","legs","splays","bar","north","grid","csv","raw","dat","notes"})
        save.set(key,false);
      save.set("transparent",true);
      jobs.save(plan);
      BackupJobs.NATIVE.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
      jobs.run(BackupPlan.MANUAL,0);
      WeekendBackupInstrumentedTest.waitForFiles(jobs);
      assertNull(jobs.warning());
      File file=new File(new File(root,jobs.state.getString("folder/tablet","")),"Latest/Sketches/1-Plan.png");
      session.assertPngObjects(before,file);
      android.graphics.Bitmap editor=android.graphics.BitmapFactory.decodeFile(manual.getAbsolutePath());
      android.graphics.Bitmap automatic=android.graphics.BitmapFactory.decodeFile(file.getAbsolutePath());
      try {
        assertTrue("Automatic PNG matches editor pixels",editor.sameAs(automatic));
      } finally { editor.recycle(); automatic.recycle(); }
    } finally {
      jobs.state.edit().clear().commit();
      com.topodroid.store.BackupTrace.awaitWrites();
    }
  }

  /** Second process in the optional crash drill. Only the preceding smoke fixture may be opened. */
  private static void reopenCrashedDrawing(String path) throws Exception {
    assertTrue(android.os.Build.HARDWARE.contains("ranchu") || android.os.Build.HARDWARE.contains("goldfish"));
    File qa = new File(android.os.Environment.getExternalStoragePublicDirectory(
        android.os.Environment.DIRECTORY_DOCUMENTS),"TopoDroid Sketch QA").getCanonicalFile();
    File database = new File(path).getCanonicalFile();
    String relative = qa.toURI().relativize(database.toURI()).getPath();
    assertTrue(relative.matches("[a-z0-9]+/SmokeWorkflowInstrumentedTest-fieldSession_[A-Za-z0-9]+-[0-9]+/qa_field_session/project\\.sqlite"));
    try (com.topodroid.store.ProjectStore store = com.topodroid.store.ProjectStore.open(database);
         android.database.Cursor plot = store.db().rawQuery("SELECT id FROM plot_live WHERE name='1p'",null)) {
      assertTrue(plot.moveToFirst());
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"qa_field_session-1p");
      manager.openSketch(store,plot.getLong(0),"qa_field_session");
      java.util.List<DrawingPath> paths = manager.getCommands();
      assertEquals(3,paths.size());
      assertTrue(paths.get(0) instanceof DrawingLinePath);
      assertTrue(paths.get(1) instanceof DrawingPointPath);
      assertTrue(paths.get(2) instanceof DrawingAreaPath);
      for (DrawingPath item : paths) assertTrue(item.itemId()>0);
      manager.closeSketch();
    }
  }

  private static void checkStoredShots(QaFieldSession session,java.util.List<Throwable> failures) {
    // A measurement mismatch keeps the test red while independent drawing/export
    // assertions still run. Never change the expected values to match corruption.
    try {session.assertShots();} catch(AssertionError failure) {failures.add(failure);}
  }
}
