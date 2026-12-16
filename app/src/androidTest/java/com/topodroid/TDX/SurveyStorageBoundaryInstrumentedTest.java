package com.topodroid.TDX;

import android.content.Context;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.prefs.TDSetting;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.AssetStore;
import com.topodroid.store.ProjectRegistry;
import java.io.*;
import java.util.concurrent.*;
import java.util.zip.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static com.topodroid.TDX.FoundationFolderInstrumentedTest.number;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.EXCHANGE})
public class SurveyStorageBoundaryInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static byte[] read(InputStream stream) throws IOException {
    try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      ProjectDumpFixtures.copy(in,out);
      return out.toByteArray();
    }
  }

  @Test public void incompleteZipCannotPublishEvenWhenEveryEntryReadSoFarIsValid() throws Exception {
    ProjectDumpFixtures f = new ProjectDumpFixtures();
    // Repack the real fixture to get exact entry boundaries without relying on compression sizes.
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    int afterSql = -1, beforeDirectory;
    try (ZipInputStream in = new ZipInputStream(ProjectDumpFixtures.asset("fixtures/Kitchen.zip"));
         ZipOutputStream out = new ZipOutputStream(bytes)) {
      ZipEntry entry;
      while ((entry = in.getNextEntry()) != null) {
        out.putNextEntry(new ZipEntry(entry.getName()));
        ProjectDumpFixtures.copy(in,out);
        out.closeEntry();
        if ("survey.sql".equals(entry.getName())) afterSql = bytes.size();
      }
      beforeDirectory = bytes.size();
    }
    byte[] archive = bytes.toByteArray();
    assertTrue(afterSql > 0 && afterSql < beforeDirectory);
    assertTrue(Archiver.getOkManifest(f.app,new ByteArrayInputStream(archive,0,afterSql)) >= 0);
    File staging = f.app.getDir("archive_import",Context.MODE_PRIVATE);
    for (int cut : new int[]{afterSql, beforeDirectory, archive.length - 1}) {
      assertTrue("Accepted truncated ZIP at byte " + cut,
          Archiver.unArchive(f.app,new ByteArrayInputStream(archive,0,cut)) < 0);
      assertFalse(TopoDroidApp.mData.hasSurveyName("Kitchen"));
      assertEquals(0,staging.list().length);
    }
    // The local entries and their data descriptors are intact, but the directory CRC disagrees.
    byte[] damaged = archive.clone();
    damaged[beforeDirectory + ZipEntry.CENCRC] ^= 1;
    assertTrue(Archiver.unArchive(f.app,new ByteArrayInputStream(damaged)) < 0);
    assertEquals(f.app.getString(R.string.archive_incomplete),Archiver.takeImportDetail());
    File damagedFile = new File(QaFixtureRule.root(),"damaged.zip");
    ProjectDumpFixtures.write(damagedFile,damaged);
    assertTrue(new Archiver().unArchive(f.app,damagedFile.getPath(),false) < 0);
    assertArrayEquals(damaged,read(new FileInputStream(damagedFile)));
    assertFalse(TopoDroidApp.mData.hasSurveyName("Kitchen"));
    assertEquals(0,staging.list().length);
    assertTrue(Archiver.unArchive(f.app,new ByteArrayInputStream(archive)) >= 0);
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(f.activate("Kitchen"))) {
      assertTrue(number(p.database,"SELECT count(*) FROM sketch_item_live") > 0);
      assertTrue(number(p.database,"SELECT count(*) FROM asset_live") > 0);
    }
    assertEquals(0,staging.list().length);
  }

  @Test public void zipIncludesUnsignaledEditsInAnOpenDrawing() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    File zip = new File(QaFixtureRule.root(),"edited.zip");
    byte[] expected;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      PlotInfo plot = data.getPlotInfo(sid,"mainp");
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      manager.openSketch(p.store,plot.id,"Kitchen");
      try {
        DrawingLinePath line = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
        line.addStartPoint(12,34);
        line.addPoint(56,78);
        expected = DrawingIO.captureItem(line,-1);
        manager.addCommand(line); // No changed() notification.
        assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
        assertTrue(line.itemId()>0);
        long revision = p.store.revision();
        manager.flushSketch();
        assertEquals(revision,p.store.revision());
      } finally { manager.closeSketch(); }
    }
    try (ZipFile archive = new ZipFile(zip)) {
      byte[] bytes = read(archive.getInputStream(archive.getEntry("Kitchen-mainp.tdr")));
      int found = 0;
      for (com.topodroid.store.TdrCodec.Item item : com.topodroid.store.TdrCodec.split(bytes).items)
        if (java.util.Arrays.equals(expected,item.data)) ++found;
      assertEquals(1,found);
    }
  }

  @Test public void releasedFolderRenameResolvesEachSourceAndRefusesAmbiguousDrawings() throws Exception {
    ProjectDumpFixtures f = new ProjectDumpFixtures();
    File root = f.switchFolder("released");
    ProjectDumpFixtures.unpack(root,ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    f.open();
    assertTrue(TopoDroidApp.mData.needsSketchConversion(TopoDroidApp.mData.getSurveyId("Kitchen")));
    TopoDroidApp.mData.closeDatabase();
    File renamed = new File(root,"Renamed");
    assertTrue(new File(root,"Kitchen").renameTo(renamed));
    File original = new File(renamed,"tdr/Kitchen-mainp.tdr");
    byte[] originalBytes = read(new FileInputStream(original));
    File duplicate = new File(renamed,"tdr/Renamed-mainp.tdr");
    ProjectDumpFixtures.write(duplicate,originalBytes);
    // Other plots may already have been renamed along with the folder.
    assertTrue(new File(renamed,"tdr/Kitchen-mains.tdr").renameTo(new File(renamed,"tdr/Renamed-mains.tdr")));
    f.open();
    DataHelper data = TopoDroidApp.mData;
    long sid = data.getSurveyId("Renamed");
    try {
      data.prepareSketches(sid,"Renamed",null);
      fail("Expected the two candidate filenames to block conversion");
    } catch (IOException expected) {
      assertTrue(expected.getMessage(),expected.getMessage().contains(duplicate.getName()));
    }
    assertTrue(data.needsSketchConversion(sid));
    assertArrayEquals(originalBytes,read(new FileInputStream(original)));
    assertTrue(duplicate.delete());
    assertEquals(sid,f.activate("Renamed"));
    assertEquals(ProjectDumpFixtures.NOTE,SurveyAssets.readNote("Renamed"));
    assertFalse(data.needsSketchConversion(sid));
    try (ProjectRegistry.Connection p = data.db(sid)) {
      assertEquals(1,number(p.database,"SELECT count(*) FROM sketch_item_resolved WHERE kind=80 AND section_name='xx0' AND survey_name='Renamed'"));
    }
    // Qualified section markers render the current survey name into their TDR bytes.
    // Restore the original folder label before comparing every item against the released golden.
    data.closeDatabase();
    assertTrue(renamed.renameTo(new File(root,"Kitchen")));
    f.open();
    String expected = new String(read(ProjectDumpFixtures.asset("goldens/project-dump/legacy-Kitchen.txt")),"UTF-8");
    assertEquals(expected,ProjectDump.dump(f.activate("Kitchen")));
  }

  @Test public void failedOverwritePreservesCompletePreviousZip() throws Exception {
    ProjectDumpFixtures f = new ProjectDumpFixtures();
    long sid = f.importAsset("Kitchen");
    boolean overwrite = TDSetting.mZipOverwrite;
    TDSetting.mZipOverwrite = true;
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      File zip = new File(TDPath.getSurveyZipFile("Kitchen"));
      assertTrue(QaFixtureRule.owns(zip));
      assertTrue(new Archiver().archiveSurvey(f.app,null));
      byte[] previous = read(new FileInputStream(zip));
      File document = new File(zip.getParentFile(),"document.zip");
      ProjectDumpFixtures.write(document,previous);
      android.net.Uri uri = com.topodroid.util.MyFileProvider.fileToUri(f.app,document);
      long asset = number(p.database,"SELECT asset_id FROM photo_live WHERE asset_id IS NOT NULL LIMIT 1");
      File photo = new AssetStore(p.store).file(asset);
      assertTrue(QaFixtureRule.owns(photo));
      try (RandomAccessFile bytes = new RandomAccessFile(photo,"rw")) {
        int first = bytes.read();
        assertTrue(first>=0);
        bytes.seek(0);
        bytes.write(first^255);
        assertFalse(new Archiver().archiveSurvey(f.app,null));
        assertArrayEquals(previous,read(new FileInputStream(zip)));
        assertFalse(new Archiver().archiveSurvey(f.app,uri));
        assertArrayEquals(previous,read(new FileInputStream(document)));
        try (ZipFile good = new ZipFile(zip)) { assertNotNull(good.getEntry("Kitchen-mainp.tdr")); }
        bytes.seek(0);
        bytes.write(first);
      }
      SurveyAssets.writeNote("Kitchen","second export",false);
      assertTrue(new Archiver().archiveSurvey(f.app,null));
      assertTrue(new Archiver().archiveSurvey(f.app,uri));
      for (File destination : new File[]{zip,document}) {
        try (ZipFile updated = new ZipFile(destination)) {
          assertEquals("second export",new String(read(updated.getInputStream(updated.getEntry("Kitchen.txt"))),"UTF-8"));
        }
      }
    } finally { TDSetting.mZipOverwrite = overwrite; }
  }

  @Test public void missingStagedDrawingRollsBackAndTheOriginalZipCanBeRetried() throws Exception {
    ProjectDumpFixtures f = new ProjectDumpFixtures();
    try (InputStream manifest = ProjectDumpFixtures.asset("fixtures/Kitchen.zip")) {
      assertTrue(Archiver.getOkManifest(f.app,manifest)>=0);
    }
    File dir = f.app.getDir("archive_import",Context.MODE_PRIVATE);
    // The importer closes its input after staging, before publishing any project rows.
    InputStream interrupted = new FilterInputStream(ProjectDumpFixtures.asset("fixtures/Kitchen.zip")) {
      @Override public void close() throws IOException {
        super.close();
        File[] staged = dir.listFiles((folder,name) -> name.startsWith("archive-sketch-"));
        assertNotNull(staged);
        assertTrue(staged.length>0);
        assertTrue(staged[0].delete());
      }
    };
    assertTrue(Archiver.unArchive(f.app,interrupted)<0);
    String reason = Archiver.takeImportDetail();
    assertNotNull(reason);
    assertTrue(reason,reason.contains("Kitchen-") && reason.contains(".tdr"));
    assertFalse(TopoDroidApp.mData.hasSurveyName("Kitchen"));
    assertEquals(0,dir.list().length);
    long sid = f.importAsset("Kitchen");
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      assertEquals(17,number(p.database,"SELECT count(*) FROM sketch_item_live"));
    }
    assertEquals(ProjectDumpFixtures.NOTE,SurveyAssets.readNote("Kitchen"));
  }

  @Test public void editsCommitDuringZipOutputAndReimportGetsThePreEditSurvey() throws Exception {
    ProjectDumpFixtures f = new ProjectDumpFixtures();
    long sid = f.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    String before = ProjectDump.dump(sid);
    long shot;
    try (ProjectRegistry.Connection p = data.db(sid)) { shot = number(p.database,"SELECT min(id) FROM shot_live"); }
    CountDownLatch captured = new CountDownLatch(1), resume = new CountDownLatch(1);
    ExecutorService threads = Executors.newFixedThreadPool(2);
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try {
      Future<Boolean> export = threads.submit(() -> {
        try (ZipOutputStream zip = new ZipOutputStream(bytes) {
          @Override public void putNextEntry(ZipEntry entry) throws IOException {
            if ("manifest".equals(entry.getName())) {
              captured.countDown();
              try {
                if (!resume.await(15,TimeUnit.SECONDS)) throw new IOException("Timed out waiting for edit");
              } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            }
            super.putNextEntry(entry);
          }
        }) { return new Archiver().writeSurveyArchive(f.app,sid,"Kitchen",zip); }
      });
      try {
        assertTrue(captured.await(10,TimeUnit.SECONDS));
        Future<?> edit = threads.submit(() -> {
          data.updateShotComment(shot,sid,"Edit during export");
          SurveyAssets.writeNote("Kitchen","New note during export",false);
        });
        edit.get(5,TimeUnit.SECONDS);
        assertEquals("New note during export",SurveyAssets.readNote("Kitchen"));
      } finally { resume.countDown(); }
      assertTrue(export.get(10,TimeUnit.SECONDS));
    } finally { threads.shutdownNow(); }
    assertNotEquals(before,ProjectDump.dump(sid));
    f.switchFolder("roundtrip");
    f.open();
    byte[] archived = bytes.toByteArray();
    assertTrue(Archiver.getOkManifest(f.app,new ByteArrayInputStream(archived))>=0);
    assertTrue(Archiver.unArchive(f.app,new ByteArrayInputStream(archived))>=0);
    assertEquals(before,ProjectDump.dump(f.activate("Kitchen")));
  }
}
