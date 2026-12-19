package com.topodroid.TDX;

import android.content.*;
import android.database.Cursor;
import android.os.*;
import com.topodroid.store.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static com.topodroid.TDX.BackupPlan.*;

/** One serial native lane, independent of the renderer and of the sketch save queue. */
final class BackupJobs {
  static final ExecutorService NATIVE=Executors.newSingleThreadExecutor(r -> new Thread(r,"survey-backups"));
  static final String OPEN="open", TICK="tick", RETRY="retry";
  static final long HOUR=3600000L;
  interface Destinations { FileBackupTarget get(String location) throws IOException; }
  final Context context;
  final DataHelper data;
  final long sid;
  final String key;
  final SharedPreferences state;
  final File work;
  final BackupEngine engine;
  final Destinations destinations;
  volatile boolean retired;
  final BackupTrace trace;
  private static final String PROCESS=UUID.randomUUID().toString();
  private static java.lang.ref.WeakReference<DataHelper> resumed=new java.lang.ref.WeakReference<>(null);

  /** The survey list can be the first screen after a reboot. Resume only projects
   * still registered in this work folder, matching the durable key, never an old sid. */
  static synchronized void resumeWorkFolder(Context context,DataHelper data) {
    if (data==null || !data.hasDB() || resumed.get()==data) return;
    resumed=new java.lang.ref.WeakReference<>(data);
    NATIVE.execute(() -> {
      try {
        SharedPreferences index=context.getSharedPreferences("backup-index",Context.MODE_PRIVATE);
        for (String name : data.selectAllSurveys()) {
          if (data!=TopoDroidApp.mData) return;
          long id=data.getSurveyIdFromName(name);
          if (id<=0 || !index.contains(data.localProjectKey(id))) continue;
          BackupJobs jobs=new BackupJobs(context,data,id);
          if (jobs.needsRecovery()) jobs.execute(OPEN,jobs.active());
        }
      } catch (RuntimeException e) { com.topodroid.util.TDLog.e("Could not resume backup jobs: "+e); }
    });
  }

  boolean needsRecovery() {
    Map<String,?> all=state.getAll();
    if (all.containsKey("openProcess") && !PROCESS.equals(all.get("openProcess"))) return true;
    if (!state.getStringSet("pending",Collections.emptySet()).isEmpty()) return true;
    for (String k : all.keySet()) if (k.startsWith("due/") || k.startsWith("todo/") || k.startsWith("checkError/")) return true;
    return false;
  }

  BackupJobs(Context context,DataHelper data,long sid) {
    this(context,data,sid,location -> BackupPlan.destination(context,location));
  }

  BackupJobs(Context context,DataHelper data,long sid,Destinations destinations) {
    this.context=context.getApplicationContext();
    this.data=data;
    this.sid=sid;
    this.destinations=destinations;
    work=ProjectRegistry.workFolder();
    ProjectRegistry registry=data.backupRegistry();
    String project=registry.projectUuidHex(sid);
    if (project==null) throw new IllegalArgumentException("Survey unavailable");
    key=registry.localProjectKey(project);
    // The first battery sample must not wait for the native backup queue or an SD card.
    trace=new BackupTrace(work,project.toLowerCase(Locale.US));
    state=context.getSharedPreferences("backup-"+key,Context.MODE_PRIVATE);
    engine=new SurveyBackup(data,sid).engine(sid);
  }

  boolean current() {
    return !retired && data==TopoDroidApp.mData && work.equals(ProjectRegistry.workFolder())
        && key.equals(data.localProjectKey(sid));
  }

  String owner() throws IOException {
    if (!current()) throw new IOException("Open this survey again.");
    try (ProjectRegistry.Connection p=data.db(sid)) {
      if (p.store==null) throw new IOException("Survey unavailable");
      try (Cursor c=p.database.rawQuery("SELECT lower(hex(value)) FROM meta WHERE key='project_uuid'",null)) {
        if (!c.moveToFirst()) throw new IOException("Missing survey identity");
        String id=c.getString(0);
        p.store.observeBackupTiming(trace);
        return id;
      }
    }
  }

