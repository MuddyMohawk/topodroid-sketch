package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The folder and project database are authoritative. The catalog supplies work-folder lookups. */
public final class ProjectRegistry implements Closeable {
  final File root;
  final String appVersion;
  final RestoreEngine.Local local;
  private final SQLiteDatabase catalog;
  private boolean restorePending;
  private final Map<Long,ProjectStore> open = new LinkedHashMap<>(4,0.75f,true);
  private final Map<Long,Integer> users = new HashMap<>();
  private final Set<Long> pendingCheckpoints = new HashSet<>();
  private final Set<Long> closeWhenIdle = new HashSet<>();
  private long selected = -1;
  private long selectionChanges;
  private final Map<Long,File> creating = new HashMap<>();
  private final Set<Long> createdDirectories = new HashSet<>();
  final Map<String,String> legacySources = new LinkedHashMap<>(); // project UUID hex -> original identity
  private final Set<Long> migrationNotices = new TreeSet<>();
  private final List<String> problems = new ArrayList<>();
  private final Set<String> failedLegacyNames = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  public ProjectRegistry(File root, String appVersion) {
    this(root,appVersion,null);
  }

  public ProjectRegistry(File root, String appVersion, RestoreEngine.Local local) {
    this.root = root;
    this.appVersion = appVersion;
    this.local = local;
    if (!root.isDirectory() && !root.mkdirs()) throw new IllegalStateException("Cannot create work folder " + root);
    catalog = SQLiteDatabase.openDatabase(new File(root,"catalog.sqlite").getPath(), null,
        SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY, ProjectStore.PRESERVE_FILE);
    try {
      catalog.execSQL("CREATE TABLE IF NOT EXISTS project (sid INTEGER PRIMARY KEY, folder TEXT NOT NULL UNIQUE, uuid BLOB NOT NULL UNIQUE) STRICT");
      catalog.execSQL("CREATE TABLE IF NOT EXISTS config (key TEXT PRIMARY KEY, value TEXT) STRICT");
      String warning=RestoreSwap.recover(this);
      if (warning!=null) problems.add(warning);
      scan();
    } catch (RuntimeException e) { close(); throw e; }
  }

  public SQLiteDatabase catalog() { return catalog; }
  public static File workFolder() { return new File(com.topodroid.TDX.TDPath.getPathBase()); }
  public List<String> problems() { return new ArrayList<>(problems); }
  public synchronized List<String> migrationNotices() {
    List<String> messages = new ArrayList<>();
    for (long sid : migrationNotices) {
      try (Connection project = borrow(sid)) {
        if (project.store == null) continue;
        try (Cursor rows = project.database.rawQuery("SELECT value FROM meta WHERE key GLOB 'migration_notice:*' ORDER BY key",null)) {
          while (rows.moveToNext()) messages.add(folder(sid) + ": " + rows.getString(0));
        }
      }
    }
    return messages;
  }

  public synchronized void acknowledgeMigrationNotices(List<String> displayed) {
    for (long sid : new ArrayList<>(migrationNotices)) {
      try (Connection project = borrow(sid)) {
        if (project.store == null) continue;
        String prefix = folder(sid) + ": ";
        boolean empty = project.store.write(tx -> {
          for (String message : displayed) {
            if (message.startsWith(prefix)) tx.db().delete("meta","key GLOB 'migration_notice:*' AND value=?",
                new String[]{message.substring(prefix.length())});
          }
          try (Cursor rows = tx.db().rawQuery("SELECT 1 FROM meta WHERE key GLOB 'migration_notice:*' LIMIT 1",null)) {
            return !rows.moveToFirst();
          }
        });
        if (empty) migrationNotices.remove(sid);
      }
    }
  }

  void failedLegacy(String name) { failedLegacyNames.add(name); }
  void convertedLegacy(String name) { failedLegacyNames.remove(name); }
  public boolean reserved(String name) {
    if (name == null || name.isEmpty()) return false;
    try { return failedLegacyNames.contains(name) || file(root,name).exists(); }
    catch (IllegalArgumentException e) { return true; }
  }

