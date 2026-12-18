package com.topodroid.TDX;

import android.content.SharedPreferences;
import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static com.topodroid.TDX.FoundationFolderInstrumentedTest.number;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class RestoreSwapInstrumentedTest {
  @Rule public final QaFixtureRule fixture=new QaFixtureRule();
  private ProjectDumpFixtures folders;
  private DataHelper data;
  private File work,tablet,card;
  private long sid;
  private RestoreEngine engine;
  private RestoreEngine.Review selected;
  private String expected;
  private int stop;
  private boolean unavailable;

  private void open() throws Exception {
    if (TopoDroidApp.mData!=null) TopoDroidApp.mData.closeDatabase();
    TopoDroidApp.mData=null;
    data=new DataHelper(folders.app) {
      @Override SurveyBackup restoreLocal() {
        return new SurveyBackup(this,-1) {
          @Override public FileBackupTarget tablet() throws IOException {
            if (unavailable) throw new IOException("tablet unavailable");
            assertTrue(QaFixtureRule.owns(tablet));
            return new FileBackupTarget(tablet);
          }
          @Override public void installedStep(int step) throws IOException {
            if (step==stop) throw new IOException("interrupted at "+step);
          }
        };
      }
    };
    TopoDroidApp.mData=data;
    engine=data.restoreEngine();
  }

  private void setup(boolean legacy) throws Exception {
    folders=new ProjectDumpFixtures();
    work=folders.switchFolder("work");
    tablet=new File(QaFixtureRule.root(),"tablet");
    card=new File(QaFixtureRule.root(),"card");
    assertTrue(QaFixtureRule.owns(work) && tablet.mkdir() && card.mkdir());
    if (legacy) ProjectDumpFixtures.unpack(work,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    open();
    sid=legacy ? folders.activate("Kitchen") : folders.importAsset("Kitchen");
    assertTrue(sid>0);
    try (ProjectRegistry.Connection p=data.db(sid)) {
      p.database.execSQL("INSERT INTO local_state(key,value) VALUES('qa-local','stale')");
    }
    expected=ProjectDump.dump(sid);
    selected=save(sid,true);
    SurveyAssets.writeNote("Kitchen","work before restore",false);
  }

  private RestoreEngine.Review save(long id,boolean full) throws Exception {
    FileBackupTarget dest=new FileBackupTarget(card);
    try (ProjectRegistry.Connection p=data.db(id)) {
      BackupEngine.Version v=data.restoreLocal().engine(id).create(p.store,dest,full,full,true);
      return engine.inspect(dest,v.folder,v.manifest.generation);
    }
  }

  private BackupHistory history() throws Exception {
    return new BackupHistory(data.restoreLocal().engine(sid),work,selected.manifest.projectId,new FileBackupTarget(tablet));
  }

  private interface Action { void run() throws Exception; }
  private static void fails(String part,Action action) throws Exception {
    try { action.run(); fail("Expected rejection: "+part); }
    catch (IOException e) { assertTrue(e.toString(),e.toString().contains(part)); }
  }

  private File marker() { return new File(work,"restore-pending.json"); }
  private File original() {
    File[] old=new File(work,".replaced").listFiles();
    assertNotNull(old);
    assertEquals(1,old.length);
    return old[0];
  }

  private void check(BackupEngine.Version pin) throws Exception {
    assertFalse(marker().exists());
    assertEquals(1,Collections.frequency(data.selectAllSurveys(),"Kitchen"));
    assertEquals(sid,folders.activate("Kitchen"));
    assertEquals(expected,ProjectDump.dump(sid));
    assertTrue(history().status(pin.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE));
    try (SQLiteDatabase db=ProjectStore.openReader(new File(original(),ProjectStore.FILE_NAME))) {
      assertEquals("work before restore",SurveyAssets.note(db));
    }
    try (ProjectRegistry.Connection p=data.db(sid)) {
      assertEquals(0,number(p.database,"SELECT count(*) FROM local_state"));
      try (Cursor c=p.database.rawQuery("SELECT lower(hex(uuid)) FROM replica WHERE idx=(SELECT value FROM meta WHERE key='self_replica')",null)) {
        assertTrue(c.moveToFirst());
        assertNotEquals(selected.manifest.replicaId,c.getString(0));
        assertNotEquals(pin.manifest.replicaId,c.getString(0));
      }
      try (Cursor c=p.database.rawQuery("SELECT id FROM asset_live",null)) {
        while (c.moveToNext()) assertTrue(new AssetStore(p.store).verify(c.getLong(0)));
      }
    }
    List<RestoreEngine.Use> uses=engine.history(selected);
    assertEquals(1,uses.size());
    assertTrue(uses.get(0).inPlace);
    assertEquals(selected.manifest.projectId,uses.get(0).projectId);
    assertEquals(pin.manifest.generation,uses.get(0).safetyGeneration);
  }

  @Test public void exactRestoreWithEarlierRevisionPinAndRepeatedUse() throws Exception {
    setup(false);
    RestoreEngine.Prepared ready=engine.prepare(sid,selected);
    BackupEngine.Version pin=ready.beforeRestore;
    assertTrue(pin.manifest.full());
    assertEquals(BackupEngine.Level.VERIFIED,pin.level);
    assertEquals(selected.manifest.assetCount(),pin.manifest.assetCount());
    assertTrue(ready.confirm().isEmpty());
    fails("expired",ready::confirm);
    check(pin);
    open();
    check(pin);
    try (ProjectRegistry.Connection p=data.db(sid)) {
      BackupEngine.Version saved=history().capture(p.store,true,true,true,new BackupRetention.Rule("manual"));
      assertTrue(saved.manifest.revision<pin.manifest.revision);
      assertEquals(pin.manifest.projectId,saved.manifest.projectId);
    }
    SurveyAssets.writeNote("Kitchen","a later edit",false);
    engine.prepare(sid,selected).confirm();
    open();
    assertEquals(2,engine.history(selected).size());
    assertEquals(2,new File(work,".replaced").listFiles().length);
    assertEquals(expected,ProjectDump.dump(sid));
  }

  @Test public void convertedLegacyPrecisionAndOriginalFilesSurvive() throws Exception {
    setup(true);
    assertTrue(expected.contains("d=12.3456789012 b=123.456789012 c=-7.000000001"));
    assertTrue(expected.contains("lon=-83.123456789012 lat=36.987654321098"));
    RestoreEngine.Prepared ready=engine.prepare(sid,selected);
    ready.confirm();
    open();
    check(ready.beforeRestore);
    assertTrue(new File(work,"distox14.sqlite").isFile());
  }

  private RestoreEngine.Prepared interrupt(int step) throws Exception {
    stop=step;
    RestoreEngine.Prepared ready=engine.prepare(sid,selected);
    fails("interrupted at "+step,ready::confirm);
    assertTrue(marker().isFile());
    stop=0;
    return ready;
  }

  private void interrupted(int step) throws Exception {
    setup(false);
    RestoreEngine.Prepared ready=interrupt(step);
    assertTrue(card.renameTo(new File(QaFixtureRule.root(),"unplugged")));
    open();
    check(ready.beforeRestore);
    open();
    check(ready.beforeRestore);
  }

  @Test public void restartAfterJournal() throws Exception { interrupted(2); }
  @Test public void restartAfterMovingOriginal() throws Exception { interrupted(3); }
  @Test public void restartAfterInstallingReplacement() throws Exception { interrupted(4); }
  @Test public void restartAfterReceipt() throws Exception { interrupted(5); }

  @Test public void recoveryItselfCanBeInterruptedRepeatedly() throws Exception {
    setup(false);
    RestoreEngine.Prepared ready=interrupt(2);
    for (stop=3;stop<=5;++stop) {
      try { open(); fail(); }
      catch (StoreException e) { assertTrue(e.toString(),e.getMessage().contains("interrupted at "+stop)); }
      assertTrue(marker().exists());
    }
    stop=0;
    open();
    check(ready.beforeRestore);
  }

  @Test public void missingStagingRestoresOriginalAndReportsIt() throws Exception {
    setup(false);
    String before=ProjectDump.dump(sid);
    interrupt(3);
    File[] stage=work.listFiles(f->f.getName().startsWith(".restoring-"));
    assertEquals(1,stage.length);
    assertTrue(stage[0].renameTo(new File(QaFixtureRule.root(),"withheld")));
    open();
    assertFalse(marker().exists());
    assertEquals(before,ProjectDump.dump(sid));
    assertTrue(engine.history(selected).isEmpty());
    assertTrue(data.conversionProblems().toString().contains("Original survey retained"));
  }

  @Test public void cancellationAndEditsAfterPinNeverInstall() throws Exception {
    setup(false);
    RestoreEngine.Prepared cancelled=engine.prepare(sid,selected);
    cancelled.close();
    fails("expired",cancelled::confirm);
    assertTrue(history().status(cancelled.beforeRestore.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE));
    SurveyAssets.writeNote("Kitchen","edit 1",false);
    RestoreEngine.Prepared stale=engine.prepare(sid,selected);
    SurveyAssets.writeNote("Kitchen","edit 2",false);
    fails("changed after protection",stale::confirm);
    RestoreEngine.Prepared unpinned=engine.prepare(sid,selected);
    history().unpin(unpinned.beforeRestore.manifest,true);
    fails("missing verified safety pin",unpinned::confirm);
    assertEquals("edit 2",SurveyAssets.readNote("Kitchen"));
    assertTrue(engine.history(selected).isEmpty());
    assertFalse(marker().exists());
  }

  @Test public void rejectsUnsafeSourcesBusySurveyAndUnavailableTablet() throws Exception {
    setup(false);
    String before=ProjectDump.dump(sid);
    RestoreEngine.Review limited=save(sid,false);
    fails("full backup",()->engine.prepare(sid,limited));
    long other=folders.activate("Other");
    fails("different survey",()->engine.prepare(other,selected));
    folders.activate("Kitchen");
    unavailable=true;
    fails("tablet unavailable",()->engine.prepare(sid,selected));
    unavailable=false;
    RestoreEngine.Prepared busy=engine.prepare(sid,selected);
    try (ProjectRegistry.Connection held=data.db(sid)) {
      fails("Close the open survey",busy::confirm);
    }
    assertEquals(before,ProjectDump.dump(sid));
    assertTrue(engine.history(selected).isEmpty());
    assertFalse(marker().exists());
  }

  @Test public void corruptSafetyBackupBlocksInstallAndInvalidatesCheck() throws Exception {
    setup(false);
    String before=ProjectDump.dump(sid);
    RestoreEngine.Prepared ready=engine.prepare(sid,selected);
    BackupEngine.Version pin=ready.beforeRestore;
    File image=new File(tablet,pin.folder+"/gen/"+pin.manifest.generation+".sqlite");
    assertTrue(QaFixtureRule.owns(image) && image.isFile());
    try (RandomAccessFile file=new RandomAccessFile(image,"rw")) { file.write(0); }
    fails("damaged backup",ready::confirm);
    assertEquals(BackupEngine.Level.WRITTEN,history().status(pin.manifest).level);
    assertEquals(before,ProjectDump.dump(sid));
    assertFalse(marker().exists());
    assertTrue(engine.history(selected).isEmpty());
  }

  private SharedPreferences journal() {
    return folders.app.getSharedPreferences("captures-"+data.localProjectKey(sid),0);
  }

  private void rejectAssets(ProjectRegistry.Connection p) {
    p.database.execSQL("CREATE TEMP TRIGGER fail_asset BEFORE INSERT ON asset BEGIN SELECT RAISE(ABORT,'disk full'); END");
  }

  private File failedAudio(long id,long owner) throws Exception {
    File file=new File(SurveyAssets.scratch("wav"));
    ProjectDumpFixtures.write(file,new byte[1024*1024]);
    try { SurveyAssets.saveAudio(sid,id,owner,MediaInfo.TYPE_SHOT,file); fail(); }
    catch (StoreException e) { assertTrue(e.toString(),e.getMessage().contains("disk full")); }
    assertTrue(file.isFile() && journal().contains(file.getName()));
    return file;
  }

  private long shot(String from,String to) {
    long id=data.insertDistoXShot(sid,-1,6.25,90,0,0,1,0,"",0);
    data.updateShotName(id,sid,from,to);
    return id;
  }

  private void clearTestJob(SharedPreferences prefs,File file) throws Exception {
    assertTrue(prefs.edit().remove(file.getName()).commit());
    assertEquals(folders.app.getDir("captures",0).getCanonicalFile(),file.getCanonicalFile().getParentFile());
    if (file.exists()) assertTrue(file.delete());
  }

  @Test public void failedRecordingBlocksRestoreReusesItsFileAndFollowsOnlyItsUuid() throws Exception {
    setup(false);
    long owner=shot("A","B"),other=shot("C","D"),id=data.nextAudioId(sid);
    File dir=new File(work,"Kitchen/assets");
    File bytes;
    try (ProjectRegistry.Connection p=data.db(sid)) {
      rejectAssets(p);
      int count=dir.list().length;
      bytes=failedAudio(id,owner);
      for (int n=0;n<4;n++) {
        assertEquals(1,PendingCapture.retry(data,sid));
        assertEquals(1024*1024,bytes.length());
        assertEquals(count+1,dir.list().length);
      }
      fails("pending captures",()->engine.prepare(sid,selected));
      assertTrue(bytes.isFile());
      assertFalse(marker().exists());
      // The stale local hint points to C-D. Only the original UUID may resolve the job.
      JSONObject job=new JSONObject(journal().getString(bytes.getName(),null));
      job.put("owner",other);
      assertTrue(journal().edit().putString(bytes.getName(),job.toString()).commit());
      p.database.execSQL("DROP TRIGGER fail_asset");
      try (RestoreEngine.Prepared ready=engine.prepare(sid,selected)) {
        assertTrue(ready.beforeRestore.manifest.full());
        assertEquals(selected.manifest.assetCount()+1,ready.beforeRestore.manifest.assetCount());
        assertEquals(owner,number(p.database,"SELECT shot_id FROM audio_live WHERE id="+id));
        assertFalse(bytes.exists());
        assertEquals(count+1,dir.list().length);
      }
      File identical=new File(SurveyAssets.scratch("wav"));
      ProjectDumpFixtures.write(identical,new byte[1024*1024]);
      SurveyAssets.saveAudio(sid,data.nextAudioId(sid),other,MediaInfo.TYPE_SHOT,identical);
      assertEquals(count+2,dir.list().length);
    }
  }

  @Test public void staleJobAfterSwapCannotAttachToReusedShotNumber() throws Exception {
    setup(false);
    long owner=shot("A","B"),id=data.nextAudioId(sid);
    SharedPreferences prefs=journal();
    File recording;
    try (ProjectRegistry.Connection p=data.db(sid)) {
      rejectAssets(p);
      recording=failedAudio(id,owner);
      p.database.execSQL("DROP TRIGGER fail_asset");
    }
    String originalJob=prefs.getString(recording.getName(),null);
    File inflight=new File(SurveyAssets.scratch("wav"));
    // Resolve on A-B, then simulate death after installation with a stale private journal.
    RestoreEngine.Prepared ready=interrupt(4);
    assertFalse(recording.exists());
    ProjectDumpFixtures.write(recording,new byte[1024*1024]);
    assertTrue(prefs.edit().putString(recording.getName(),originalJob).commit());
    try {
      open();
      assertEquals(sid,folders.activate("Kitchen"));
      assertEquals(owner,shot("C","D"));
      assertEquals(1,PendingCapture.retry(data,sid));
      JSONObject job=new JSONObject(originalJob);
      try (ProjectRegistry.Connection p=data.db(sid)) {
        // Even without the replica mismatch, a different owner UUID must stop the retry.
        job.put("replica",CaptureOwner.replica(p.database));
        assertTrue(prefs.edit().putString(recording.getName(),job.toString()).commit());
        assertEquals(1,PendingCapture.retry(data,sid));
        assertEquals(0,number(p.database,"SELECT count(*) FROM audio_live WHERE shot_id="+owner));
        ProjectDumpFixtures.write(inflight,new byte[]{8,9});
        try { SurveyAssets.saveAudio(sid,id,owner,MediaInfo.TYPE_SHOT,inflight); fail(); }
        catch (StoreException e) { assertTrue(e.toString(),e.getMessage().contains("different survey replica")); }
        assertEquals(0,number(p.database,"SELECT count(*) FROM audio_live WHERE shot_id="+owner));
      }
      assertTrue(recording.isFile() && inflight.isFile());
      assertTrue(history().status(ready.beforeRestore.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE));
      try (SQLiteDatabase db=ProjectStore.openReader(new File(original(),ProjectStore.FILE_NAME))) {
        assertEquals(owner,number(db,"SELECT shot_id FROM audio_live WHERE id="+id));
      }
    } finally {
      clearTestJob(prefs,recording);
      clearTestJob(prefs,inflight);
    }
  }

  @Test public void unidentifiableJobAtStartupRetainsOriginalAndPrivateBytes() throws Exception {
    setup(false);
    SharedPreferences prefs=journal();
    File file=new File(SurveyAssets.scratch("wav"));
    long owner=shot("A","B");
    String before=ProjectDump.dump(sid);
    interrupt(3);
    ProjectDumpFixtures.write(file,new byte[]{1,2,3});
    JSONObject job=new JSONObject().put("file",file.getName()).put("role",MediaInfo.TYPE_SHOT)
        .put("owner",owner).put("id",27).put("kind","audio").put("order",1).put("group","audio/27");
    assertTrue(prefs.edit().putString(file.getName(),job.toString()).commit());
    try {
      open();
      assertEquals(sid,folders.activate("Kitchen"));
      assertEquals(1,PendingCapture.retry(data,sid));
      assertEquals(before,ProjectDump.dump(sid));
      assertTrue(file.isFile());
      assertFalse(marker().exists());
      assertTrue(engine.history(selected).isEmpty());
      assertTrue(data.conversionProblems().toString().contains("pending"));
      fails("pending captures",()->engine.prepare(sid,selected));
    } finally { clearTestJob(prefs,file); }
  }

  @Test public void retakeRequiresTheOriginalMediaIdentity() throws Exception {
    setup(false);
    long owner=shot("A","B"),id=data.nextAudioId(sid);
    File original=new File(SurveyAssets.scratch("wav"));
    ProjectDumpFixtures.write(original,new byte[]{4,5,6});
    String saved=SurveyAssets.saveAudio(sid,id,owner,MediaInfo.TYPE_SHOT,original);
    SharedPreferences prefs=journal();
    try (ProjectRegistry.Connection p=data.db(sid)) {
      rejectAssets(p);
      File file=failedAudio(id,owner);
      String job=prefs.getString(file.getName(),null);
      JSONObject changed=new JSONObject(job);
      assertEquals(32,changed.getString("expectedMedia").length());
      changed.put("expectedMedia","00000000000000000000000000000000");
      assertTrue(prefs.edit().putString(file.getName(),changed.toString()).commit());
      p.database.execSQL("DROP TRIGGER fail_asset");
      assertEquals(1,PendingCapture.retry(data,sid));
      assertEquals(saved,SurveyAssets.mediaPath(sid,"audio","asset_id",id));
      assertTrue(file.isFile());
      assertTrue(prefs.edit().putString(file.getName(),job).commit());
      assertEquals(0,PendingCapture.retry(data,sid));
      assertNotEquals(saved,SurveyAssets.mediaPath(sid,"audio","asset_id",id));
    }
  }

  @Test public void switchingSurveyAndOpenDrawingBothInvalidateConfirmation() throws Exception {
    setup(false);
    RestoreEngine.Prepared first=engine.prepare(sid,selected);
    assertTrue(folders.activate("Unrelated")>0);
    fails("changed after protection",first::confirm);
    assertEquals(sid,folders.activate("Kitchen"));
    SurveyAssets.writeNote("Kitchen","after switch",false);
    DrawingCommandManager drawing=new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
    try (ProjectRegistry.Connection p=data.db(sid)) {
      drawing.openSketch(p.store,data.getPlotInfo(sid,"mainp").id,"Kitchen");
    }
    try {
      DrawingLinePath line=FoundationFolderInstrumentedTest.wall(drawing);
      assertEquals(0,line.itemId());
      RestoreEngine.Prepared drawingOpen=engine.prepare(sid,selected);
      assertTrue(line.itemId()>0);
      fails("Close the open survey",drawingOpen::confirm);
    } finally { drawing.closeSketch(); }
    assertEquals("after switch",SurveyAssets.readNote("Kitchen"));
    assertTrue(engine.history(selected).isEmpty());
  }

  @Test public void changedMediaAfterReviewBlocksInstallEvenWhenItIsOptionalForCopies() throws Exception {
    setup(false);
    long photo=data.getStation(sid,"B",null).getPhotoId();
    File current=new File(SurveyAssets.photoPath(sid,photo));
    File folder=card.listFiles(File::isDirectory)[0];
    File saved=new File(folder,"assets/"+current.getName());
    RestoreEngine.Prepared ready=engine.prepare(sid,selected);
    assertTrue(QaFixtureRule.owns(saved) && saved.isFile());
    try (RandomAccessFile f=new RandomAccessFile(saved,"rw")) {
      int b=f.readUnsignedByte();
      f.seek(0);
      f.writeByte(b^1);
    }
    fails("changed since review",ready::confirm);
    RestoreEngine.Review damaged=engine.inspect(new FileBackupTarget(card),folder.getName(),selected.manifest.generation);
    assertTrue(damaged.needsAgreement());
    fails("full backup",()->engine.prepare(sid,damaged));
    assertTrue(history().status(ready.beforeRestore.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE));
    assertTrue(current.isFile());
    assertEquals("work before restore",SurveyAssets.readNote("Kitchen"));
    assertTrue(engine.history(selected).isEmpty());
  }

  @Test public void missingCurrentMediaOrFailedProtectionWriteCannotAuthorizeReplacement() throws Exception {
    setup(false);
    long photo=data.getStation(sid,"B",null).getPhotoId();
    File current=new File(SurveyAssets.photoPath(sid,photo));
    File withheld=new File(QaFixtureRule.root(),"withheld-photo");
    assertTrue(QaFixtureRule.owns(current) && current.renameTo(withheld));
    fails("fully protected",()->engine.prepare(sid,selected));
    assertTrue(withheld.renameTo(current));
    SurveyAssets.writeNote("Kitchen","new note",false);
    File index=new File(work,".backup-protection/"+selected.manifest.projectId+".json");
    assertTrue(QaFixtureRule.owns(index) && index.isFile());
    ProjectDumpFixtures.write(index,new byte[]{1,2,3});
    fails("without protection",()->engine.prepare(sid,selected));
    assertFalse(marker().exists());
    assertTrue(engine.history(selected).isEmpty());
    assertEquals("new note",SurveyAssets.readNote("Kitchen"));
  }

  @Test public void selectionHeldDuringPruningAndReleasedWhenCancelled() throws Exception {
    setup(false);
    BackupHistory tracked=new BackupHistory(data.restoreLocal().engine(sid),work,selected.manifest.projectId,
        new FileBackupTarget(tablet));
    BackupRetention.Rule rule=new BackupRetention.Rule("interval",1,0,false);
    BackupEngine.Version first;
    try (ProjectRegistry.Connection p=data.db(sid)) {
      first=tracked.capture(p.store,true,true,true,rule);
      for (int i=0;i<4;i++) {
        SurveyAssets.writeNote("Kitchen","edit "+i,false);
        tracked.capture(p.store,true,true,true,rule);
      }
    }
    String id=first.manifest.generation;
    RestoreEngine.Review old=engine.inspect(new FileBackupTarget(tablet),first.folder,id);
    assertTrue(tracked.estimate().generations.contains(id));
    SurveyAssets.writeNote("Kitchen","before review",false);
    try (RestoreEngine.Prepared ready=engine.prepare(sid,old)) {
      BackupHistory.Estimate plan=tracked.estimate();
      assertFalse(plan.generations.contains(id));
      tracked.prune(plan);
      tracked.verify(first.manifest);
    }
    assertTrue(tracked.estimate().generations.contains(id));
    assertTrue(engine.history(old).isEmpty());
  }
}
