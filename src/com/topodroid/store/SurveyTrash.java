package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;

/**
 * The directory move is the commit point. There is no second copy to reconcile
 * or delete. On restart registry discovery reconciles the catalog in either
 * direction. All project files, including any SQLite sidecars, travel together.
 */
public final class SurveyTrash {
  private SurveyTrash() {}
  public static final class Entry {
    public final String name,project;
    public final long time;
    private final File folder;
    private Entry(File folder,String project,long time) {
      this.folder=folder;
      this.name=folder.getName();
      this.project=project;
      this.time=time;
    }
  }

  private static File base(ProjectRegistry projects) throws IOException {
    File root=new File(projects.root.getCanonicalFile(),".trash");
    if (!root.getCanonicalFile().equals(root) || new File(root,ProjectStore.FILE_NAME).exists())
      throw new IOException("Trash folder is unavailable");
    return root;
  }

  private static String identity(File dir) throws IOException {
    File file=new File(dir,ProjectStore.FILE_NAME);
    if (!file.isFile() || !file.equals(file.getCanonicalFile())) throw new IOException("Missing survey database");
    try (SQLiteDatabase db=ProjectStore.openReader(file);
         Cursor row=db.rawQuery("SELECT lower(hex(value)) FROM meta WHERE key='project_uuid'",null)) {
      if (row.moveToFirst() && row.getString(0).matches("[0-9a-f]{32}")) return row.getString(0);
      throw new IOException("Missing survey identity");
    }
  }

  public static List<Entry> list(ProjectRegistry projects) throws IOException {
    synchronized (projects) {
      List<Entry> result=new ArrayList<>();
      File base=base(projects);
      if (!base.exists()) return result;
      File[] slots=base.listFiles();
      if (slots==null) throw new IOException("Cannot read Trash");
      for (File slot : slots) {
        if (!slot.getName().matches("[0-9a-f]{32}-[0-9]{1,18}-[0-9a-f-]{36}") ||
            !slot.equals(slot.getCanonicalFile())) continue;
        File[] children=slot.listFiles(File::isDirectory);
        if (children==null || children.length!=1) continue;
        File folder=children[0];
        if (!folder.equals(folder.getCanonicalFile())) continue;
        String[] parts=slot.getName().split("-",3);
        result.add(new Entry(folder,parts[0],Long.parseLong(parts[1])));
      }
      Collections.sort(result,(a,b)->Long.compare(b.time,a.time));
      return result;
    }
  }

  public static Entry move(ProjectRegistry projects,long sid,String name,String key) throws IOException {
    RestoreEngine.Local local=projects.local;
    if (local==null) throw new IOException("Cannot check pending captures");
    synchronized (local.captureLock()) {
      synchronized (projects) {
        if (!name.equals(projects.folder(sid)) || !key.equals(projects.localProjectKey(sid)))
          throw new IOException("The selected survey changed. Open it again.");
        if (local.pending(key)) throw new IOException("Finish saving photos and audio before moving this survey.");
        if (StoreFailureHandler.hasUnsavedChanges()) throw new IOException("Resolve the save failure before moving this survey.");
        projects.closeForRestore(sid);
        File original=ProjectRegistry.file(projects.root.getCanonicalFile(),name).getParentFile();
        if (!original.getCanonicalFile().equals(original)) throw new IOException("Unexpected survey folder");
        String project=identity(original);
        if (!key.equals(projects.localProjectKey(project))) throw new IOException("Survey identity changed");
        long now=System.currentTimeMillis();
        File slot=new File(base(projects),project+"-"+now+"-"+UUID.randomUUID());
        if (!slot.mkdirs()) throw new IOException("Cannot create Trash folder");
        File folder=new File(slot,name);
        if (folder.exists() || !original.renameTo(folder)) {
          slot.delete(); // Empty slot only. Never delete a survey.
          throw new IOException("Couldn’t move the survey to Trash");
        }
        if (!folder.isDirectory() || original.exists()) throw new IOException("Reopen the work folder to check Trash");
        projects.catalog().delete("project","sid=? AND folder=?",new String[]{Long.toString(sid),name});
        return new Entry(folder,project,now);
      }
    }
  }

  public static long restore(ProjectRegistry projects,Entry entry) throws IOException {
    synchronized (projects) {
      File source=entry.folder,slot=source.getParentFile();
      if (!slot.getParentFile().equals(base(projects)) || !source.equals(source.getCanonicalFile())
          || !entry.project.equals(identity(source))) throw new IOException("Trash entry changed. Review it again.");
      if (!projects.freeCopyName(entry.name))
        throw new IOException("A survey or folder already has this name. Rename it before returning this survey.");
      try (Cursor c=projects.catalog().rawQuery("SELECT 1 FROM project WHERE lower(hex(uuid))=?",
          new String[]{entry.project})) {
        if (c.moveToFirst()) throw new IOException("This survey is already in the survey list");
      }
      File destination=ProjectRegistry.file(projects.root,entry.name).getParentFile();
      if (destination.exists() || !source.renameTo(destination)) throw new IOException("Couldn’t return this survey");
      slot.delete(); // Only if empty. Discovery also ignores empty slots after an interruption.
      try { return projects.register(entry.name); }
      catch (RuntimeException e) { throw new IOException("Survey returned. Reopen this work folder to refresh the list.",e); }
    }
  }
}
