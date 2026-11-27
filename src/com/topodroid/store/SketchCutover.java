package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Switch an existing project only after every plot has been imported and verified. */
public final class SketchCutover {
  private SketchCutover() { }

  public interface Recovery { void settle() throws IOException; }
  public interface Progress { void imported(String plot, int completed, int total) throws IOException; }

  public static boolean usesRows(SQLiteDatabase db) {
    try (Cursor c = db.rawQuery("SELECT value FROM meta WHERE key='sketch_authority'", null)) {
      if (!c.moveToFirst()) return false;
      String value = c.getString(0);
      if ("rows".equals(value)) return true;
      if ("files".equals(value)) return false;
      throw new StoreException("Unknown sketch authority: " + value);
    }
  }

  private static Map<Long,String> plots(SQLiteDatabase db) throws IOException {
    Map<Long,String> plots = new LinkedHashMap<>();
    try (Cursor c = db.rawQuery("SELECT id,name FROM plot_live ORDER BY id", null)) {
      while (c.moveToNext()) {
        if (c.isNull(0) || c.isNull(1) || plots.put(c.getLong(0), c.getString(1)) != null)
          throw new IOException("Cannot identify a unique plot for sketch import");
      }
    }
    return plots;
  }

  public static String originalSurveyName(SQLiteDatabase db, String current) throws IOException {
    try (Cursor c = db.rawQuery("SELECT value FROM meta WHERE key='legacy_source'",null)) {
      if (!c.moveToFirst()) return current;
      try { return new org.json.JSONObject(c.getString(0)).getString("name"); }
      catch (org.json.JSONException e) { throw new IOException("Cannot identify the original survey for "+current,e); }
    }
  }

  /** A folder may have been renamed, with or without renaming its pending files. */
  public static File pendingFile(File dir,String original,String current,String suffix) throws IOException {
    File root = dir.getCanonicalFile();
    File oldFile = new File(root,original+suffix), currentFile = new File(root,current+suffix);
    if (!root.equals(oldFile.getCanonicalFile().getParentFile()) || !root.equals(currentFile.getCanonicalFile().getParentFile()))
      throw new IOException("Invalid legacy filename for "+current+suffix);
    if (oldFile.equals(currentFile) || !currentFile.exists()) return oldFile;
    if (oldFile.exists()) {
      try {
        android.system.StructStat old = android.system.Os.stat(oldFile.getPath());
        android.system.StructStat currentStat = android.system.Os.stat(currentFile.getPath());
        if (old.st_ino != 0 && old.st_dev == currentStat.st_dev && old.st_ino == currentStat.st_ino) return oldFile;
      } catch (android.system.ErrnoException e) { throw new IOException("Cannot inspect legacy files",e); }
      throw new IOException("Two possible source files: "+oldFile.getName()+" and "+currentFile.getName()+". Resolve the duplicate before converting.");
    }
    return currentFile;
  }

  /** Check sizes only, once per survey open. File contents are never consumed after the switch. */
  public static String changedFileWarning(ProjectStore store, File directory) {
    String file = store.read(db -> {
      try (Cursor c = db.rawQuery("SELECT i.source,i.source_size,p.name FROM sketch_import i"
          + " JOIN plot_live p ON p.id=i.plot_id WHERE EXISTS (SELECT 1 FROM meta WHERE key='sketch_cutover_from_files')"
          + " AND NOT EXISTS (SELECT 1 FROM meta WHERE key='sketch_file_warning')", null)) {
        while (c.moveToNext()) {
          String name = c.isNull(1) ? directory.getParentFile().getName()+"-"+c.getString(2)+".tdr" : c.getString(0);
          if (!new File(name).getName().equals(name)) continue;
          File frozen = new File(directory,name);
          if (c.isNull(1) ? frozen.exists() : !frozen.isFile() || frozen.length()!=c.getLong(1)) return name;
        }
      }
      return null;
    });
    if (file == null) return null;
    return store.write(tx -> {
      android.content.ContentValues values = new android.content.ContentValues();
      values.put("key","sketch_file_warning"); values.put("value","shown");
      long id = tx.db().insertWithOnConflict("meta", null, values, SQLiteDatabase.CONFLICT_IGNORE);
      return id == -1 ? null : file;
    });
  }

  public static void run(ProjectStore store, File directory, String survey, Recovery recovery, Progress progress)
      throws IOException {
    synchronized (store) {
      if (usesRows(store.db())) return;
      recovery.settle();
      Map<Long,String> plots = plots(store.db());
      File root = directory.getCanonicalFile();
      String original = originalSurveyName(store.db(),survey);
      // Find an unreadable or malformed plot before committing any new imports.
      for (String plot : plots.values()) {
        try {
          byte[] bytes = SketchImport.readFile(pendingFile(root,original,survey,"-"+plot+".tdr"));
          if (bytes != null) TdrCodec.split(bytes);
        } catch (IOException e) { throw new IOException("Cannot read sketch " + plot + ": " + e.getMessage(), e); }
      }
      int completed = 0;
      for (Map.Entry<Long,String> plot : plots.entrySet()) {
        SketchImport.importPlot(store, plot.getKey(), pendingFile(root,original,survey,"-"+plot.getValue()+".tdr"));
        completed++;
        if (progress != null) progress.imported(plot.getValue(), completed, plots.size());
      }
      // Recheck earlier sources too. A changed file must block the final authority switch.
      for (Map.Entry<Long,String> plot : plots.entrySet())
        SketchImport.importPlot(store, plot.getKey(), pendingFile(root,original,survey,"-"+plot.getValue()+".tdr"));
      store.write(tx -> {
        if (!plots.equals(plots(tx.db()))) throw new IOException("Plot list changed during sketch import");
        tx.db().execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES ('sketch_cutover_from_files',1)");
        tx.db().delete("local_state","key='sketch_commit'",null);
        tx.db().execSQL("INSERT OR REPLACE INTO meta(key,value) VALUES ('sketch_authority','rows')");
        return null;
      });
    }
  }
}
