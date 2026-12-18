package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.store.*;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;

/** Sketch-specific interpretation of a frozen database. No drawing window or live survey lookup. */
class SurveyBackup implements BackupEngine.Source, RestoreEngine.Symbols, RestoreEngine.Local {
  private final DataHelper data;
  private final long sid;

  SurveyBackup(DataHelper data, long sid) {
    this.data = data;
    this.sid = sid;
  }

  @Override public boolean pendingCapture() { return PendingCapture.hasPending(data,sid); }

  @Override public Object captureLock() { return PendingCapture.class; }

  @Override public boolean pending(String localKey) { return PendingCapture.hasPending(localKey); }

  @Override public boolean resolve(long id) {
    return PendingCapture.retry(data,id)==0 && !PendingCapture.hasPending(data,id);
  }

  @Override public FileBackupTarget tablet() throws IOException {
    return new FileBackupTarget(com.topodroid.util.TDFile.getExternalDir("TopoDroid Sketch Backups"));
  }

  // Android can evict ordinary cache files while the backup is publishing.
  // Keep only rebuildable intermediate databases here, outside Android backup.
  private static File scratch;
  static synchronized File staging(android.content.Context context) {
    if (scratch!=null && scratch.isDirectory()) return scratch;
    File parent=context.getNoBackupFilesDir();
    if (parent==null) throw new IllegalStateException("Private storage is unavailable");
    File dir=new File(parent,"survey-backup-staging");
    if (!dir.isDirectory() && !dir.mkdir()) throw new IllegalStateException("Cannot create backup staging folder");
    // First use in this process, before any writer is handed the directory.
    File[] files=dir.listFiles();
    if (files!=null) for (File file : files) {
      if (file.isFile() && file.getName().matches("(backup|verify|field)-[0-9]+\\.sqlite(-journal|-shm|-wal)?")
          && !file.delete()) com.topodroid.util.TDLog.e("Could not clear interrupted backup staging file");
    }
    scratch=dir;
    return dir;
  }

  @Override public BackupEngine engine(long id) {
    return new BackupEngine(staging(TDInstance.context),new SurveyBackup(data,id),com.topodroid.util.TDVersion.VERSION);
  }

  @Override public File definition(String kind, String symbol) throws IOException {
    File file = destination(kind,symbol);
    return file.isFile() ? file : null;
  }

  @Override public File destination(String kind,String symbol) throws IOException {
    String name = Symbol.deprefix_u(symbol);
    if (name.isEmpty() || name.equals(".") || name.equals("..") ||
        name.contains("/") || name.contains("\\") || name.indexOf('\0') >= 0)
      throw new IOException("Invalid symbol name: " + symbol);
    File file;
    switch (kind) {
      case "point": file = TDPath.getPointFile(name); break;
      case "line": file = TDPath.getLineFile(name); break;
      case "area": file = TDPath.getAreaFile(name); break;
      default: throw new IOException("Invalid symbol type " + kind);
    }
    if (!file.getCanonicalFile().getParentFile().equals(file.getParentFile().getCanonicalFile()))
      throw new IOException("Symbol outside library: "+symbol);
    return file;
  }

  @Override public void validate(String kind,String symbol,File staged) throws IOException {
    String name = Symbol.deprefix_u(symbol);
    String locale = "name-"+com.topodroid.util.TDLocale.getLocaleCode();
    Symbol parsed;
    switch (kind) {
      case "line": parsed = new SymbolLine(staged.getPath(),name,locale,"UTF-8"); break;
      case "area": parsed = new SymbolArea(staged.getPath(),name,locale,"UTF-8"); break;
      case "point": parsed = new SymbolPoint(staged.getPath(),name,locale,"UTF-8"); break;
      default: throw new IOException("Invalid symbol type "+kind);
    }
    if (parsed.getName()==null || parsed.getThName()==null || !name.equals(Symbol.deprefix_u(parsed.getThName())))
      throw new IOException("Invalid symbol definition: "+symbol);
    if (parsed instanceof SymbolLine && RequiredLineSymbols.isRequired(name)) {
      String error = RequiredLineSymbols.semanticError((SymbolLine)parsed);
      if (error!=null) throw new IOException(error);
    }
  }

  @Override public BackupSummary summarize(SQLiteDatabase db) throws IOException {
    if (!SurveyAssets.ready(db)) throw new IOException("Survey media conversion is pending");
    int mode;
    try (Cursor c = db.rawQuery("SELECT datamode FROM survey_live WHERE id=1",null)) {
      if (!c.moveToFirst()) throw new IOException("Missing survey");
      mode = c.getInt(0);
    }
    List<DBlock> shots = DataHelper.readSurveyShots(db,1,mode);
    int legs = 0;
    for (SurveyShotPairing.Leg leg : SurveyShotPairing.resolve(shots).values()) {
      DBlock head = leg.forward.head;
      if (!head.isSurface() && !head.isDuplicate()) ++legs;
    }
    LinkedHashSet<String> recent = new LinkedHashSet<>();
    for (int i=shots.size()-1; i>=0 && recent.size()<3; --i) {
      DBlock shot = shots.get(i);
      if (shot.mTo!=null && !shot.mTo.isEmpty()) recent.add(shot.mTo);
      if (recent.size()<3 && shot.mFrom!=null && !shot.mFrom.isEmpty()) recent.add(shot.mFrom);
    }
    List<String> stations = new ArrayList<>(recent);
    Collections.reverse(stations);

    Map<Long,String> ids = new HashMap<>();
    Set<Long> drawn = new HashSet<>();
    List<PlotInfo> plots = new ArrayList<>();
    try (Cursor c = db.rawQuery("SELECT id,name,type,lower(hex(uuid)) FROM plot_live WHERE status=0 ORDER BY ord,uuid",null)) {
      while (c.moveToNext()) {
        PlotInfo plot = new PlotInfo();
        plot.id = c.getLong(0);
        plot.name = c.getString(1);
        plot.type = c.getInt(2);
        ids.put(plot.id,c.getString(3));
        plots.add(plot);
      }
    }
    try (Cursor c = db.rawQuery("SELECT DISTINCT plot_id FROM sketch_item_live",null)) {
      while (c.moveToNext()) drawn.add(c.getLong(0));
    }
    Set<String> sketches = new LinkedHashSet<>(), populated = new LinkedHashSet<>();
    for (SketchSummary sketch : SketchSummary.pair(plots,Collections.emptySet())) {
      String id = ids.get(sketch.id());
      sketches.add(id);
      if (drawn.contains(sketch.id()) || (sketch.profile!=null && drawn.contains(sketch.profile.id)))
        populated.add(id);
    }
    try (Cursor c = db.rawQuery("SELECT count(*) FROM photo_live WHERE status=0",null)) {
      c.moveToFirst();
      return new BackupSummary(shots.size(),legs,c.getInt(0),stations,sketches,populated);
    }
  }
}