  BackupPlan plan() {
    String text=state.getString("plan",null);
    if (text==null) return new BackupPlan();
    try { return new BackupPlan(text); }
    catch (JSONException e) { throw new IllegalStateException("Can’t read backup settings",e); }
  }
  long active() { return state.getLong("active",0); }
  void save(BackupPlan p) {
    SharedPreferences.Editor edit=state.edit().putString("plan",p.encode());
    BackupPlan old=plan();
    for (Trigger t : p.triggers) {
      Trigger prior=old.find(t.id);
      if (prior==null || !prior.on("enabled") || prior.minutes()!=t.minutes())
        edit.putLong("last/"+t.id,active());
    }
    edit.apply();
    // Discard obsolete retry records only after any in-flight run finishes. A drive
    // that was removed from the plan must never get a deferred automatic write.
    NATIVE.execute(() -> {
      BackupPlan saved=plan();
      Set<String> pending=new HashSet<>(state.getStringSet("pending",Collections.emptySet()));
      Set<String> valid=new HashSet<>(),scopes=new HashSet<>();
      for (Trigger t : saved.triggers) if (t.on("enabled")) for (String loc : t.destinations()) {
        valid.add(t.id+"/"+loc);
        scopes.add(new Group(loc,t).scope);
      }
      pending.retainAll(valid);
      SharedPreferences.Editor cleanup=state.edit().putStringSet("pending",pending);
      for (String key : state.getAll().keySet()) {
        if ((key.startsWith("error/") || key.startsWith("checkError/")) && !scopes.contains(key.substring(key.indexOf('/')+1)))
          cleanup.remove(key);
      }
      cleanup.apply();
      FieldExports.reconcilePlan(this,saved);
    });
  }

  Set<String> locations() {
    Set<String> result=new LinkedHashSet<>();
    result.add(TABLET);
    for (Trigger t : plan().triggers) result.addAll(t.destinations());
    for (String k : state.getAll().keySet()) if (k.startsWith("seen/")) result.add(k.substring(5));
    return result;
  }

  String warning() {
    Map<String,?> all=state.getAll();
    for (String k : all.keySet()) if (k.startsWith("loss/")) return "Check survey changes";
    for (String k : all.keySet()) if (k.startsWith("error/") || k.startsWith("checkError/") ||
        (k.startsWith("level/") && "FAILED".equals(all.get(k)))) return "Backup failed";
    for (String k : all.keySet()) if (k.startsWith("exportError/")) return "Human readable export failed";
    for (String k : all.keySet()) if (k.startsWith("pngSince/") && active()-(Long)all.get(k)>=HOUR/2) return "PNG overdue";
    return null;
  }

  static String message(Throwable e) {
    return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
  }
  void request(String event,long elapsed) {
    if (retired) return;
    // Journal departures before waiting for a previous card write. A killed process
    // can resume them on the next survey open. Active use excludes time away.
    if (elapsed>0) state.edit().putLong("active",active()+elapsed).apply();
    if (OPEN.equals(event)) {
      context.getSharedPreferences("backup-index",Context.MODE_PRIVATE).edit().putBoolean(key,true).apply();
      SharedPreferences.Editor edit=state.edit().putString("openProcess",PROCESS);
      if (!PROCESS.equals(state.getString("openProcess",PROCESS))) edit.putBoolean("due/"+LEAVE,true);
      edit.apply();
    }
    if (CLOSE.equals(event)) state.edit().putBoolean("due/"+CLOSE,true).apply();
    if (LEAVE.equals(event)) state.edit().putBoolean("due/"+LEAVE,true).remove("openProcess").apply();
    final long now=active();
    NATIVE.execute(() -> execute(event,now));
  }

  private void execute(String event,long now) {
    if (retired) return;
    try { run(event,now); }
    catch (Exception e) {
      trace.event("scheduler_failed",0,event+" "+e.getClass().getSimpleName());
      state.edit().putString("error/survey",message(e)).apply();
    }
  }

