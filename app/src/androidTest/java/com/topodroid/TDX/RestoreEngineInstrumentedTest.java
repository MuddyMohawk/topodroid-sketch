package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import java.io.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.topodroid.TDX.FoundationFolderInstrumentedTest.number;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.EXCHANGE})
public class RestoreEngineInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private ProjectDumpFixtures folders;
  private DataHelper data;
  private long sid;
  private File root;
  private FileBackupTarget target;
  private RestoreEngine restores;

  private void kitchen() throws Exception {
    folders = new ProjectDumpFixtures();
    sid = folders.importAsset("Kitchen");
    data = TopoDroidApp.mData;
    root = new File(QaFixtureRule.root(),"history");
    assertTrue(QaFixtureRule.owns(root) && root.mkdir());
    target = new FileBackupTarget(root);
    restores = data.restoreEngine();
  }

  private BackupEngine.Version save(long id, boolean photos,boolean audio) throws Exception {
    try (ProjectRegistry.Connection p = data.db(id)) {
      BackupEngine engine = new BackupEngine(SurveyBackup.staging(folders.app),new SurveyBackup(data,id),BuildConfig.VERSION_NAME);
      BackupEngine.Version version = engine.create(p.store,target,photos,audio,true);
      assertEquals(BackupEngine.Level.VERIFIED,version.level);
      return version;
    }
  }

  private RestoreEngine.Review inspect(BackupEngine.Version version) throws IOException {
    return restores.inspect(target,version.folder,version.manifest.generation);
  }

  private interface Operation { void run() throws Exception; }
  private static void fails(String reason,Operation operation) throws Exception {
    try { operation.run(); fail("Expected rejection: "+reason); }
    catch (IOException e) { assertTrue(e.toString(),e.getMessage().contains(reason)); }
  }

  private static void damage(File file) throws IOException {
    assertTrue(QaFixtureRule.owns(file) && file.isFile());
    try (RandomAccessFile io = new RandomAccessFile(file,"rw")) {
      int b = io.readUnsignedByte();
      io.seek(0);
      io.writeByte(b^1);
    }
  }

  private static void checkAssets(ProjectRegistry.Connection p) throws Exception {
    AssetStore store = new AssetStore(p.store);
    try (Cursor rows = p.database.rawQuery("SELECT id FROM asset_live",null)) {
      while (rows.moveToNext()) assertTrue(store.verify(rows.getLong(0)));
    }
  }

  @Test public void fullCopyIsIndependentAndUseSurvivesReopen() throws Exception {
    kitchen();
    String before = ProjectDump.dump(sid);
    // Survey-qualified section points legitimately encode the new name in their bytes.
    // Compare with the full digest of an ordinary rename, including those points.
    assertTrue(data.renameSurvey(sid,"Kitchen-copy"));
    String expectedCopy = ProjectDump.dump(sid);
    assertTrue(data.renameSurvey(sid,"Kitchen"));
    assertEquals(before,ProjectDump.dump(sid));
    try (ProjectRegistry.Connection p = data.db(sid)) {
      p.store.write(tx -> {
        tx.db().execSQL("INSERT OR REPLACE INTO local_state(key,value) VALUES('qa-device','old')");
        tx.db().execSQL("INSERT INTO meta(key,value) VALUES('capture_committed:stale',1)");
        return null;
      });
    }
    BackupEngine.Version original = save(sid,true,true);
    RestoreEngine.Review review = inspect(original);
    assertFalse(review.needsAgreement());
    assertEquals("Kitchen-copy",restores.suggestName(review));
    assertTrue(restores.history(review).isEmpty());
    fails("already in use",()->restores.restoreCopy(review,"KITCHEN",false));
    fails("Invalid survey name",()->restores.restoreCopy(review,"../Kitchen",false));
    SurveyAssets.writeNote("Kitchen","newer field notes",false);
    String live = ProjectDump.dump(sid);
    assertNotEquals(before,live);
    RestoreEngine.Copy copy = restores.restoreCopy(review,"Kitchen-copy",false);
    assertNotEquals(sid,copy.sid);
    assertNotEquals(original.manifest.projectId,copy.projectId);
    assertTrue(copy.symbolConflicts.toString(),copy.symbolConflicts.isEmpty());
    assertEquals(expectedCopy,ProjectDump.dump(copy.sid));
    assertEquals(live,ProjectDump.dump(sid));
    try (ProjectRegistry.Connection p = data.db(copy.sid)) {
      assertEquals(0,number(p.database,"SELECT count(*) FROM local_state"));
      assertEquals(0,number(p.database,"SELECT count(*) FROM meta WHERE key GLOB 'capture_committed:*' OR key GLOB 'pending_catalog:*'"));
      checkAssets(p);
    }
    BackupEngine.Version again = save(copy.sid,true,true);
    assertEquals(copy.projectId,again.manifest.projectId);
    assertNotEquals(original.manifest.replicaId,again.manifest.replicaId);
    assertTrue(restores.history(inspect(again)).isEmpty());
    assertEquals("Kitchen-copy-2",restores.suggestName(review));
    data.closeDatabase();
    folders.open();
    data = TopoDroidApp.mData;
    restores = data.restoreEngine();
    List<RestoreEngine.Use> uses = restores.history(inspect(original));
    assertEquals(1,uses.size());
    assertEquals("Kitchen-copy",uses.get(0).name);
    assertEquals(copy.projectId,uses.get(0).projectId);
    assertFalse(uses.get(0).recovered);
    assertEquals(copy.sid,data.getSurveyId("Kitchen-copy"));
    assertEquals(live,ProjectDump.dump(sid));
    fails("already in use",()->restores.restoreCopy(review,"Kitchen-copy",false));
    assertEquals(1,restores.history(review).size());
  }

  @Test public void convertedLegacyDataReopensAtFullPrecisionWithoutOriginal() throws Exception {
    kitchen();
    File legacy = folders.switchFolder("legacy");
    ProjectDumpFixtures.unpack(legacy,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    folders.open();
    data = TopoDroidApp.mData;
    sid = folders.activate("Kitchen");
    data.prepareSketches(sid,"Kitchen",null);
    String expected = ProjectDump.dump(sid);
    assertTrue(expected.contains("d=12.3456789012 b=123.456789012 c=-7.000000001"));
    assertTrue(expected.contains("lon=-83.123456789012 lat=36.987654321098"));
    BackupEngine.Version version = save(sid,true,true);
    folders.switchFolder("new-tablet");
    folders.open();
    data = TopoDroidApp.mData;
    restores = data.restoreEngine();
    RestoreEngine.Copy copy = restores.restoreCopy(inspect(version),"Kitchen",false);
    assertNotEquals(version.manifest.projectId,copy.projectId);
    assertEquals(expected,ProjectDump.dump(copy.sid));
    try (ProjectRegistry.Connection p = data.db(copy.sid)) {
      assertEquals(0,number(p.database,"SELECT count(*) FROM meta WHERE key='legacy_source'"));
      checkAssets(p);
    }
  }

  @Test public void recoveryRequiresCurrentAgreementAndRetainsIntactFiles() throws Exception {
    kitchen();
    long photo = data.getStation(sid,"B",null).getPhotoId();
    File live = new File(SurveyAssets.photoPath(sid,photo));
    BackupEngine.Version version = save(sid,true,true);
    RestoreEngine.Review clean = inspect(version);
    File bad = new File(root,version.folder+"/assets/"+live.getName());
    damage(bad);
    fails("changed since review",()->restores.restoreCopy(clean,"Outdated",true));
    RestoreEngine.Review damaged = inspect(version);
    assertTrue(damaged.needsAgreement());
    assertEquals(Collections.singletonList("assets/"+bad.getName()),damaged.damagedMedia);
    fails("Review",()->restores.restoreCopy(damaged,"Unapproved",false));
    assertTrue(restores.history(damaged).isEmpty());
    String name = restores.suggestName(damaged);
    assertEquals("Kitchen-recovered",name);
    RestoreEngine.Copy copy = restores.restoreCopy(damaged,name,true);
    assertEquals(0,data.getStation(copy.sid,"B",null).getPhotoId());
    assertEquals(photo,data.getStation(sid,"B",null).getPhotoId());
    assertEquals(1,inspect(version).damagedMedia.size());
    assertTrue(restores.history(damaged).get(0).recovered);
    try (ProjectRegistry.Connection p = data.db(copy.sid)) {
      assertEquals(0,number(p.database,"SELECT count(*) FROM photo_live WHERE id="+photo));
      assertEquals(version.manifest.assetCount()-1,number(p.database,"SELECT count(*) FROM asset_live"));
      checkAssets(p);
    }
    assertEquals(version.manifest.assetCount()-1,save(copy.sid,true,true).manifest.assetCount());
    assertTrue(live.isFile());
  }

  @Test public void limitedCopyDropsOnlyReviewedMediaAndCanBeBackedUp() throws Exception {
    kitchen();
    // A superseded station record can share an owner with a new, active one.
    // Recovery must not try to reactivate that row while detaching its old photo.
    long old;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      old = number(p.database,"SELECT id FROM stations_live WHERE name='B' AND photoId>0");
      long owner = number(p.database,"SELECT station_id FROM stations WHERE id="+old);
      p.store.write(tx -> {
        tx.remove("stations",old);
        android.content.ContentValues replacement = new android.content.ContentValues();
        replacement.put("station_id",owner);
        replacement.put("comment","replacement record");
        tx.insert("stations",replacement);
        return null;
      });
    }
    BackupEngine.Version limited = save(sid,false,false);
    RestoreEngine.Review review = inspect(limited);
    assertTrue(review.needsAgreement());
    assertFalse(review.excludedMedia.isEmpty());
    assertTrue(review.damagedMedia.isEmpty());
    fails("Review",()->restores.restoreCopy(review,"Limited",false));
    RestoreEngine.Copy copy = restores.restoreCopy(review,"Limited",true);
    try (ProjectRegistry.Connection p = data.db(copy.sid)) {
      assertEquals(0,number(p.database,"SELECT count(*) FROM stations_live WHERE photoId>0"));
      assertEquals(1,number(p.database,"SELECT count(*) FROM stations_live WHERE name='B' AND comment='replacement record'"));
      assertEquals(1,number(p.database,"SELECT count(*) FROM stations WHERE id="+old+" AND deleted=1 AND photoId=0"));
      assertEquals(0,number(p.database,"SELECT count(*) FROM audio_live"));
      assertEquals(0,number(p.database,"SELECT count(*) FROM sketch_item_live WHERE link_audio_id IS NOT NULL"));
      assertEquals(limited.manifest.assetCount(),number(p.database,"SELECT count(*) FROM asset_live"));
      checkAssets(p);
    }
    try (ProjectRegistry.Connection p = data.db(sid)) {
      assertEquals(1,number(p.database,"SELECT count(*) FROM stations WHERE id="+old+" AND deleted=1 AND photoId>0"));
    }
    BackupEngine.Version fresh = save(copy.sid,true,true);
    assertTrue(fresh.manifest.full());
    assertEquals(limited.manifest.summary.shots,fresh.manifest.summary.shots);
    assertEquals(limited.manifest.summary.sketches,fresh.manifest.summary.sketches);
    assertEquals(limited.manifest.assetCount(),fresh.manifest.assetCount());
  }

  @Test public void interruptedCopyAndFailedEssentialCheckNeverInstall() throws Exception {
    kitchen();
    BackupEngine.Version version = save(sid,true,true);
    String after = ProjectDump.dump(sid);
    File parent = new File(root,version.folder);
    File corrupt = new File(parent,"gen/"+version.manifest.generation+".sqlite");
    damage(corrupt);
    fails(corrupt.getName(),()->inspect(version));
    damage(corrupt);
    String asset = target.list(version.folder+"/assets")[0];
    BackupTarget interrupted = new BackupTarget() {
      int reads;
      @Override public String location() { return target.location(); }
      @Override public String[] list(String dir) throws IOException { return target.list(dir); }
      @Override public long size(String file) throws IOException { return target.size(file); }
      @Override public long available() { return 0; }
      @Override public InputStream open(String file) throws IOException {
        if (file.endsWith(asset) && ++reads==3) throw new IOException("unplugged during staging");
        return target.open(file);
      }
      @Override public void writeNew(String path,InputStream in) { throw new AssertionError("Source is read only"); }
    };
    RestoreEngine.Review review = restores.inspect(interrupted,version.folder,version.manifest.generation);
    fails("unplugged",()->restores.restoreCopy(review,"Incomplete",false));
    assertTrue(restores.history(review).isEmpty());
    assertFalse(new File(ProjectRegistry.workFolder(),"Incomplete").exists());
    for (String entry : ProjectRegistry.workFolder().list()) assertFalse(entry.startsWith(".restore-"));
    assertEquals(after,ProjectDump.dump(sid));
    assertTrue(restores.restoreCopy(inspect(version),"Retry",false).sid>0);
  }

  @Test public void interruptedCatalogRegistrationReplaysExactlyOneHistoryEntry() throws Exception {
    kitchen();
    BackupEngine.Version version = save(sid,true,true);
    RestoreEngine.Review review = inspect(version);
    File work = new File(QaFixtureRule.root(),"registration");
    assertTrue(QaFixtureRule.owns(work));
    SurveyBackup source = new SurveyBackup(data,sid);
    BackupEngine engine = new BackupEngine(SurveyBackup.staging(folders.app),source,BuildConfig.VERSION_NAME);
    try (ProjectRegistry registry = new ProjectRegistry(work,BuildConfig.VERSION_NAME)) {
      RestoreEngine copy = new RestoreEngine(registry,engine,source);
      registry.catalog().execSQL("CREATE TEMP TRIGGER fail_history BEFORE INSERT ON config "
          +"WHEN NEW.key GLOB 'backup_use:*' BEGIN SELECT RAISE(ABORT,'interrupted'); END");
      fails("retry registration",()->copy.restoreCopy(review,"Interrupted",false));
      assertTrue(ProjectRegistry.file(work,"Interrupted").isFile());
      assertTrue(registry.names().isEmpty());
      assertTrue(copy.history(review).isEmpty());
    }
    for (int n=0; n<2; ++n) {
      try (ProjectRegistry registry = new ProjectRegistry(work,BuildConfig.VERSION_NAME)) {
        RestoreEngine copy = new RestoreEngine(registry,engine,source);
        assertEquals(Collections.singletonList("Interrupted"),registry.names());
        assertEquals(1,copy.history(review).size());
        assertEquals("Interrupted",copy.history(review).get(0).name);
        try (ProjectRegistry.Connection p = registry.borrow(registry.id("Interrupted"))) {
          checkAssets(p);
          assertEquals(0,number(p.database,"SELECT count(*) FROM meta WHERE key GLOB 'pending_catalog:*'"));
        }
      }
    }
  }

  @Test public void missingSymbolIsInstalledAndExistingEditedDefinitionWins() throws Exception {
    kitchen();
    String symbol;
    try (ProjectRegistry.Connection p = data.db(sid);
         Cursor c = p.database.rawQuery("SELECT symbol FROM sketch_item_live WHERE kind=80 AND symbol<>'' LIMIT 1",null)) {
      assertTrue(c.moveToFirst());
      symbol = c.getString(0);
    }
    File sample = new File(root,"source-symbol");
    byte[] bytes = ("symbol point\nname example\nth_name "+symbol+"\ncolor 0x00ff00\n"
        +"path\nmoveTo 0 0 lineTo 10 0\nendpath\nendsymbol\n").getBytes("UTF-8");
    ProjectDumpFixtures.write(sample,bytes);
    SurveyBackup real = new SurveyBackup(data,sid);
    BackupEngine.Source source = new BackupEngine.Source() {
      @Override public BackupSummary summarize(io.requery.android.database.sqlite.SQLiteDatabase db)
          throws IOException { return real.summarize(db); }
      @Override public File definition(String kind,String name) {
        return "point".equals(kind) && symbol.equals(name) ? sample : null;
      }
      @Override public boolean pendingCapture() { return false; }
    };
    BackupEngine engine = new BackupEngine(SurveyBackup.staging(folders.app),source,BuildConfig.VERSION_NAME);
    BackupEngine.Version version;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      version = engine.create(p.store,target,true,true,true);
    }
    File library = new File(root,"test-library");
    assertTrue(library.mkdir());
    File installed = new File(library,Symbol.deprefix_u(symbol));
    RestoreEngine.Symbols isolated = new RestoreEngine.Symbols() {
      @Override public File destination(String kind,String name) { return installed; }
      @Override public void validate(String kind,String name,File file) throws IOException {
        real.validate(kind,name,file);
      }
    };
    try (ProjectRegistry registry = new ProjectRegistry(new File(root,"new-library"),BuildConfig.VERSION_NAME)) {
      RestoreEngine copy = new RestoreEngine(registry,engine,isolated);
      RestoreEngine.Review review = copy.inspect(target,version.folder,version.manifest.generation);
      assertTrue(copy.restoreCopy(review,"First",false).symbolConflicts.isEmpty());
      try (InputStream in = new FileInputStream(installed); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        ProjectDumpFixtures.copy(in,out);
        assertArrayEquals(bytes,out.toByteArray());
      }
      ProjectDumpFixtures.write(installed,new byte[]{1,2,3,4});
      assertEquals(Collections.singletonList("point/"+symbol),copy.restoreCopy(review,"Next",false).symbolConflicts);
      assertEquals(4,installed.length());
      assertEquals(2,copy.history(review).size());
      File[] symbols = new File(root,version.folder+"/symbols/point").listFiles();
      assertNotNull(symbols);
      damage(symbols[0]);
      fails(symbols[0].getName(),()->copy.inspect(target,version.folder,version.manifest.generation));
    }
  }
}
