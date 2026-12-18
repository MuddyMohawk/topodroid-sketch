package com.topodroid.store;

import android.database.Cursor;
import android.system.ErrnoException;
import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.json.*;
import static com.topodroid.store.BackupManifest.Entry;
import static com.topodroid.store.BackupManifest.require;

/** One committed replacement per work folder. The two directory renames are
 * separate durability boundaries. Never discover projects in between them. */
final class RestoreSwap {
  private static final String JOURNAL="restore-pending.json";
  private static final int MAX_RECORD=65536;
  private final ProjectRegistry projects;
  private final JSONObject record;
  private final File journal,target,staged,saved;
  private final String name,project,operation;
  private final BackupEngine engine;

  static boolean stagingName(String name) { return name.matches("\\.restoring-[0-9a-f]{32}"); }

  private static File child(File parent,String name) throws IOException {
    File path=new File(parent,name);
    require(path.equals(path.getCanonicalFile()) && parent.equals(path.getParentFile()),"unsafe restore path");
    return path;
  }

  private RestoreSwap(ProjectRegistry projects,JSONObject record) throws IOException,JSONException {
    this.projects=projects;
    this.record=record;
    engine=projects.local.engine(-1);
    name=record.getString("target");
    project=record.getString("project");
    operation=record.getString("operation");
    require(record.getInt("format")==1 && BackupManifest.UUID.matcher(project).matches()
        && BackupManifest.UUID.matcher(operation).matches() && !name.isEmpty() && !name.startsWith(".")
        && !name.contains("/") && !name.contains("\\") && name.indexOf(0)<0
        && BackupManifest.GENERATION.matcher(record.getString("generation")).matches()
        && BackupManifest.GENERATION.matcher(record.getString("pin")).matches()
        && BackupManifest.UUID.matcher(record.getString("replica")).matches()
        && BackupManifest.UUID.matcher(record.getString("oldReplica")).matches()
        && !record.getString("replica").equals(record.getString("oldReplica")),"restore identity");
    File root=projects.root.getCanonicalFile();
    journal=child(root,JOURNAL);
    target=child(root,name);
    staged=child(root,".restoring-"+operation);
    saved=child(child(root,".replaced"),name+"-"+record.getLong("time")+"-"+operation.substring(0,8));
    require(staged.getName().equals(record.getString("staged"))
        && saved.getName().equals(record.getString("saved")),"restore folder names");
  }

  interface InstallSymbols { List<String> install() throws IOException; }

  static List<String> install(ProjectRegistry projects,File ready,BackupInventory replacement,
                      BackupManifest selected,String location,BackupEngine.Version before,InstallSymbols symbols)
      throws IOException {
    BackupManifest safety=before.manifest;
    require(selected.full() && safety.full() && selected.projectId.equals(safety.projectId)
        && replacement.projectId.equals(safety.projectId) && replacement.name.equals(safety.name),
        "wrong replacement project");
    String op=Uuids.hex(UUID.randomUUID());
    long now=System.currentTimeMillis();
    try {
      JSONObject record=new JSONObject().put("format",1).put("operation",op).put("time",now)
          .put("target",safety.name).put("project",safety.projectId).put("oldReplica",safety.replicaId)
          .put("replica",replacement.replicaId).put("revision",replacement.revision)
          .put("staged",".restoring-"+op).put("saved",safety.name+"-"+now+"-"+op.substring(0,8))
          .put("generation",selected.generation).put("location",location).put("snapshot",selected.snapshot.digest)
          .put("pin",safety.generation).put("folder",before.folder).put("pinSnapshot",safety.snapshot.digest)
          .put("image",image(ready).json());
      RestoreSwap swap=new RestoreSwap(projects,record);
      require(!swap.journal.exists() && !swap.saved.exists() && !swap.staged.exists(),"restore already in progress");
      swap.checkOriginal(swap.target);
      require(!projects.local.pending(projects.localProjectKey(safety.projectId)),"pending captures prevent restore");
      File archive=swap.saved.getParentFile();
      if (!archive.isDirectory() && !archive.mkdir()) throw new IOException("Cannot reserve replaced survey folder");
      require(!new File(archive,ProjectStore.FILE_NAME).exists(),"replacement folder occupied by a survey");
      List<String> conflicts=symbols.install();
      move(ready,swap.staged);
      try {
        swap.publish();
      } finally {
        if (swap.journal.exists()) projects.restorePending(true);
        else move(swap.staged,ready);
      }
      projects.local.installedStep(2);
      swap.finish(false);
      return conflicts;
    } catch (JSONException e) { throw new IOException("Cannot record replacement",e); }
  }

