package com.topodroid.store;

import android.database.Cursor;
import java.io.*;
import java.util.*;
import org.json.*;
import static com.topodroid.store.BackupManifest.require;
import static com.topodroid.store.BackupManifest.Entry;
import static com.topodroid.store.BackupRetention.Rule;

/** The managed, worker-thread entry point for one project's direct-file history.
 * A version's immutable contents and its mutable protection state are independent. */
public final class BackupHistory {
  public enum Pin { MANUAL, TRIGGER, LOSS, BEFORE_RESTORE }

  public static final class Status {
    public final Set<Pin> pins;
    public final BackupEngine.Level level;
    public final String failure;
    public final List<Rule> rules;
    private Status(Record record) {
      pins=Collections.unmodifiableSet(record.pins.clone());
      level=record.level;
      failure=record.failure;
      rules=Collections.unmodifiableList(record.rules);
    }
  }

  public static final class Loss {
    public final BackupManifest before,after;
    private Loss(BackupManifest before,BackupManifest after) { this.before=before; this.after=after; }
  }

  public static final class Estimate {
    public final Set<String> generations;
    public final long bytes;
    private final String location,folder,token,lastFull;
    private final Map<String,Long> files;

    private Estimate(String location,String folder,String token,String lastFull,Set<String> ids,Map<String,Long> files) {
      this.location=location;
      this.folder=folder;
      this.token=token;
      this.lastFull=lastFull;
      this.generations=Collections.unmodifiableSet(ids);
      this.files=files;
      long sum=0;
      for (long size : files.values()) sum+=size;
      bytes=sum;
    }
  }

  private static String digest(BackupManifest m) throws IOException {
    byte[] bytes=m.encode();
    return Entry.measure(m.manifestPath(),new ByteArrayInputStream(bytes),null,bytes.length).digest;
  }

  private static final class Record {
    final String id,hash;
    final long day;
    final List<Rule> rules=new ArrayList<>();
    final EnumSet<Pin> pins=EnumSet.noneOf(Pin.class);
    BackupEngine.Level level;
    String failure;

    Record(BackupEngine.Version version,Rule[] triggers) throws IOException {
      id=version.manifest.generation;
      hash=digest(version.manifest);
      day=BackupRetention.localDay(System.currentTimeMillis());
      level=version.level;
      Collections.addAll(rules,triggers);
    }

    Record(JSONObject o) throws JSONException {
      id=o.getString("id");
      hash=o.getString("hash");
      day=o.getLong("day");
      level=BackupEngine.Level.valueOf(o.getString("level"));
      if (o.has("failure")) failure=o.getString("failure");
      JSONArray reasons=o.getJSONArray("pins");
      for (int i=0;i<reasons.length();++i) pins.add(Pin.valueOf(reasons.getString(i)));
      JSONArray triggers=o.getJSONArray("rules");
      for (int i=0;i<triggers.length();++i) {
        JSONObject r=triggers.getJSONObject(i);
        rules.add(new Rule(r.getString("id"),r.getInt("newest"),r.getInt("days"),r.getBoolean("pin")));
      }
    }

    JSONObject json() throws JSONException {
      JSONArray triggers=new JSONArray(),reasons=new JSONArray();
      for (Rule rule : rules) triggers.put(new JSONObject().put("id",rule.id).put("newest",rule.newest)
          .put("days",rule.days).put("pin",rule.pin));
      for (Pin pin : pins) reasons.put(pin.name());
      return new JSONObject().put("id",id).put("hash",hash).put("day",day).put("level",level.name())
          .put("failure",failure).put("rules",triggers).put("pins",reasons);
    }
  }

  private final BackupEngine engine;
  private final FileBackupTarget target;
  private final File work;
  private final String project;

  public BackupHistory(BackupEngine engine,File work,String project,FileBackupTarget target) {
    this.engine=engine;
    this.work=work;
    this.project=project;
    this.target=target;
  }

  public static BackupHistory forProject(BackupEngine engine,ProjectStore live,FileBackupTarget target)
      throws IOException {
    File parent=new File(live.db().getPath()).getParentFile();
    return new BackupHistory(engine,parent.getParentFile(),projectId(live),target);
  }

  static String projectId(ProjectStore live) throws IOException {
    try (Cursor row=live.db().rawQuery("SELECT lower(hex(value)) FROM meta WHERE key='project_uuid'",null)) {
      require(row.moveToFirst(),"missing live project identity");
      return row.getString(0);
    }
  }

  private final class State {
    final BackupProtection book;
    final Map<String,Record> records=new LinkedHashMap<>();
    String folder,baseline="",loss="";