  private static final class Group {
    final String location,scope;
    final List<Trigger> members=new ArrayList<>();
    final boolean photos,audio;
    boolean check,force;
    Group(String location,Trigger trigger) {
      this.location=location;
      photos=trigger.on("photos");
      audio=trigger.on("audio");
      scope=location+"/"+(photos?"p":"-")+(audio?"a":"-");
    }
    void add(Trigger t,boolean manual) {
      members.add(t);
      check|=!INTERVAL.equals(t.kind) || t.on("check") || t.on("pin");
      force|=manual;
    }
    String triggers() {
      List<String> names=new ArrayList<>();
      for (Trigger t : members) names.add(t.kind+(INTERVAL.equals(t.kind)?"-"+t.minutes():""));
      return android.text.TextUtils.join("+",names);
    }
  }

  /** Called only on NATIVE. The clock is injectable for deterministic device tests. */
  void run(String event,long now) throws Exception {
    if (!current()) return;
    BackupPlan plan=plan();
    boolean resume=OPEN.equals(event) || RETRY.equals(event);
    boolean close=CLOSE.equals(event) || (resume && state.getBoolean("due/"+CLOSE,false));
    boolean interrupted=resume && !PROCESS.equals(state.getString("openProcess",PROCESS));
    boolean leave=LEAVE.equals(event) || interrupted || (resume && state.getBoolean("due/"+LEAVE,false));
    Set<String> pending=new LinkedHashSet<>(state.getStringSet("pending",Collections.emptySet()));
    Map<String,Group> groups=new LinkedHashMap<>();
    SharedPreferences.Editor edit=state.edit();
    boolean hourly=now-state.getLong("hour",0)>=HOUR;
    boolean trigger=close || leave || MANUAL.equals(event);
    for (Trigger t : plan.triggers) if (INTERVAL.equals(t.kind) && t.on("enabled") &&
        now-state.getLong("last/"+t.id,0)>=t.minutes()*60000L) trigger=true;
    for (Trigger t : plan.triggers) {
      if (!t.on("enabled")) continue;
      boolean interval=INTERVAL.equals(t.kind) && now-state.getLong("last/"+t.id,0)>=t.minutes()*60000L;
      boolean manual=MANUAL.equals(t.kind) && MANUAL.equals(event);
      boolean due=manual || interval || (CLOSE.equals(t.kind) && close) || (LEAVE.equals(t.kind) && leave);
      if (interval) edit.putLong("last/"+t.id,now);
      for (String dest : t.destinations()) {
        String task=t.id+"/"+dest;
        if (!due && !((resume || trigger) && pending.contains(task))) continue;
        pending.add(task);
        Group group=new Group(dest,t);
        if (!groups.containsKey(group.scope)) groups.put(group.scope,group);
        groups.get(group.scope).add(t,MANUAL.equals(t.kind));
      }
    }
    if (hourly) edit.putLong("hour",now);
    if (close) edit.remove("due/"+CLOSE);
    if (leave) edit.remove("due/"+LEAVE);
    if (interrupted) edit.remove("openProcess");
    if (groups.isEmpty() && !hourly && !resume) {
      if (close || leave) edit.apply();
      return;
    }
    if (!edit.remove("error/survey").putStringSet("pending",new LinkedHashSet<>(pending)).commit())
      throw new IOException("Cannot record pending work");
    String project=owner();
    if (resume || trigger) {
      if (resume) trace.event("resume",0,"interrupted="+interrupted+" pending="+pending.size()+" close="+close+" leave="+leave);
      if (needsRecovery()) FieldExports.resume(this);
    }
    // Prefer the tablet when both are due, even if a card-only trigger came first.
    List<Group> ordered=new ArrayList<>(groups.values());
    Collections.sort(ordered,(a,b) -> Boolean.compare(TABLET.equals(b.location),TABLET.equals(a.location)));
    Set<String> checked=new HashSet<>();
    for (Group group : ordered) {
      String loc=group.location;
      state.edit().putBoolean("seen/"+loc,true).apply();
      long start=BackupTrace.now();
      String detail="target="+group.scope+" triggers="+group.triggers()+" hourly="+hourly;
      trace.event("backup_start",0,detail);
      try {
        capture(group,project,now,hourly);
        for (Trigger t : group.members) pending.remove(t.id+"/"+loc);
        state.edit().remove("error/"+group.scope).putStringSet("pending",new LinkedHashSet<>(pending)).commit();
        checked.add(group.scope);
      } catch (Exception e) {
        trace.event("backup_failed",start,detail+" cause="+e.getClass().getSimpleName());
        state.edit().putString("error/"+group.scope,message(e)).commit();
      }
    }
    if (hourly || resume) {
      for (Trigger t : plan.triggers) if (t.on("enabled") && !MANUAL.equals(t.kind)) {
        for (String loc : t.destinations()) {
          Group g=new Group(loc,t);
          if (!checked.add(g.scope) || groups.containsKey(g.scope)) continue;
          String id=state.getString("version/"+g.scope,null);
          if (id==null || (now-state.getLong("checked/"+g.scope,0)<HOUR &&
              !state.contains("checkError/"+g.scope))) continue;
          long start=BackupTrace.now();
          try {
            FileBackupTarget target=destinations.get(loc);
            BackupHistory h=new BackupHistory(engine,work,project,target);
            h.verifyGeneration(id);
            recordCheck(loc,id,true);
            trace.event("check_passed",start,"target="+loc+" version="+id);
            state.edit().putLong("checked/"+g.scope,now).remove("checkError/"+g.scope).apply();
          } catch (Exception e) {
            trace.event("check_failed",start,"target="+loc+" version="+id+" cause="+e.getClass().getSimpleName());
            recordCheck(loc,id,false);
            state.edit().putString("checkError/"+g.scope,message(e)).apply();
          }
        }
      }
    }
  }