  private static Entry image(File dir) throws IOException {
    File database=child(dir,ProjectStore.FILE_NAME);
    require(new File(database.getPath()+"-wal").length()==0,"uncheckpointed restore database");
    return Entry.local(ProjectStore.FILE_NAME,database);
  }

  private static String checksum(String text) throws IOException {
    byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
    return Entry.measure(JOURNAL,new ByteArrayInputStream(bytes),null,bytes.length).digest;
  }

  private void publish() throws IOException,JSONException {
    String body=record.toString();
    byte[] bytes=new JSONObject().put("restore",body).put("sha256",checksum(body)).toString().getBytes(StandardCharsets.UTF_8);
    require(bytes.length<=MAX_RECORD,"restore record too large");
    File tmp=File.createTempFile(".restore-",".tmp",journal.getParentFile());
    try {
      try (FileOutputStream out=new FileOutputStream(tmp)) {
        out.write(bytes);
        out.getFD().sync();
      }
      require(!journal.exists(),"pending restore");
      try { Os.rename(tmp.getPath(),journal.getPath()); }
      catch (ErrnoException e) { throw new IOException("Cannot publish restore record",e); }
      require(body.equals(read(journal)),"restore journal read-back");
    } finally {
      if (tmp.exists() && !tmp.delete()) com.topodroid.util.TDLog.e("Cannot remove restore staging file "+tmp);
    }
  }

  private static String read(File journal) throws IOException,JSONException {
    long n=journal.length();
    require(journal.isFile() && n>0 && n<=MAX_RECORD,"restore record size");
    byte[] bytes=new byte[(int)n];
    try (DataInputStream in=new DataInputStream(new FileInputStream(journal))) {
      in.readFully(bytes);
      require(in.read()==-1,"restore record length");
    }
    JSONObject wrapper=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
    String body=wrapper.getString("restore");
    require(checksum(body).equals(wrapper.getString("sha256")),"restore record checksum");
    return body;
  }

  /** Recovery must precede scan, legacy conversion and any pending capture retry.
   * A removable source is no longer needed once its checked contents are staged. */
  static String recover(ProjectRegistry projects) {
    if (!new File(projects.root,JOURNAL).exists()) return null;
    if (projects.local==null) throw new StoreException("Restore requires the tablet capture journal");
    synchronized (BackupEngine.HISTORY) {
      synchronized (projects.local.captureLock()) {
        try {
          File file=child(projects.root.getCanonicalFile(),JOURNAL);
          return new RestoreSwap(projects,new JSONObject(read(file))).finish(true);
        } catch (IOException | JSONException e) {
          throw StoreException.wrap(new IOException("Cannot finish survey restore: "+e.getMessage(),e));
        }
      }
    }
  }

  private BackupInventory inventory(File dir) throws IOException {
    return new BackupInventory(child(dir,ProjectStore.FILE_NAME),engine.source,true,true);
  }