    State() throws IOException,JSONException {
      book=new BackupProtection(work,project,target);
      JSONObject state=book.load();
      if (state==null) return;
      folder=state.getString("folder");
      baseline=state.getString("baseline");
      loss=state.getString("loss");
      JSONArray entries=state.getJSONArray("records");
      for (int i=0;i<entries.length();++i) {
        Record record=new Record(entries.getJSONObject(i));
        require(records.put(record.id,record)==null,"duplicate protection record");
      }
      require((baseline.isEmpty() || records.containsKey(baseline))
          && (loss.isEmpty() || (!baseline.isEmpty() && records.containsKey(loss))),"missing protection baseline");
    }

    JSONObject json() throws JSONException {
      JSONArray entries=new JSONArray();
      for (Record record : records.values()) entries.put(record.json());
      return new JSONObject().put("format",1).put("project",project).put("location",target.location())
          .put("folder",folder).put("records",entries).put("baseline",baseline).put("loss",loss);
    }

    void commit() throws IOException,JSONException { book.commit(json(),!loss.isEmpty()); }

    Record match(BackupManifest m) throws IOException {
      Record r=records.get(m.generation);
      require(r!=null && m.projectId.equals(project) && r.hash.equals(digest(m)),"unknown or changed generation");
      return r;
    }

    BackupManifest manifest(String id) throws IOException {
      BackupManifest m=BackupEngine.read(target,folder,id);
      match(m);
      return m;
    }

    void check(Record r) throws IOException {
      try {
        match(engine.verify(target,folder,r.id));
        r.level=BackupEngine.Level.VERIFIED;
        r.failure=null;
      } catch (IOException e) {
        r.failure=e.toString();
        if (r.level==BackupEngine.Level.VERIFIED) r.level=BackupEngine.Level.WRITTEN;
        throw e;
      }
    }

    void compare(BackupManifest next,Record record) throws IOException {
      if (!loss.isEmpty()) return;
      if (!baseline.isEmpty()) {
        BackupManifest before=manifest(baseline);
        if (next.summary.needsReviewSince(before.summary)) {
          loss=record.id;
          Record earlier=records.get(baseline);
          check(earlier);
          earlier.pins.add(Pin.LOSS);
          return;
        }
      }
      if (record.level==BackupEngine.Level.VERIFIED) baseline=record.id;
    }
  }

  private interface Action<T> { T run(State state) throws IOException,JSONException; }

  private <T> T access(Action<T> action) throws IOException {
    synchronized (BackupEngine.HISTORY) {
      try { return action.run(new State()); }
      catch (JSONException | IllegalArgumentException e) { throw new IOException("Invalid backup protection state",e); }
    }
  }

  /** Retry an interrupted mirror update without accepting arbitrary destination changes. */
  public void retryProtection() throws IOException {
    synchronized (BackupEngine.HISTORY) {
      try { new BackupProtection(work,project,target).retry(); }
      catch (JSONException e) { throw new IOException("Invalid backup protection state",e); }
    }
  }

  public BackupEngine.Version capture(ProjectStore live,boolean photos,boolean audio,boolean fullCheck,
                                      Rule... rules) throws IOException {
    return capture(live,photos,audio,fullCheck,false,rules);
  }

  /** The new version and its safety pin must first become visible in the same protection write. */
  BackupEngine.Version beforeRestore(ProjectStore live) throws IOException {
    return capture(live,true,true,true,true,new Rule("before-restore"));
  }

  private BackupEngine.Version capture(ProjectStore live,boolean photos,boolean audio,boolean fullCheck,
                                       boolean beforeRestore,Rule... rules) throws IOException {
    require(rules.length>0,"no backup trigger");
    Set<String> ids=new HashSet<>();
    for (Rule rule : rules) require(ids.add(rule.id),"duplicate trigger");
    require(project.equals(projectId(live)) && work.getCanonicalFile().equals(
        new File(live.db().getPath()).getParentFile().getParentFile().getCanonicalFile()),"wrong live project");
    synchronized (BackupEngine.HISTORY) {
      State state;
      try {
        // Put a hold in the shared index before touching the card. If protection is
        // unreadable, preserve new work anyway, but never claim successful enrollment.
        new BackupProtection(work,project,target).begin();
        state=new State();
      } catch (IOException | JSONException e) {
        BackupEngine.Version saved=engine.create(live,target,photos,audio,true);
        throw new IOException("Saved "+saved.manifest.generation+" without protection. Cleanup blocked.",e);
      }
      try { return capture(state,live,photos,audio,fullCheck,beforeRestore,rules); }
      catch (JSONException e) { throw new IOException("Cannot save backup protection",e); }
    }
  }