  void recordCheck(String loc,String generation,boolean ok) {
    recordCheck(state,loc,generation,ok);
  }

  static void recordCheck(SharedPreferences state,String loc,String generation,boolean ok) {
    SharedPreferences.Editor edit=state.edit();
    if (ok) markChecked(edit,loc,generation);
    if (generation.equals(state.getString("latest/"+loc,null))) edit.putString("level/"+loc,ok?"VERIFIED":"FAILED");
    for (String key : state.getAll().keySet()) if (key.startsWith("version/"+loc+"/")
        && generation.equals(state.getString(key,null))) {
      String scope=key.substring("version/".length());
      if (ok) edit.remove("checkError/"+scope).putLong("checked/"+scope,state.getLong("active",0));
      else edit.putString("checkError/"+scope,"File check failed. Open Versions & restore to review this backup.");
    }
    edit.apply();
  }

  private static void markChecked(SharedPreferences.Editor edit,String loc,String generation) {
    edit.putString("lastCheck/"+loc,generation).putLong("checkTime/"+loc,System.currentTimeMillis());
  }

  /** Sample the committed revision without dirtying the survey or forcing a save. */
  static final class Live {
    final long revision;
    final String replica;
    final boolean pending;
    Live(long revision,String replica,boolean pending) {
      this.revision=revision; this.replica=replica; this.pending=pending;
    }
  }

  Live live() throws IOException {
    if (!current()) throw new IOException("Survey changed");
    try (ProjectRegistry.Connection p=data.db(sid)) {
      if (p.store==null) throw new IOException("Survey unavailable");
      return new Live(p.store.revision(),CaptureOwner.replica(p.database),PendingCapture.hasPending(data,sid));
    }
  }

  String coverage(String loc,Live live) {
    if (live==null || live.revision<0) return "Couldn’t check the current survey.";
    if (StoreFailureHandler.hasUnsavedChanges()) return "A local save failed. Check the survey before relying on this backup.";
    if (live.pending) return "A photo or recording is still waiting to be saved.";
    if ("FAILED".equals(state.getString("level/"+loc,null))) return "Check failed. Review this backup before using it.";
    for (String k : state.getAll().keySet())
      if (k.startsWith("error/"+loc+"/") || k.startsWith("checkError/"+loc+"/"))
        return "Couldn’t confirm this backup. Check the destination and retry.";
    if (!live.replica.equals(state.getString("latestReplica/"+loc,null))) return "Current survey version not yet covered.";
    if (live.revision!=state.getLong("latestRevision/"+loc,-1)) return "Changes since this backup.";
    return "Includes the latest saved changes for this scope.";
  }

