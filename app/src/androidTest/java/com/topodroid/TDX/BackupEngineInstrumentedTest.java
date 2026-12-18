package com.topodroid.TDX;

import android.os.Bundle;
import android.os.Environment;
import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import java.io.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class BackupEngineInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private File root;
  private long sid;
  private DataHelper data;
  private BackupEngine engine;
  private FileBackupTarget target;

  private ProjectDumpFixtures kitchen() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    sid = folders.importAsset("Kitchen");
    data = TopoDroidApp.mData;
    root = new File(QaFixtureRule.root(),"native backups");
    assertTrue(QaFixtureRule.owns(root) && root.mkdir());
    target = new FileBackupTarget(root);
    engine = new BackupEngine(SurveyBackup.staging(folders.app),new SurveyBackup(data,sid),BuildConfig.VERSION_NAME);
    return folders;
  }

  private static class Destination implements BackupTarget {
    final BackupTarget delegate;
    Destination(BackupTarget target) { delegate = target; }
    @Override public String location() { return delegate.location(); }
    @Override public long available() throws IOException { return delegate.available(); }
    @Override public long size(String path) throws IOException { return delegate.size(path); }
    @Override public String[] list(String path) throws IOException { return delegate.list(path); }
    @Override public InputStream open(String path) throws IOException { return delegate.open(path); }
    @Override public void writeNew(String path, InputStream in) throws IOException { delegate.writeNew(path,in); }
  }

  private interface Operation { void run() throws Exception; }

  private static void fails(String part, Operation operation) throws Exception {
    try { operation.run(); fail("Expected failure: " + part); }
    catch (IOException expected) { assertTrue(expected.toString(),expected.getMessage().contains(part)); }
  }

  private static void flip(File file) throws IOException {
    assertTrue(QaFixtureRule.owns(file));
    try (RandomAccessFile out = new RandomAccessFile(file,"rw")) {
      int v = out.readUnsignedByte();
      out.seek(0);
      out.writeByte(v^1);
    }
  }

  private static void cleanDiagnostic(File owned, File file) throws IOException {
    File canonical = file.getCanonicalFile();
    if (!canonical.equals(file) || !(file.equals(owned) || file.getPath().startsWith(owned.getPath()+File.separator)))
      throw new IOException("Outside diagnostic folder: "+file);
    if (file.isDirectory()) {
      File[] files = file.listFiles();
      if (files==null) throw new IOException("Cannot list "+file);
      for (File child : files) cleanDiagnostic(owned,child);
    }
    if (!file.delete()) throw new IOException("Cannot remove diagnostic file "+file);
  }

  @Test @TestTier(TestTier.Tier.DIAGNOSTIC)
  public void measureFieldExports() throws Exception {
    ProjectDumpFixtures folders=kitchen();
    Map<String,File> drives=BackupPlan.cards(folders.app);
    String card=drives.isEmpty()?null:drives.keySet().iterator().next();
    File tablet=new File(root,"tablet");
    assertTrue(QaFixtureRule.owns(tablet) && tablet.mkdir());
    File owned=null;
    if (card!=null) {
      File documents=drives.get(card).getParentFile().getCanonicalFile();
      assertTrue(Environment.isExternalStorageRemovable(documents));
      assertEquals(Environment.DIRECTORY_DOCUMENTS,documents.getName());
      owned=new File(documents,"backup-qa-"+UUID.randomUUID());
      assertTrue(owned.mkdirs());
    }
    final File target=owned;
    try {
      StringBuilder report=new StringBuilder();
      File evidence=folders.app.getExternalFilesDir("test-artifacts");
      for (String name : new String[]{"Kitchen","Demo"}) {
        if (!name.equals("Kitchen")) sid=folders.importAsset(name);
        BackupJobs jobs=new BackupJobs(folders.app,data,sid,loc ->
            new FileBackupTarget(BackupPlan.TABLET.equals(loc)?tablet:target));
        try {
          jobs.state.edit().clear().commit();
          BackupPlan plan=jobs.plan();
          for (BackupPlan.Trigger t : plan.triggers) if (card!=null) t.set("card",card);
          jobs.save(plan);
          long baseline=dispatchProbe();
          if (name.equals("Demo")) {
            try (ProjectRegistry.Connection p=data.db(sid)) {
              DrawingCommandManager manager=new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Demo-Demop");
              manager.openSketch(p.store,data.getPlotInfo(sid,"Demop").id,"Demo");
              try { timeCaptures(manager,"idle",report); }
              finally { manager.closeSketch(); }
            }
          }
          jobs.run(BackupJobs.TICK,600000);
          // Time a real measurement commit and main-loop response while the large
          // fixture is rendering. The first backup must still contain the old count.
          int count=data.selectSurveyShots(sid).size();
          long edit=System.nanoTime();
          long shot=data.insertDistoXShot(sid,-1,4.1,10,3,0,1,0,"02:00:00:00:00:01",5);
          assertTrue(shot>0);
          data.updateShotName(shot,sid,"QA1","QA2");
          report.append(name+" shotMs="+(System.nanoTime()-edit)/1000000+" idleUiMaxMs="+baseline+
              " exportUiMaxMs="+dispatchProbe()+"\n");
          if (name.equals("Demo")) timeStroke(report);
          WeekendBackupInstrumentedTest.waitForFiles(jobs);
          assertNull(jobs.state.getAll().toString(),jobs.warning());
          for (String loc : jobs.locations()) {
            FileBackupTarget where=jobs.destinations.get(loc);
            File latest=new File(new File(where.location(),jobs.state.getString("folder/"+loc,"")),"Latest");
            assertTrue(new File(latest,"README.txt").isFile());
            assertTrue(new File(latest,name+".csv").isFile());
            assertEquals(count,jobs.engine.list(where,latest.getParentFile().getName()).get(0).manifest.summary.shots);
            assertTrue(new File(latest,"Sketches").list().length>0);
            if (BackupPlan.TABLET.equals(loc)) {
              for (File png : new File(latest,"Sketches").listFiles()) {
                if (png.getName().endsWith(".png")) checkPng(png,evidence,name);
              }
            }
            report.append(name+" "+loc+" nativeMs="+jobs.state.getLong("duration/"+loc,-1)
                +" exportsMs="+jobs.state.getLong("exportDuration/"+loc,-1)+"\n");
          }
          Bundle progress=new Bundle();
          progress.putString("stream","Checked "+name+" first snapshot and exports\n");
          InstrumentationRegistry.getInstrumentation().sendStatus(0,progress);
          jobs.run(BackupJobs.TICK,1200000);
          long start=System.nanoTime();
          jobs.run(BackupJobs.TICK,4200000);
          report.append("hourlyMs="+(System.nanoTime()-start)/1000000+"\n");
          WeekendBackupInstrumentedTest.waitForFiles(jobs);
          assertNull(jobs.state.getAll().toString(),jobs.warning());
          for (String loc : jobs.locations()) {
            FileBackupTarget where=jobs.destinations.get(loc);
            List<BackupEngine.Listing> versions=jobs.engine.list(where,jobs.state.getString("folder/"+loc,""));
            assertEquals(2,versions.size());
            assertEquals(count+1,versions.get(0).manifest.summary.shots);
          }
          assertTrue(QaFixtureRule.owns(new File(jobs.work,name)));
          ProjectRegistry registry=data.backupRegistry();
          SurveyTrash.Entry item=SurveyTrash.move(registry,sid,name,jobs.key);
          assertTrue(registry.id(name)<=0);
          sid=SurveyTrash.restore(registry,item);
          assertEquals(sid,folders.activate(name));
          assertEquals(count+1,data.selectSurveyShots(sid).size());
          report.append(name+" Trash round trip passed\n");
        } finally { jobs.state.edit().clear().commit(); }
      }
      ProjectDumpFixtures.write(new File(evidence,"field-backup-timings.txt"),
          report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
      BackupTrace.awaitWrites();
      File trace=new File(ProjectRegistry.workFolder(),BackupTrace.FILE);
      assertTrue(QaFixtureRule.owns(trace));
      try (InputStream in=new FileInputStream(trace); OutputStream out=new FileOutputStream(new File(evidence,"backup-events.tsv"))) {
        ProjectDumpFixtures.copy(in,out);
      }
    } finally { if (owned!=null) cleanDiagnostic(owned,owned); }
  }

  private static void timeCaptures(DrawingCommandManager manager,String mode,StringBuilder report) throws Exception {
    report.append("Demo ").append(mode).append(" captureMs=");
    for (int i=0;i<5;i++) {
      long start=System.nanoTime();
      int size=manager.captureSketch().size();
      long elapsed=System.nanoTime()-start;
      assertTrue(size>=417);
      report.append(String.format(Locale.US," %.2f",elapsed/1e6));
    }
    report.append("\n");
  }

  private void timeStroke(StringBuilder report) throws Exception {
    try (ProjectRegistry.Connection p=data.db(sid)) {
      DrawingCommandManager manager=new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Demo-Demop");
      manager.openSketch(p.store,data.getPlotInfo(sid,"Demop").id,"Demo");
      try {
        DrawingLinePath line=new DrawingLinePath(BrushManager.getLineWallIndex(),manager.scrapIndex());
        line.addStartPoint(100,120);
        line.addPoint(103,121);
        long revision=p.store.revision(),start=BackupTrace.now();
        manager.addCommand(line);
        manager.sketchChanged();
        while (p.store.revision()==revision && BackupTrace.now()-start<5000) Thread.sleep(10);
        assertTrue("Stroke saved during export",p.store.revision()>revision);
        report.append("Demo strokeThroughCommitMs="+(BackupTrace.now()-start)+"\n");
        timeCaptures(manager,"export",report);
      } finally { manager.closeSketch(); }
    }
  }

  private static void checkPng(File file,File evidence,String fixture) throws Exception {
    android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
    options.inJustDecodeBounds=true;
    android.graphics.BitmapFactory.decodeFile(file.getPath(),options);
    assertTrue(options.outWidth>0 && options.outHeight>0);
    if (!evidence.isDirectory()) assertTrue(evidence.mkdirs());
    options.inSampleSize=1;
    while (Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1024)
      options.inSampleSize*=2;
    options.inJustDecodeBounds=false;
    android.graphics.Bitmap sample=android.graphics.BitmapFactory.decodeFile(file.getPath(),options);
    assertNotNull(file.getName(),sample);
    try (OutputStream out=new FileOutputStream(new File(evidence,fixture+"-"+file.getName()))) {
      assertTrue(sample.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out));
    } finally { sample.recycle(); }
  }

  private static long dispatchProbe() throws Exception {
    long worst=0;
    for (int i=0;i<16;i++) {
      long start=System.nanoTime();
      InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {});
      worst=Math.max(worst,(System.nanoTime()-start)/1000000);
      Thread.sleep(16);
    }
    return worst;
  }

  @Test @TestTier(TestTier.Tier.DIAGNOSTIC)
  public void measureRemovableBackup() throws Exception {
    ProjectDumpFixtures folders = kitchen();
    // Exercise the production restore flow with both sides confined to this diagnostic.
    File tablet=new File(root,"tablet");
    assertTrue(QaFixtureRule.owns(tablet) && tablet.mkdir());
    data.closeDatabase();
    data=TopoDroidApp.mData=new DataHelper(folders.app) {
      @Override SurveyBackup restoreLocal() {
        return new SurveyBackup(this,-1) {
          @Override public FileBackupTarget tablet() throws IOException {
            assertTrue(QaFixtureRule.owns(tablet));
            return new FileBackupTarget(tablet);
          }
        };
      }
    };
    assertEquals(sid,folders.activate("Kitchen"));
    boolean physical = "true".equals(InstrumentationRegistry.getArguments().getString("qa_physical"));
    File base = root;
    if (physical) {
      base = null;
      for (File dir : folders.app.getExternalFilesDirs(null)) {
        if (dir!=null && Environment.isExternalStorageRemovable(dir) &&
            Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(dir)) && dir.canWrite()) {
          base = dir;
          break;
        }
      }
      assertNotNull("Insert a writable removable SD card for this diagnostic",base);
    }
    File owned = new File(base.getCanonicalFile(),"backup-qa-"+UUID.randomUUID());
    assertTrue(owned.mkdir());
    try {
      FileBackupTarget card = new FileBackupTarget(owned);
      String measurements = "removable="+Environment.isExternalStorageRemovable(owned)+"\n";
      measurements += measure(folders,card,"Kitchen",true);
      sid = folders.importAsset("Demo");
      measurements += measure(folders,card,"Demo",false);
      File evidence = folders.app.getExternalFilesDir("test-artifacts");
      assertNotNull(evidence);
      ProjectDumpFixtures.write(new File(evidence,"backup-timings.txt"),
          measurements.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    } finally { cleanDiagnostic(owned,owned); }
  }

  private String measure(ProjectDumpFixtures folders,FileBackupTarget card,String name,boolean extraPhoto)
      throws Exception {
    engine = new BackupEngine(SurveyBackup.staging(folders.app),new SurveyBackup(data,sid),BuildConfig.VERSION_NAME);
    RestoreEngine restores=data.restoreEngine();
    RestoreEngine.Review review;
    String timings,expected;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      if (extraPhoto)
        new AssetStore(p.store).put(new ByteArrayInputStream(new byte[4*1024*1024]),AssetStore.PHOTO,"jpg",null);
      File image = File.createTempFile("qa-snapshot-", ".sqlite",folders.app.getCacheDir());
      long captureMs,bytes;
      try {
        long capture = System.nanoTime();
        p.store.snapshotTo(image);
        captureMs = (System.nanoTime()-capture)/1000000;
        bytes = image.length();
      } finally { assertTrue(image.delete()); }
      BackupHistory history = BackupHistory.forProject(engine,p.store,card);
      BackupRetention.Rule interval = new BackupRetention.Rule("interval");
      expected=ProjectDump.dump(sid);
      long start = System.nanoTime();
      BackupEngine.Version one = history.capture(p.store,true,true,false,interval);
      long first = System.nanoTime();
      assertEquals(BackupEngine.Level.VERIFIED,one.level);
      SurveyAssets.writeNote(name,"card test",false);
      long next = System.nanoTime();
      BackupEngine.Version two = history.capture(p.store,true,true,false,interval);
      long written = System.nanoTime();
      assertEquals(BackupEngine.Level.WRITTEN,two.level);
      history.verify(two.manifest);
      long checked = System.nanoTime();
      assertEquals(BackupEngine.Level.VERIFIED,history.status(two.manifest).level);
      history.pin(one.manifest,BackupHistory.Pin.MANUAL);
      history = BackupHistory.forProject(engine,p.store,card);
      assertTrue(history.status(one.manifest).pins.contains(BackupHistory.Pin.MANUAL));
      assertTrue(history.estimate().generations.isEmpty());
      history.unpin(one.manifest,true);
      assertTrue(history.status(one.manifest).pins.isEmpty());
      assertEquals(one.manifest.assetCount(),card.list(one.folder+"/assets").length);
      assertEquals(2,engine.list(card,one.folder).size());
      String restoredName = name+"-card-copy";
      assertTrue(QaFixtureRule.owns(ProjectRegistry.file(ProjectRegistry.workFolder(),restoredName)));
      review = restores.inspect(card,one.folder,one.manifest.generation);
      long restoreStart = System.nanoTime();
      RestoreEngine.Copy copy = restores.restoreCopy(review,restoredName,false);
      long restored = System.nanoTime();
      assertNotEquals(one.manifest.projectId,copy.projectId);
      assertEquals(1,restores.history(review).size());
      assertEquals(two.manifest.revision,p.store.revision());
      try (ProjectRegistry.Connection reopened = data.db(copy.sid)) {
        assertEquals(one.manifest.summary.shots,new SurveyBackup(data,copy.sid).summarize(reopened.database).shots);
        AssetStore store = new AssetStore(reopened.store);
        try (android.database.Cursor files = reopened.database.rawQuery("SELECT id FROM asset_live",null)) {
          assertEquals(one.manifest.assetCount(),files.getCount());
          while (files.moveToNext()) assertTrue(store.verify(files.getLong(0)));
        }
      }
      timings="BACKUP_TIMINGS survey="+name+" snapshotBytes="+bytes
          +" snapshotMs="+captureMs+" firstVerifiedMs="+(first-start)/1000000
          +" reusedWriteMs="+(written-next)/1000000
          +" reusedVerifyMs="+(checked-written)/1000000+" restoreCopyMs="+(restored-restoreStart)/1000000
          +" assets="+one.manifest.assetCount();
    }
    File work=ProjectRegistry.workFolder();
    assertTrue(QaFixtureRule.owns(work) && QaFixtureRule.owns(ProjectRegistry.file(work,name)));
    assertEquals(sid,data.getSurveyId(name));
    long start=System.nanoTime();
    try (RestoreEngine.Prepared ready=restores.prepare(sid,review)) {
      long confirmed=System.nanoTime();
      ready.confirm();
      long done=System.nanoTime();
      timings+=" protectMs="+(confirmed-start)/1000000+" replaceMs="+(done-confirmed)/1000000+"\n";
      assertTrue(ready.beforeRestore.manifest.full());
      BackupHistory pins=new BackupHistory(engine,work,review.manifest.projectId,data.restoreLocal().tablet());
      assertTrue(pins.status(ready.beforeRestore.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE));
    }
    assertEquals(sid,folders.activate(name));
    assertEquals(expected,ProjectDump.dump(sid));
    assertEquals(2,restores.history(review).size());
    assertTrue(restores.history(review).get(0).inPlace);
    assertFalse(new File(work,"restore-pending.json").exists());
    Bundle result=new Bundle();
    result.putString("stream",timings);
    InstrumentationRegistry.getInstrumentation().sendStatus(0,result);
    return timings;
  }

  @Test public void fullBackupIncludesPendingStrokeAndReopensWithoutOriginal() throws Exception {
    ProjectDumpFixtures folders = kitchen();
    BackupEngine.Version result;
    String expected;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      DrawingCommandManager drawing = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      drawing.openSketch(p.store,data.getPlotInfo(sid,"mainp").id,"Kitchen");
      try {
        DrawingLinePath line = FoundationFolderInstrumentedTest.wall(drawing);
        assertEquals(0,line.itemId());
        result = engine.create(p.store,target,true,true,true);
        assertTrue(line.itemId()>0);
        assertEquals(BackupEngine.Level.VERIFIED,result.level);
        assertFalse(result.pendingCapture);
        assertEquals(p.store.revision(),result.manifest.revision);
        assertTrue(result.manifest.full());
        assertTrue(result.manifest.assetCount()>0);
        assertTrue(result.manifest.summary.populated.size()>0);
        expected = ProjectDump.dump(sid);
      } finally { drawing.closeSketch(); }
      SurveyAssets.writeNote("Kitchen","newer than backup",false);
      assertTrue(p.store.revision()>result.manifest.revision);
    }
    File copy = new File(folders.switchFolder("isolated-copy"),"Kitchen");
    assertTrue(new File(copy,"assets").mkdirs());
    assertEquals(1,engine.list(target,result.folder).size());
    BackupManifest checked = engine.verify(target,result.folder,result.manifest.generation);
    assertEquals(result.manifest.projectId,checked.projectId);
    File history = new File(root,result.folder);
    FoundationFolderInstrumentedTest.copyFile(new File(history,"gen/"+checked.generation+".sqlite"),
        new File(copy,ProjectStore.FILE_NAME));
    for (File file : new File(history,"assets").listFiles())
      FoundationFolderInstrumentedTest.copyFile(file,new File(copy,"assets/"+file.getName()));
    folders.open();
    long copyId = TopoDroidApp.mData.getSurveyId("Kitchen");
    assertTrue(copyId>0);
    assertEquals(expected,ProjectDump.dump(copyId));
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(copyId)) {
      AssetStore store = new AssetStore(p.store);
      try (android.database.Cursor assets = p.database.rawQuery("SELECT id FROM asset WHERE deleted=0",null)) {
        while (assets.moveToNext()) assertTrue(store.verify(assets.getLong(0)));
      }
    }
  }

  @Test public void rechecksReusedAssetsAndDistinguishesDeliberateExclusions() throws Exception {
    kitchen();
    try (ProjectRegistry.Connection p = data.db(sid)) {
      AssetStore store = new AssetStore(p.store);
      long photo = store.put(new ByteArrayInputStream(new byte[]{4,5,6}),AssetStore.PHOTO,"jpg",null);
      BackupEngine.Version one = engine.create(p.store,target,true,true,true);
      File old = new File(root,one.folder+"/assets/"+store.file(photo).getName());
      flip(old);
      SurveyAssets.writeNote("Kitchen","after first",false);
      List<String> writes = new ArrayList<>();
      Destination counted = new Destination(target) {
        @Override public void writeNew(String path, InputStream in) throws IOException {
          writes.add(path); super.writeNew(path,in);
        }
      };
      BackupEngine.Version two = engine.create(p.store,counted,true,true,false);
      assertEquals(BackupEngine.Level.WRITTEN,two.level);
      assertEquals(2,writes.size());
      assertTrue(writes.get(1).endsWith(".json"));
      try { engine.verify(target,two.folder,two.manifest.generation); fail(); }
      catch (BackupEngine.FileProblems problems) {
        assertTrue(problems.essential.isEmpty());
        assertEquals(Collections.singletonList("assets/"+old.getName()),problems.optionalMedia);
      }
      SurveyAssets.writeNote("Kitchen","after second",false);
      fails(old.getName(),()->engine.create(p.store,target,true,true,true));
      SurveyAssets.writeNote("Kitchen","without photos",false);
      BackupEngine.Version limited = engine.create(p.store,target,false,true,true);
      assertFalse(limited.manifest.full());
      assertTrue(limited.manifest.complete());
      assertTrue(limited.manifest.omittedCount()>0);
      assertEquals(BackupEngine.Level.VERIFIED,limited.level);
      flip(old);
      engine.verify(target,one.folder,one.manifest.generation);
      File db = new File(root,two.folder+"/gen/"+two.manifest.generation+".sqlite");
      flip(db);
      fails(db.getName(),()->engine.verify(target,two.folder,two.manifest.generation));
    }
  }

  @Test public void interruptedPublicationAndInvalidManifestNeverReplaceEarlierVersion() throws Exception {
    kitchen();
    try (ProjectRegistry.Connection p = data.db(sid)) {
      BackupEngine.Version good = engine.create(p.store,target,true,true,true);
      SurveyAssets.writeNote("Kitchen","second",false);
      Destination full = new Destination(target) {
        @Override public long available() { return 0; }
      };
      fails("space",()->engine.create(p.store,full,true,true,false));
      Destination interrupted = new Destination(target) {
        @Override public void writeNew(String path,InputStream in) throws IOException {
          if (path.endsWith(".json")) throw new IOException("card disconnected");
          super.writeNew(path,in);
        }
      };
      fails("card disconnected",()->engine.create(p.store,interrupted,true,true,false));
      List<BackupEngine.Listing> entries = engine.list(target,good.folder);
      assertEquals(2,entries.size());
      int broken = 0;
      for (BackupEngine.Listing e : entries) if (e.problem!=null) ++broken;
      assertEquals(1,broken);
      SurveyAssets.writeNote("Kitchen","third",false);
      BackupEngine.Version next = engine.create(p.store,target,true,true,true);
      File manifest = new File(root,next.folder+"/"+next.manifest.manifestPath());
      byte[] bytes;
      try (InputStream in = new FileInputStream(manifest); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        ProjectDumpFixtures.copy(in,out);
        bytes = out.toByteArray();
      }
      org.json.JSONObject obj = new org.json.JSONObject(new String(bytes,"UTF-8"));
      obj.put("future_key",1);
      ProjectDumpFixtures.write(manifest,obj.toString().getBytes("UTF-8"));
      engine.verify(target,next.folder,next.manifest.generation);
      obj.put("schema_version",Integer.MAX_VALUE);
      ProjectDumpFixtures.write(manifest,obj.toString().getBytes("UTF-8"));
      fails("unsupported schema",()->engine.verify(target,next.folder,next.manifest.generation));
      obj.put("schema_version",next.manifest.schema);
      obj.getJSONObject("summary").put("shots",next.manifest.summary.shots+1);
      ProjectDumpFixtures.write(manifest,obj.toString().getBytes("UTF-8"));
      fails("summary",()->engine.verify(target,next.folder,next.manifest.generation));
      obj.getJSONObject("summary").put("shots",next.manifest.summary.shots);
      obj.getJSONObject("snapshot").put("file","../project.sqlite");
      ProjectDumpFixtures.write(manifest,obj.toString().getBytes("UTF-8"));
      fails("snapshot path",()->engine.verify(target,next.folder,next.manifest.generation));
      ProjectDumpFixtures.write(manifest,new byte[]{'{'});
      fails("manifest",()->engine.verify(target,next.folder,next.manifest.generation));
      engine.verify(target,good.folder,good.manifest.generation);
    }
  }

  @Test public void snapshotKeepsItsRevisionAndBothSymbolDefinitionsSurvive() throws Exception {
    ProjectDumpFixtures folders = kitchen();
    File symbol = new File(QaFixtureRule.root(),"example-symbol");
    ProjectDumpFixtures.write(symbol,new byte[]{1,2,3});
    SurveyBackup survey = new SurveyBackup(data,sid);
    BackupEngine.Source source = new BackupEngine.Source() {
      @Override public BackupSummary summarize(io.requery.android.database.sqlite.SQLiteDatabase snapshot)
          throws IOException { return survey.summarize(snapshot); }
      @Override public boolean pendingCapture() { return survey.pendingCapture(); }
      @Override public File definition(String kind,String name) { return symbol; }
    };
    engine = new BackupEngine(SurveyBackup.staging(folders.app),source,BuildConfig.VERSION_NAME);
    try (ProjectRegistry.Connection p = data.db(sid)) {
      long before = p.store.revision();
      Destination concurrent = new Destination(target) {
        @Override public void writeNew(String path, InputStream in) throws IOException {
          if (path.endsWith(".json")) SurveyAssets.writeNote("Kitchen","committed during backup",false);
          super.writeNew(path,in);
        }
      };
      BackupEngine.Version first = engine.create(p.store,concurrent,true,true,true);
      assertEquals(before,first.manifest.revision);
      assertTrue(before<p.store.revision());
      String symbols = first.folder+"/symbols";
      String[] kinds = target.list(symbols);
      assertTrue(kinds.length>0);
      String directory = symbols+"/"+kinds[0];
      String original = target.list(directory)[0];
      ProjectDumpFixtures.write(symbol,new byte[]{1,2,4});
      BackupEngine.Version second = engine.create(p.store,target,true,true,true);
      assertEquals(p.store.revision(),second.manifest.revision);
      assertEquals(2,target.list(directory).length);
      engine.verify(target,first.folder,first.manifest.generation);
      flip(new File(root,directory+"/"+original));
      fails(original,()->engine.verify(target,first.folder,first.manifest.generation));
      engine.verify(target,second.folder,second.manifest.generation);
    }
  }

  @Test public void missingRequiredFilesNeverCountAsOptionalOrVerified() throws Exception {
    kitchen();
    try (ProjectRegistry.Connection p = data.db(sid)) {
      AssetStore assets = new AssetStore(p.store);
      long ref = assets.put(new ByteArrayInputStream(new byte[]{1,2,3}),AssetStore.REFERENCE_IMAGE,"png",null);
      File source = assets.file(ref);
      assertTrue(QaFixtureRule.owns(source) && source.delete());
      BackupEngine.Version pending = engine.create(p.store,target,false,false,true);
      assertEquals(BackupEngine.Level.INCOMPLETE,pending.level);
      assertFalse(pending.manifest.complete());
      assertNotNull(engine.list(target,pending.folder).get(0).problem);
      fails("pending assets",()->engine.verify(target,pending.folder,pending.manifest.generation));
      ProjectDumpFixtures.write(source,new byte[]{1,2,3});
      SurveyAssets.writeNote("Kitchen","now available",false);
      flip(source);
      fails(source.getName(),()->engine.create(p.store,target,false,false,true));
      assertEquals(-1,target.size(pending.folder+"/assets/"+source.getName()));
      flip(source);
      BackupEngine.Version complete = engine.create(p.store,target,false,false,true);
      assertEquals(BackupEngine.Level.VERIFIED,complete.level);
      assertEquals(pending.manifest.assetCount()+1,complete.manifest.assetCount());
      assertEquals(3,target.size(complete.folder+"/assets/"+source.getName()));
    }
  }

  @Test public void repeatedRevisionPreservesBothEarlierAndInterruptedGenerations() throws Exception {
    kitchen();
    try (ProjectRegistry.Connection p=data.db(sid)) {
      BackupEngine.Version first=engine.create(p.store,target,true,true,true);
      List<String> occupied=new ArrayList<>();
      Destination collision=new Destination(target) {
        @Override public long size(String path) throws IOException {
          if (path.endsWith(".json") && occupied.isEmpty() && super.size(path)==-1) {
            // A stranded manifest occupies the next otherwise available timestamp.
            occupied.add(path);
            super.writeNew(path,new ByteArrayInputStream(new byte[]{1}));
          }
          return super.size(path);
        }
      };
      BackupEngine.Version later=engine.create(p.store,collision,true,true,true);
      assertEquals(1,occupied.size());
      assertEquals(1,target.size(occupied.get(0)));
      assertEquals(first.manifest.revision,later.manifest.revision);
      assertNotEquals(first.manifest.generation,later.manifest.generation);
      engine.verify(target,first.folder,first.manifest.generation);
      engine.verify(target,later.folder,later.manifest.generation);
    }
  }

  @Test public void reuseHistoryByFullIdentityAndCopyOnlyTheNewPhoto() throws Exception {
    kitchen();
    try (ProjectRegistry.Connection p = data.db(sid)) {
      BackupEngine.Version first = engine.create(p.store,target,true,true,true);
      String suffix = " ["+first.manifest.projectId.substring(0,8)+"]";
      String oldName = "Older name"+suffix;
      File previous = new File(root,oldName);
      assertTrue(QaFixtureRule.owns(previous) && new File(root,first.folder).renameTo(previous));
      // Unowned lookalike with an interrupted generation must never receive this project's files.
      File other = new File(root,first.folder+"/gen/"+first.manifest.generation+".json");
      ProjectDumpFixtures.write(other,new byte[]{'{'});
      AssetStore assets = new AssetStore(p.store);
      long added = assets.put(new ByteArrayInputStream(new byte[]{7,8,9}),AssetStore.PHOTO,"jpg",null);
      List<String> written = new ArrayList<>();
      Destination counted = new Destination(target) {
        @Override public void writeNew(String path,InputStream in) throws IOException {
          written.add(path);
          super.writeNew(path,in);
        }
      };
      BackupEngine.Version second = engine.create(p.store,counted,true,true,true);
      assertEquals(oldName,second.folder);
      assertEquals(3,written.size());
      assertEquals(oldName+"/assets/"+assets.file(added).getName(),written.get(0));
      assertEquals(1,other.length());
      engine.verify(target,oldName,first.manifest.generation);
      assertTrue(QaFixtureRule.owns(new File(root,written.get(0))) && new File(root,written.get(0)).delete());
      fails(assets.file(added).getName(),()->engine.verify(target,oldName,second.manifest.generation));
      engine.verify(target,oldName,first.manifest.generation);
    }
  }
}