  private BackupEngine.Version capture(State state,ProjectStore live,boolean photos,boolean audio,
                                       boolean fullCheck,boolean beforeRestore,Rule[] rules) throws IOException,JSONException {
    BackupEngine.Version written=engine.create(live,target,photos,audio,false);
    BackupManifest m=written.manifest;
    require(project.equals(m.projectId) && (state.folder==null || state.folder.equals(written.folder)),
        "changed backup destination");
    state.folder=written.folder;
    Record r=new Record(written,rules);
    require(state.records.put(r.id,r)==null,"reused generation identity");
    boolean triggerPin=false;
    for (Rule rule : rules) triggerPin|=rule.pin;
    IOException failure=null;
    if (m.complete() && (triggerPin || fullCheck || state.baseline.isEmpty())) {
      try {
        state.check(r);
        if (triggerPin) r.pins.add(Pin.TRIGGER);
        if (beforeRestore && m.full() && !written.pendingCapture) r.pins.add(Pin.BEFORE_RESTORE);
      } catch (IOException e) { failure=e; }
    }
    try { state.compare(m,r); }
    catch (IOException e) {
      // If the old baseline is unreadable the survey still needs a durable hold.
      state.loss=r.id;
      if (failure==null) failure=e;
      else failure.addSuppressed(e);
    }
    state.commit();
    if (failure!=null) throw failure;
    return new BackupEngine.Version(state.folder,m,r.level,written.pendingCapture);
  }

  public String folder() throws IOException { return access(s -> s.folder); }

  /** Read the protection ledger once for the entire versions screen. */
  public Map<String,Status> statuses(List<BackupEngine.Listing> versions) throws IOException {
    return access(s -> {
      Map<String,Status> result=new HashMap<>();
      for (BackupEngine.Listing version : versions) if (version.manifest!=null) {
        try { result.put(version.id,new Status(s.match(version.manifest))); }
        catch (IOException unknown) { /* Keep untracked copies visible for inspection. */ }
      }
      return result;
    });
  }

  /** Reuse only a known, complete generation of this replica and exact media scope.
   * An older scope match must never advance the baseline past newer work. */
  public BackupManifest reuse(String generation,long revision,String replica,boolean photos,
                              boolean audio,boolean verify,Rule... triggers) throws IOException {
    return access(s -> {
      if (!s.records.containsKey(generation)) return null;
      Record record=s.records.get(generation);
      if (record.failure!=null || record.level==BackupEngine.Level.INCOMPLETE) return null;
      BackupManifest m;
      try { m=s.manifest(generation); }
      catch (IOException unavailable) { return null; }
      if (m.revision!=revision || !m.replicaId.equals(replica) || m.photos!=photos || m.audio!=audio
          || target.size(s.folder+"/"+m.snapshot.path)!=m.snapshot.size) return null;
      boolean pin=false;
      List<Rule> additions=new ArrayList<>();
      for (Rule trigger : triggers) {
        boolean present=false;
        for (Rule existing : record.rules) if (existing.id.equals(trigger.id)) present=true;
        if (!present) { additions.add(trigger); pin|=trigger.pin; }
      }
      if (!verify && !pin && additions.isEmpty()) return m;
      s.book.begin();
      if (verify || pin) {
        try { s.check(record); }
        catch (IOException e) { s.commit(); throw e; }
        if (pin) record.pins.add(Pin.TRIGGER);
        if (s.loss.isEmpty() && generation.equals(new ArrayList<>(s.records.keySet()).get(s.records.size()-1)))
          s.compare(m,record);
      }
      record.rules.addAll(additions);
      s.commit();
      return m;
    });
  }

  public Status status(BackupManifest version) throws IOException {
    return access(s -> new Status(s.match(version)));
  }

  public boolean deletionHeld() throws IOException { return access(s -> s.book.held()); }

  public Loss pendingLoss() throws IOException {
    return access(s -> s.loss.isEmpty() ? null : new Loss(s.manifest(s.baseline),s.manifest(s.loss)));
  }

  public void acknowledge(Loss reviewed) throws IOException {
    access(s -> {
      require(reviewed!=null && s.match(reviewed.before).id.equals(s.baseline)
          && s.match(reviewed.after).id.equals(s.loss),"stale loss review");
      require(s.records.get(s.baseline).pins.contains(Pin.LOSS),"earlier version needs protection");
      s.manifest(s.baseline);
      s.manifest(s.loss);
      s.baseline=s.loss;
      s.loss="";
      s.commit();
      return null;
    });
  }

  public void verify(BackupManifest m) throws IOException { checkAndPin(m,null); }

  public void verifyGeneration(String generation) throws IOException {
    verify(access(s -> s.manifest(generation)));
  }

  public void pin(BackupManifest m,Pin reason) throws IOException {
    require(reason!=null && reason!=Pin.TRIGGER,"invalid pin reason");
    if (reason==Pin.BEFORE_RESTORE) require(m.full(),"restore protection requires all media");
    checkAndPin(m,reason);
  }

