package com.topodroid.store;

import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import static com.topodroid.store.BackupManifest.Entry;
import static com.topodroid.store.BackupManifest.require;

/** Synchronous native backup operations. Run on a worker while holding a project connection. */
public final class BackupEngine {
  // Serialize publication and cleanup across engine instances. Readers retain individual
  // generations without blocking the next publication or holding a live survey lock.
  static final Object HISTORY = new Object();
  private static final Map<List<String>,Integer> readers = new HashMap<>();

  public static final class Reader implements Closeable {
    private final List<String> key;
    private boolean closed;
    private Reader(List<String> key) { this.key=key; }
    @Override public void close() {
      synchronized (HISTORY) {
        if (closed) return;
        closed=true;
        int n=readers.get(key);
        if (n==1) readers.remove(key);
        else readers.put(key,n-1);
      }
    }
  }

  public static Reader retain(BackupTarget target,String folder,String generation) {
    synchronized (HISTORY) {
      List<String> key=Arrays.asList(target.location(),folder,generation);
      readers.put(key,readers.containsKey(key) ? readers.get(key)+1 : 1);
      return new Reader(key);
    }
  }

  static boolean reading(BackupTarget target,String folder,String generation) {
    synchronized (HISTORY) { return readers.containsKey(Arrays.asList(target.location(),folder,generation)); }
  }
  public interface Source {
    BackupSummary summarize(SQLiteDatabase snapshot) throws IOException;
    File definition(String kind, String symbol) throws IOException;
    boolean pendingCapture();
  }

  public enum Level { INCOMPLETE, WRITTEN, VERIFIED }

  private static final class DamagedFile extends IOException {
    DamagedFile(String path) { super("Missing or damaged backup file: "+path); }
  }

  /** Only raised after the database and inventory passed. Never implies permission to restore. */
  public static final class FileProblems extends IOException {
    final BackupManifest manifest;
    public final List<String> essential, optionalMedia;

    FileProblems(BackupManifest manifest,List<String> essential,List<String> optionalMedia) {
      super("Backup file check failed. Required: "+essential+". Optional media: "+optionalMedia);
      this.manifest = manifest;
      this.essential = Collections.unmodifiableList(essential);
      this.optionalMedia = Collections.unmodifiableList(optionalMedia);
    }
  }

  public static final class Version {
    public final String folder;
    public final BackupManifest manifest;
    public final Level level;
    /** Private capture jobs are separate from the committed data in the snapshot. */
    public final boolean pendingCapture;

    Version(String folder, BackupManifest manifest, Level level, boolean pendingCapture) {
      this.folder = folder;
      this.manifest = manifest;
      this.level = level;
      this.pendingCapture = pendingCapture;
    }
  }

  public static final class Listing {
    public final String id;
    public final BackupManifest manifest;
    public final String problem;

    Listing(String id, BackupManifest manifest, String problem) {
      this.id = id;
      this.manifest = manifest;
      this.problem = problem;
    }
  }

  private final File cache;
  final Source source;
  private final String appVersion;

  public BackupEngine(File cache, Source source, String appVersion) {
    this.cache = cache;
    this.source = source;
    this.appVersion = appVersion;
  }

  private static String date(Date date,String format) {
    SimpleDateFormat f = new SimpleDateFormat(format,Locale.US);
    f.setTimeZone(TimeZone.getTimeZone("UTC"));
    return f.format(date);
  }

