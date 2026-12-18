package com.topodroid.TDX;

import android.app.Activity;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import com.topodroid.store.*;
import java.io.*;
import java.text.*;
import java.util.*;
import static com.topodroid.TDX.BackupPlan.*;

/** Full-page backup settings and recovery, always bound to the survey that opened the screen. */
public final class BackupActivity extends Activity {
  private static final int BG=0xff20262b, DARK=0xff12171a, FG=0xfff2f5f6, MUTED=0xffbdcbd0,
      ACCENT=0xff64d2e2, YELLOW=0xffffeb3b, LINE=0xff39454b;
  private static final String CHECK="A full check opens the database and compares each included file with its recorded checksum. It can find missing or changed files. It can’t tell if the survey readings are right.";
  private BackupJobs jobs;
  private BackupCatalog catalog;
  private BackupCatalog.Survey selected;
  private String survey;
  private LinearLayout body;
  private Runnable back;
  private boolean busy;
  private BackupPlan draft;
  private volatile RestoreEngine.Prepared prepared;
  private TextView report;
  private BackupJobs.Live live;
  private boolean sampling;
  private String reportedWarning;
  private final Handler main=new Handler(Looper.getMainLooper());
  private final Runnable refresh=new Runnable() {
    @Override public void run() {
      if (report==null || isFinishing()) return;
      if (!Objects.equals(reportedWarning,jobs.warning())) { home(); return; }
      report.setText(status());
      report.setTextColor(jobs.warning()==null?MUTED:YELLOW);
      if (!sampling) {
        sampling=true;
        BackupJobs.NATIVE.execute(() -> {
          BackupJobs.Live sample;
          try { sample=jobs.live(); }
          catch (IOException | RuntimeException e) { sample=new BackupJobs.Live(-1,"",false); }
          final BackupJobs.Live result=sample;
          main.post(() -> {
            sampling=false;
            if (report==null || isDestroyed() || isFinishing()) return;
            live=result;
            report.setText(status());
          });
        });
      }
      main.postDelayed(this,1500);
    }
  };

  static void open(Activity a) {
    if (TDInstance.sid>0) a.startActivity(new Intent(a,BackupActivity.class)
        .putExtra("project",TopoDroidApp.mData.localProjectKey(TDInstance.sid))
        .putExtra("fromShots",a instanceof ShotWindow));
  }

  static void trash(Activity a) {
    if (TDInstance.sid>0) a.startActivity(new Intent(a,BackupActivity.class)
        .putExtra("project",TopoDroidApp.mData.localProjectKey(TDInstance.sid)).putExtra("trash",true));
  }

