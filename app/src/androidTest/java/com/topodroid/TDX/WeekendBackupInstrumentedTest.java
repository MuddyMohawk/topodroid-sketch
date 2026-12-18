package com.topodroid.TDX;

import android.graphics.BitmapFactory;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.topodroid.TDX.BackupPlan.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class WeekendBackupInstrumentedTest {
  @Rule public final QaFixtureRule fixture=new QaFixtureRule();

  private static File directory(String name) throws IOException {
    File path=new File(QaFixtureRule.root(),name);
    assertTrue(QaFixtureRule.owns(path) && path.mkdir());
    return path;
  }
  static void waitForFiles(BackupJobs jobs) throws Exception {
    FieldExports.WORKER.submit(() -> {}).get(110,TimeUnit.SECONDS);
    for (String key : jobs.state.getAll().keySet())
      if (key.startsWith("exportError/")) fail(key+" "+jobs.state.getString(key,""));
  }

  @Test public void defaultsAndFrozenOutputs() throws Exception {
    ProjectDumpFixtures folders=new ProjectDumpFixtures();
    long sid=folders.importAsset("Kitchen");
    File root=directory("tablet");
    FileBackupTarget tablet=new FileBackupTarget(root);
    BackupJobs jobs=new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc -> tablet);
    try {
      jobs.state.edit().clear().commit();
      BackupPlan p=jobs.plan();
      assertEquals(4,p.triggers.size());
      assertEquals(10,p.triggers.get(0).minutes());
      for (Trigger t : p.triggers) {
        assertTrue(t.full() && t.on("enabled") && t.on("datSplays") && t.on("grid") && t.on("legs")
            && t.on("transparent") && t.on("stations") && t.on("bar") && t.on("north"));
        assertFalse(t.on("pin") || t.on("splays") || t.on("prefix") || t.on("swap"));
        assertEquals(Collections.singletonList(TABLET),t.destinations());
        assertEquals(10,t.rule().newest);
        assertEquals(30,t.rule().days);
        for (String format : FORMATS) assertTrue(t.on(format));
      }
      jobs.run(BackupJobs.TICK,599999);
      assertEquals(0,root.list().length);
      jobs.run(BackupJobs.TICK,600000);
      waitForFiles(jobs);
      assertNull(jobs.state.getAll().toString(),jobs.warning());
      BackupHistory h=new BackupHistory(jobs.engine,jobs.work,jobs.owner(),tablet);
      File latest=new File(new File(root,h.folder()),"Latest");
      for (String name : new String[]{"Kitchen.csv","Kitchen-raw.csv","Kitchen.dat","Notes.txt","README.txt"})
        assertTrue(name,new File(latest,name).isFile());
      try (InputStream in=new FileInputStream(new File(latest,"README.txt"))) {
        for (int b;(b=in.read())!=-1;) assertTrue(b<128);
      }
      File[] images=new File(latest,"Sketches").listFiles();
      assertNotNull(images);
      assertTrue(images.length>0);
      for (File image : images) {
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(image.getPath(),o);
        assertTrue(o.outWidth>0 && o.outHeight>0);
      }
      long modified=images[0].lastModified();
      jobs.run(CLOSE,700000);
      jobs.run(LEAVE,710000);
      waitForFiles(jobs);
      assertEquals(modified,images[0].lastModified());
      List<BackupEngine.Listing> versions=jobs.engine.list(tablet,h.folder());
      assertEquals(1,versions.size());
      BackupManifest m=versions.get(0).manifest;
      assertEquals(BackupEngine.Level.VERIFIED,h.status(m).level);
      assertEquals(3,h.status(m).rules.size());
      assertTrue(h.status(m).pins.isEmpty());
      RestoreEngine r=jobs.data.restoreEngine();
      RestoreEngine.Review review=r.inspect(tablet,h.folder(),m.generation);
      RestoreEngine.Copy copy=r.restoreCopy(review,r.suggestName(review),false);
      assertNotEquals(sid,copy.sid);
      assertEquals(copy.projectId,r.history(review).get(0).projectId);
    } finally { jobs.state.edit().clear().commit(); }
  }

  @Test public void missingDriveAndDifferentScopesRecoverIndependently() throws Exception {
    ProjectDumpFixtures folders=new ProjectDumpFixtures();
    long sid=folders.importAsset("Kitchen");
    FileBackupTarget tablet=new FileBackupTarget(directory("tablet"));
    FileBackupTarget card=new FileBackupTarget(directory("card"));
    boolean[] mounted={false};
    BackupJobs jobs=new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc -> {
      if (loc.equals(TABLET)) return tablet;
      if (!mounted[0]) throw new IOException("No card");
      return card;
    });
    try {
      jobs.state.edit().clear().commit();
      BackupPlan plan=new BackupPlan();
      for (Trigger t : plan.triggers) for (String f : FORMATS) t.set(f,false);
      Trigger interval=plan.triggers.get(0);
      interval.set("photos",false);
      interval.set("minutes",2);
      interval.set("card","A");
      jobs.save(plan);
      jobs.run(BackupJobs.TICK,120000);
      waitForFiles(jobs);
      assertNotNull(jobs.warning());
      BackupHistory h=new BackupHistory(jobs.engine,jobs.work,jobs.owner(),tablet);
      assertFalse(jobs.engine.list(tablet,h.folder()).get(0).manifest.photos);
      mounted[0]=true;
      jobs.run(BackupJobs.OPEN,130000);
      waitForFiles(jobs);
      assertNull(jobs.state.getAll().toString(),jobs.warning());
      assertEquals(1,jobs.engine.list(card,h.folder()).size());
      jobs.run(CLOSE,140000);
      waitForFiles(jobs);
      assertEquals(2,jobs.engine.list(tablet,h.folder()).size());
      assertEquals(1,jobs.engine.list(card,h.folder()).size());
      jobs.state.edit().putLong("pngSince/A",0).putLong("active",1799999).apply();
      assertNull(jobs.warning());
      jobs.state.edit().putLong("active",1800000).apply();
      assertEquals("PNG overdue",jobs.warning());
    } finally { jobs.state.edit().clear().commit(); }
  }

  @Test public void clockCheckAndUnchangedVersionsAreIndependentOfFiles() throws Exception {
    ProjectDumpFixtures folders=new ProjectDumpFixtures();
    long sid=folders.importAsset("Kitchen");
    File root=directory("tablet");
    FileBackupTarget tablet=new FileBackupTarget(root);
    BackupJobs jobs=new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc -> tablet);
    try {
      jobs.state.edit().clear().commit();
      BackupPlan plan=jobs.plan();
      Trigger other=new Trigger(INTERVAL);
      other.set("minutes",20);
      plan.triggers.add(other);
      for (Trigger t : plan.triggers) t.set("png",false);
      jobs.save(plan);
      jobs.run(BackupJobs.TICK,600000);
      waitForFiles(jobs);
      SurveyAssets.writeNote("Kitchen","Overlapping triggers",false);
      jobs.run(BackupJobs.TICK,1200000);
      waitForFiles(jobs);
      BackupHistory history=new BackupHistory(jobs.engine,jobs.work,jobs.owner(),tablet);
      List<BackupEngine.Listing> versions=jobs.engine.list(tablet,history.folder());
      assertEquals(2,versions.size());
      BackupManifest last=versions.get(0).manifest;
      assertEquals(2,history.status(last).rules.size());
      assertEquals(BackupEngine.Level.WRITTEN,history.status(last).level);
      File notes=new File(new File(root,history.folder()),"Latest/Notes.txt");
      try (BufferedReader in=new BufferedReader(new FileReader(notes))) {
        assertEquals("Overlapping triggers",in.readLine());
      }
      jobs.run(BackupJobs.TICK,3600000);
      waitForFiles(jobs);
      assertEquals(2,jobs.engine.list(tablet,history.folder()).size());
      assertEquals(BackupEngine.Level.VERIFIED,history.status(last).level);
      assertTrue(history.status(last).pins.isEmpty());
      jobs.run(MANUAL,3600000);
      waitForFiles(jobs);
      assertEquals(3,jobs.engine.list(tablet,history.folder()).size());
    } finally { jobs.state.edit().clear().commit(); }
  }

  @Test public void storageListCanRecoverWithoutOriginalSurveyOrProtectionIndex() throws Exception {
    ProjectDumpFixtures folders=new ProjectDumpFixtures();
    long sid=folders.importAsset("Kitchen");
    File root=directory("tablet");
    FileBackupTarget target=new FileBackupTarget(root);
    BackupJobs jobs=new BackupJobs(folders.app,TopoDroidApp.mData,sid,loc -> target);
    String owner=jobs.owner();
    BackupEngine.Version saved;
    try (ProjectRegistry.Connection p=jobs.data.db(sid)) {
      BackupHistory history=BackupHistory.forProject(jobs.engine,p.store,target);
      saved=history.capture(p.store,true,true,true,new BackupRetention.Rule("manual"));
    }
    folders.switchFolder("blank");
    folders.open();
    BackupCatalog catalog=new BackupCatalog(TopoDroidApp.mData);
    catalog.scan(TABLET,root);
    assertEquals(1,catalog.surveys.size());
    BackupCatalog.Survey item=catalog.surveys.get(owner);
    assertEquals("Kitchen",item.name);
    assertTrue(item.bytes>0);
    assertEquals(saved.manifest.generation,item.newest.get(TABLET));
    RestoreEngine r=catalog.data.restoreEngine();
    RestoreEngine.Review review=r.inspect(target,item.folders.get(TABLET),item.newest.get(TABLET));
    RestoreEngine.Copy copy=r.restoreCopy(review,"Recovered",false);
    assertEquals(copy.sid,catalog.data.getSurveyId("Recovered"));
    assertEquals(saved.manifest.summary.shots,catalog.data.selectSurveyShots(copy.sid).size());
  }
}
