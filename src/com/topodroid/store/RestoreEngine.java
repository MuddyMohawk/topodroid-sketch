package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.util.TDString;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import org.json.*;
import static com.topodroid.store.BackupManifest.Entry;
import static com.topodroid.store.BackupManifest.require;

/** Worker-thread operations. Replacement requires a one-use confirmation and a checked tablet pin. */
public final class RestoreEngine {
  /** Local state must be available before registry discovery, even with no selected survey. */
  public interface Local {
    Object captureLock();
    boolean pending(String localKey);
    boolean resolve(long sid);
    FileBackupTarget tablet() throws IOException;
    BackupEngine engine(long sid);
    default void installedStep(int step) throws IOException { } // Interruption tests.
  }

  public interface Symbols {
    File destination(String kind,String name) throws IOException;
    void validate(String kind,String name,File staged) throws IOException;
  }

  public static final class Review {
    public final BackupManifest manifest;
    public final List<String> damagedMedia;
    public final Map<String,Integer> excludedMedia;
    private final BackupTarget target;
    private final String folder;

    private Review(BackupTarget target,String folder,BackupManifest manifest,List<String> damaged) {
      this.target = target;
      this.folder = folder;
      this.manifest = manifest;
      damagedMedia = Collections.unmodifiableList(new ArrayList<>(damaged));
      excludedMedia = Collections.unmodifiableMap(new LinkedHashMap<>(manifest.omitted));
    }

    public boolean needsAgreement() { return !manifest.full() || !damagedMedia.isEmpty(); }
  }

  public static final class Copy {
    public final long sid;
    public final String projectId;
    public final List<String> symbolConflicts;
    Copy(long sid,String projectId,List<String> conflicts) {
      this.sid = sid;
      this.projectId = projectId;
      symbolConflicts = Collections.unmodifiableList(conflicts);
    }
  }

  public static final class Use {
    public final String name,projectId;
    public final long timeMillis;
    public final boolean recovered,inPlace;
    public final String safetyGeneration;
    Use(JSONObject record) throws JSONException {
      name = record.getString("name");
      projectId = record.getString("copy");
      timeMillis = record.getLong("time");
      recovered = record.getBoolean("recovered");
      inPlace = record.has("beforeRestore");
      safetyGeneration = record.optString("beforeRestore",null);
    }
  }

  private final ProjectRegistry projects;
  private final BackupEngine backups;
  private final Symbols symbols;

  public RestoreEngine(ProjectRegistry projects,BackupEngine backups,Symbols symbols) {
    this.projects = projects;
    this.backups = backups;
    this.symbols = symbols;
  }

  public Review inspect(BackupTarget target,String folder,String generation) throws IOException {
    try {
      return new Review(target,folder,backups.verify(target,folder,generation),Collections.emptyList());
    } catch (BackupEngine.FileProblems issues) {
      if (!issues.essential.isEmpty()) throw issues;
      return new Review(target,folder,issues.manifest,issues.optionalMedia);
    }
  }

  public String suggestName(Review review) throws IOException {
    String base = review.manifest.name+(review.damagedMedia.isEmpty() ? "-copy" : "-recovered");
    String name = base;
    for (int n=2; !projects.freeCopyName(name); ++n) name = base+"-"+n;
    return name;
  }

  private static String historyKey(Review review) {
    return "backup_use:"+review.manifest.projectId+":"+review.manifest.generation+":";
  }

  /** Registration consumes pending_catalog entries transactionally, including after a restart.
   * The new UUID makes a retry of the same registration idempotent. */
  private static void receipt(SQLiteDatabase db,Review review,String uuid,String name) throws JSONException {
    String value = new JSONObject().put("copy",uuid).put("name",name).put("time",System.currentTimeMillis())
        .put("location",review.target.location()).put("snapshot",review.manifest.snapshot.digest)
        .put("recovered",!review.damagedMedia.isEmpty()).toString();
    db.execSQL("INSERT INTO meta(key,value) VALUES(?,?)",
        new Object[]{"pending_catalog:"+historyKey(review)+uuid,value});
  }

