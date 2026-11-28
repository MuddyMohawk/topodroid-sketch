package com.topodroid.store;

import android.database.Cursor;
import android.system.ErrnoException;
import android.system.Os;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads public legacy files as bytes. Only the private snapshot is opened by SQLite. */
public final class LegacyConversion {
  private static final String[] LEGACY_CHILD_TABLES = {"shots","fixeds","stations","plots","photos","sensors","audios","originals"};
  static final String LEGACY = "distox14.sqlite";
  public interface Progress { void survey(String name, int position, int total); }
  interface Hook { void reached(String step, String name); }
  private final ProjectRegistry registry;
  private final File ledgerFile;
  private final JSONObject ledger;
  private final JSONObject entries;
  private final Hook hook;

  public static boolean hasSource(File root) { return new File(root,LEGACY).isFile(); }

  public static synchronized List<String> run(ProjectRegistry registry, File privateDirectory, Progress progress) {
    try { return new LegacyConversion(registry,null).convert(privateDirectory,progress); }
    catch (IOException | JSONException e) { throw new IllegalStateException("Cannot convert legacy surveys: " + e.getMessage(),e); }
  }

  LegacyConversion(ProjectRegistry registry, Hook hook) throws IOException, JSONException {
    this.registry = registry;
    this.hook = hook;
    ledgerFile = new File(registry.root,"legacy-converted.json");
    if (ledgerFile.exists()) {
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      read(ledgerFile,bytes,null);
      ledger = new JSONObject(bytes.toString("UTF-8"));
      entries = ledger.getJSONObject("entries");
    } else {
      ledger = new JSONObject();
      entries = new JSONObject();
      ledger.put("entries",entries);
    }
  }

  private static void read(File file, OutputStream out, MessageDigest digest) throws IOException {
    byte[] buf = new byte[65536];
    try (FileInputStream in = new FileInputStream(file)) {
      int n;
      while ((n = in.read(buf)) != -1) {
        if (out != null) out.write(buf,0,n);
        if (digest != null) digest.update(buf,0,n);
      }
    }
  }