  private void checkAndPin(BackupManifest m,Pin reason) throws IOException {
    access(s -> {
      Record r=s.match(m);
      s.book.begin();
      try { s.check(r); }
      catch (IOException e) { s.commit(); throw e; }
      if (reason!=null) r.pins.add(reason);
      if (s.loss.isEmpty() && r.id.equals(new ArrayList<>(s.records.keySet()).get(s.records.size()-1)))
        s.compare(m,r);
      s.commit();
      return null;
    });
  }

  public void unpin(BackupManifest m,boolean confirmed) throws IOException {
    require(confirmed,"unpin requires confirmation");
    access(s -> {
      Record r=s.match(m);
      require(s.loss.isEmpty() || !r.id.equals(s.baseline),"earlier version is under review");
      s.manifest(r.id);
      r.pins.clear();
      s.commit();
      return null;
    });
  }

  // Retention and deletion use the same plan, rebuilt under the publication lock.
  public Estimate estimate() throws IOException {
    return access(this::plan);
  }

  private Estimate plan(State s) throws IOException,JSONException {
    require(!s.book.held() && s.loss.isEmpty(),"automatic deletion is on hold");
    require(s.folder!=null && !s.records.isEmpty(),"no protected history");
    Map<String,BackupManifest> manifests=new LinkedHashMap<>();
    for (BackupEngine.Listing listing : engine.list(target,s.folder)) {
      require(listing.problem==null && listing.manifest!=null,"unresolved generation "+listing.id);
      s.match(listing.manifest);
      manifests.put(listing.id,listing.manifest);
    }
    require(manifests.keySet().equals(s.records.keySet()),"incomplete protection history");
    List<BackupRetention.Item> items=new ArrayList<>();
    String lastFull=null;
    for (Record r : s.records.values()) {
      BackupManifest m=manifests.get(r.id);
      require(r.failure==null && m.complete() && r.level!=BackupEngine.Level.INCOMPLETE,
          "unresolved check for "+r.id);
      boolean protect=!r.pins.isEmpty() || r.id.equals(s.baseline) || BackupEngine.reading(target,s.folder,r.id);
      boolean verifiedFull=r.level==BackupEngine.Level.VERIFIED && m.full();
      if (verifiedFull) lastFull=r.id;
      items.add(new BackupRetention.Item(r.id,r.day,r.rules,verifiedFull,protect));
    }
    Set<String> expired=BackupRetention.eligible(items,BackupRetention.localDay(System.currentTimeMillis()));
    Map<String,Long> files=new LinkedHashMap<>();
    Map<String,Entry> shared=new LinkedHashMap<>();
    Set<String> retained=new HashSet<>();
    for (BackupManifest m : manifests.values()) {
      boolean remove=expired.contains(m.generation);
      if (remove) {
        // Remove the manifest before the snapshot so an interruption cannot advertise a usable copy.
        files.put(m.manifestPath(),target.size(s.folder+"/"+m.manifestPath()));
        files.put(m.snapshot.path,m.snapshot.size);
      }
      for (Entry entry : m.assets.values()) reference(shared,retained,entry,remove);
      for (Entry entry : m.symbols.values()) if (entry!=null) reference(shared,retained,entry,remove);
    }
    for (Entry file : shared.values()) {
      require(target.size(s.folder+"/"+file.path)==file.size,"missing dependency "+file.path);
      if (!retained.contains(file.path)) files.put(file.path,file.size);
    }
    return new Estimate(target.location(),s.folder,s.json().toString(),lastFull,expired,files);
  }

  private static void reference(Map<String,Entry> shared,Set<String> retained,Entry entry,boolean remove)
      throws IOException {
    Entry old=shared.put(entry.path,entry);
    if (old!=null) old.check(entry);
    if (!remove) retained.add(entry.path);
  }

  /** Only this exact set of older generations may be removed. A change in readers,
   * protections or dependencies requires a fresh estimate. */
  public long prune(Estimate preview) throws IOException {
    return access(s -> {
      Estimate current=plan(s);
      require(current.location.equals(preview.location) && current.folder.equals(preview.folder)
          && current.token.equals(preview.token) && current.generations.equals(preview.generations)
          && current.files.equals(preview.files),"stale retention estimate");
      if (current.generations.isEmpty()) return 0L;
      // Never discard a fallback on the strength of a stale file check.
      s.book.begin();
      if (current.lastFull!=null) {
        try { s.check(s.records.get(current.lastFull)); }
        catch (IOException e) { s.commit(); throw e; }
      }
      for (String path : current.files.keySet()) target.removeNative(s.folder,path);
      for (String id : current.generations) s.records.remove(id);
      s.commit();
      return current.bytes;
    });
  }
}
