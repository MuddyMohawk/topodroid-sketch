package com.topodroid.store;

import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.QaFixtureRule;
import com.topodroid.TDX.QaJUnit4;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class LegacyConversionInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private File root, cache;
  private final Map<File,byte[]> original = new LinkedHashMap<>();

  private static byte[] hash(File f) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    try (FileInputStream in = new FileInputStream(f)) {
      byte[] bytes = new byte[8192];
      int n;
      while ((n = in.read(bytes)) != -1) digest.update(bytes,0,n);
    }
    return digest.digest();
  }

  private void unpack() throws Exception {
    root = new File(QaFixtureRule.root(),"work");
    cache = new File(QaFixtureRule.root(),"conversion-private");
    assertTrue(cache.mkdir());
    try (ZipInputStream zip = new ZipInputStream(InstrumentationRegistry.getInstrumentation()
        .getContext().getAssets().open("fixtures/legacy-workdir-v60.zip"))) {
      ZipEntry entry;
      while ((entry = zip.getNextEntry()) != null) {
        File f = new File(root,entry.getName());
        assertTrue(f.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator));
        if (entry.isDirectory()) continue;
        assertTrue(f.getParentFile().isDirectory() || f.getParentFile().mkdirs());
        try (FileOutputStream out = new FileOutputStream(f)) {
          byte[] buf = new byte[8192];
          int n;
          while ((n = zip.read(buf)) != -1) out.write(buf,0,n);
        }
        original.put(f,hash(f));
      }
    }
  }

  private List<String> run(ProjectRegistry r, LegacyConversion.Hook hook) throws Exception {
    return new LegacyConversion(r,hook).convert(cache,null);
  }

  @Test public void interruptedPrivateSnapshotIsReplacedFromTheOriginal() throws Exception {
    unpack();
    File working = new File(cache,"working");
    assertTrue(working.mkdir());
    File interrupted = new File(working,LegacyConversion.LEGACY);
    try (FileOutputStream out = new FileOutputStream(interrupted)) { out.write(42); }
    try (ProjectRegistry registry = new ProjectRegistry(root,"qa")) {
      assertTrue(run(registry,(step,name) -> {
        if ("open".equals(step)) assertEquals(new File(root,LegacyConversion.LEGACY).length(),interrupted.length());
      }).isEmpty());
      assertEquals(2,registry.names().size());
      assertFalse(working.exists());
    }
  }

  @Test public void verifiedConversionDoesNotResurrectRenamedOrDeletedSurveys() throws Exception {
    unpack();
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      List<String> errors = run(r,null);
      assertTrue(errors.toString(),errors.isEmpty());
      assertEquals(2,r.names().size());
      for (Map.Entry<File,byte[]> e : original.entrySet()) assertArrayEquals(e.getKey().getName(),e.getValue(),hash(e.getKey()));
      assertTrue(r.rename(r.id("Kitchen"),"Renamed"));
      r.delete(r.id("Demo"));
    }
    for (int pass=0; pass<2; ++pass) {
      if (pass == 1) assertTrue(SQLiteDatabase.deleteDatabase(new File(root,"catalog.sqlite")));
      try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
        assertTrue(run(r,(step,name) -> fail("Unexpected legacy operation: " + step)).isEmpty());
        assertEquals(java.util.Collections.singletonList("Renamed"),r.names());
      }
    }
  }

  @Test public void failedCopyRetriesAndUnrelatedProjectSurvives() throws Exception {
    unpack();
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      List<String> errors = run(r,(step,name) -> {
        if ("copied".equals(step) && "Kitchen".equals(name)) throw new IllegalStateException("injected failure");
      });
      assertEquals(errors.toString(),1,errors.size());
      assertFalse(ProjectRegistry.file(root,"Kitchen").exists());
      assertFalse(new File(root,"Kitchen/project.sqlite.tmp").exists());
      long unrelated = r.create("Kitchen",0);
      try (ProjectRegistry.Connection project = r.borrow(unrelated)) {
        project.store.write(tx -> { android.content.ContentValues row = new android.content.ContentValues();
          row.put("comment","untouched"); tx.update("survey",1,row); return null; });
      }
      assertEquals(1,run(r,null).size());
      try (android.database.Cursor c = r.db(unrelated).rawQuery("SELECT comment FROM survey",null)) {
        assertTrue(c.moveToFirst()); assertEquals("untouched",c.getString(0));
      }
      r.delete(unrelated);
      List<String> retried = run(r,null);
      assertTrue(retried.toString(),retried.isEmpty());
    }
  }

  @Test public void repairsMissingLedgerEntryAfterInstall() throws Exception {
    unpack();
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      try {
        run(r,(step,name) -> { if ("installed".equals(step) && "Kitchen".equals(name)) throw new IllegalStateException("power loss"); });
        fail("Expected interruption");
      } catch (IllegalStateException e) { assertEquals("power loss",e.getMessage()); }
    }
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      assertTrue(run(r,(step,name) -> fail("Unexpected legacy operation: " + step)).isEmpty());
      assertEquals(2,r.names().size());
    }
  }

  @Test public void replacementInputReusingAnIdKeepsBothProjects() throws Exception {
    unpack();
    File live = new File(root,LegacyConversion.LEGACY);
    File replacement = new File(cache,"replacement-"+java.util.UUID.randomUUID());
    try (FileInputStream in = new FileInputStream(live); FileOutputStream out = new FileOutputStream(replacement)) {
      byte[] buf = new byte[32768];
      int n;
      while ((n=in.read(buf))!=-1) out.write(buf,0,n);
    }
    try (SQLiteDatabase copy = SQLiteDatabase.openDatabase(replacement.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      copy.execSQL("UPDATE surveys SET name='Replacement',created=123 WHERE name='Kitchen'");
    }
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      assertTrue(run(r,null).isEmpty());
      long original = r.id("Kitchen");
      try (FileInputStream in = new FileInputStream(replacement); FileOutputStream out = new FileOutputStream(live)) {
        byte[] buf = new byte[32768];
        int n;
        while ((n=in.read(buf))!=-1) out.write(buf,0,n);
      }
      assertTrue(run(r,null).isEmpty());
      long assigned = r.id("Replacement");
      assertTrue(assigned > 0 && assigned != original);
      assertEquals(original,r.id("Kitchen"));
      try (android.database.Cursor c = r.catalog().rawQuery("SELECT sid FROM project WHERE folder='Replacement'",null)) {
        assertTrue(c.moveToFirst()); assertEquals(assigned,c.getLong(0)); assertFalse(c.moveToNext());
      }
      try (android.database.Cursor c = r.db(assigned).rawQuery("SELECT value FROM meta WHERE key='legacy_source'",null)) {
        assertTrue(c.moveToFirst());
        assertEquals(original,new org.json.JSONObject(c.getString(0)).getLong("sid"));
      }
      assertTrue(run(r,(step,name) -> fail(step)).isEmpty());
    } finally { SQLiteDatabase.deleteDatabase(replacement); }
  }

  @Test public void upgradesOnlyThePrivateCopyOfAV59Database() throws Exception {
    unpack();
    File legacy = new File(root,LegacyConversion.LEGACY);
    File input = new File(root,"fixture-preparation.sqlite");
    assertTrue(legacy.renameTo(input));
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(input.getPath(),null,SQLiteDatabase.OPEN_READWRITE)) {
      db.execSQL("ALTER TABLE stations DROP COLUMN photoId");
      db.setVersion(59);
    }
    assertTrue(input.renameTo(legacy));
    byte[] old = hash(legacy);
    try (ProjectRegistry r = new ProjectRegistry(root,"qa")) {
      assertTrue(run(r,null).isEmpty());
      try (android.database.Cursor c = r.db(r.id("Kitchen")).rawQuery("SELECT photoId FROM stations",null)) {
        assertTrue(c.moveToFirst());
        assertEquals(0,c.getLong(0));
      }
    }
    assertArrayEquals(old,hash(legacy));
  }
}
