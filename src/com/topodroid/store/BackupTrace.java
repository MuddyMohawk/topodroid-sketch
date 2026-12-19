package com.topodroid.store;

import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Field QA only. No survey measurements, names, paths, notes or exception messages.
 * Bound both the pending queue and the on-disk log. Diagnostics can never fail a save. */
public final class BackupTrace {
  public static final String FILE="Sketch-backup-QA.tsv";
  private static final String HEADER="utc_ms\tuptime_ms\tproject_uuid\tevent\telapsed_ms\tdetail";
  private static final int LIMIT=2*1024*1024;
  private static final AtomicInteger dropped=new AtomicInteger();
  private static final ThreadPoolExecutor LOG=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
      new ArrayBlockingQueue<>(1024),r->new Thread(r,"backup-diagnostics"),(r,e)->dropped.incrementAndGet());
  private final File work;
  private final String project;

  public BackupTrace(File work,String project) { this.work=work; this.project=project; }
  public static long now() { return SystemClock.elapsedRealtime(); }

  public void event(String name,long start,String detail) {
    long time=now(),utc=System.currentTimeMillis();
    LOG.execute(()->append(utc,time,name,start==0?0:time-start,detail));
  }

  public interface Sample { String read(); }

  /** Query Android services off the UI and backup threads. Keep the observation
   * time separate from the time the lifecycle callback requested a sample. */
  public void sample(String name,Sample sample) {
    long requested=now();
    LOG.execute(()->{
      long time=now(),utc=System.currentTimeMillis();
      try { append(utc,time,name,0,sample.read()+" lag_ms="+(time-requested)); }
      catch (RuntimeException e) { dropped.incrementAndGet(); }
    });
  }

  private void append(long utc,long time,String name,long elapsed,String detail) {
    String line=utc+"\t"+time+"\t"+project+"\t"+name+"\t"+elapsed+"\t"+detail;
    try {
      if (!work.isDirectory()) return;
      File file=new File(work.getCanonicalFile(),FILE);
      if (!file.equals(file.getCanonicalFile())) return;
      if (file.exists()) {
        if (!owned(file)) return;
        if (file.length()>=LIMIT) {
          File prior=new File(file.getParentFile(),FILE+".previous");
          if (prior.exists() && (!owned(prior) || !prior.delete())) return;
          if (!file.renameTo(prior)) return;
        }
      }
      boolean header=!file.exists();
      int lost=dropped.getAndSet(0);
      try (FileOutputStream out=new FileOutputStream(file,true)) {
        out.write(((header?HEADER+"\n":"")+line+(lost==0?"":" dropped="+lost)+"\n").getBytes(StandardCharsets.UTF_8));
      }
    } catch (IOException | RuntimeException e) { dropped.incrementAndGet(); }
  }
  private static boolean owned(File file) throws IOException {
    if (!file.isFile() || !file.equals(file.getCanonicalFile())) return false;
    try (RandomAccessFile in=new RandomAccessFile(file,"r")) {
      byte[] header=new byte[HEADER.length()+1];
      in.readFully(header);
      return (HEADER+"\n").equals(new String(header,StandardCharsets.US_ASCII));
    }
  }
  public static void awaitWrites() throws Exception { LOG.submit(()->{}).get(5,TimeUnit.SECONDS); }
}