  public static File file(File root, String name) {
    if (name == null || name.isEmpty() || ".".equals(name) || "..".equals(name)
        || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0)
      throw new IllegalArgumentException("Invalid survey folder: " + name);
    File dir = new File(root, name);
    try {
      if (!dir.getCanonicalFile().getParentFile().equals(root.getCanonicalFile()))
        throw new IllegalArgumentException("Survey folder outside work folder: " + name);
    } catch (IOException e) { throw new IllegalStateException("Cannot locate survey folder " + name, e); }
    return new File(dir, ProjectStore.FILE_NAME);
  }

  public synchronized long id(String name) {
    if (name == null) return -1;
    try (Cursor c = catalog.rawQuery("SELECT sid FROM project WHERE folder=? COLLATE NOCASE",new String[]{name})) {
      return c.moveToFirst() ? c.getLong(0) : -1;
    }
  }

  public synchronized String projectUuidHex(long sid) {
    try (Cursor c = catalog.rawQuery("SELECT hex(uuid) FROM project WHERE sid=?",new String[]{Long.toString(sid)})) {
      return c.moveToFirst() ? c.getString(0) : null;
    }
  }

  /** A copied work folder must not consume this tablet's outstanding captures for the original. */
  public synchronized String localProjectKey(long sid) {
    String id=projectUuidHex(sid);
    return id==null ? null : localProjectKey(id);
  }