  private static String hash(File file, File copy) throws IOException {
    MessageDigest digest;
    try { digest = MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    try (OutputStream out = copy == null ? null : new FileOutputStream(copy)) { read(file,out,digest); }
    StringBuilder result = new StringBuilder();
    for (byte b : digest.digest()) result.append(String.format(java.util.Locale.ROOT,"%02x",b & 255));
    return result.toString();
  }

  private static String fingerprint(File original, File copy) throws IOException {
    String main = hash(original,copy);
    File journal = new File(original.getPath()+"-journal");
    return main + "/" + (journal.exists() ? hash(journal,copy == null ? null : new File(copy.getPath()+"-journal")) : "-");
  }

  private void saveLedger() throws IOException {
    File tmp = new File(registry.root,ledgerFile.getName()+".tmp");
    try (FileOutputStream out = new FileOutputStream(tmp)) {
      out.write(ledger.toString().getBytes(StandardCharsets.UTF_8));
      out.getFD().sync();
    }
    try { Os.rename(tmp.getPath(),ledgerFile.getPath()); }
    catch (ErrnoException e) { throw new IOException("Cannot install conversion ledger",e); }
  }

  private static String key(JSONObject src) throws JSONException {
    return new JSONArray().put(src.getLong("sid")).put(src.getString("name")).put(src.get("created")).toString();
  }

  private boolean converted(String key) {
    JSONObject entry = entries.optJSONObject(key);
    return entry != null && "converted".equals(entry.optString("status"));
  }

  private void record(JSONObject src, String uuid, String reason) throws JSONException, IOException {
    JSONObject entry = new JSONObject(src.toString());
    entry.put("status",reason == null ? "converted" : "failed");
    entry.put("uuid",uuid);
    entry.put("reason",reason);
    entry.put("date",System.currentTimeMillis());
    entry.put("app_version",registry.appVersion);
    entries.put(key(src),entry);
    saveLedger();
  }

  private boolean complete(String fingerprint) throws JSONException {
    if (!fingerprint.equals(ledger.optString("fingerprint"))) return false;
    JSONArray expected = ledger.optJSONArray("expected");
    if (expected == null) return false;
    for (int i=0; i<expected.length(); ++i) if (!converted(expected.getString(i))) return false;
    return true;
  }

  List<String> convert(File privateDirectory, Progress progress) throws IOException, JSONException {
    List<String> failures = registry.problems();
    for (Map.Entry<String,String> source : registry.legacySources.entrySet()) {
      JSONObject src = new JSONObject(source.getValue());
      if (!converted(key(src))) record(src,source.getKey(),null);
    }
    // Only this converter owns this directory. Reclaim a private copy left by a stopped process.
    File dir = new File(privateDirectory,"working");
    File snapshot = new File(dir,LEGACY);
    if (dir.exists()) {
      SQLiteDatabase.deleteDatabase(snapshot);
      if (!dir.delete()) throw new IOException("Cannot clear the private conversion folder");
    }
    File original = new File(registry.root,LEGACY);
    if (!original.exists()) return failures;
    if (new File(original.getPath()+"-wal").length() > 0)
      throw new IOException("The legacy database has an outstanding write-ahead log. Close and checkpoint it in the application that wrote it before conversion.");
    String fingerprint = fingerprint(original,null);
    if (complete(fingerprint)) return failures;
    if (!dir.mkdir()) throw new IOException("Cannot create private conversion folder");
    try {
      if (!fingerprint.equals(fingerprint(original,snapshot)) || !fingerprint.equals(fingerprint(original,null)))
        throw new IOException("Legacy database changed during conversion. Close the other writer and retry.");
      if (hook != null) hook.reached("open",null);
      int oldVersion = LegacyDatabase.prepare(snapshot);
      try (SQLiteDatabase legacy = SQLiteDatabase.openDatabase(snapshot.getPath(),null,SQLiteDatabase.OPEN_READONLY,ProjectStore.PRESERVE_FILE)) {
        JSONArray expected = new JSONArray();
        List<JSONObject> surveys = new ArrayList<>();
        try (Cursor c = legacy.rawQuery("SELECT id,name,created FROM surveys ORDER BY id",null)) {
          while (c.moveToNext()) {
            JSONObject src = new JSONObject().put("sid",c.getLong(0)).put("name",c.getString(1))
                .put("created",c.isNull(2) ? JSONObject.NULL : c.getLong(2)).put("database_version",oldVersion);
            surveys.add(src);
            expected.put(key(src));
          }
        }
        if (!fingerprint.equals(ledger.optString("fingerprint"))) copyConfigs(legacy,registry.catalog(),-1);
        ledger.put("fingerprint",fingerprint).put("expected",expected);
        saveLedger();
        int position = 0;
        for (JSONObject src : surveys) {
          ++position;
          if (converted(key(src))) continue;
          String name = src.getString("name");
          if (progress != null) progress.survey(name,position,surveys.size());
          String uuid;
          try { uuid = install(legacy,snapshot,src); }
          catch (RuntimeException | IOException e) {
            String reason = e.getMessage() == null ? e.toString() : e.getMessage();
            record(src,null,reason);
            registry.failedLegacy(name);
            failures.add(name + ": " + reason + ". The survey remains in the legacy database.");
            continue;
          }
          if (hook != null) hook.reached("installed",name);
          record(src,uuid,null);
          registry.convertedLegacy(name);
        }
      }
    } finally {
      File[] copies = dir.listFiles();
      if (copies != null) for (File f : copies) f.delete();
      dir.delete();
    }
    return failures;
  }

  private static long copyConfigs(SQLiteDatabase legacy, SQLiteDatabase target, long sid) {
    long count = 0;
    target.beginTransaction();
    try (Cursor c = legacy.rawQuery("SELECT key,value,rowid FROM configs ORDER BY rowid",null)) {
      while (c.moveToNext()) {
        String key = c.getString(0);
        if (ProjectConfig.owner(key) != sid) continue;
        target.execSQL(sid < 0 ? "INSERT OR IGNORE INTO config (key,value) VALUES (?,?)"
            : "INSERT INTO configs (key,value) SELECT key,value FROM legacy.configs WHERE rowid=?",
          sid < 0 ? new Object[]{key,c.getString(1)} : new Object[]{c.getLong(2)});
        ++count;
      }
      target.setTransactionSuccessful();
    } finally { target.endTransaction(); }
    return count;
  }

  private static long count(SQLiteDatabase db, String table, String where, String[] args) {
    try (Cursor c = db.rawQuery("SELECT count(*) FROM " + table + where,args)) {
      c.moveToFirst();
      return c.getLong(0);
    }
  }

  private static void copyTable(SQLiteDatabase db, String table, long sid) {
    // Destination v1 determines the named list on both sides, independent of legacy column order.
    StringBuilder columns = new StringBuilder();
    StringBuilder sourceColumns = new StringBuilder();
    try (Cursor c = db.rawQuery("PRAGMA main.table_info(" + table + ")",null)) {
      while (c.moveToNext()) {
        String field = c.getString(1);
        // These columns belong to the project schema and have no v60 source.
        if ((table.equals("shots") && field.equals("ord"))
            || (table.equals("surveys") && field.equals("note"))
            || ((table.equals("photos") || table.equals("audios")) && field.equals("asset_id"))
            || (table.equals("plots") && (field.equals("section_jpg_asset_id") || field.equals("section_png_asset_id")))) continue;
        if (columns.length() > 0) { columns.append(','); sourceColumns.append(','); }
        String column = field.replace("\"","\"\"");
        columns.append('"').append(column).append('"');
        sourceColumns.append("src.\"").append(column).append('"');
      }
    }
    String id = table.equals("surveys") ? "id" : "surveyId";
    db.execSQL("INSERT INTO main."+table+" ("+columns+") SELECT "+sourceColumns+" FROM legacy."+table+" AS src WHERE src."+id+"=?",
        new Object[]{sid});
  }

  private String install(SQLiteDatabase legacy, File snapshot, JSONObject src) throws IOException, JSONException {
    long sid = src.getLong("sid");
    String name = src.getString("name");
    File project = ProjectRegistry.file(registry.root,name);
    File dir = project.getParentFile();
    if (project.exists() || registry.id(name) > 0) throw new IOException("A project already occupies this folder");
    if (!dir.isDirectory() && !dir.mkdir()) throw new IOException("Cannot create survey folder");
    File tmp = new File(dir,ProjectStore.FILE_NAME+".tmp");
    if (tmp.exists() && !SQLiteDatabase.deleteDatabase(tmp)) throw new IOException("Cannot remove interrupted conversion");
    String uuid;
    try {
      try (ProjectStore store = ProjectStore.createForLegacyCopy(tmp,registry.appVersion,src.toString())) {
        SQLiteDatabase db = store.db();
        long configs;
        db.beginTransaction();
        try {
          db.execSQL("ATTACH DATABASE ? AS legacy",new Object[]{snapshot.getPath()});
          copyTable(db,"surveys",sid);
          for (String table : LEGACY_CHILD_TABLES) copyTable(db,table,sid);
          ShotOrder.initializeLegacyOrder(db);
          configs = copyConfigs(legacy,db,sid);
          if (hook != null) hook.reached("copied",name);
          db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        db.execSQL("DETACH DATABASE legacy");
        ProjectStore.check(db,"integrity_check");
        if (count(db,"surveys","",null) != 1 || count(db,"configs","",null) != configs)
          throw new IOException("Survey or config verification failed");
        String[] args = { Long.toString(sid) };
        for (String table : LEGACY_CHILD_TABLES) {
          if (count(db,table,"",null) != count(legacy,table," WHERE surveyId=?",args))
            throw new IOException("Row count mismatch in " + table);
        }
        Migrations.apply(db);
        ProjectStore.check(db,"integrity_check");
        try (Cursor c = db.rawQuery("SELECT hex(value) FROM meta WHERE key='project_uuid'",null)) {
          c.moveToFirst();
          uuid = c.getString(0);
        }
      }
      if (project.exists() || !tmp.renameTo(project)) throw new IOException("Cannot install verified project");
    } finally { if (tmp.exists()) SQLiteDatabase.deleteDatabase(tmp); }
    registry.register(name);
    return uuid;
  }
}
