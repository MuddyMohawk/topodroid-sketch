package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import com.topodroid.store.BackupHistory.Pin;
import com.topodroid.store.BackupRetention.Rule;
import java.io.*;
import java.util.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class BackupHistoryInstrumentedTest {
  @org.junit.Rule public final QaFixtureRule fixture=new QaFixtureRule();
  private final Rule tiny=new Rule("interval",1,0,false);
  private File work,root,card;
  private BackupEngine engine;
  private FileBackupTarget tablet,sd;
  private BackupHistory history,other;
  private String uuid;
  private long sid;
  private ProjectDumpFixtures fixtures;

  private void open() throws Exception {
    fixtures=new ProjectDumpFixtures();
    sid=fixtures.importAsset("Kitchen");
    work=ProjectRegistry.workFolder();
    root=new File(QaFixtureRule.root(),"tablet-versions");
    card=new File(QaFixtureRule.root(),"card-versions");
    assertTrue(QaFixtureRule.owns(work) && root.mkdir() && card.mkdir());
    try (ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid);
         Cursor row=p.database.rawQuery("SELECT lower(hex(value)) FROM meta WHERE key='project_uuid'",null)) {
      assertTrue(row.moveToFirst());
      uuid=row.getString(0);
    }
    reopen();
  }

  private void reopen() throws IOException {
    engine=new BackupEngine(SurveyBackup.staging(fixtures.app),new SurveyBackup(TopoDroidApp.mData,sid),BuildConfig.VERSION_NAME);
    tablet=new FileBackupTarget(root);
    sd=new FileBackupTarget(card);
    history=new BackupHistory(engine,work,uuid,tablet);
    other=new BackupHistory(engine,work,uuid,sd);
  }

  private BackupEngine.Version save(BackupHistory destination,boolean full,boolean verify,Rule... triggers) throws Exception {
    SurveyAssets.writeNote("Kitchen","revision "+UUID.randomUUID(),false);
    try (ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid)) {
      return destination.capture(p.store,full,full,verify,triggers.length==0 ? new Rule[]{tiny} : triggers);
    }
  }

  private interface Operation { void run() throws Exception; }
  private static void fails(String part,Operation op) throws Exception {
    try { op.run(); fail("Expected rejection: "+part); }
    catch (IOException e) { assertTrue(e.toString(),e.toString().contains(part)); }
  }

  private static void flip(File file) throws Exception {
    assertTrue(QaFixtureRule.owns(file) && file.isFile());
    try (RandomAccessFile io=new RandomAccessFile(file,"rw")) {
      int b=io.readUnsignedByte();
      io.seek(0);
      io.writeByte(b^1);
    }
  }

  @Test public void staleEstimatesPinsReadersAndSharedFiles() throws Exception {
    open();
    BackupEngine.Version first=save(history,true,false);
    assertEquals(BackupEngine.Level.VERIFIED,first.level);
    BackupEngine.Version second=save(history,true,true);
    BackupEngine.Version third=save(history,true,false);
    for (int n=0;n<3;++n) save(history,true,true);
    File latest=new File(root,first.folder+"/Latest/field.csv");
    ProjectDumpFixtures.write(latest,new byte[]{1,2});
    File unrelated=new File(root,first.folder+"/assets/user-file.jpg");
    ProjectDumpFixtures.write(unrelated,new byte[]{1,2,3});
    BackupHistory.Estimate original=history.estimate();
    assertEquals(3,original.generations.size());
    history.pin(first.manifest,Pin.MANUAL);
    reopen();
    assertTrue(history.status(first.manifest).pins.contains(Pin.MANUAL));
    fails("stale",()->history.prune(original));
    fails("confirmation",()->history.unpin(first.manifest,false));
    try (BackupEngine.Reader read=BackupEngine.retain(tablet,second.folder,second.manifest.generation)) {
      BackupHistory.Estimate protectedPlan=history.estimate();
      assertEquals(Collections.singleton(third.manifest.generation),protectedPlan.generations);
      String base=third.folder+"/gen/"+third.manifest.generation;
      assertEquals(tablet.size(base+".sqlite")+tablet.size(base+".json"),protectedPlan.bytes);
      assertEquals(protectedPlan.bytes,history.prune(protectedPlan));
      assertEquals(-1,tablet.size(base+".sqlite"));
      engine.verify(tablet,second.folder,second.manifest.generation);
    }
    history.unpin(first.manifest,true);
    engine.verify(tablet,first.folder,first.manifest.generation);
    assertEquals(2,history.estimate().generations.size());
    history.prune(history.estimate());
    assertTrue(latest.isFile() && unrelated.isFile());
    List<BackupEngine.Listing> left=engine.list(tablet,first.folder);
    assertEquals(3,left.size());
    for (BackupEngine.Listing item : left) engine.verify(tablet,first.folder,item.id);
  }

  @Test public void restorePinAndTriggerRulesSurviveAReopenAndLimitedCopies() throws Exception {
    open();
    BackupEngine.Version safe=save(history,true,true);
    history.pin(safe.manifest,Pin.BEFORE_RESTORE);
    BackupEngine.Version newestFull=save(history,true,true);
    BackupEngine.Version trigger=save(history,false,false,tiny,new Rule("milestone",1,0,true));
    assertEquals(BackupEngine.Level.VERIFIED,trigger.level);
    for (int i=0;i<5;++i) save(history,false,true);
    reopen();
    assertEquals(2,history.status(trigger.manifest).rules.size());
    assertTrue(history.status(safe.manifest).pins.contains(Pin.BEFORE_RESTORE));
    assertTrue(history.status(trigger.manifest).pins.contains(Pin.TRIGGER));
    fails("all media",()->history.pin(trigger.manifest,Pin.BEFORE_RESTORE));
    history.prune(history.estimate());
    for (BackupEngine.Version v : Arrays.asList(safe,newestFull,trigger))
      engine.verify(tablet,v.folder,v.manifest.generation);
    assertEquals(6,engine.list(tablet,safe.folder).size());
  }

  private void removeAll(String table) throws Exception {
    try (ProjectRegistry.Connection p=TopoDroidApp.mData.db(sid)) {
      p.store.write(tx -> {
        List<Long> ids=new ArrayList<>();
        try (Cursor rows=tx.db().rawQuery("SELECT id FROM "+table+"_live",null)) {
          while (rows.moveToNext()) ids.add(rows.getLong(0));
        }
        for (long id : ids) tx.remove(table,id);
        return null;
      });
    }
  }

  @Test public void writtenLossBlocksBothDestinationsAndAcknowledgementKeepsPin() throws Exception {
    open();
    BackupEngine.Version before=save(history,true,true);
    assertTrue(before.manifest.summary.shots>=3);
    assertNull(history.pendingLoss());
    removeAll("shot");
    BackupEngine.Version after=save(history,true,false);
    assertEquals(BackupEngine.Level.WRITTEN,after.level);
    assertTrue(other.deletionHeld());
    assertTrue(history.status(before.manifest).pins.contains(Pin.LOSS));
    fails("under review",()->history.unpin(before.manifest,true));
    BackupHistory.Loss review=history.pendingLoss();
    assertEquals(after.manifest.generation,review.after.generation);
    for (int n=0;n<4;++n) save(other,true,true);
    save(history,true,true);
    TopoDroidApp.mData.closeDatabase();
    fixtures.open();
    reopen();
    assertTrue(other.deletionHeld());
    fails("on hold",()->other.estimate());
    assertEquals(before.manifest.generation,history.pendingLoss().before.generation);
    history.acknowledge(review);
    assertFalse(other.deletionHeld());
    assertEquals(BackupEngine.Level.WRITTEN,history.status(after.manifest).level);
    assertTrue(history.status(before.manifest).pins.contains(Pin.LOSS));
    fails("stale",()->history.acknowledge(review));
    BackupEngine.Version unchanged=save(history,true,true);
    assertNull(history.pendingLoss());
    assertFalse(unchanged.manifest.summary.populated.isEmpty());
    removeAll("plot");
    save(history,true,true);
    assertTrue(history.deletionHeld());
    assertEquals(unchanged.manifest.generation,history.pendingLoss().before.generation);
  }

  @Test public void failedRecheckCorruptProtectionAndOrphansBlockCleanup() throws Exception {
    open();
    BackupEngine.Version first=save(history,true,true);
    for (int i=0;i<4;++i) save(history,true,true);
    BackupHistory.Estimate old=history.estimate();
    File db=new File(root,first.folder+"/gen/"+first.manifest.generation+".sqlite");
    flip(db);
    fails(db.getName(),()->history.pin(first.manifest,Pin.MANUAL));
    reopen();
    BackupHistory.Status status=history.status(first.manifest);
    assertNotNull(status.failure);
    assertTrue(status.pins.isEmpty());
    assertNotEquals(BackupEngine.Level.VERIFIED,status.level);
    fails("unresolved check",()->history.prune(old));
    flip(db);
    history.verify(first.manifest);
    File protection=new File(root,first.folder+"/protection.state");
    flip(protection);
    fails("checksum",()->history.prune(old));
    flip(protection);
    File orphan=new File(root,first.folder+"/gen/20260101-120000-5.sqlite");
    ProjectDumpFixtures.write(orphan,new byte[]{3});
    fails("unresolved generation",()->history.estimate());
    assertTrue(db.isFile() && orphan.isFile());
  }

  @Test public void failingPinWriteCannotAllowCleanupElsewhere() throws Exception {
    open();
    BackupEngine.Version saved=save(history,true,true);
    for (int i=0;i<4;++i) save(other,true,true);
    BackupHistory.Estimate old=other.estimate();
    assertFalse(old.generations.isEmpty());
    File state=new File(root,saved.folder+"/protection.state");
    SurveyBackup actual=new SurveyBackup(TopoDroidApp.mData,sid);
    BackupEngine.Source interrupted=new BackupEngine.Source() {
      @Override public BackupSummary summarize(io.requery.android.database.sqlite.SQLiteDatabase snapshot)
          throws IOException {
        // The destination changes after the initial protection read, before pin publication.
        assertTrue(QaFixtureRule.owns(state));
        ProjectDumpFixtures.write(state,new byte[]{1});
        return actual.summarize(snapshot);
      }
      @Override public File definition(String kind,String name) throws IOException { return actual.definition(kind,name); }
      @Override public boolean pendingCapture() { return false; }
    };
    BackupHistory broken=new BackupHistory(new BackupEngine(SurveyBackup.staging(fixtures.app),interrupted,
        BuildConfig.VERSION_NAME),work,uuid,tablet);
    fails("protection size",()->broken.pin(saved.manifest,Pin.MANUAL));
    reopen();
    assertTrue(other.deletionHeld());
    fails("on hold",()->other.prune(old));
    fails("without protection",()->save(history,true,false));
    assertEquals(2,engine.list(tablet,saved.folder).size());
    save(other,true,true);
    assertTrue(other.deletionHeld());
    engine.verify(tablet,saved.folder,saved.manifest.generation);
  }

  @Test public void badLastFullCheckPreservesOlderCopiesAndSharedMedia() throws Exception {
    open();
    BackupEngine.Version first=save(history,true,true);
    BackupEngine.Version latest=save(history,true,true);
    for (int n=0;n<4;++n) save(history,false,false);
    BackupHistory.Estimate plan=history.estimate();
    assertTrue(plan.generations.contains(first.manifest.generation));
    File snapshot=new File(root,latest.folder+"/gen/"+latest.manifest.generation+".sqlite");
    flip(snapshot);
    fails(snapshot.getName(),()->history.prune(plan));
    reopen();
    assertNotNull(history.status(latest.manifest).failure);
    engine.verify(tablet,first.folder,first.manifest.generation);
    assertEquals(6,engine.list(tablet,first.folder).size());
  }

  @Test public void editedSymbolIsReclaimedOnlyAfterLastPinIsReleased() throws Exception {
    open();
    File symbol=new File(QaFixtureRule.root(),"test-definition");
    ProjectDumpFixtures.write(symbol,new byte[]{1,2,3});
    SurveyBackup real=new SurveyBackup(TopoDroidApp.mData,sid);
    BackupEngine.Source definitions=new BackupEngine.Source() {
      @Override public BackupSummary summarize(io.requery.android.database.sqlite.SQLiteDatabase snapshot)
          throws IOException { return real.summarize(snapshot); }
      @Override public File definition(String kind,String name) { return symbol; }
      @Override public boolean pendingCapture() { return false; }
    };
    engine=new BackupEngine(SurveyBackup.staging(fixtures.app),definitions,BuildConfig.VERSION_NAME);
    history=new BackupHistory(engine,work,uuid,tablet);
    BackupEngine.Version pinned=save(history,true,true);
    history.pin(pinned.manifest,Pin.MANUAL);
    save(history,true,true);
    String dir=pinned.folder+"/symbols";
    String[] kinds=tablet.list(dir);
    assertTrue(kinds.length>0);
    String old=dir+"/"+kinds[0]+"/"+tablet.list(dir+"/"+kinds[0])[0];
    ProjectDumpFixtures.write(symbol,new byte[]{4,5,6});
    BackupEngine.Version recent=null;
    for (int i=0;i<3;++i) recent=save(history,true,true);
    history.prune(history.estimate());
    assertEquals(3,tablet.size(old));
    engine.verify(tablet,pinned.folder,pinned.manifest.generation);
    history.unpin(pinned.manifest,true);
    BackupHistory.Estimate plan=history.estimate();
    String base=pinned.folder+"/gen/"+pinned.manifest.generation;
    assertEquals(tablet.size(base+".sqlite")+tablet.size(base+".json")+3L*kinds.length,plan.bytes);
    history.prune(plan);
    assertEquals(-1,tablet.size(old));
    engine.verify(tablet,recent.folder,recent.manifest.generation);
  }
}