  private void checkOriginal(File dir) throws IOException,JSONException {
    FileBackupTarget tablet=projects.local.tablet();
    BackupManifest pin=BackupEngine.read(tablet,record.getString("folder"),record.getString("pin"));
    require(pin.full() && pin.projectId.equals(project) && pin.name.equals(name)
        && pin.replicaId.equals(record.getString("oldReplica"))
        && pin.snapshot.digest.equals(record.getString("pinSnapshot")),"incorrect safety backup");
    BackupHistory history=new BackupHistory(engine,projects.root,project,tablet);
    BackupHistory.Status status=history.status(pin);
    require(status.pins.contains(BackupHistory.Pin.BEFORE_RESTORE) && status.level==BackupEngine.Level.VERIFIED,
        "missing verified safety pin");
    history.verify(pin);
    BackupInventory live=inventory(dir);
    require(pin.revision==live.revision,"survey changed after protection");
    live.check(pin);
    checkAssets(dir,live);
  }

  private void checkReplacement(File dir) throws IOException,JSONException {
    new Entry(record.getJSONObject("image")).check(image(dir));
    BackupInventory copy=inventory(dir);
    require(project.equals(copy.projectId) && name.equals(copy.name)
        && record.getString("replica").equals(copy.replicaId) && record.getLong("revision")==copy.revision,
        "wrong staged replacement");
    checkAssets(dir,copy);
  }

  private static void checkAssets(File dir,BackupInventory survey) throws IOException {
    for (Entry asset : survey.assets.values()) {
      File file=new File(dir,asset.path);
      require(file.equals(file.getCanonicalFile()),"unsafe survey asset");
      asset.check(Entry.local(asset.path,file));
    }
  }

  private static void move(File from,File to) throws IOException {
    if (!from.isDirectory() || to.exists() || !from.renameTo(to))
      throw new IOException("Cannot move "+from+" to "+to);
  }

  private void clear() throws IOException {
    if (!journal.delete()) throw new IOException("Reopen to finish restore bookkeeping");
    projects.restorePending(false);
  }

  /** Never discard the old folder. This also covers interruption during rollback itself. */
  private String keepOriginal(String reason) throws IOException,JSONException {
    File original=saved.exists() ? saved : target;
    BackupInventory old=inventory(original);
    require(project.equals(old.projectId) && name.equals(old.name)
        && record.getString("oldReplica").equals(old.replicaId),"cannot identify original survey");
    if (saved.exists()) move(saved,target);
    clear();
    return name+": restore stopped. Original survey retained. "+reason;
  }

  private String finish(boolean restart) throws IOException,JSONException {
    if (staged.exists()) {
      require(target.exists()!=saved.exists(),"ambiguous original survey location");
      if (restart) {
        if (projects.local.pending(projects.localProjectKey(project)))
          return keepOriginal("A photo or recording is still pending.");
        try {
          checkOriginal(saved.exists() ? saved : target);
          checkReplacement(staged);
        } catch (IOException e) { return keepOriginal(e.getMessage()); }
      }
      if (target.exists()) {
        move(target,saved);
        projects.local.installedStep(3);
      }
      move(staged,target);
      projects.local.installedStep(4);
    } else if (!target.exists() || !saved.exists()) {
      return keepOriginal("Staged survey missing.");
    } else {
      checkReplacement(target);
    }
    projects.register(name);
    recordUse();
    projects.local.installedStep(5);
    clear();
    return null;
  }

  private void recordUse() throws IOException,JSONException {
    String key="backup_use:"+project+":"+record.getString("generation")+":"+operation;
    String value=new JSONObject().put("name",name).put("copy",project).put("time",record.getLong("time"))
        .put("location",record.getString("location")).put("snapshot",record.getString("snapshot"))
        .put("recovered",false).put("beforeRestore",record.getString("pin")).toString();
    projects.catalog().execSQL("INSERT INTO config(key,value) VALUES(?,?) ON CONFLICT(key) DO NOTHING",
        new Object[]{key,value});
    try (Cursor row=projects.catalog().rawQuery("SELECT value FROM config WHERE key=?",new String[]{key})) {
      require(row.moveToFirst() && value.equals(row.getString(0)),"conflicting restore receipt");
    }
  }
}
