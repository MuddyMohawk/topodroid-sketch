package com.topodroid.store;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** One writer thread per open project, with a separate first-edit deadline per open plot. */
public final class SketchSaveQueue {
  public interface Save { void captureAndCommit() throws IOException; }
  private final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1,
      r -> new Thread(r, "Sketch store"));
  private final Map<Long,Session> sessions = new HashMap<>();
  private static final long DELAY_MS = 500;
  volatile BackupTrace trace;

  SketchSaveQueue() { worker.setRemoveOnCancelPolicy(true); }

  synchronized boolean hasSessions() { return !sessions.isEmpty(); }

  public final class Session {
    private final Save save;
    private long generation, committed;
    private ScheduledFuture<?> timer;
    private boolean retired;
    private long scheduled;
    private long firstEdit;
    private Session(Save save) { this.save = save; }

    public synchronized void changed() {
      if (retired) throw new StoreException("Drawing session is closed");
      if (trace!=null && firstEdit==0) firstEdit=BackupTrace.now();
      generation++;
      schedule();
    }

    private void schedule() {
      if (timer == null && !retired) {
        long token = ++scheduled;
        timer = worker.schedule(() -> saveOne(token), DELAY_MS, TimeUnit.MILLISECONDS);
      }
    }

    private void saveOne(long token) {
      boolean timed = token != 0;
      long observed;
      long edit;
      synchronized (this) {
        if (timed && token != scheduled) return;
        if (timed) timer = null;
        if (committed == generation || retired) return;
        observed = generation;
        edit=firstEdit;
        firstEdit=0;
      }
      BackupTrace log=trace;
      long started=log==null?0:BackupTrace.now();
      boolean success=false;
      try {
        save.captureAndCommit();
        synchronized (this) { committed = observed; }
        success=true;
      } catch (StoreException e) {
        // The gateway or differ already reported the failed write.
        if (!timed) throw e;
      } catch (Exception e) {
        StoreException failure = StoreException.wrap(e);
        StoreFailureHandler.report(failure);
        if (!timed) throw failure;
      } finally {
        synchronized (this) {
          if (!success && edit!=0) firstEdit=edit;
          if (committed != generation) schedule();
        }
        if (log!=null) log.event(edit==0?"sketch_flush":"sketch_save",edit==0?started:edit,
            (success?"saved":"failed")+" capture_and_commit_ms="+(BackupTrace.now()-started));
      }
    }

    /** Reconcile even an unreported edit at a durability boundary. The diff skips unchanged rows. */
    public void flush() {
      Future<?> job;
      synchronized (this) {
        if (retired) return;
        // An explicit capture is a new request, including when the preceding capture is still running.
        generation++;
        if (timer != null) { ++scheduled; timer.cancel(false); timer = null; }
        job = worker.submit(() -> saveOne(0));
      }
      try { job.get(); }
      catch (InterruptedException e) { Thread.currentThread().interrupt(); throw StoreException.wrap(e); }
      catch (ExecutionException e) { throw StoreException.wrap(e.getCause()); }
    }

    public void close() {
      synchronized (SketchSaveQueue.this) {
        flush();
        retire();
        sessions.values().remove(this);
      }
    }

    private synchronized void retire() {
      retired = true;
      if (timer != null) { ++scheduled; timer.cancel(false); timer = null; }
    }
  }

  public synchronized Session open(long plot, Save save) {
    Session old = sessions.get(plot);
    if (old != null) { old.flush(); old.retire(); }
    Session next = new Session(save);
    sessions.put(plot, next);
    return next;
  }

  public void flush() {
    ArrayList<Session> copy;
    synchronized (this) { copy = new ArrayList<>(sessions.values()); }
    for (Session session : copy) session.flush();
  }

  synchronized void close() {
    flush();
    for (Session session : sessions.values()) session.retire();
    sessions.clear();
    worker.shutdown();
  }
}
