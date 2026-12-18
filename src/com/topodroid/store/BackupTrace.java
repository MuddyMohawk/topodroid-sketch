package com.topodroid.store;

import android.os.SystemClock;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Field QA only. No measurements, survey names, paths, notes or exception messages.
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
    String line=utc+"\t"+time+"\t"+project+"\t"+name+"\t"+(start==0?0:time-start)+"\t"+detail;
    LOG.execute(()->{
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
    });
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