  public List<Use> history(BackupTarget target,String folder,BackupManifest manifest) throws IOException {
    return history(new Review(target,folder,manifest,Collections.emptyList()));
  }

  public List<Use> history(Review review) throws IOException {
    List<Use> result = new ArrayList<>();
    try (Cursor rows = projects.catalog().rawQuery("SELECT value FROM config WHERE key GLOB ?",
        new String[]{historyKey(review)+"*"})) {
      while (rows.moveToNext()) {
        JSONObject record = new JSONObject(rows.getString(0));
        if (review.target.location().equals(record.getString("location")) &&
            review.manifest.snapshot.digest.equals(record.getString("snapshot"))) result.add(new Use(record));
      }
    } catch (JSONException e) { throw new IOException("Invalid restore history",e); }
    Collections.sort(result,(a,b)->Long.compare(b.timeMillis,a.timeMillis));
    return result;
  }

  private Review recheck(Review review) throws IOException {
    Review now=inspect(review.target,review.folder,review.manifest.generation);
    require(Arrays.equals(review.manifest.encode(),now.manifest.encode())
        && review.damagedMedia.equals(now.damagedMedia),"backup changed since review");
    return now;
  }

  /** Keep the selected files alive until the user cancels or confirms. Closing never removes a pin. */
  public final class Prepared implements Closeable {
    public final Review selected;
    public final BackupEngine.Version beforeRestore;
    private final long sid,selection;
    private final BackupEngine.Reader reader;
    private boolean closed;

    private Prepared(long sid,long selection,Review selected,BackupEngine.Version before,BackupEngine.Reader reader) {
      this.sid=sid;
      this.selection=selection;
      this.selected=selected;
      this.beforeRestore=before;
      this.reader=reader;
    }

    @Override public synchronized void close() {
      closed=true;
      reader.close();
    }

    /** Only call for an explicit final confirmation of this pair of versions. */
    public synchronized List<String> confirm() throws IOException {
      require(!closed,"restore confirmation expired");
      try {
        Review now=recheck(selected);
        try (Staged stage=stage(now,beforeRestore.manifest.name,true)) {
          synchronized (BackupEngine.HISTORY) {
            synchronized (projects.local.captureLock()) {
              synchronized (projects) {
                require(selection==projects.selectionChanges() && beforeRestore.manifest.name.equals(projects.folder(sid)),
                    "survey changed after protection");
                require(!projects.local.pending(projects.localProjectKey(sid)),"pending captures prevent restore");
                projects.closeForRestore(sid);
                recheck(selected);
                return RestoreSwap.install(projects,stage.ready,stage.restored,selected.manifest,selected.target.location(),
                    beforeRestore,()->installSymbols(now,stage.directory));
              }
            }
          }
        }
      } catch (RuntimeException e) { throw new IOException("Cannot restore survey: "+e.getMessage(),e); }
      finally { close(); }
    }
  }

  /** First user action. No installation is attempted until Prepared.confirm(). */
  public Prepared prepare(long sid,Review review) throws IOException {
    require(projects.local!=null && sid>0,"local recovery unavailable");
    require(!review.needsAgreement(),"only a checked full backup can replace a survey");
    BackupEngine.Reader reader=BackupEngine.retain(review.target,review.folder,review.manifest.generation);
    boolean ready=false;
    try {
      long selection=projects.selectionChanges();
      recheck(review);
      try (ProjectRegistry.Connection live=projects.borrow(sid)) {
        require(live.store!=null && review.manifest.projectId.equals(BackupHistory.projectId(live.store)),
            "different survey");
        live.store.sketchSaves().flush();
        require(projects.local.resolve(sid),"pending captures prevent restore");
        BackupHistory history=BackupHistory.forProject(projects.local.engine(sid),live.store,projects.local.tablet());
        BackupEngine.Version before=history.beforeRestore(live.store);
        require(before.level==BackupEngine.Level.VERIFIED && before.manifest.full() && !before.pendingCapture,
            "current survey could not be fully protected");
        require(history.status(before.manifest).pins.contains(BackupHistory.Pin.BEFORE_RESTORE),"missing safety pin");
        require(selection==projects.selectionChanges() && live.store.revision()==before.manifest.revision,
            "survey changed during protection");
        ready=true;
        return new Prepared(sid,selection,review,before,reader);
      }
    } catch (RuntimeException e) { throw new IOException("Cannot protect survey: "+e.getMessage(),e); }
    finally { if (!ready) reader.close(); }
  }