  public String localProjectKey(String uuidHex) {
    String location = root.getAbsolutePath()+"/"+uuidHex.toUpperCase(java.util.Locale.US);
    return java.util.UUID.nameUUIDFromBytes(location.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
  }

  // An abandoned installation must be recovered before the old catalog can be used again.
  void restorePending(boolean pending) { restorePending=pending; }

  private void requireReady() {
    if (restorePending) throw new StoreException("Reopen this work folder to finish restoring the survey");
  }

  synchronized void closeForRestore(long sid) throws IOException {
    requireReady();
    ProjectStore store=open.get(sid);
    if (users.containsKey(sid) || creating.containsKey(sid) ||
        (store!=null && store.sketchSaves().hasSessions()))
      throw new IOException("Close the open survey or drawing before restoring");
    closeProject(sid);
  }

  synchronized long selectionChanges() { return selectionChanges; }

  synchronized String legacySource(String project) {
    return legacySources.get(project.toUpperCase(java.util.Locale.US));
  }

  public synchronized String folder(long sid) {
    try (Cursor c = catalog.rawQuery("SELECT folder FROM project WHERE sid=?",new String[]{Long.toString(sid)})) {
      return c.moveToFirst() ? c.getString(0) : null;
    }
  }

  public synchronized List<String> names() {
    List<String> names = new ArrayList<>();
    try (Cursor c = catalog.rawQuery("SELECT folder FROM project ORDER BY folder",null)) {
      while (c.moveToNext()) names.add(c.getString(0));
    }
    return names;
  }

  private long nextId() {
    try (Cursor c = catalog.rawQuery("SELECT coalesce(max(sid),0)+1 FROM project",null)) {
      c.moveToFirst();
      long sid = c.getLong(0);
      for (long pending : creating.keySet()) if (pending >= sid) sid = pending+1;
      return sid;
    }
  }

  private void scan() {
    File[] dirs = root.listFiles(File::isDirectory);
    if (dirs == null) throw new IllegalStateException("Cannot scan " + root);
    Arrays.sort(dirs);
    for (String name : names()) {
      if (!file(root,name).isFile()) catalog.delete("project","folder=?",new String[]{name});
    }
    for (File dir : dirs) {
      if (RestoreSwap.stagingName(dir.getName())) continue;
      if (!new File(dir,ProjectStore.FILE_NAME).isFile()) continue;
      try { register(dir.getName()); }
      catch (RuntimeException e) {
        catalog.delete("project","folder=?",new String[]{dir.getName()});
        problems.add(dir.getName() + ": " + e.getMessage());
      }
    }
  }

  synchronized long register(String name) { return register(name,-1); }

  /** Never adopt an existing folder, including an empty one or a case variant. */
  synchronized boolean freeCopyName(String name) throws IOException {
    requireReady();
    if (!catalog.isOpen()) throw new IOException("Work folder is closed");
    if (reserved(name) || id(name)>0) return false;
    String[] children = root.list();
    if (children==null) throw new IOException("Cannot list survey folders");
    for (String child : children) if (name.equalsIgnoreCase(child)) return false;
    return true;
  }

  /** A copy becomes discoverable only after all its assets are in place. */
  synchronized long installCopy(File staged,String name) throws IOException {
    File database = file(root,name);
    File destination = database.getParentFile();
    if (!freeCopyName(name) || !destination.mkdir())
      throw new IOException("Survey name is already in use or unavailable: "+name);
    File assets = new File(staged,"assets"), installed = new File(destination,"assets");
    boolean moved = false;
    try {
      if (installed.exists() || !assets.renameTo(installed)) throw new IOException("Cannot install restored media");
      moved = true;
      if (database.exists() || !new File(staged,ProjectStore.FILE_NAME).renameTo(database))
        throw new IOException("Cannot install restored survey");
    } catch (IOException e) {
      if (moved && !installed.renameTo(assets))
        e.addSuppressed(new IOException("Media left in "+installed));
      if (!destination.delete()) e.addSuppressed(new IOException("Reserved folder left at "+destination));
      throw e;
    }
    // The folder is authoritative now. If interrupted, scan() replays registration
    // and its pending catalog record on the next open. Never delete a published copy.
    try { return register(name); }
    catch (RuntimeException e) { throw new IOException("Copy installed. Reopen to retry registration of "+name,e); }
  }

  private synchronized long register(String name,long preferredId) {
    try (ProjectStore store = ProjectStore.open(file(root,name))) {
      SQLiteDatabase db = store.db();
      byte[] uuid;
      String uuidHex, source, storedName;
      try (Cursor c = db.rawQuery("SELECT id,name,value,hex(value),"
          + "(SELECT value FROM meta WHERE key='legacy_source') FROM survey_live,meta WHERE key='project_uuid'",null)) {
        if (!c.moveToFirst()) throw new IllegalStateException("Missing survey or project identity");
        if (c.getLong(0) != 1) throw new IllegalStateException("Invalid singleton survey header");
        storedName = c.getString(1);
        uuid = c.getBlob(2);
        uuidHex = c.getString(3);
        source = c.getString(4);
        if (uuid == null || uuid.length != 16 || c.moveToNext())
          throw new IllegalStateException("Invalid project identity");
      }
      long sid = preferredId;
      if (sid<=0 && source!=null) {
        try { sid = new org.json.JSONObject(source).optLong("sid",-1); }
        catch (org.json.JSONException e) { throw new StoreException("Invalid legacy survey identity"); }
      }
      try (Cursor c = catalog.rawQuery("SELECT folder,sid FROM project WHERE hex(uuid)=?",new String[]{uuidHex})) {
        if (c.moveToFirst()) {
          if (!name.equals(c.getString(0))) throw new IllegalStateException("Project UUID already registered in " + c.getString(0));
          sid = c.getLong(1);
        }
      }
      String occupant = folder(sid);
      if (sid<=0 || (occupant!=null && !name.equals(occupant))) sid = nextId();
      if (!name.equals(storedName)) store.write(tx -> { setHeaderName(tx,name); return null; });
      ContentValues values = new ContentValues();
      values.put("sid",sid);
      values.put("folder",name);
      values.put("uuid",uuid);
      boolean copiedSettings = false;
      catalog.beginTransaction();
      try {
        catalog.delete("project","folder=?",new String[]{name});
        catalog.insertOrThrow("project",null,values);
        try (Cursor settings = db.rawQuery("SELECT substr(key,17),value FROM meta WHERE key GLOB 'pending_catalog:*'",null)) {
          while (settings.moveToNext()) {
            String key = settings.getString(0), value = settings.getString(1);
            catalog.execSQL("INSERT INTO config(key,value) VALUES(?,?) ON CONFLICT(key) DO NOTHING",new Object[]{key,value});
            try (Cursor installed = catalog.query("config",new String[]{"value"},"key=?",new String[]{key},null,null,null)) {
              if (!installed.moveToFirst() || !java.util.Objects.equals(installed.getString(0),value))
                throw new StoreException("Conflicting work-folder setting: "+key);
            }
            copiedSettings = true;
          }
        }
        catalog.setTransactionSuccessful();
      } finally { catalog.endTransaction(); }
      if (copiedSettings) db.delete("meta","key GLOB 'pending_catalog:*'",null);
      try (Cursor pending = db.rawQuery("SELECT 1 FROM meta WHERE key GLOB 'migration_notice:*'",null)) {
        if (pending.moveToFirst()) migrationNotices.add(sid);
      }
      if (source != null) legacySources.put(uuidHex,source);
      return sid;
    }
  }

  public synchronized SQLiteDatabase db(long sid) {
    requireReady();
    ProjectStore store = open.get(sid);
    if (store == null) {
      String name = folder(sid);
      if (name == null) return null;
      store = ProjectStore.open(file(root,name));
      open.put(sid,store);
    }
    return store.db();
  }

  /** Hold a project while a caller uses its handle, including nested transactions. */
  public static final class Connection implements Closeable {
    public static final Connection EMPTY = new Connection(null,0,null,null);
    public final SQLiteDatabase database;
    public final ProjectStore store;
    private ProjectRegistry owner;
    private final long sid;
    private Connection(ProjectRegistry owner,long sid,SQLiteDatabase database,ProjectStore store) {
      this.store=store;
      this.owner=owner; this.sid=sid; this.database=database;
    }
    @Override public synchronized void close() {
      ProjectRegistry registry = owner;
      owner = null;
      if (registry != null) registry.release(sid);
    }
  }

  public synchronized Connection borrow(long sid) {
    SQLiteDatabase database = sid == 0 ? catalog : db(sid);
    if (database == null) return Connection.EMPTY;
    Integer count = users.get(sid);
    users.put(sid,count == null ? 1 : count+1);
    return new Connection(this,sid,database,open.get(sid));
  }

  private synchronized void release(long sid) {
    int count = users.get(sid);
    if (count == 1) {
      users.remove(sid);
      if (closeWhenIdle.remove(sid)) closeProject(sid);
      else if (pendingCheckpoints.remove(sid)) open.get(sid).checkpoint();
    } else users.put(sid,count-1);
    trim();
  }

  public synchronized void select(long sid) {
    long previous = selected;
    if (previous!=sid) ++selectionChanges;
    selected = sid;
    closeWhenIdle.remove(sid);
    if (previous != sid && previous > 0) {
      if (users.containsKey(previous)) closeWhenIdle.add(previous);
      else closeProject(previous);
    }
    trim();
  }

  private void trim() {
    if (open.size() <= 3) return;
    for (long id : new ArrayList<>(open.keySet())) {
      if (id != selected && !creating.containsKey(id) && !users.containsKey(id)) closeProject(id);
      if (open.size() <= 3) return;
    }
  }

  public synchronized long create(String name, int dataMode) {
    long existing = id(name);
    if (existing > 0) { db(existing); return existing; }
    long sid = beginNew(name,dataMode);
    try { return finishNew(sid); }
    finally { abandonNew(sid); }
  }

  /** An archive import can populate this sid through DataHelper before the final file is visible. */
  public long beginNew(String name, int dataMode) {
    return beginNew(name,dataMode,new ContentValues(),null);
  }

  public interface InitialRows { void write(long sid, ProjectStore project, Tx tx) throws Exception; }

  /** Stamp the header, survey data and attachment links together before publishing a new project. */
  public synchronized long beginNew(String name, int dataMode, ContentValues info, InitialRows populate) {
    requireReady();
    File file = file(root,name);
    File dir = file.getParentFile();
    if (creating.containsValue(file) || id(name) > 0 || file.exists())
      throw new IllegalStateException("A project already occupies " + dir);
    boolean madeDir = dir.mkdir();
    if (!madeDir && !dir.isDirectory()) throw new IllegalStateException("Cannot create survey folder " + dir);
    File stage = new File(dir,ProjectStore.FILE_NAME+".new");
    long sid = nextId();
    ProjectStore store = null;
    try {
      if (stage.exists() && !SQLiteDatabase.deleteDatabase(stage)) throw new IOException("Cannot remove interrupted creation");
      store = ProjectStore.create(stage,appVersion,null);
      final ProjectStore project = store;
      creating.put(sid,file);
      if (madeDir) createdDirectories.add(sid);
      open.put(sid,store);
      store.write(tx -> {
        tx.db().execSQL("INSERT INTO meta(key,value) VALUES ('sketch_authority','rows')");
        ContentValues header = new ContentValues();
        header.put("name",name);
        header.put("day","");
        header.put("comment","");
        header.putAll(info);
        header.put("datamode",dataMode);
        tx.insertWithId("survey",1,header);
        if (populate != null) populate.write(sid,project,tx);
        return null;
      });
      return sid;
    } catch (IOException | RuntimeException e) {
      creating.remove(sid);
      createdDirectories.remove(sid);
      open.remove(sid);
      if (store != null) store.close();
      if (stage.exists()) SQLiteDatabase.deleteDatabase(stage);
      if (madeDir) dir.delete();
      throw new IllegalStateException("Cannot create survey " + name,e);
    }
  }

  public synchronized long finishNew(long sid) {
    File file = creating.get(sid);
    if (file == null) throw new IllegalStateException("No survey is being created");
    closeProject(sid);
    File stage = new File(file.getParentFile(),ProjectStore.FILE_NAME+".new");
    if (file.exists() || !stage.renameTo(file)) throw new IllegalStateException("Cannot install " + file);
    try {
      long registered = register(file.getParentFile().getName(),sid);
      creating.remove(sid);
      createdDirectories.remove(sid);
      return registered;
    } catch (RuntimeException e) {
      SQLiteDatabase.deleteDatabase(file);
      throw e;
    }
  }

  public synchronized void abandonNew(long sid) {
    File file = creating.get(sid);
    if (file == null) return;
    closeProject(sid);
    File stage = new File(file.getParentFile(),ProjectStore.FILE_NAME+".new");
    if (stage.exists()) SQLiteDatabase.deleteDatabase(stage);
    creating.remove(sid);
    if (createdDirectories.remove(sid)) file.getParentFile().delete(); // Only an empty directory can be removed.
  }

  public synchronized void closeProject(long sid) {
    if (users.containsKey(sid)) throw new IllegalStateException("Survey is still in use");
    ProjectStore store = open.get(sid);
    if (store != null) store.close();
    open.remove(sid);
    pendingCheckpoints.remove(sid);
    closeWhenIdle.remove(sid);
  }

  private static void setHeaderName(Tx tx, String name) {
    ContentValues values = new ContentValues();
    values.put("name",name);
    SurveySchema.updateHeader(tx,values);
  }

  public synchronized boolean rename(long sid, String name) {
    requireReady();
    String old = folder(sid);
    if (old == null || id(name) > 0) return false;
    File from = file(root,old).getParentFile(), to = file(root,name).getParentFile();
    closeProject(sid);
    if (to.exists() || !from.renameTo(to)) return false;
    // The folder is authoritative. A scan repairs either interrupted database update.
    catalog.execSQL("UPDATE project SET folder=? WHERE sid=?",new Object[]{name,sid});
    try (Connection project = borrow(sid)) {
      project.store.write(tx -> { setHeaderName(tx,name); return null; });
    }
    return true;
  }

  public synchronized void delete(long sid) {
    requireReady();
    String name = folder(sid);
    if (name == null) return;
    closeProject(sid);
    File file = file(root,name);
    if (file.exists()) {
      SQLiteDatabase.deleteDatabase(file);
      if (file.exists()) throw new IllegalStateException("Cannot delete " + file);
    }
    catalog.delete("project","sid=?",new String[]{Long.toString(sid)});
  }

  public synchronized void checkpoint() {
    for (Map.Entry<Long,ProjectStore> entry : open.entrySet()) {
      if (users.containsKey(entry.getKey())) pendingCheckpoints.add(entry.getKey());
      else entry.getValue().checkpoint();
    }
  }

  @Override public synchronized void close() {
    if (!users.isEmpty()) throw new IllegalStateException("Work folder is still in use");
    RuntimeException failure = null;
    for (ProjectStore store : open.values()) {
      try { store.close(); }
      catch (RuntimeException e) {
        if (failure == null) failure = e; else failure.addSuppressed(e);
      }
    }
    open.clear();
    pendingCheckpoints.clear();
    catalog.close();
    if (failure != null) throw failure;
  }
}
