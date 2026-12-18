package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.AssetStore;
import com.topodroid.store.BackupEngine;
import com.topodroid.store.FileBackupTarget;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.StoreException;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.EXCHANGE})
@QaFixtureRule.Database
public class ProjectAssetsInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private static final byte[] BYTES = {1, 2, 3, 4, 5};

  private static int rowCount(ProjectStore project) {
    try (Cursor c = project.db().rawQuery("SELECT count(*) FROM asset", null)) {
      assertTrue(c.moveToFirst());
      return c.getInt(0);
    }
  }

  @Test public void writeOnceFilesSurviveRollbackAndSameSizeDamageIsDetected() throws Exception {
    File directory = new File(QaFixtureRule.root(), "asset-test");
    assertTrue(directory.mkdir());
    try (ProjectStore project = ProjectStore.create(new File(directory, ProjectStore.FILE_NAME), "qa", null)) {
      AssetStore assets = new AssetStore(project);
      File files = new File(directory, "assets");
      File oversized = new File(directory,"oversized.jpg") {
        @Override public long length() { return Long.MAX_VALUE; }
      };
      try { assets.put(oversized,AssetStore.PHOTO,"jpg"); fail("Expected low-space check before copy"); }
      catch (IOException expected) { assertTrue(expected.getMessage().contains("Insufficient free space")); }
      assertEquals(0,rowCount(project));
      try (InputStream broken = new InputStream() {
        int index;
        @Override public int read() throws IOException {
          if (index == 2) throw new IOException("interrupted source");
          return BYTES[index++];
        }
      }) {
        try { assets.put(broken, AssetStore.PHOTO, "jpg", null); fail("Expected interrupted copy"); }
        catch (IOException expected) { assertEquals("interrupted source", expected.getMessage()); }
      }
      assertEquals(0, rowCount(project));
      assertEquals(0, files.list().length);
      project.db().execSQL("CREATE TEMP TRIGGER fail_asset BEFORE INSERT ON asset BEGIN SELECT RAISE(ABORT,'injected asset failure'); END");
      try {
        assets.put(new ByteArrayInputStream(BYTES), AssetStore.PHOTO, "jpg", null);
        fail("Expected rejected insert");
      } catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected asset failure")); }
      project.db().execSQL("DROP TRIGGER fail_asset");
      assertEquals(0, rowCount(project));
      assertEquals(1, files.list().length);
      long a = assets.put(new ByteArrayInputStream(BYTES), AssetStore.PHOTO, "jpg", "7.jpg");
      long b = assets.put(new ByteArrayInputStream(BYTES), AssetStore.PHOTO, "jpg", "8.jpg");
      assertNotEquals(a, b);
      assertTrue(assets.file(a).getName().matches("[0-9a-f]{32}\\.jpg"));
      assertNotEquals(assets.file(a), assets.file(b));
      assertTrue(assets.verify(a));
      try (RandomAccessFile damaged = new RandomAccessFile(assets.file(a), "rw")) { damaged.write(99); }
      assertFalse(assets.verify(a));
      File second = assets.file(b);
      assertTrue(assets.verify(b));
      assertTrue(second.delete()); // simulate a pending file in this test's isolated directory
      assertNull(assets.file(b));
      assertFalse(assets.verify(b));
    }
  }

  private static byte[] bytes(InputStream input) throws IOException {
    try (InputStream in = input; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
      ProjectDumpFixtures.copy(in, out);
      return out.toByteArray();
    }
  }

  private static long sectionId(SQLiteDatabase db, String name) {
    try (Cursor c = db.rawQuery("SELECT id FROM plot_live WHERE name=?", new String[]{name})) {
      assertTrue(c.moveToFirst());
      return c.getLong(0);
    }
  }

  private static void assertSection(ProjectStore project, long id, byte[] jpg, byte[] png) throws IOException {
    AssetStore assets = new AssetStore(project);
    try (Cursor c = project.db().rawQuery("SELECT section_jpg_asset_id,section_png_asset_id FROM plot_live WHERE id=?",
        new String[]{Long.toString(id)})) {
      assertTrue(c.moveToFirst());
      assertNotEquals(c.getLong(0),c.getLong(1));
      assertArrayEquals(jpg,bytes(new java.io.FileInputStream(assets.file(c.getLong(0)))));
      assertArrayEquals(png,bytes(new java.io.FileInputStream(assets.file(c.getLong(1)))));
      assertTrue(assets.verify(c.getLong(0)));
      assertTrue(assets.verify(c.getLong(1)));
    }
  }

  @Test public void sectionImagesFollowPlotRenameAndUnmatchedFilesKeepArchiveNames() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    File photos = new File(TDPath.getSurveyDir("Kitchen"), "photo");
    byte[] jpg = {1,2}, png = {3,4}, other = {5,6};
    ProjectDumpFixtures.write(new File(photos,"xx0.jpg"),jpg);
    ProjectDumpFixtures.write(new File(photos,"xx0.png"),png);
    ProjectDumpFixtures.write(new File(photos,"detached.jpg"),other);
    DataHelper data = TopoDroidApp.mData;
    data.prepareSketches(sid,"Kitchen",null);
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      long plot = sectionId(p.database,"xx0");
      assertSection(p.store,plot,jpg,png);
      for (String table : new String[]{"photo","audio"}) {
        try (Cursor c = p.database.rawQuery("SELECT asset_id FROM "+table,null)) {
          assertTrue(c.getCount() > 0);
          while (c.moveToNext()) assertTrue(new AssetStore(p.store).verify(c.getLong(0)));
        }
      }
      try (Cursor c = p.database.rawQuery("SELECT codec,scrap,data,link_photo_id,link_audio_id FROM sketch_item WHERE kind IN (89,90)",null)) {
        boolean photo = false, audio = false;
        while (c.moveToNext()) {
          com.topodroid.store.TdrCodec.Item item = new com.topodroid.store.TdrCodec.Item(c.getInt(0),c.getInt(1),c.getBlob(2));
          assertEquals(0,item.mediaId());
          if (item.kind == 'Y') { assertTrue(c.getLong(3) > 0); photo = true; }
          else { assertTrue(c.getLong(4) > 0); audio = true; }
        }
        assertTrue(photo && audio);
      }
      int count = rowCount(p.store);
      data.prepareSketches(sid,"Kitchen",null);
      assertEquals(count,rowCount(p.store));
      data.updatePlotName(sid,plot,"renamed");
      assertEquals(plot,sectionId(p.database,"renamed"));
      assertArrayEquals(jpg,bytes(new java.io.FileInputStream(new File(photos,"xx0.jpg"))));
      assertArrayEquals(png,bytes(new java.io.FileInputStream(new File(photos,"xx0.png"))));
      assertArrayEquals(other,bytes(new java.io.FileInputStream(new File(photos,"detached.jpg"))));
    }
    File zip = new File(QaFixtureRule.root(),"section-media.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zip)));
    try (java.util.zip.ZipFile contents = new java.util.zip.ZipFile(zip)) {
      assertNull(contents.getEntry("xx0.jpg"));
      assertNull(contents.getEntry("xx0.png"));
      assertArrayEquals(jpg,bytes(contents.getInputStream(contents.getEntry("renamed.jpg"))));
      assertArrayEquals(png,bytes(contents.getInputStream(contents.getEntry("renamed.png"))));
      assertArrayEquals(other,bytes(contents.getInputStream(contents.getEntry("detached.jpg"))));
    }
    fixtures.switchFolder("reimport");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zip.getPath(),false) >= 0);
    long restored = fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(restored)) {
      assertSection(p.store,sectionId(p.database,"renamed"),jpg,png);
      assertArrayEquals(other,bytes(new java.io.FileInputStream(SurveyAssets.archiveEntries(p.store).get("detached.jpg"))));
      assertEquals(ProjectDumpFixtures.NOTE,SurveyAssets.note(p.database));
    }
  }

  @Test public void stationRetakeKeepsThePreviousPhotoUntilTheReplacementCommits() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long row = data.getStation(sid,"B",null).getPhotoId();
    File original = new File(SurveyAssets.photoPath(sid,row));
    byte[] before = bytes(new java.io.FileInputStream(original));
    File staging = new File(QaFixtureRule.root(),"station-retake.jpg");
    long next = data.nextPhotoId(sid);
    // The first capture fails after the tentative row update; its failure must leave the link usable.
    final boolean[] saved = {true};
    androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
        saved[0] = SurveyAssets.savePhoto(sid,next,0,"B","2026.01.01","",0,"",MediaInfo.TYPE_STATION,PhotoInfo.FORMAT_JPEG,staging.getPath()));
    assertFalse(saved[0]);
    assertEquals(row,data.getStation(sid,"B",null).getPhotoId());
    assertEquals(original.getPath(),SurveyAssets.photoPath(sid,row));
    ProjectDumpFixtures.write(staging,BYTES);
    assertTrue(SurveyAssets.savePhoto(sid,next,0,"B","2026.01.01","",0,"",MediaInfo.TYPE_STATION,PhotoInfo.FORMAT_JPEG,staging.getPath()));
    assertEquals(row,data.getStation(sid,"B",null).getPhotoId());
    assertArrayEquals(BYTES,bytes(new java.io.FileInputStream(SurveyAssets.photoPath(sid,row))));
    assertArrayEquals(before,bytes(new java.io.FileInputStream(original)));
  }

  @Test public void failedCapturesRetainTheirBytesAndOwnersAcrossReopen() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long photo = data.nextPhotoId(sid), annotation = data.nextPhotoId(sid), recording = data.nextAudioId(sid);
    long plot = data.getPlotId(sid,"xx0");
    String[] extensions = {"jpg","png","wav","jpg"};
    File[] captures = new File[extensions.length];
    for (int i=0;i<captures.length;++i) {
      captures[i] = new File(SurveyAssets.scratch(extensions[i]));
      ProjectDumpFixtures.write(captures[i],new byte[]{(byte)(i+1),7,8});
    }
    long shot;
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      shot = FoundationFolderInstrumentedTest.number(p.database,"SELECT min(id) FROM shot_live");
      p.database.execSQL("CREATE TEMP TRIGGER reject_capture BEFORE INSERT ON asset BEGIN SELECT RAISE(ABORT,'injected capture failure'); END");
      androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
        assertFalse(SurveyAssets.savePhoto(sid,photo,shot,"","today","",0,"",MediaInfo.TYPE_SHOT,PhotoInfo.FORMAT_JPEG,captures[0].getPath()));
        assertFalse(SurveyAssets.savePhoto(sid,annotation,0,"B","today","",0,"",MediaInfo.TYPE_STATION,PhotoInfo.FORMAT_PNG,captures[1].getPath()));
      });
      try { SurveyAssets.saveAudio(sid,recording,shot,MediaInfo.TYPE_SHOT,captures[2]); fail(); }
      catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected capture failure")); }
      try { SurveyAssets.saveSection(sid,plot,captures[3],new MediaManager(data)); fail(); }
      catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected capture failure")); }
      for (File capture : captures) assertTrue(capture.isFile());
      assertTrue(new SurveyBackup(data,sid).pendingCapture());
    }
    data.closeDatabase();
    fixtures.open();
    assertEquals(sid,fixtures.activate("Kitchen"));
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      String[] links = {"SELECT asset_id FROM photo_live WHERE id="+photo+" AND shot_id="+shot,
          "SELECT asset_id FROM photo_live WHERE id="+annotation+" AND station_id=(SELECT id FROM station_live WHERE label='B')",
          "SELECT asset_id FROM audio_live WHERE id="+recording+" AND shot_id="+shot,
          "SELECT section_jpg_asset_id FROM plot_live WHERE id="+plot};
      for (int i=0;i<links.length;++i) {
        long asset = FoundationFolderInstrumentedTest.number(p.database,links[i]);
        assertArrayEquals(new byte[]{(byte)(i+1),7,8},bytes(new java.io.FileInputStream(new AssetStore(p.store).file(asset))));
        assertFalse(captures[i].exists());
      }
      long revision = p.store.revision();
      assertEquals(0,PendingCapture.retry(TopoDroidApp.mData,sid));
      assertFalse(new SurveyBackup(TopoDroidApp.mData,sid).pendingCapture());
      assertEquals(revision,p.store.revision());
    }
  }

  @Test public void recoveredPlotCapturesRetainTheirDrawingSymbolsAndOnlyAppearOnce() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long plot = data.getPlotId(sid,"mainp"), photoId = data.nextPhotoId(sid), audioId = data.nextAudioId(sid);
    DrawingAudioPath audio = new DrawingAudioPath(41,62,1,null,audioId,0);
    DrawingPhotoPath photo = new DrawingPhotoPath("caption",31,52,1,"",photoId,0);
    DrawingPicturePath picture = new DrawingPicturePath(2,32,53,photoId,0);
    picture.setLink(photo);
    photo.setPicture(picture);
    File jpg = new File(SurveyAssets.scratch("jpg")), wav = new File(SurveyAssets.scratch("wav"));
    ProjectDumpFixtures.write(jpg,BYTES);
    ProjectDumpFixtures.write(wav,BYTES);
    android.content.SharedPreferences journal = fixtures.app.getSharedPreferences("captures-"+data.localProjectKey(sid),0);
    String originalJob;
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      p.database.execSQL("CREATE TEMP TRIGGER fail_capture BEFORE INSERT ON asset BEGIN SELECT RAISE(ABORT,'unavailable'); END");
      androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
          assertFalse(SurveyAssets.savePhoto(sid,photoId,plot,"","today","caption",0,"",MediaInfo.TYPE_PLOT,PhotoInfo.FORMAT_JPEG,jpg.getPath(),photo)));
      try { SurveyAssets.saveAudio(sid,audioId,plot,MediaInfo.TYPE_PLOT,wav,audio); fail(); }
      catch (StoreException expected) { assertTrue(expected.getMessage().contains("unavailable")); }
      originalJob = journal.getString(jpg.getName(),null);
      assertNotNull(originalJob);
      // Keep the receipt so we can replay the crash window immediately after the project commit.
      p.database.execSQL("CREATE TRIGGER keep_receipt BEFORE DELETE ON meta WHEN OLD.key GLOB 'capture_committed:*' BEGIN SELECT RAISE(ABORT,'interrupted cleanup'); END");
    }
    data.closeDatabase();
    fixtures.open();
    assertEquals(sid,fixtures.activate("Kitchen"));
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      long revision = p.store.revision();
      assertTrue(journal.edit().putString(jpg.getName(),originalJob).commit());
      assertFalse(jpg.exists());
      p.database.execSQL("DROP TRIGGER keep_receipt");
      assertEquals(0,PendingCapture.retry(TopoDroidApp.mData,sid));
      assertEquals(revision,p.store.revision());
      for (DrawingPath point : new DrawingPath[]{photo,audio}) {
        String link = point == photo ? "link_photo_id" : "link_audio_id";
        long id = point == photo ? photoId : audioId;
        try (Cursor c = p.database.rawQuery("SELECT data FROM sketch_item_live WHERE plot_id=? AND "+link+"=?",
            new String[]{Long.toString(plot),Long.toString(id)})) {
          assertTrue(c.moveToFirst());
          assertArrayEquals(DrawingIO.captureItem(point,-1),c.getBlob(0));
          assertFalse(c.moveToNext());
        }
      }
    }
  }

  @Test public void registeredSectionPhotoRetakeReplacesItsLinkAndKeepsOriginalBytes() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      long plot = sectionId(p.database,"xx0");
      long row = data.insertPhotoRecord(sid,-1,plot,"","2026.01.01","",0,"",MediaInfo.TYPE_XSECTION,PhotoInfo.FORMAT_JPEG);
      File legacy = new File(new File(TDPath.getSurveyDir("Kitchen"),"photo"),"xx0.jpg");
      ProjectDumpFixtures.write(legacy,BYTES);
      data.prepareSketches(sid,"Kitchen",null);
      assertNull(SurveyAssets.takeMissingNotice(p.store));
      File old = new File(SurveyAssets.photoPath(sid,row));
      assertEquals(old,SurveyAssets.archiveEntries(p.store).get("xx0.jpg"));
      assertFalse(SurveyAssets.archiveEntries(p.store).containsKey(row+".jpg"));
      File capture = new File(QaFixtureRule.root(),"camera.jpg");
      byte[] replacement = {19,20,21};
      ProjectDumpFixtures.write(capture,replacement);
      SurveyAssets.saveSection(sid,plot,capture,new MediaManager(data));
      File current = new File(SurveyAssets.photoPath(sid,row));
      assertNotEquals(old,current);
      assertArrayEquals(replacement,bytes(new java.io.FileInputStream(current)));
      assertEquals(current,SurveyAssets.archiveEntries(p.store).get("xx0.jpg"));
      assertArrayEquals(BYTES,bytes(new java.io.FileInputStream(old)));
      assertArrayEquals(BYTES,bytes(new java.io.FileInputStream(legacy)));
      // This photo doubles as a section image, even with optional media turned off.
      File destination = new File(QaFixtureRule.root(),"section-backup");
      assertTrue(destination.mkdir());
      BackupEngine engine = new BackupEngine(fixtures.app.getCacheDir(),new SurveyBackup(data,sid),BuildConfig.VERSION_NAME);
      FileBackupTarget target = new FileBackupTarget(destination);
      BackupEngine.Version backup = engine.create(p.store,target,false,false,true);
      assertEquals(BackupEngine.Level.VERIFIED,backup.level);
      String path = "assets/"+current.getName();
      assertEquals(replacement.length,target.size(backup.folder+"/"+path));
      File saved = new File(destination,backup.folder+"/"+path);
      assertTrue(QaFixtureRule.owns(saved) && saved.delete());
      try { engine.verify(target,backup.folder,backup.manifest.generation); fail(); }
      catch (BackupEngine.FileProblems problems) {
        assertTrue(problems.essential.contains(path));
        assertTrue(problems.optionalMedia.isEmpty());
      }
    }
  }

  @Test public void conversionResumesAfterFailedOwnerUpdateAndRetainsCommittedFiles() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      p.database.execSQL("CREATE TRIGGER reject_audio BEFORE UPDATE OF asset_id ON audio BEGIN SELECT RAISE(ABORT,'storage unavailable'); END");
      try { data.prepareSketches(sid,"Kitchen",null); fail("Expected conversion to stop"); }
      catch (StoreException expected) { assertTrue(expected.getMessage().contains("storage unavailable")); }
      assertFalse(SurveyAssets.ready(p.database));
      int committed = rowCount(p.store);
      assertEquals(3,committed);
      String first = SurveyAssets.photoPath(sid,1);
      p.database.execSQL("DROP TRIGGER reject_audio");
      data.prepareSketches(sid,"Kitchen",null);
      assertTrue(SurveyAssets.ready(p.database));
      assertEquals(committed + 2,rowCount(p.store));
      assertEquals(first,SurveyAssets.photoPath(sid,1));
      assertNull(SurveyAssets.takeMissingNotice(p.store));
    }
  }

  @Test public void noteEditsPreserveEmptyTextAndLineEndingsInArchives() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    TopoDroidApp.mData.prepareSketches(sid,"Kitchen",null);
    File legacy = new File(TDPath.getSurveyNoteFile("Kitchen"));
    byte[] original = bytes(new java.io.FileInputStream(legacy));
    for (String expected : new String[]{"","First line\r\nSecond line\n"}) {
      SurveyAssets.writeNote("Kitchen","",false);
      SurveyAssets.writeNote("Kitchen",expected,true);
      assertEquals(expected,SurveyAssets.readNote("Kitchen"));
      File archive = new File(QaFixtureRule.root(),"note.zip");
      assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(archive)));
      try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(archive)) {
        assertArrayEquals(expected.getBytes("UTF-8"),bytes(zip.getInputStream(zip.getEntry("Kitchen.txt"))));
      }
      assertArrayEquals(original,bytes(new java.io.FileInputStream(legacy)));
    }
  }

  @Test public void archiveKeepsDrawingAndSectionRolesOnOnePlotAndBytesForDetachedMedia() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    File audio = new File(QaFixtureRule.root(),"record.wav");
    ProjectDumpFixtures.write(audio,BYTES);
    SurveyAssets.saveAudio(sid,12,1,MediaInfo.TYPE_XSECTION,audio);
    SurveyAssets.saveAudio(sid,13,1,MediaInfo.TYPE_SHOT,audio);
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      FixtureRows.update(p.store,"audio",FixtureRows.values("shot_id",(Object)null),13);
      FixtureRows.update(p.store,"photo",FixtureRows.values("status,plot_id",1,null),2);
      // Plot zero is legal. Accidentally encoding a missing plot as zero would reconnect the PNG.
      FixtureRows.insert(p.store,"plot","id,name,type,status,ord",0,"zero",1,0,"A");
    }
    File zipFile = new File(QaFixtureRule.root(),"roles.zip");
    assertTrue(new Archiver().archiveSurvey(fixtures.app,android.net.Uri.fromFile(zipFile)));
    try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(zipFile)) {
      assertNotNull(zip.getEntry("11p.wav"));
      assertArrayEquals(BYTES,bytes(zip.getInputStream(zip.getEntry("12x.wav"))));
      assertArrayEquals(BYTES,bytes(zip.getInputStream(zip.getEntry("13s.wav"))));
      assertNotNull(zip.getEntry("2.png"));
    }
    fixtures.switchFolder("roles-import");
    fixtures.open();
    assertTrue(new Archiver().unArchive(fixtures.app,zipFile.getPath(),false)>=0);
    long imported = fixtures.activate("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(imported)) {
      try (Cursor row = p.database.rawQuery("SELECT id,reftype,plot_id,shot_id,asset_id FROM audio ORDER BY id",null)) {
        for (int[] expected : new int[][]{{11,2},{12,3},{13,1}}) {
          assertTrue(row.moveToNext());
          assertEquals(expected[0],row.getInt(0));
          assertEquals(expected[1],row.getInt(1));
          if (expected[0]==13) assertTrue(row.isNull(2)); else assertEquals(1,row.getInt(2));
          assertTrue(row.isNull(3));
          assertTrue(new AssetStore(p.store).verify(row.getLong(4)));
        }
        assertFalse(row.moveToNext());
      }
      try (Cursor row = p.database.rawQuery("SELECT reftype,plot_id,status,asset_id FROM photo WHERE id=2",null)) {
        assertTrue(row.moveToFirst());
        assertEquals(2,row.getInt(0));
        assertTrue(row.isNull(1));
        assertEquals(1,row.getInt(2));
        assertTrue(new AssetStore(p.store).verify(row.getLong(3)));
      }
      try (Cursor rows = p.database.rawQuery("PRAGMA foreign_key_check",null)) { assertFalse(rows.moveToFirst()); }
    }
    assertEquals(java.util.Collections.singletonList("Kitchen: Kept media records with missing shot or plot owners (2)"
        +" or an unspecified owner type (0)."),ProjectDumpFixtures.acknowledgeNotices());
    assertTrue(ProjectDumpFixtures.acknowledgeNotices().isEmpty());
  }

  @Test public void captureIdsSurviveCancellationDeletionAndReopen() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long first = data.nextPhotoId(sid), second = data.nextPhotoId(sid);
    assertTrue(second>first);
    assertEquals(second,data.insertPhotoRecord(sid,second,1,"two","","",0,"",MediaInfo.TYPE_SHOT,0));
    data.deletePhotoRecord(sid,second);
    assertEquals(first,data.insertPhotoRecord(sid,first,1,"one","","",0,"",MediaInfo.TYPE_PLOT,0));
    long reservedAudio = data.nextAudioId(sid);
    data.deleteAudioRecord(sid,reservedAudio);
    long sensor = data.nextSensorId(sid);
    data.closeDatabase();
    fixtures.open();
    data = TopoDroidApp.mData;
    assertTrue(data.nextAudioId(sid)>reservedAudio);
    assertTrue(data.nextSensorId(sid)>sensor);
    assertTrue(data.insertPhotoRecord(sid,-1,1,"three","","",0,"",MediaInfo.TYPE_SHOT,0)>second);
  }

  @Test public void failedStationPhotoDeletionRollsBackBothRecords() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    try (com.topodroid.store.ProjectRegistry.Connection p = data.db(sid)) {
      p.database.execSQL("CREATE TRIGGER protect_photo BEFORE UPDATE OF deleted ON photo WHEN NEW.deleted=1 BEGIN SELECT RAISE(ABORT,'last statement failed'); END");
      for (boolean station : new boolean[]{true,false}) {
        try {
          if (station) data.deleteStation(sid,"B"); else data.deletePhotoRecord(sid,3);
          fail("Deletion reported success");
        } catch (StoreException expected) { assertTrue(expected.getMessage().contains("last statement failed")); }
        try (Cursor row = p.database.rawQuery("SELECT f.id FROM stations_live s JOIN photo f ON f.id=s.photoId WHERE s.name='B'",null)) {
          assertTrue(row.moveToFirst());
          assertEquals(3,row.getLong(0));
        }
      }
      p.database.execSQL("DROP TRIGGER protect_photo");
      assertEquals(3,data.deleteStation(sid,"B"));
      assertNull(data.selectPhotoById(sid,3,MediaInfo.TYPE_STATION));
    }
  }

  @Test public void replacingAndDeletingAudioKeepsBothImmutableRecordings() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    File old = new File(SurveyAssets.mediaPath(sid,"audio","asset_id",11));
    byte[] original = bytes(new java.io.FileInputStream(old));
    File capture = new File(QaFixtureRule.root(),"recording.wav");
    ProjectDumpFixtures.write(capture,BYTES);
    File replacement = new File(SurveyAssets.saveAudio(sid,11,TopoDroidApp.mData.getPlotId(sid,"mainp"),MediaInfo.TYPE_PLOT,capture));
    assertNotEquals(old,replacement);
    assertEquals(replacement.getPath(),SurveyAssets.mediaPath(sid,"audio","asset_id",11));
    TopoDroidApp.mData.deleteAudioRecord(sid,11);
    assertNull(SurveyAssets.mediaPath(sid,"audio","asset_id",11));
    assertArrayEquals(original,bytes(new java.io.FileInputStream(old)));
    assertArrayEquals(BYTES,bytes(new java.io.FileInputStream(replacement)));
  }

  @Test public void missingLegacyPhotoLeavesRowUnlinkedAndReportsFilenameOnce() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importFileProject("Kitchen");
    File photos = new File(TDPath.getSurveyDir("Kitchen"), "photo");
    String name;
    try (com.topodroid.store.ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid);
         Cursor c = p.database.rawQuery("SELECT id FROM photo WHERE format=0 ORDER BY id LIMIT 1",null)) {
      assertTrue(c.moveToFirst());
      name = c.getLong(0)+".jpg";
      File missing = new File(photos,name);
      assertTrue(QaFixtureRule.owns(missing) && missing.delete());
      TopoDroidApp.mData.prepareSketches(sid,"Kitchen",null);
      assertNull(SurveyAssets.photoPath(sid,c.getLong(0)));
      assertEquals(name,SurveyAssets.takeMissingNotice(p.store));
      TopoDroidApp.mData.prepareSketches(sid,"Kitchen",null);
      assertNull(SurveyAssets.takeMissingNotice(p.store));
      assertFalse(SurveyAssets.archiveEntries(p.store).containsKey(name));
      BackupEngine engine = new BackupEngine(
          fixtures.app.getCacheDir(),new SurveyBackup(TopoDroidApp.mData,sid),BuildConfig.VERSION_NAME);
      File destination = new File(QaFixtureRule.root(),"unlinked");
      assertTrue(destination.mkdir());
      BackupEngine.Version version = engine.create(p.store,new FileBackupTarget(destination),true,true,true);
      assertEquals(BackupEngine.Level.INCOMPLETE,version.level);
      assertTrue(version.manifest.unlinkedCount()>0);
      assertFalse(version.manifest.full());
    }
  }

  @Test public void versionThreeRowProjectMigratesWithGoldenIntact() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    fixtures.importFileProject("Kitchen");
    File database = new File(TDPath.getSurveyDir("Kitchen"), ProjectStore.FILE_NAME);
    TopoDroidApp.mData.closeDatabase();
    assertTrue(QaFixtureRule.owns(database));
    assertTrue(SQLiteDatabase.deleteDatabase(database));
    try (InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v3.sqlite");
         FileOutputStream out = new FileOutputStream(database)) { ProjectDumpFixtures.copy(in, out); }
    try (SQLiteDatabase old = ProjectStore.openReader(database)) { assertEquals(3, old.getVersion()); }
    try (ProjectStore project = ProjectStore.open(database)) {
      assertEquals(com.topodroid.store.Migrations.VERSION, project.db().getVersion());
      assertEquals(0, rowCount(project));
      try (Cursor c = project.db().rawQuery("PRAGMA foreign_key_check", null)) { assertFalse(c.moveToFirst()); }
    }
    assertTrue(SQLiteDatabase.deleteDatabase(new File(database.getParentFile().getParentFile(), "catalog.sqlite")));
    fixtures.open();
    long sid = fixtures.activate("Kitchen");
    try (InputStream in = ProjectDumpFixtures.asset("goldens/project-dump/Kitchen.txt")) {
      java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
      ProjectDumpFixtures.copy(in, bytes);
      assertEquals(bytes.toString("UTF-8"), ProjectDump.dump(sid));
    }
  }
}
