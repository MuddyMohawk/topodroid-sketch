package com.topodroid.TDX;

import android.app.*;
import android.os.*;
import android.view.*;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.topodroid.store.StoreFailureHandler;
import static com.topodroid.TDX.BackupPlan.*;

/** Only a foreground survey contributes active time. Switching editor windows isn't a close. */
public final class BackupLifecycle implements Application.ActivityLifecycleCallbacks {
  public static volatile boolean instrumented;
  private static BackupJobs session;
  // The survey list is still in the foreground. A leave-only rule must survive
  // this transition, including when several surveys are closed in one visit.
  static final class Departures {
    private final java.util.Map<String,BackupJobs> closed=new java.util.LinkedHashMap<>();
    void close(BackupJobs jobs) {
      if (jobs==null || jobs.retired) return;
      closed.put(jobs.key,jobs);
      jobs.request(CLOSE,0);
    }
    void reopen(BackupJobs jobs) { closed.remove(jobs.key); }
    void background(BackupJobs active) {
      if (active!=null) closed.put(active.key,active);
      for (BackupJobs jobs : closed.values()) jobs.request(LEAVE,0);
      closed.clear();
    }
  }
  private final Departures departures=new Departures();
  private final SurveyBattery battery=new SurveyBattery();
  private final Handler ui=new Handler(Looper.getMainLooper());
  private int started;
  private Activity foreground;
  private long since;
  private boolean background;

  static boolean enabled() { return BuildConfig.DEBUG && !instrumented; }
  static BackupJobs session() { return session; }

  private void account(String event) {
    long now=SystemClock.elapsedRealtime();
    if (session!=null) session.request(event,since==0?0:Math.max(0,now-since));
    if (since!=0) since=now;
  }
  private final Runnable clock=new Runnable() {
    @Override public void run() {
      if (foreground==null || session==null) return;
      account(BackupJobs.TICK);
      battery.tick(SystemClock.elapsedRealtime());
      warning();
      ui.postDelayed(this,15000);
    }
  };

  private void warning() {
    if (!(foreground instanceof DrawingWindow || foreground instanceof ShotWindow) || session==null) return;
    TextView title=foreground.findViewById(android.R.id.title);
    if (title==null) title=foreground.findViewById(R.id.title_text);
    if (title==null || !(title.getParent() instanceof LinearLayout)) return;
    // A confirmed write failure already has its own persistent ProjectWriteWarning.
    String warning=StoreFailureHandler.hasUnsavedChanges()?null:session.warning();
    TextView badge=foreground.findViewById(R.id.backup_warning_tag);
    if (warning==null) {
      if (badge!=null) badge.setVisibility(View.GONE);
      return;
    }
    if (badge==null) {
      Activity owner=foreground;
      LinearLayout row=(LinearLayout)title.getParent();
      badge=new TextView(owner);
      badge.setId(R.id.backup_warning_tag);
      badge.setSingleLine(true);
      badge.setTextColor(0xffffeb3b);
      badge.setTextSize(14);
      badge.setMaxWidth((int)(owner.getResources().getDisplayMetrics().widthPixels*0.4f));
      badge.setEllipsize(android.text.TextUtils.TruncateAt.END);
      badge.setGravity(Gravity.CENTER_VERTICAL);
      int pad=(int)(6*owner.getResources().getDisplayMetrics().density);
      badge.setPadding(pad,0,pad,0);
      badge.setCompoundDrawablesWithIntrinsicBounds(R.drawable.backup_attention,0,0,0);
      badge.setCompoundDrawablePadding(pad);
      badge.setOnClickListener(v -> BackupActivity.open(owner));
      row.addView(badge,row.indexOfChild(title)+1,new LinearLayout.LayoutParams(-2,-1));
    }
    badge.setText(warning);
    badge.setVisibility(View.VISIBLE);
  }

  @Override public void onActivityResumed(Activity a) {
    if (!enabled()) return;
    if (a instanceof BackupActivity && a.getIntent().getBooleanExtra("catalog",false)) return;
    if (a instanceof MainWindow) {
      departures.close(session);
      session=null;
      since=0;
      return;
    }
    if (!(a instanceof ShotWindow || a instanceof DrawingWindow || a instanceof SurveyWindow || a instanceof BackupActivity)) return;
    if (TDInstance.sid<=0 || TopoDroidApp.mData==null || TDInstance.survey==null) return;
    try {
      if (session==null || session.sid!=TDInstance.sid || !session.current()) {
        departures.close(session);
        session=new BackupJobs(a,TopoDroidApp.mData,TDInstance.sid);
        departures.reopen(session);
        session.request(BackupJobs.OPEN,0);
      } else if (background) session.request(BackupJobs.OPEN,0);
      background=false;
      foreground=a;
      since=SystemClock.elapsedRealtime();
      battery.start(session.context,session.trace,a instanceof DrawingWindow?"sketch":
          a instanceof ShotWindow?"shots":a instanceof BackupActivity?"backups":"survey",since);
      warning();
      ui.removeCallbacks(clock);
      ui.postDelayed(clock,15000);
    } catch (RuntimeException e) {
      com.topodroid.util.TDLog.e("Cannot start backup scheduling: "+e);
    }
  }

  @Override public void onActivityPaused(Activity a) {
    if (a!=foreground) return;
    battery.stop();
    account(BackupJobs.TICK);
    foreground=null;
    since=0;
    ui.removeCallbacks(clock);
  }
  @Override public void onActivityStarted(Activity a) { started++; }
  @Override public void onActivityStopped(Activity a) {
    if (--started==0 && !a.isChangingConfigurations()) {
      background=true;
      departures.background(session);
    }
  }
  @Override public void onActivityCreated(Activity a,Bundle state) {}
  @Override public void onActivityDestroyed(Activity a) {}
  @Override public void onActivitySaveInstanceState(Activity a,Bundle out) {}
}