  /** Recheck the same source and omissions after the user has reviewed them. */
  public Copy restoreCopy(Review review,String name,boolean acceptOmissions) throws IOException {
    try (BackupEngine.Reader ignored=BackupEngine.retain(review.target,review.folder,review.manifest.generation)) {
      return installCopy(review,name,acceptOmissions);
    }
  }

  private Copy installCopy(Review review,String name,boolean acceptOmissions) throws IOException {
    if (review.needsAgreement() && !acceptOmissions) throw new IOException("Review the omitted media first");
    if (name==null || name.isEmpty() || name.startsWith(".") || name.indexOf(0)>=0
        || !name.equals(TDString.spacesToUnderscore(name)) || TDString.hasSpecials(name))
      throw new IOException("Invalid survey name");
    if (!projects.freeCopyName(name)) throw new IOException("Survey name is already in use: "+name);
    Review now = recheck(review);
    try (Staged stage=stage(now,name,false)) {
      List<String> conflicts=installSymbols(now,stage.directory);
      return new Copy(projects.installCopy(stage.ready,name),stage.restored.projectId,conflicts);
    }
  }

  private static final class Staged implements Closeable {
    final File directory,ready;
    final BackupInventory restored;
    Staged(File directory,File ready,BackupInventory restored) {
      this.directory=directory;
      this.ready=ready;
      this.restored=restored;
    }
    @Override public void close() { discard(directory); }
  }

  private Staged stage(Review now,String name,boolean replace) throws IOException {
    BackupManifest m = now.manifest;
    Set<String> skip = new LinkedHashSet<>(m.omitted.keySet());
    long space = projects.root.getUsableSpace();
    space = reserve(space,m.snapshot);
    for (Map.Entry<String,Entry> asset : m.assets.entrySet()) {
      if (now.damagedMedia.contains(asset.getValue().path)) skip.add(asset.getKey());
      else space = reserve(space,asset.getValue());
    }
    for (Entry symbol : m.symbols.values()) if (symbol!=null) space = reserve(space,symbol);

    // The catalog scans only immediate children containing project.sqlite. An abandoned
    // staging area must never be mistaken for an installed copy, even after process death.
    File staging = new File(projects.root.getCanonicalFile(),".restore-"+UUID.randomUUID());
    if (!staging.mkdir()) throw new IOException("Cannot start restore staging");
    boolean completed=false;
    try {
      File ready = new File(staging,"ready");
      if (!new File(ready,"assets").mkdirs()) throw new IOException("Cannot stage media");
      File image = new File(ready,ProjectStore.FILE_NAME);
      copy(now,m.snapshot,image);
      for (Map.Entry<String,Entry> asset : m.assets.entrySet()) {
        if (!skip.contains(asset.getKey())) copy(now,asset.getValue(),new File(ready,asset.getValue().path));
      }
      for (Entry symbol : m.symbols.values()) if (symbol!=null) {
        File file = new File(staging,symbol.path);
        if (!file.exists()) copy(now,symbol,file);
      }
      UUID uuid = UUID.randomUUID();
      String id = replace ? m.projectId : Uuids.hex(uuid);
      String localOrigin = replace ? projects.legacySource(id) : null;
      try (ProjectStore store = ProjectStore.open(image)) {
        store.adoptAsNewReplica();
        store.write(tx -> {
          SQLiteDatabase db = tx.db();
          db.delete("local_state",null,null);
          db.delete("meta","key IN ('legacy_source','sketch_cutover_from_files','missing_media_notice')"
              +" OR key GLOB 'pending_catalog:*' OR key GLOB 'migration_notice:*' OR key GLOB 'capture_committed:*'",null);
          if (localOrigin!=null) db.execSQL("INSERT INTO meta(key,value) VALUES('legacy_source',?)",new Object[]{localOrigin});
          if (!replace) {
            ContentValues identity = new ContentValues();
            identity.put("value",Uuids.toBytes(uuid));
            require(db.update("meta",identity,"key='project_uuid'",null)==1,"missing project identity");
          }
          if (!name.equals(m.name)) {
            ContentValues header = new ContentValues();
            header.put("name",name);
            SurveySchema.updateHeader(tx,header);
          }
          RestoreMedia.omit(tx,skip);
          RestoreMedia.check(db);
          if (!replace) receipt(db,now,id,name);
          return null;
        });
      }
      BackupInventory restored = new BackupInventory(image,backups.source,true,true);
      require(id.equals(restored.projectId) && !m.replicaId.equals(restored.replicaId)
          && name.equals(restored.name) && restored.unlinked.isEmpty(),"invalid restored copy");
      require(restored.summary.shots==m.summary.shots && restored.summary.traverseLegs==m.summary.traverseLegs
          && restored.summary.sketches.equals(m.summary.sketches),"unexpected survey change");
      Set<String> retained = new HashSet<>(m.assets.keySet());
      retained.removeAll(skip);
      require(retained.equals(restored.assets.keySet()),"unexpected media change");
      for (String key : retained) m.assets.get(key).check(restored.assets.get(key));
      completed=true;
      return new Staged(staging,ready,restored);
    } catch (RuntimeException e) {
      throw new IOException("Cannot restore survey: "+e.getMessage(),e);
    } finally { if (!completed) discard(staging); }
  }