  @Override protected void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (getIntent().getBooleanExtra("catalog",false)) {
      if (!BackupLifecycle.enabled() || TopoDroidApp.mData==null) { finish(); return; }
      browse();
      return;
    }
    jobs=BackupLifecycle.session();
    if (jobs==null || jobs.sid!=TDInstance.sid || !jobs.key.equals(getIntent().getStringExtra("project")) ||
        !jobs.current() || !BackupLifecycle.enabled()) { finish(); return; }
    survey=TDInstance.survey;
    if (getIntent().getBooleanExtra("trash",false)) confirmTrash(); else home();
  }
  @Override protected void onDestroy() {
    main.removeCallbacks(refresh);
    release();
    super.onDestroy();
  }
  private void release() {
    RestoreEngine.Prepared pin=prepared;
    prepared=null;
    if (pin!=null) BackupJobs.NATIVE.execute(pin::close);
  }
  @Override public void onBackPressed() { if (!busy) { if (back==null) finish(); else back.run(); } }

  private int dp(int n) { return Math.round(n*getResources().getDisplayMetrics().density); }
  private LinearLayout column(int color) {
    LinearLayout v=new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    v.setBackgroundColor(color);
    return v;
  }
  private TextView label(String value,int size,int color,boolean bold) {
    TextView text=new TextView(this);
    text.setText(value);
    text.setTextSize(size);
    text.setTextColor(color);
    if (bold) text.setTypeface(Typeface.DEFAULT_BOLD);
    text.setLineSpacing(0,1.08f);
    return text;
  }
  private void screen(String title,Runnable parent) {
    back=parent;
    report=null;
    main.removeCallbacks(refresh);
    LinearLayout page=column(BG);
    LinearLayout header=new LinearLayout(this);
    header.setBackgroundColor(DARK);
    header.setGravity(Gravity.CENTER_VERTICAL);
    TextView arrow=label("‹",38,ACCENT,false);
    arrow.setGravity(Gravity.CENTER);
    arrow.setContentDescription("Back");
    arrow.setOnClickListener(v -> onBackPressed());
    header.addView(arrow,dp(60),dp(68));
    LinearLayout heading=column(DARK);
    heading.setPadding(0,dp(8),dp(12),dp(10));
    heading.addView(label(title+(title.equals("Backup settings")?" for":""),15,MUTED,false));
    heading.addView(label(survey==null?"All surveys":survey,25,FG,true));
    header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
    page.addView(header,-1,-2);
    ScrollView scroll=new ScrollView(this);
    body=column(BG);
    int pad=Math.max(dp(14),(getResources().getDisplayMetrics().widthPixels-dp(720))/2);
    body.setPadding(pad,dp(4),pad,dp(34));
    scroll.addView(body,-1,-2);
    page.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
    setContentView(page);
  }
  private TextView text(String value) {
    TextView t=label(value,16,MUTED,false);
    t.setPadding(dp(6),dp(7),dp(6),dp(11));
    body.addView(t,-1,-2);
    return t;
  }
  private void section(String value) {
    TextView t=label(value,17,ACCENT,true);
    t.setPadding(dp(6),dp(19),dp(6),dp(6));
    body.addView(t,-1,-2);
  }
  private void rule() {
    View line=new View(this);
    line.setBackgroundColor(LINE);
    body.addView(line,-1,dp(1));
  }
  private void row(String title,String detail,Runnable action) {
    LinearLayout row=new LinearLayout(this);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(dp(6),dp(13),dp(7),dp(13));
    LinearLayout copy=column(Color.TRANSPARENT);
    copy.addView(label(title,18,FG,false));
    if (!detail.isEmpty()) {
      TextView sub=label(detail,15,MUTED,false);
      sub.setPadding(0,dp(4),dp(5),0);
      copy.addView(sub);
    }
    row.addView(copy,new LinearLayout.LayoutParams(0,-2,1));
    if (action!=null) {
      row.addView(label("›",27,ACCENT,false));
      android.util.TypedValue selectable=new android.util.TypedValue();
      getTheme().resolveAttribute(android.R.attr.selectableItemBackground,selectable,true);
      row.setBackgroundResource(selectable.resourceId);
      row.setOnClickListener(v -> { if (!busy) action.run(); });
      row.setFocusable(true);
    }
    body.addView(row,-1,-2);
    rule();
  }
  private void button(String name,Runnable action) {
    Button button=new Button(this);
    button.setText(name);
    button.setAllCaps(false);
    button.setTextSize(17);
    button.setTextColor(DARK);
    button.setBackgroundTintList(android.content.res.ColorStateList.valueOf(ACCENT));
    button.setOnClickListener(v -> { if (!busy) action.run(); });
    button.setMinHeight(dp(58));
    body.addView(button,-1,-2);
  }
  private EditText field(String name,String value,int type) {
    section(name);
    EditText field=new EditText(this);
    field.setInputType(type);
    field.setSingleLine(true);
    field.setText(value);
    field.setSelectAllOnFocus(true);
    field.setContentDescription(name);
    body.addView(field,-1,-2);
    return field;
  }
  private void toggle(Trigger t,String key,String name) {
    Switch view=new Switch(this);
    view.setText(name);
    view.setTextColor(FG);
    view.setTextSize(17);
    view.setPadding(dp(6),dp(13),dp(6),dp(13));
    view.setChecked(t.on(key));
    view.setOnCheckedChangeListener((v,on) -> t.set(key,on));
    body.addView(view,-1,-2);
    rule();
  }
  private void toast(String value) { Toast.makeText(this,value,Toast.LENGTH_LONG).show(); }

  interface Work { Runnable execute() throws Exception; }
  private void task(String name,Runnable parent,Work work) {
    if (busy) return;
    busy=true;
    screen(name,null);
    text(name+"…");
    body.addView(new ProgressBar(this),-1,dp(54));
    BackupJobs.NATIVE.execute(() -> {
      try {
        if ((jobs!=null && !jobs.current()) || (catalog!=null && !catalog.current()))
          throw new IOException("Survey changed. Open Backups again.");
        Runnable next=work.execute();
        main.post(() -> {
          busy=false;
          if (isDestroyed() || isFinishing()) { release(); return; }
          next.run();
        });
      } catch (Exception e) {
        main.post(() -> {
          busy=false;
          if (isDestroyed() || isFinishing()) return;
          screen("Backups",parent);
          section("Couldn’t finish");
          text(BackupJobs.message(e)).setTextColor(YELLOW);
          button("Go back",parent);
        });
      }
    });
  }

  private static String time(String generation) {
    if (generation==null) return "No backup yet";
    try {
      SimpleDateFormat utc=new SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US);
      utc.setTimeZone(TimeZone.getTimeZone("UTC"));
      return new SimpleDateFormat("MMM d, yyyy  HH:mm:ss",Locale.getDefault()).format(utc.parse(generation));
    } catch (ParseException e) { return generation; }
  }
  private String status() {
    StringBuilder s=new StringBuilder();
    Map<String,?> all=jobs.state.getAll();
    for (String loc : jobs.locations()) {
      String id=jobs.state.getString("latest/"+loc,null);
      s.append(BackupPlan.label(loc)).append("  ·  ").append(time(id)).append('\n');
      if (id!=null && all.containsKey("scope/"+loc)) {
        String stations=jobs.state.getString("stations/"+loc,"");
        s.append(jobs.state.getString("scope/"+loc,""));
        Object level=all.get("level/"+loc);
        s.append("FAILED".equals(level)?" · Check failed":
            "VERIFIED".equals(level)?" · All included files checked":" · New files checked").append('\n');
        if (!stations.isEmpty()) s.append("Last stations  ").append(stations).append('\n');
        s.append(live==null?"Checking for later edits…":jobs.coverage(loc,live)).append('\n');
      }
      if (all.containsKey("lastCheck/"+loc)) {
        s.append("Last successful full check  ").append(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT)
            .format(new Date(jobs.state.getLong("checkTime/"+loc,0)))).append('\n');
        String checked=jobs.state.getString("lastCheck/"+loc,null);
        if (!Objects.equals(checked,id)) s.append("Checked version  ").append(time(checked)).append('\n');
      }
      if (all.containsKey("loss/"+loc)) s.append("Check survey changes before relying on this version.\n");
      for (String k : all.keySet()) {
        if (k.startsWith("error/"+loc+"/") || k.startsWith("checkError/"+loc+"/") || k.startsWith("exportError/"+loc+"/"))
          s.append(k.startsWith("exportError/")?"Export failed · ":k.startsWith("checkError/")?"Check failed · ":"Backup failed · ")
              .append(all.get(k)).append('\n');
      }
      if (all.containsKey("pngSince/"+loc)) s.append(jobs.active()-jobs.state.getLong("pngSince/"+loc,0)>=1800000?
          "PNG overdue\n":"Updating sketch PNGs…\n");
    }
    if (all.containsKey("error/survey")) s.append(all.get("error/survey"));
    return s.toString().trim();
  }

  private void home() {
    release();
    if (catalog!=null) { browse(); return; }
    screen("Backup settings",this::finish);
    BackupPlan plan=jobs.plan();
    section("Backup status");
    live=null;
    report=text("");
    reportedWarning=jobs.warning();
    refresh.run();
    for (String loc : jobs.locations()) if (jobs.state.contains("loss/"+loc))
      row("Check survey changes",BackupPlan.label(loc)+" · Compare versions",() -> reviewLoss(loc));
    Trigger manual=plan.find(MANUAL);
    button("Back up now",() -> {
      if (!manual.full()) {
        screen("Back up now",this::home);
        section(manual.scope());
        text("You can restore this version as a separate survey. To restore over this survey, include photos and audio in the manual trigger.");
        button("Back up with these settings",() -> runNow(MANUAL));
      } else runNow(MANUAL);
    });
    text(manual.scope()+" to the "+manual.where()+(manual.on("pin")?" · Pinned":""));
    row("Versions & restore","Check files, pin a version or restore a survey",this::locations);
    row("Human readable files","See what’s in Latest and when each file was backed up",this::files);
    if (jobs.warning()!=null) row("Retry unfinished work","Reconnect any missing drive first",() -> runNow(BackupJobs.RETRY));
    row("Backup plan","Change when, what, where and how long",() -> { draft=jobs.plan(); plan(); });
    section("Your current settings");
    text(plan.summary());
    row("What does a file check do?",CHECK, null);
  }

  private void files() {
    screen("Human readable files",this::home);
    text("The times below refer to the source backup. Files skipped by a trigger may contain older work. For restore, keep the entire backup folder together.");
    for (String loc : jobs.locations()) {
      section(BackupPlan.label(loc));
      String folder=jobs.state.getString("folder/"+loc,null);
      if (folder==null) { text("No backup yet"); continue; }
      text("Documents/"+DIRECTORY+"/"+folder+"/Latest/");
      String last=jobs.state.getString("latest/"+loc,null);
      try {
        org.json.JSONObject files=new org.json.JSONObject(jobs.state.getString("files/"+loc,"{}"));
        for (int i=0;i<FORMATS.length;i++) {
          String suffix=loc+"/"+FORMATS[i];
          String error=jobs.state.getString("exportError/"+suffix,null);
          if (error!=null) text(LABELS[i]+" failed. "+error).setTextColor(YELLOW);
          else if (jobs.state.contains("todo/"+suffix)) text(LABELS[i]+" pending");
          for (Iterator<String> keys=files.keys();keys.hasNext();) {
            String path=keys.next();
            org.json.JSONObject info=files.getJSONObject(path);
            if (!FORMATS[i].equals(info.getString("format"))) continue;
            String source=info.getString("source").replace("T"," ").replace("Z"," UTC");
            row(path,(info.getString("matches").equals(last)?"Current":"Older backup")+" · "+source,null);
          }
        }
      } catch (org.json.JSONException e) { text("Couldn’t read the file list. Check Latest/README.txt."); }
    }
    button("Refresh file list",this::files);
  }

  private void runNow(String event) {
    task("Backing up",this::home,() -> {
      jobs.run(event,jobs.active());
      return () -> {
        home();
        toast(jobs.warning()==null?"Backup work finished. Human readable files update separately.":"Review the backup status above.");
      };
    });
  }
  private void plan() {
    screen("Backup plan",this::home);
    section("Triggers");
    for (Trigger t : draft.triggers)
      row(t.when(),t.on("enabled")?t.scope()+" to the "+t.where()+(t.on("pin")?" · Pinned":""):"Off",() -> trigger(t));
    row("Add an interval","Use a different schedule for photos or another drive",() -> {
      Trigger t=new Trigger(INTERVAL);
      draft.triggers.add(t);
      trigger(t);
    });
    section("With these settings");
    text(draft.summary());
    button("Save backup plan",() -> {
      for (Trigger t : draft.triggers) if (t.on("enabled") && t.destinations().isEmpty()) {
        toast("Choose a destination for "+t.when());
        return;
      }
      jobs.save(draft);
      home();
    });
    row("Discard changes","",this::home);
  }
  private void trigger(Trigger t) {
    screen(t.when(),this::plan);
    if (!t.kind.equals(MANUAL)) toggle(t,"enabled","Enabled");
    if (INTERVAL.equals(t.kind)) {
      row("When",t.when(),() -> {
        screen("When to back up",() -> trigger(t));
        EditText mins=field("Minutes of active survey use",String.valueOf(t.minutes()),InputType.TYPE_CLASS_NUMBER);
        button("Done",() -> {
          int n=integer(mins,1);
          if (n>0) { t.set("minutes",n); trigger(t); }
        });
      });
    }
    row("What to back up",t.scope()+"\n"+t.formats(),() -> what(t));
    row("Where to save",t.destinations().isEmpty()?"Choose a destination":t.where(),() -> where(t));
    row("How long to keep backups","All versions kept during QA",() -> retention(t));
    if (INTERVAL.equals(t.kind)) {
      toggle(t,"check","Check every included file each time");
      text("Sketch always checks new files. It also checks every included file on the first backup, after each hour of active use and before pinning.");
    } else text("Sketch checks every included file for this trigger.");
    button("Done",this::plan);
    if (INTERVAL.equals(t.kind)) row("Remove this interval","Existing versions stay on disk",() -> { draft.triggers.remove(t); plan(); });
  }
  private int integer(EditText field,int minimum) {
    try {
      int n=Integer.parseInt(field.getText().toString());
      if (n>=minimum) return n;
    } catch (NumberFormatException ignored) {}
    field.setError("Enter a whole number of at least "+minimum);
    return -1;
  }
  private void what(Trigger t) {
    screen("What to back up",() -> trigger(t));
    section("Survey and sketches");
    text("Shots, sketches, notes, symbols and files needed by drawings are always included.");
    toggle(t,"photos","Photos");
    toggle(t,"audio","Audio");
    text("Leaving out media limits restore to a new survey so a partial copy can’t replace your original.");
    section("Human readable files");
    text("Sketch updates these files in Latest. A file you turn off keeps its previous contents and date.");
    for (int i=0;i<FORMATS.length;i++) {
      toggle(t,FORMATS[i],LABELS[i]);
      if (FORMATS[i].equals("dat")) row("Compass settings","Naming, splays and left / right",() -> format(t,false));
      if (FORMATS[i].equals("png")) row("PNG settings","Naming, scale and layers",() -> format(t,true));
    }
    button("Done",() -> trigger(t));
  }
  private void format(Trigger t,boolean png) {
    screen(png?"Sketch PNGs":"Compass DAT",() -> what(t));
    String key=png?"pngName":"datName";
    EditText name=field("File name without extension",t.json.optString(key,png?"{sketch}-{view}":"{survey}"),InputType.TYPE_CLASS_TEXT);
    text(png?"Use {sketch} and {view}. You can also include {survey} and {date}.":"Use {survey} and {date}.");
    EditText scale=png?field("Scale (0.05 to 4)",String.valueOf(t.json.optDouble("scale",1)),
        InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL):null;
    if (png) {
      toggle(t,"stations","Station names");
      toggle(t,"legs","Legs");
      toggle(t,"splays","Splays");
      toggle(t,"grid","Grid");
      toggle(t,"bar","Scale bar");
      toggle(t,"north","North arrow on plans");
      toggle(t,"transparent","Transparent background");
    } else {
      toggle(t,"datSplays","Include splays");
      toggle(t,"prefix","Prefix stations with the survey name");
      toggle(t,"swap","Swap left and right");
    }
    button("Done",() -> {
      String pattern=name.getText().toString().trim();
      if (pattern.isEmpty() || pattern.contains("/") || pattern.contains("\\") || pattern.startsWith(".")
          || (png && !(pattern.contains("{sketch}") && pattern.contains("{view}")))) {
        name.setError(png?"Include {sketch} and {view} in the file name":"Enter a file name");
        return;
      }
      if (png) {
        double n=0;
        try { n=Double.parseDouble(scale.getText().toString().replace(',','.')); } catch (NumberFormatException ignored) {}
        if (!(n>=0.05 && n<=4)) { scale.setError("Use 0.05 to 4"); return; }
        t.set("scale",n);
      }
      t.set(key,pattern);
      what(t);
    });
  }
  private void where(Trigger t) {
    task("Looking for drives",() -> trigger(t),() -> {
      Map<String,File> drives=cards(this);
      return () -> {
        screen("Where to save",() -> trigger(t));
        toggle(t,TABLET,"Tablet");
        text("Documents/"+DIRECTORY+"/");
        section("SD card or USB drive");
        if (!t.card().isEmpty() && !drives.containsKey(t.card()))
          row(t.card()+" · Disconnected","Tap to stop using this drive",() -> { t.set("card",""); where(t); });
        if (drives.isEmpty()) text("Insert a writable SD card or USB drive to add a separate copy.");
        for (String card : drives.keySet())
          row((card.equals(t.card())?"✓  ":"")+BackupPlan.label(card),drives.get(card).getPath(),() -> {
            t.set("card",card.equals(t.card())?"":card);
            where(t);
          });
        button("Done",() -> {
          if (t.destinations().isEmpty()) toast("Choose at least one destination.");
          else trigger(t);
        });
      };
    });
  }
  private void retention(Trigger t) {
    screen("How long to keep backups",() -> trigger(t));
    text("Automatic deletion is off during QA. Sketch saves these settings for later. Pinned versions are protected until you unpin them.");
    toggle(t,"pin","Pin each new version");
    EditText newest=field("Keep this many newest versions",String.valueOf(t.rule().newest),InputType.TYPE_CLASS_NUMBER);
    EditText days=field("Also keep the last version of each day for this many days",String.valueOf(t.rule().days),InputType.TYPE_CLASS_NUMBER);
    button("Done",() -> {
      int n=integer(newest,0),d=integer(days,0);
      if (n>=0 && d>=0) { t.set("newest",n); t.set("days",d); trigger(t); }
    });
  }

  private static String summary(BackupManifest m) {
    BackupSummary s=m.summary;
    return s.shots+" shots · "+s.traverseLegs+" legs · "+s.sketches.size()+" sketches · "+s.photos+" photos"+
        (s.lastStations.isEmpty()?"":"\nLast stations  "+TextUtils.join("  ",s.lastStations));
  }
  private void confirmTrash() {
    screen("Move to Trash",this::finish);
    section("Remove "+survey+" from the survey list?");
    text("Trash keeps the original survey, sketches, photos and recordings. Your backups and pins stay where they are. Nothing expires automatically.");
    text("To bring it back, open Backups from the survey list and choose Trash.");
    button("Move to Trash",() -> task("Moving survey",this::confirmTrash,() -> {
      ensureIdle();
      long start=BackupTrace.now();
      SurveyTrash.Entry entry=SurveyTrash.move(jobs.data.backupRegistry(),jobs.sid,survey,jobs.key);
      jobs.retired=true;
      jobs.state.edit().remove("openProcess").apply();
      new BackupTrace(jobs.work,entry.project).event("trash_move",start,"");
      return () -> {
        TopoDroidApp.mSurveyWindow=null;
        TopoDroidApp.mShotWindow=null;
        ((TopoDroidApp)getApplication()).setSurveyFromName(null,SurveyInfo.DATAMODE_NORMAL,false,true);
        toast(survey+" moved to Trash");
        startActivity(new Intent(this,MainWindow.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
      };
    }));
    row("Cancel","Keep this survey in the list",this::finish);
  }

  private void trashList() {
    survey=null;
    task("Reading Trash",this::browse,() -> {
      ProjectRegistry registry=catalog.data.backupRegistry();
      List<SurveyTrash.Entry> entries=SurveyTrash.list(registry);
      return () -> {
        screen("Trash",this::browse);
        text(entries.isEmpty()?"Trash is empty.":"Surveys here stay on the tablet until you return them to the list.");
        for (SurveyTrash.Entry entry : entries)
          row(entry.name,DateFormat.getDateTimeInstance().format(new Date(entry.time))+" · "+entry.project.substring(0,8),() -> {
            survey=entry.name;
            screen("Return from Trash",this::trashList);
            text("Return the original survey and all its files to the survey list? Existing surveys will be left alone.");
            button("Return to survey list",() -> task("Returning survey",this::trashList,() -> {
              long start=BackupTrace.now();
              SurveyTrash.restore(registry,entry);
              new BackupTrace(catalog.work,entry.project).event("trash_return",start,"");
              return () -> { toast(entry.name+" returned to the survey list"); finish(); };
            }));
            row("Cancel","",this::trashList);
          });
      };
    });
  }

  private void browse() {
    survey=null;
    selected=null;
    task("Finding backups",this::finish,() -> {
      BackupCatalog found=BackupCatalog.discover(getApplicationContext(),TopoDroidApp.mData);
      return () -> {
        catalog=found;
        screen("Backup storage",this::finish);
        row("Trash","Return a survey to the list",this::trashList);
        text("Choose a survey to check files or restore a copy. Connect the original card or USB drive to see its versions.");
        if (catalog.surveys.isEmpty()) text("No survey backups found.");
        List<BackupCatalog.Survey> list=new ArrayList<>(catalog.surveys.values());
        Collections.sort(list,(a,b) -> a.name.compareToIgnoreCase(b.name));
        for (BackupCatalog.Survey item : list) {
          List<String> places=new ArrayList<>();
          for (String loc : item.folders.keySet()) places.add(BackupPlan.label(loc));
          row(item.name,TextUtils.join(" + ",places)+" · "+android.text.format.Formatter.formatFileSize(this,item.bytes)
              +" · "+item.project.substring(0,8),() -> {
            selected=item;
            survey=item.name;
            locations();
          });
        }
        for (String problem : catalog.problems) text(problem).setTextColor(YELLOW);
        row("Scan again","",this::browse);
      };
    });
  }

  private void locations() {
    screen("Versions & restore",this::home);
    Set<String> places=selected==null?jobs.locations():selected.folders.keySet();
    for (String loc : places) row(BackupPlan.label(loc),time(selected==null?
        jobs.state.getString("latest/"+loc,null):selected.newest.get(loc)),() -> versions(loc));
    text("Each location has its own files and check results. You may see the same survey on both drives.");
  }
  private final class History {
    final FileBackupTarget target;
    final BackupEngine engine;
    final BackupHistory ledger;
    final RestoreEngine restore;
    final String loc,folder,project;
    BackupTrace trace() { return new BackupTrace(jobs==null?catalog.work:jobs.work,project); }
    void checked(BackupManifest m,boolean ok,long start) {
      trace().event(ok?"check_passed":"check_failed",start,"target="+loc+" version="+m.generation+" manual=true");
      if (jobs!=null) jobs.recordCheck(loc,m.generation,ok);
      else {
        String key=catalog.data.backupRegistry().localProjectKey(project);
        SharedPreferences state=getSharedPreferences("backup-"+key,MODE_PRIVATE);
        if (folder.equals(state.getString("folder/"+loc,null))) BackupJobs.recordCheck(state,loc,m.generation,ok);
      }
    }

    History(String loc) throws IOException {
      this.loc=loc;
      if (selected!=null) {
        project=selected.project;
        target=new FileBackupTarget(catalog.roots.get(loc));
        engine=catalog.engine;
        ledger=new BackupHistory(engine,catalog.work,project,target);
        restore=catalog.data.restoreEngine();
        folder=selected.folders.get(loc);
        return;
      }
      engine=jobs.engine;
      project=jobs.owner();
      target=jobs.destinations.get(loc);
      ledger=new BackupHistory(jobs.engine,jobs.work,project,target);
      restore=jobs.data.restoreEngine();
      ledger.retryProtection();
      folder=ledger.folder();
    }
  }
  private void reviewLoss(String loc) {
    task("Checking survey changes",this::home,() -> {
      History h=new History(loc);
      BackupHistory.Loss change=h.ledger.pendingLoss();
      return () -> {
        if (change==null) { jobs.state.edit().remove("loss/"+loc).apply(); home(); return; }
        screen("Check survey changes",this::home);
        section("Earlier version · "+time(change.before.generation));
        text(summary(change.before));
        section("Later version · "+time(change.after.generation));
        text(summary(change.after));
        text("Sketch found a drop in shots or traverse legs, or a missing sketch that held drawing work. This check compares the saved contents. It doesn’t judge whether loops close.");
        row("Review versions",BackupPlan.label(loc),() -> versions(loc));
        button("I expected these changes",() -> task("Saving review",this::home,() -> {
          h.ledger.acknowledge(change);
          jobs.state.edit().remove("loss/"+loc).commit();
          return this::home;
        }));
        text("The earlier version stays pinned even after you acknowledge these changes.");
      };
    });
  }

  private static String checked(BackupHistory.Status status) {
    if (status==null) return "Check required";
    if (status.failure!=null) return "Check failed";
    switch (status.level) {
      case VERIFIED: return "All included files checked";
      case WRITTEN: return "New files checked";
      default: return "Incomplete";
    }
  }
  private void versions(String loc) {
    task("Reading versions",this::locations,() -> {
      History h=new History(loc);
      List<BackupEngine.Listing> entries=h.folder==null?Collections.emptyList():h.engine.list(h.target,h.folder);
      Map<String,BackupHistory.Status> statuses=new HashMap<>();
      String ledgerIssue;
      try {
        statuses.putAll(h.ledger.statuses(entries));
        ledgerIssue=null;
      } catch (IOException e) { ledgerIssue="Can’t read pin records. Check a version to recover a copy."; }
      final String warning=ledgerIssue;
      Map<String,String> uses=new HashMap<>();
      for (BackupEngine.Listing entry : entries) if (entry.manifest!=null && h.project.equals(entry.manifest.projectId)) {
        StringBuilder used=new StringBuilder();
        for (RestoreEngine.Use use : h.restore.history(h.target,h.folder,entry.manifest)) {
          used.append(use.inPlace?"\nRestored over ":"\nRestored as ").append(use.name)
              .append(" on ").append(DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(new Date(use.timeMillis)));
        }
        uses.put(entry.id,used.toString());
      }
      return () -> {
        screen("Versions on "+BackupPlan.label(loc),this::locations);
        if (warning!=null) text(warning).setTextColor(YELLOW);
        if (entries.isEmpty()) text("No versions saved here yet.");
        for (BackupEngine.Listing entry : entries) {
          BackupManifest m=entry.manifest;
          if (m==null || !h.project.equals(m.projectId)) {
            row(time(entry.id),"Can’t read this version. "+(entry.problem==null?"Different survey":entry.problem),null);
            continue;
          }
          BackupHistory.Status status=statuses.get(entry.id);
          String used=uses.get(entry.id);
          row(time(entry.id)+(status!=null && !status.pins.isEmpty()?" · Pinned":""),
              summary(m)+"\n"+(m.full()?"Full survey":"Partial survey")+" · "+
              (entry.problem==null?checked(status):entry.problem)+used,() -> detail(h,m,status,used));
        }
      };
    });
  }
  private void detail(History h,BackupManifest m,BackupHistory.Status status,String used) {
    Runnable parent=() -> versions(h.loc);
    screen("Backup details",parent);
    section(time(m.generation)+" · "+BackupPlan.label(h.loc));
    text(summary(m)+used);
    text((m.full()?"Full backup":("Partial backup"+(!m.photos?" · Photos off":"")+(!m.audio?" · Audio off":"")))+
        "\n"+m.assetCount()+" media files included · "+m.omittedCount()+" left out\n"+m.generation);
    section(checked(status));
    text(CHECK);
    if (status!=null && status.failure!=null) text(status.failure).setTextColor(YELLOW);
    row("Check files now","Read back the database and every included file",() -> task("Checking files",parent,() -> {
      long start=BackupTrace.now();
      try {
        if (status==null) h.engine.verify(h.target,h.folder,m.generation);
        else h.ledger.verify(m);
        h.checked(m,true,start);
      } catch (IOException failure) {
        h.checked(m,false,start);
        throw failure;
      }
      return () -> { toast("All included files passed."); versions(h.loc); };
    }));
    if (status!=null) {
      if (status.pins.isEmpty()) row("Pin this version","Check and protect it",() -> task("Checking and pinning",parent,() -> {
        h.ledger.pin(m,BackupHistory.Pin.MANUAL);
        return parent;
      }));
      else row("Unpin this version",status.pins.contains(BackupHistory.Pin.BEFORE_RESTORE)?"Protected before restore":
          status.pins.contains(BackupHistory.Pin.LOSS)?"Protected after unexpected changes":"Protected from automatic deletion",() -> {
        screen("Unpin version",parent);
        text("Remove all pins from "+time(m.generation)+"? This won’t delete the files.");
        button("Remove pins",() -> task("Removing pins",parent,() -> { h.ledger.unpin(m,true); return parent; }));
      });
    }
    section("Restore");
    text("Sketch checks the files again. If only optional photos or recordings are damaged, you can recover the rest in a new survey.");
    button("Review restore options",() -> task("Checking restore options",parent,() -> {
      RestoreEngine.Review review=h.restore.inspect(h.target,h.folder,m.generation);
      if (!h.project.equals(review.manifest.projectId)) throw new IOException("This is a different survey.");
      String suggested=h.restore.suggestName(review);
      return () -> restoreOptions(h,review,suggested);
    }));
  }
  private void restoreOptions(History h,RestoreEngine.Review review,String name) {
    Runnable parent=() -> versions(h.loc);
    screen("Restore options",parent);
    section(time(review.manifest.generation));
    text(summary(review.manifest));
    if (review.needsAgreement()) {
      section("Restore to a new survey only");
      text("This version can’t replace the current survey. "+review.excludedMedia.size()+" media files were excluded and "+
          review.damagedMedia.size()+" failed their check. Sketch will leave these out of the new copy.");
      if (!review.damagedMedia.isEmpty()) text(TextUtils.join("\n",review.damagedMedia));
    }
    EditText field=field("New survey name",name,InputType.TYPE_CLASS_TEXT);
    text("Your current survey will stay as it is. Open the new copy from the survey list.");
    button(review.needsAgreement()?"Create copy without those files":"Restore as a new survey",() -> {
      String copy=field.getText().toString().trim();
      if (copy.isEmpty()) { field.setError("Enter a survey name"); return; }
      task("Restoring copy",parent,() -> {
        long start=BackupTrace.now();
        RestoreEngine.Copy restored=h.restore.restoreCopy(review,copy,review.needsAgreement());
        h.trace().event("restore_copy",start,"target="+h.loc+" version="+review.manifest.generation+
            " omitted_or_damaged="+review.needsAgreement());
        return () -> {
          screen("Restore complete",this::home);
          section("Created "+copy);
          text("You can now open "+copy+" from the survey list. Your original survey is unchanged.");
          conflicts(restored.symbolConflicts);
          button("Done",this::home);
        };
      });
    });
    if (review.needsAgreement()) return;
    section("Restore this survey");
    if (catalog!=null || !getIntent().getBooleanExtra("fromShots",false)) {
      text("To restore over an existing survey, open Backups from that survey’s shot list.");
      return;
    }
    text("First Sketch will make, check and pin a full tablet backup of the current survey. You’ll confirm the restore on the next page.");
    row("Protect current survey and continue","No survey changes yet",() -> task("Protecting current survey",parent,() -> {
      ensureIdle();
      RestoreEngine.Prepared result=h.restore.prepare(jobs.sid,review);
      prepared=result;
      return () -> confirm(h,result);
    }));
  }

  private void ensureIdle() throws IOException {
    if (TDInstance.sid!=jobs.sid || ((TopoDroidApp)getApplication()).isDownloading())
      throw new IOException("Stop the instrument connection and return to the shot list first.");
  }
  private void conflicts(List<String> names) {
    if (!names.isEmpty()) text("The tablet’s existing symbols were kept for "+TextUtils.join(", ",names)).setTextColor(YELLOW);
  }
  private void confirm(History h,RestoreEngine.Prepared result) {
    Runnable cancel=() -> { release(); versions(h.loc); };
    screen("Confirm restore",cancel);
    section("Pinned on this tablet");
    text(time(result.beforeRestore.manifest.generation)+"\n"+summary(result.beforeRestore.manifest));
    section("Version to restore");
    text(time(result.selected.manifest.generation)+"\n"+summary(result.selected.manifest));
    text("Continuing will replace the current contents of "+survey+". You can undo this by restoring the pinned version above.");
    button("Restore this survey",() -> task("Restoring survey",cancel,() -> {
      ensureIdle();
      long start=BackupTrace.now();
      List<String> kept=result.confirm();
      h.trace().event("restore_protected",start,"target="+h.loc+" version="+result.selected.manifest.generation+
          " pinned="+result.beforeRestore.manifest.generation);
      jobs.retired=true;
      // A restored replica may have a lower revision. It needs fresh coverage on every drive.
      SharedPreferences.Editor edit=jobs.state.edit().remove("pending").remove("openProcess");
      for (String key : jobs.state.getAll().keySet())
        if (key.startsWith("version/") || key.startsWith("checked/") || key.startsWith("due/") ||
            key.startsWith("todo/") || key.startsWith("pngSince/") || key.startsWith("exportError/") ||
            key.startsWith("error/") || key.startsWith("checkError/")) edit.remove(key);
      edit.commit();
      return () -> {
        prepared=null;
        String message="Restored "+survey+". Reopen it from the survey list.";
        if (!kept.isEmpty()) message+=" Kept local symbols for "+TextUtils.join(", ",kept);
        toast(message);
        TopoDroidApp.mShotWindow=null;
        ((TopoDroidApp)getApplication()).setSurveyFromName(null,SurveyInfo.DATAMODE_NORMAL,true,true);
        startActivity(new Intent(this,MainWindow.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
      };
    }));
    row("Cancel","Keep the current survey and its pinned backup",cancel);
  }
}
