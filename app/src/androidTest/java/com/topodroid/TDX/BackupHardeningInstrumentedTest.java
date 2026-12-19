package com.topodroid.TDX;

import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.topodroid.TDX.BackupPlan.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class BackupHardeningInstrumentedTest {
  @Rule public final QaFixtureRule fixture=new QaFixtureRule();
  private ProjectDumpFixtures folders;
  private BackupJobs jobs;
  private FileBackupTarget tablet;
  private File root;
  private long sid;

  @Before public void setUp() throws Exception {
    folders=new ProjectDumpFixtures();
    sid=folders.importAsset("Kitchen");
    root=new File(QaFixtureRule.root(),"scheduled");
    assertTrue(QaFixtureRule.owns(root) && root.mkdir());
    tablet=new FileBackupTarget(root);
    jobs=session();
    jobs.state.edit().clear().commit();
  }
  private BackupJobs session() {
    return new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc->tablet);
  }
  private void drain() throws Exception {
    BackupJobs.NATIVE.submit(()->{}).get(30,TimeUnit.SECONDS);
    FieldExports.WORKER.submit(()->{}).get(60,TimeUnit.SECONDS);
    BackupTrace.awaitWrites();
  }
  @After public void clean() throws Exception {
    drain();
    if (jobs!=null) {
      jobs.state.edit().clear().commit();
      jobs.context.getSharedPreferences("backup-index",0).edit().remove(jobs.key).commit();
    }
  }
  private List<BackupEngine.Listing> versions() throws Exception {
    return jobs.engine.list(tablet,jobs.state.getString("folder/tablet",""));
  }
  private BackupPlan quietPlan() {
    BackupPlan plan=new BackupPlan();
    for (Trigger t : plan.triggers) for (String format : FORMATS) t.set(format,false);
    return plan;
  }

  @Test public void reusedCaptureBufferPreservesEveryDemoDrawingRecord() throws Exception {
    long demo=folders.importAsset("Demo");
    try (ProjectRegistry.Connection p=jobs.data.db(demo)) {
      DrawingCommandManager manager=new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Demo-Demop");
      manager.openSketch(p.store,jobs.data.getPlotInfo(demo,"Demop").id,"Demo");
      try {
        List<SketchPersistence.Capture> items=manager.captureSketch();
        assertEquals(417,items.size());
        for (SketchPersistence.Capture item : items)
          assertArrayEquals(DrawingIO.encodeItem((DrawingPath)item.object,-1),item.bytes);
      } finally { manager.closeSketch(); }
    }
  }

  @Test public void batteryUsesForegroundClockAndSharesSurveyTraceWithoutEditingIt() throws Exception {
    assertEquals(android.content.pm.PackageManager.PERMISSION_GRANTED,
        jobs.context.checkCallingOrSelfPermission(android.Manifest.permission.ACCESS_WIFI_STATE));
    long before=jobs.live().revision;
    SurveyBattery battery=new SurveyBattery();
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
      try {
        battery.start(jobs.context,jobs.trace,"shots",100);
        battery.tick(60099);
        battery.tick(60100);
        battery.tick(60101);
        battery.onReceive(jobs.context,new android.content.Intent(android.content.Intent.ACTION_POWER_CONNECTED));
        battery.stop();
        battery.tick(300000);
        battery.start(jobs.context,jobs.trace,"sketch",400000);
      } finally { battery.stop(); }
    });
    drain();
    assertEquals(before,jobs.live().revision);
    assertEquals(0,root.list().length);
    List<String> samples=new ArrayList<>();
    String project=jobs.owner();
    try (BufferedReader in=new BufferedReader(new FileReader(new File(jobs.work,BackupTrace.FILE)))) {
      for (String line;(line=in.readLine())!=null;) {
        String[] fields=line.split("\t");
        if (!"battery".equals(fields[3])) continue;
        assertEquals(6,fields.length);
        assertEquals(project,fields[2]);
        assertFalse(line.contains("Kitchen"));
        assertTrue(line.contains(" charge_uah=") && line.contains(" plugged=") && line.contains(" brightness="));
        assertTrue(line.matches(".* wifi=(on|off|unknown) .*"));
        assertTrue(line.matches(".* level=[0-9]+ scale=[1-9][0-9]* .*"));
        samples.add(fields[5]);
      }
    }
    assertEquals(6,samples.size());
    String[] stages={"start","tick","change","end","start","end"};
    for (int i=0;i<stages.length;i++) {
      assertTrue(samples.get(i).contains("screen="+(i<4?"shots":"sketch")+" seq="+(i%4)+" edge="+stages[i]+" "));
    }
    assertNotEquals(samples.get(0).split(" ")[0],samples.get(4).split(" ")[0]);
  }

  @Test public void leaveOnlyStillRunsAfterClosingToSurveyList() throws Exception {
    BackupPlan plan=quietPlan();
    plan.find(CLOSE).set("enabled",false);
    jobs.save(plan);
    BackupLifecycle.Departures visits=new BackupLifecycle.Departures();
    visits.close(jobs);
    drain();
    assertEquals(0,root.list().length);
    visits.background(null);
    drain();
    assertNull(jobs.warning());
    assertEquals(1,versions().size());
    BackupHistory h=new BackupHistory(jobs.engine,jobs.work,jobs.owner(),tablet);
    assertEquals(LEAVE,h.status(versions().get(0).manifest).rules.get(0).id);
    visits.background(null);
    drain();
    assertEquals(1,versions().size());
  }

  @Test public void interruptedDepartureResumesOnNewConnectionAndReportsLaterEdits() throws Exception {
    jobs.save(quietPlan());
    drain();
    jobs.state.edit().putString("openProcess","interrupted-process").commit();
    jobs.data.closeDatabase();
    folders.open();
    sid=folders.activate("Kitchen");
    jobs=session();
    assertTrue(jobs.needsRecovery());
    jobs.run(BackupJobs.OPEN,0);
    drain();
    assertFalse(jobs.needsRecovery());
    assertEquals(1,versions().size());
    assertTrue(jobs.coverage(TABLET,jobs.live()).contains("latest saved"));
    SurveyAssets.writeNote("Kitchen","Changed after the snapshot",false);
    assertTrue(jobs.coverage(TABLET,jobs.live()).contains("Changes since"));
    jobs.state.edit().putStringSet("pending",Collections.singleton(CLOSE+"/tablet")).commit();
    jobs=session();
    assertTrue(jobs.needsRecovery());
    jobs.run(BackupJobs.OPEN,0);
    drain();
    assertEquals(2,versions().size());
    assertTrue(jobs.coverage(TABLET,jobs.live()).contains("latest saved"));
    assertEquals(versions().get(0).id,jobs.state.getString("lastCheck/tablet",null));
    File trace=new File(jobs.work,BackupTrace.FILE);
    assertTrue(trace.length()>0);
    boolean interrupted=false,complete=false;
    try (BufferedReader in=new BufferedReader(new FileReader(trace))) {
      for (String line;(line=in.readLine())!=null;) {
        assertFalse(line.contains("Kitchen") || line.contains("Changed after the snapshot"));
        interrupted|=line.contains("interrupted=true");
        complete|=line.contains("snapshot_rev=") && line.contains("live_rev=");
      }
    }
    assertTrue(interrupted && complete);
  }

  @Test public void exportFailureDoesNotBreakNativeVersionAndResumesWithoutNewSnapshot() throws Exception {
    BackupPlan plan=quietPlan();
    jobs.save(plan);
    drain();
    jobs.run(CLOSE,0);
    drain();
    File latest=new File(new File(root,jobs.state.getString("folder/tablet","")),"Latest");
    File block=new File(latest,"Sketches");
    assertTrue(block.createNewFile());
    plan.find(CLOSE).set("png",true);
    jobs.save(plan);
    drain();
    jobs.run(CLOSE,0);
    drain();
    assertNotNull(jobs.state.getString("exportError/tablet/png",null));
    assertTrue(jobs.needsRecovery());
    assertEquals(1,versions().size());
    assertTrue(block.renameTo(new File(latest,"block")));
    jobs=session();
    jobs.run(BackupJobs.OPEN,0);
    drain();
    assertNull(jobs.warning());
    assertFalse(jobs.needsRecovery());
    assertTrue(block.isDirectory() && block.list().length>0);
    assertEquals(1,versions().size());
  }

  @Test public void interruptedAssetPublicationRequiresMatchingStagedBytes() throws Exception {
    jobs.save(quietPlan());
    drain();
    jobs.run(CLOSE,0);
    drain();
    File folder=new File(root,jobs.state.getString("folder/tablet",""));
    File asset=new File(folder,"assets").listFiles(f->f.length()>0)[0];
    assertTrue(QaFixtureRule.owns(asset));
    long size=asset.length();
    File staged=new File(asset.getParentFile(),".pending-"+asset.getName()+"-81.tmp");
    assertTrue(asset.renameTo(staged));
    assertTrue(asset.createNewFile());
    try (RandomAccessFile bytes=new RandomAccessFile(staged,"rw")) {
      int b=bytes.read();
      bytes.seek(0);
      bytes.write(b^1);
      jobs.run(MANUAL,0);
      drain();
      assertNotNull(jobs.warning());
      assertEquals(0,asset.length());
      assertTrue(staged.isFile());
      bytes.seek(0);
      bytes.write(b);
    }
    jobs.run(BackupJobs.OPEN,0);
    drain();
    assertNull(jobs.state.getAll().toString(),jobs.warning());
    assertEquals(size,asset.length());
    assertFalse(staged.exists());
    assertEquals(2,versions().size());
    for (BackupEngine.Listing v : versions()) jobs.engine.verify(tablet,folder.getName(),v.id);
  }

  @Test public void corruptUnchangedVersionLosesItsVerifiedStatusAndRetries() throws Exception {
    jobs.save(quietPlan());
    drain();
    jobs.run(CLOSE,0);
    drain();
    String first=versions().get(0).id;
    File image=new File(new File(root,jobs.state.getString("folder/tablet","")),"gen/"+first+".sqlite");
    assertTrue(QaFixtureRule.owns(image) && image.length()>1024);
    try (RandomAccessFile bytes=new RandomAccessFile(image,"rw")) {
      bytes.seek(1024);
      int b=bytes.read();
      bytes.seek(1024);
      bytes.write(b^1);
    }
    jobs.run(LEAVE,0);
    drain();
    assertEquals("FAILED",jobs.state.getString("level/tablet",""));
    assertTrue(jobs.coverage(TABLET,jobs.live()).contains("Check failed"));
    assertNotNull(jobs.warning());
    assertTrue(jobs.needsRecovery());
    jobs.run(BackupJobs.RETRY,0);
    drain();
    assertNull(jobs.warning());
    assertEquals(2,versions().size());
    assertNotEquals(first,jobs.state.getString("lastCheck/tablet",""));
    assertEquals("VERIFIED",jobs.state.getString("level/tablet",""));
  }

  @Test public void removingDriveCancelsUnfinishedExportsAcrossRestart() throws Exception {
    BackupPlan p=quietPlan();
    Trigger rule=p.find(CLOSE);
    rule.set("card","card");
    rule.set("png",true);
    jobs.save(p);
    drain();
    String task=new org.json.JSONObject().put("options",rule.json).put("id","unfinished").toString();
    jobs.state.edit().putString("todo/card/png",task).putString("todo/card/readme",task)
        .putString("exportError/card/queue","disconnected").putLong("pngSince/card",1)
        .putBoolean("seen/card",true).commit();
    // A crash after saving the plan but before the asynchronous cleanup.
    rule.set("card","");
    jobs.state.edit().putString("plan",p.encode()).commit();
    jobs=new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc->{throw new AssertionError("Unexpected write to "+loc);});
    jobs.run(BackupJobs.OPEN,100);
    drain();
    assertFalse(jobs.needsRecovery());
    assertFalse(jobs.state.contains("pngSince/card"));
    assertNull(jobs.warning());
  }

  @Test public void trashSurvivesRebuildAndRefusesNameReuse() throws Exception {
    jobs.save(quietPlan());
    drain();
    jobs.run(CLOSE,0);
    drain();
    String before=ProjectDump.dump(sid);
    String key=jobs.key;
    ProjectRegistry registry=jobs.data.backupRegistry();
    try (ProjectRegistry.Connection held=jobs.data.db(sid)) {
      try { SurveyTrash.move(registry,sid,"Kitchen",key); fail("Active connection"); }
      catch (IOException expected) { assertTrue(expected.getMessage().contains("Close")); }
    }
    assertTrue(registry.id("Kitchen")>0);
    SurveyTrash.Entry moved=SurveyTrash.move(registry,sid,"Kitchen",key);
    assertTrue(registry.id("Kitchen")<=0);
    assertEquals(1,versions().size());
    jobs.data.closeDatabase();
    File catalog=new File(jobs.work,"catalog.sqlite");
    assertTrue(QaFixtureRule.owns(catalog) && catalog.renameTo(new File(jobs.work,"previous-catalog.sqlite")));
    folders.open();
    registry=TopoDroidApp.mData.backupRegistry();
    assertTrue(registry.id("Kitchen")<=0);
    SurveyTrash.Entry item=SurveyTrash.list(registry).get(0);
    assertEquals(moved.project,item.project);
    File conflict=new File(jobs.work,"Kitchen");
    assertTrue(conflict.mkdir());
    try { SurveyTrash.restore(registry,item); fail("Occupied name"); }
    catch (IOException expected) { assertTrue(expected.getMessage().contains("name")); }
    assertTrue(conflict.renameTo(new File(jobs.work,"Unrelated")));
    long returned=SurveyTrash.restore(registry,item);
    assertEquals(key,registry.localProjectKey(returned));
    assertTrue(SurveyTrash.list(registry).isEmpty());
    assertEquals(returned,folders.activate("Kitchen"));
    assertEquals(before,ProjectDump.dump(returned));
    assertEquals(1,versions().size());
  }
}
