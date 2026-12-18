package com.topodroid.TDX;

import android.content.Context;
import android.os.Environment;
import com.topodroid.store.*;
import java.io.*;
import java.util.*;

/** Discover backups without opening, selecting or even requiring a surviving live survey. */
final class BackupCatalog {
  static final class Survey {
    final String project;
    final String name;
    final Map<String,String> folders=new LinkedHashMap<>();
    final Map<String,String> newest=new HashMap<>();
    long bytes;
    Survey(BackupManifest manifest) { name=manifest.name; project=manifest.projectId; }
  }

  final DataHelper data;
  final File work;
  final BackupEngine engine;
  final Map<String,File> roots=new LinkedHashMap<>();
  final Map<String,Survey> surveys=new LinkedHashMap<>();
  final List<String> problems=new ArrayList<>();

  BackupCatalog(DataHelper data) {
    this.data=data;
    work=ProjectRegistry.workFolder();
    engine=new SurveyBackup(data,-1).engine(-1);
  }
  boolean current() { return data==TopoDroidApp.mData && work.equals(ProjectRegistry.workFolder()); }

  static BackupCatalog discover(Context context,DataHelper data) throws IOException {
    BackupCatalog catalog=new BackupCatalog(data);
    catalog.scan(BackupPlan.TABLET,new File(Environment.getExternalStoragePublicDirectory(
        Environment.DIRECTORY_DOCUMENTS),BackupPlan.DIRECTORY));
    for (Map.Entry<String,File> drive : BackupPlan.cards(context).entrySet()) catalog.scan(drive.getKey(),drive.getValue());
    return catalog;
  }

  void scan(String location,File root) throws IOException {
    if (!root.isDirectory()) return;
    FileBackupTarget target=new FileBackupTarget(root);
    roots.put(location,root);
    String[] directories;
    try { directories=target.list(""); }
    catch (IOException e) { problems.add(BackupJobs.message(e)); return; }
    for (String folder : directories) {
      if (!folder.matches(".+ \\[[0-9a-f]{8}\\]")) continue;
      try {
        BackupManifest newest=null;
        for (BackupEngine.Listing listing : engine.list(target,folder)) {
          if (listing.manifest==null) continue;
          if (newest==null) newest=listing.manifest;
          if (!listing.manifest.projectId.equals(newest.projectId)) throw new IOException("Mixed survey identities");
        }
        if (newest==null) throw new IOException("No readable versions");
        Survey survey=surveys.get(newest.projectId);
        if (survey==null) { survey=new Survey(newest); surveys.put(survey.project,survey); }
        if (survey.folders.containsKey(location)) throw new IOException("Duplicate survey folder");
        survey.folders.put(location,folder);
        survey.newest.put(location,newest.generation);
        survey.bytes+=bytes(new File(root,folder),0);
      } catch (IOException e) { problems.add(BackupPlan.label(location)+" · "+folder+"\n"+BackupJobs.message(e)); }
    }
  }
  private static long bytes(File file,int depth) throws IOException {
    if (depth>5 || !file.equals(file.getCanonicalFile())) return 0;
    if (file.isFile()) return file.length();
    long total=0;
    File[] children=file.listFiles();
    if (children!=null) for (File child : children) total+=bytes(child,depth+1);
    return total;
  }
}