  private static long reserve(long available,Entry entry) throws IOException {
    if (entry.size>available) throw new IOException("Insufficient space for restored survey");
    return available-entry.size;
  }

  private static void copy(Review review,Entry entry,File file) throws IOException {
    File parent = file.getParentFile();
    if ((!parent.isDirectory() && !parent.mkdirs()) || !file.createNewFile())
      throw new IOException("Cannot stage "+entry.path);
    try (FileOutputStream stream = new FileOutputStream(file)) {
      BackupEngine.checkFile(review.target,review.folder,entry,stream);
      stream.getFD().sync();
    }
    entry.check(Entry.local(entry.path,file));
  }

  private List<String> installSymbols(Review review,File staging) throws IOException {
    List<String> conflicts = new ArrayList<>();
    Map<File,Entry> missing = new LinkedHashMap<>();
    for (Map.Entry<String,Entry> item : review.manifest.symbols.entrySet()) {
      Entry symbol = item.getValue();
      if (symbol==null) continue;
      String key = item.getKey();
      int slash = key.indexOf('/');
      String kind = key.substring(0,slash), name = key.substring(slash+1);
      File dest = symbols.destination(kind,name);
      if (dest.exists()) {
        if (!Entry.local(symbol.path,dest).digest.equals(symbol.digest)) conflicts.add(key);
        continue;
      }
      symbols.validate(kind,name,new File(staging,symbol.path));
      Entry prior = missing.put(dest,symbol);
      require(prior==null || prior.digest.equals(symbol.digest),"conflicting symbol definitions for "+key);
    }
    // Validate all missing definitions before publishing any to the tablet's library.
    for (Map.Entry<File,Entry> item : missing.entrySet()) {
      File dest = item.getKey();
      Entry symbol = item.getValue();
      try (FileInputStream in = new FileInputStream(new File(staging,symbol.path))) {
        new FileBackupTarget(dest.getParentFile()).writeNew(dest.getName(),in);
      }
      symbol.check(Entry.local(symbol.path,dest));
    }
    return conflicts;
  }

  private static void discard(File dir) {
    try {
      if (!dir.equals(dir.getCanonicalFile())) throw new IOException("Unexpected link");
      if (dir.isDirectory()) {
        File[] files = dir.listFiles();
        if (files==null) throw new IOException("Cannot list staging files");
        for (File file : files) discard(file);
      }
      if (dir.exists() && !dir.delete()) throw new IOException("Cannot remove staging file");
    } catch (IOException e) { com.topodroid.util.TDLog.e("Restore cleanup: "+dir+" "+e.getMessage()); }
  }
}