  /** A restore may return to the same revision within one UTC second. Keep the
   * timestamp truthful and leave both complete and interrupted versions alone.
   * Bound the wait even if the wall clock is stuck or has just moved backwards. */
  private static Date freeTimestamp(BackupTarget target,String folder,long revision) throws IOException {
    long started=System.nanoTime();
    while (true) {
      Date now=new Date();
      String path=folder+"/gen/"+date(now,"yyyyMMdd-HHmmss")+"-"+revision;
      if (target.size(path+".sqlite")==-1 && target.size(path+".json")==-1) return now;
      long delay=1000-now.getTime()%1000;
      if ((System.nanoTime()-started)/1000000+delay>3000)
        throw new IOException("No free backup timestamp for this revision. Check the clock and retry.");
      try { Thread.sleep(delay); }
      catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new InterruptedIOException("Interrupted while reserving a backup timestamp");
      }
    }
  }

  private static void space(long available, long bytes, String place) throws IOException {
    if (available >= 0 && bytes > available) throw new IOException("Not enough space in " + place);
  }

  private static void discard(File temp) {
    if (temp.exists() && !temp.delete()) com.topodroid.util.TDLog.e("Could not remove private backup staging file " + temp);
  }

  /** Accept an existing history after a survey rename only when its full UUID agrees. */
  private String folder(BackupTarget target, BackupInventory data) throws IOException {
    String suffix = " [" + data.projectId.substring(0,8) + "]";
    String found = null;
    String[] children = target.list("");
    for (String child : children) {
      if (!child.endsWith(suffix)) continue;
      // A short UUID is only a hint. Avoid parsing an entire card's history on each interval.
      for (String id : generations(target,child)) {
        BackupManifest owner;
        try { owner = read(target,child,id); }
        catch (IOException unreadable) { continue; }
        if (owner.projectId.equals(data.projectId)) {
          require(found==null,"ambiguous project folder");
          found = child;
        }
        break;
      }
    }
    if (found!=null) return found;
    // A different owner, or only an interrupted first publication. Leave that folder intact.
    Set<String> taken = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    Collections.addAll(taken,children);
    String name = data.name + suffix;
    for (int n=2; taken.contains(name); ++n) name = data.name+" ("+n+")"+suffix;
    return name;
  }

  private static void checkFolder(String folder) throws IOException {
    require(!folder.contains("/") && !folder.contains("\\") && folder.indexOf(0)<0
        && folder.matches(".+ \\[[0-9a-f]{8}\\]"),"project folder name");
  }

  private static Set<String> generations(BackupTarget target,String folder) throws IOException {
    checkFolder(folder);
    Set<String> ids = new TreeSet<>(Collections.reverseOrder());
    for (String name : target.list(folder+"/gen")) {
      if (!name.endsWith(".json") && !name.endsWith(".sqlite")) continue;
      String id = name.substring(0,name.lastIndexOf('.'));
      if (BackupManifest.GENERATION.matcher(id).matches()) ids.add(id);
    }
    return ids;
  }

  /** An interrupted transfer may leave the database without a readable manifest. */
  public List<Listing> list(BackupTarget target,String folder) throws IOException {
    List<Listing> result = new ArrayList<>();
    for (String id : generations(target,folder)) {
      try {
        BackupManifest m = read(target,folder,id);
        result.add(new Listing(id,m,!m.unlinked.isEmpty() ? "Missing media links" : !m.complete() ? "Pending assets" :
            target.size(folder+"/"+m.snapshot.path)!=m.snapshot.size ? "Missing or truncated database" : null));
      } catch (IOException e) {
        result.add(new Listing(id,null,e.getMessage()));
      }
    }
    return result;
  }

  static BackupManifest read(BackupTarget target,String folder,String id) throws IOException {
    checkFolder(folder);
    require(BackupManifest.GENERATION.matcher(id).matches(),"generation name");
    try (InputStream in = target.open(folder+"/gen/"+id+".json")) {
      BackupManifest manifest = BackupManifest.read(in,id);
      require(folder.endsWith(" ["+manifest.projectId.substring(0,8)+"]"),"wrong project folder");
      return manifest;
    }
  }

  static void checkFile(BackupTarget target,String folder,Entry entry,OutputStream copy) throws IOException {
    String path = folder+"/"+entry.path;
    if (target.size(path)!=entry.size) throw new DamagedFile(entry.path);
    try (InputStream in = target.open(path)) {
      Entry actual = Entry.measure(entry.path,in,copy,entry.size);
      if (actual.size!=entry.size || !entry.digest.equals(actual.digest)) throw new DamagedFile(entry.path);
    }
  }

  private static void publish(BackupTarget target,String folder,Entry entry,File file) throws IOException {
    String path = folder+"/"+entry.path;
    long size = target.size(path);
    if (size==entry.size) return; // Reused files are hashed by full verification.
    if (size!=-1) throw new IOException("Conflicting backup file: "+entry.path);
    // Never occupy an immutable asset path with corrupt source bytes. Symbol files have
    // already been hashed from their local contents when building the manifest.
    if (entry.path.startsWith("assets/")) entry.check(Entry.local(entry.path,file));
    try (InputStream in = new FileInputStream(file)) {
      target.writeNew(path,in);
    }
    checkFile(target,folder,entry,null);
  }

  public Version create(ProjectStore project, BackupTarget target, boolean photos, boolean audio,
                        boolean fullCheck) throws IOException {
    synchronized (HISTORY) { return publishVersion(project,target,photos,audio,fullCheck); }
  }

  private Version publishVersion(ProjectStore project,BackupTarget target,boolean photos,boolean audio,
                                 boolean fullCheck) throws IOException {
    File live = new File(project.db().getPath());
    space(target.available(),1,"backup folder");
    space(cache.getUsableSpace(),live.length(),"private cache");
    File image = File.createTempFile("backup-", ".sqlite", cache);
    try {
      try { project.snapshotTo(image); }
      catch (RuntimeException error) { throw new IOException("Cannot snapshot survey: "+error.getMessage(),error); }
      BackupInventory data = new BackupInventory(image,source,photos,audio);
      String folder = folder(target,data);
      checkFolder(folder);
      // Never reuse a generation path. A collision leaves the previous version untouched.
      Date when = freeTimestamp(target,folder,data.revision);
      String id = date(when,"yyyyMMdd-HHmmss")+"-"+data.revision;
      Entry db = Entry.local("gen/"+id+".sqlite",image);
      Map<String,Entry> definitions = new LinkedHashMap<>();
      Map<String,File> files = new LinkedHashMap<>();
      Map<String,Entry> needed = new LinkedHashMap<>();
      for (String key : data.symbols) {
        int sep = key.indexOf('/');
        String kind = key.substring(0,sep);
        File file = source.definition(kind,key.substring(sep+1));
        Entry symbol = null;
        if (file!=null) {
          Entry hash = Entry.local(key,file);
          symbol = new Entry("symbols/"+kind+"/"+hash.digest,hash.size,hash.digest);
          needed.put(symbol.path,symbol);
          files.put(symbol.path,file);
        }
        definitions.put(key,symbol);
      }
      for (Iterator<Map.Entry<String,Entry>> it=data.assets.entrySet().iterator(); it.hasNext();) {
        Map.Entry<String,Entry> item = it.next();
        Entry asset = item.getValue();
        File file = new File(live.getParentFile(),asset.path);
        if (!file.exists()) {
          data.pending.add(item.getKey());
          it.remove();
        } else {
          require(file.isFile() && file.length()==asset.size,"damaged source file " + asset.path);
          needed.put(asset.path,asset);
          files.put(asset.path,file);
        }
      }
      BackupManifest m = new BackupManifest(data,id,date(when,"yyyy-MM-dd'T'HH:mm:ss'Z'"),appVersion,db,definitions);
      byte[] bytes = m.encode();
      long available = target.available();
      long required = db.size + bytes.length;
      for (Entry e : needed.values()) {
        long size = target.size(folder+"/"+e.path);
        if (size==-1) required += e.size;
        else if (size==0 && e.size>0 && target instanceof FileBackupTarget &&
            ((FileBackupTarget)target).finishReservation(folder,e)) continue;
        else require(size==e.size,"conflicting file "+e.path);
      }
      space(available,required,"backup folder");
      for (Entry e : needed.values()) publish(target,folder,e,files.get(e.path));
      // The database is always new. A concurrent writer must never supply our snapshot.
      try (InputStream in = new FileInputStream(image)) {
        target.writeNew(folder+"/"+db.path,in);
      }
      checkFile(target,folder,db,null);
      discard(image); // Full verification stages a separate copy read back from the destination.
      String manifestPath = folder+"/"+m.manifestPath();
      target.writeNew(manifestPath,new ByteArrayInputStream(bytes));
      try (InputStream in = target.open(manifestPath)) {
        byte[] block = new byte[8192];
        for (int offset=0; offset<bytes.length;) {
          int count = in.read(block,0,Math.min(block.length,bytes.length-offset));
          if (count<0) throw new IOException("Truncated manifest: "+id);
          for (int i=0;i<count;++i)
            if (block[i]!=bytes[offset++]) throw new IOException("Manifest read-back failed: "+id);
        }
        if (in.read()!=-1) throw new IOException("Unexpected data after manifest: "+id);
      }
      boolean pendingCapture = source.pendingCapture();
      if (m.complete() && fullCheck) {
        verify(target,folder,id);
        return new Version(folder,m,Level.VERIFIED,pendingCapture);
      }
      return new Version(folder,m,m.complete() ? Level.WRITTEN : Level.INCOMPLETE,pendingCapture);
    } finally { discard(image); }
  }

  /** Export workers read a private, checksum-checked image, never the live database. */
  public static BackupManifest exportImage(BackupTarget target,String folder,String id,
                                            String project,File image) throws IOException {
    BackupManifest m=read(target,folder,id);
    require(m.projectId.equals(project),"wrong export project");
    try (OutputStream out=new FileOutputStream(image)) { checkFile(target,folder,m.snapshot,out); }
    return m;
  }

  /** Recheck the destination itself. Neither cached status nor the live project is an input. */
  public BackupManifest verify(BackupTarget target, String folder, String id) throws IOException {
    try (Reader ignored=retain(target,folder,id)) { return verifyFiles(target,folder,id); }
  }

  private BackupManifest verifyFiles(BackupTarget target,String folder,String id) throws IOException {
    BackupManifest m = read(target,folder,id);
    require(m.unlinked.isEmpty(),"missing media links in "+id);
    require(m.complete(),"pending assets in "+id);
    space(cache.getUsableSpace(),m.snapshot.size,"private cache");
    File image = File.createTempFile("verify-", ".sqlite",cache);
    try {
      try (OutputStream out = new FileOutputStream(image)) {
        checkFile(target,folder,m.snapshot,out);
      }
      BackupInventory expected = new BackupInventory(image,source,m.photos,m.audio);
      expected.check(m);
      List<String> essential = new ArrayList<>(), optional = new ArrayList<>();
      for (Map.Entry<String,Entry> item : m.assets.entrySet()) {
        try { checkFile(target,folder,item.getValue(),null); }
        catch (DamagedFile e) {
          (expected.optional.contains(item.getKey()) ? optional : essential).add(item.getValue().path);
        }
      }
      for (Entry e : m.symbols.values()) if (e!=null) {
        try { checkFile(target,folder,e,null); }
        catch (DamagedFile failure) { essential.add(e.path); }
      }
      if (!essential.isEmpty() || !optional.isEmpty()) throw new FileProblems(m,essential,optional);
      return m;
    } finally { discard(image); }
  }
}