  private void capture(Group g,String project,long now,boolean hourly) throws Exception {
    String loc=g.location;
    FileBackupTarget target=destinations.get(loc);
    BackupHistory h=new BackupHistory(engine,work,project,target);
    h.retryProtection();
    BackupRetention.Rule[] rules=new BackupRetention.Rule[g.members.size()];
    for (int i=0;i<rules.length;i++) rules[i]=g.members.get(i).rule();
    String previous=state.getString("version/"+g.scope,null);
    boolean check=g.check || hourly || previous==null || state.contains("checkError/"+g.scope) ||
        now-state.getLong("checked/"+g.scope,0)>=HOUR;
    BackupManifest m=null;
    boolean created=false;
    long liveRevision;
    long start=SystemClock.elapsedRealtime();
    if (!current()) throw new IOException("Survey changed");
    try (ProjectRegistry.Connection p=data.db(sid)) {
      if (p.store==null) throw new IOException("Survey unavailable");
      if (previous!=null && !g.force) {
        p.store.sketchSaves().flush();
        long revision=p.store.revision();
        if (revision==state.getLong("revision/"+g.scope,-1)) {
          try {
            m=h.reuse(previous,revision,CaptureOwner.replica(p.database),g.photos,g.audio,check,rules);
          } catch (IOException e) {
            if (check) {
              recordCheck(loc,previous,false);
              trace.event("check_failed",start,"target="+loc+" version="+previous+" cause="+e.getClass().getSimpleName());
            }
            throw e;
          }
        }
      }
      if (m==null) {
        BackupEngine.Version version=h.capture(p.store,g.photos,g.audio,check,rules);
        created=true;
        if (!version.manifest.complete()) throw new IOException("Missing or pending media. Check the survey and retry.");
        if (version.pendingCapture) throw new IOException("A photo or recording is waiting to be saved.");
        m=version.manifest;
      } else if (PendingCapture.hasPending(data,sid)) throw new IOException("An unsaved capture is waiting.");
      liveRevision=p.store.revision();
    }
    String folder=h.folder();
    BackupEngine.Level level=h.status(m).level;
    SharedPreferences.Editor success=state.edit().putString("version/"+g.scope,m.generation)
        .putLong("revision/"+g.scope,m.revision).putString("folder/"+loc,folder)
        .putLong("duration/"+loc,SystemClock.elapsedRealtime()-start);
    // Rechecking an older, fuller version at the same revision must not move the
    // latest publication backwards or relabel a newer partial version as full.
    if (created || m.generation.equals(state.getString("latest/"+loc,null))) {
      success.putString("latest/"+loc,m.generation)
          .putLong("latestRevision/"+loc,m.revision)
          .putString("latestReplica/"+loc,m.replicaId)
          .putString("scope/"+loc,g.members.get(0).scope())
          .putString("stations/"+loc,android.text.TextUtils.join("  ",m.summary.lastStations))
          .putString("level/"+loc,level.name());
    }
    if (check && level==BackupEngine.Level.VERIFIED) {
      success.putLong("checked/"+g.scope,now).remove("checkError/"+g.scope);
      markChecked(success,loc,m.generation);
    }
    if (h.pendingLoss()!=null) success.putBoolean("loss/"+loc,true);
    if (!success.commit()) throw new IOException("Cannot record the backup result");
    trace.event("backup_complete",start,"target="+g.scope+" version="+m.generation+" created="+created+
        " snapshot_rev="+m.revision+" live_rev="+liveRevision+" level="+level+" full_check="+check);
    FieldExports.submit(this,loc,folder,m,g.members);
  }
}
