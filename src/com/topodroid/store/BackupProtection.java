package com.topodroid.store;

import android.system.ErrnoException;
import android.system.Os;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.*;
import static com.topodroid.store.BackupManifest.require;

/** Mutable protection state, outside the replaceable survey and its catalog. One
 * work-folder index coordinates holds even while another destination is unplugged.
 * A destination also carries its own checksummed copy. Access under BackupEngine.HISTORY. */
final class BackupProtection {
  private static final int LIMIT = 16*1024*1024;
  private final File index;
  private final String project;
  private final FileBackupTarget target;
  private final JSONObject root,locations,local;

  private static String digest(byte[] bytes) throws IOException {
    return BackupManifest.Entry.measure("protection",new ByteArrayInputStream(bytes),null,bytes.length).digest;
  }

  private static String digest(String text) throws IOException {
    return digest(text.getBytes(StandardCharsets.UTF_8));
  }

  private static String read(File file) throws IOException {
    require(file.equals(file.getCanonicalFile()),"unexpected protection link");
    if (!file.exists()) return null;
    long length=file.length();
    require(length>65 && length<=LIMIT,"protection size");
    byte[] bytes=new byte[(int)length];
    try (DataInputStream in=new DataInputStream(new FileInputStream(file))) {
      in.readFully(bytes);
      require(in.read()==-1,"protection length");
    }
    String body=new String(bytes,65,bytes.length-65,StandardCharsets.UTF_8);
    require(bytes[64]=='\n' && digest(body).equals(new String(bytes,0,64,StandardCharsets.US_ASCII)),
        "protection checksum");
    return body;
  }

  /** Sync and atomically replace only our state file. Read back before reporting success. */
  private static void write(File file,String value) throws IOException {
    byte[] bytes=(digest(value)+"\n"+value).getBytes(StandardCharsets.UTF_8);
    require(bytes.length<=LIMIT && file.equals(file.getCanonicalFile()),"protection file");
    File dir=file.getParentFile();
    if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create protection directory");
    File tmp=File.createTempFile(".protect-",".tmp",dir);
    try {
      try (FileOutputStream out=new FileOutputStream(tmp)) {
        out.write(bytes);
        out.getFD().sync();
      }
      try { Os.rename(tmp.getPath(),file.getPath()); }
      catch (ErrnoException e) { throw new IOException("Cannot publish protection state",e); }
      require(value.equals(read(file)),"protection read-back");
    } finally {
      if (tmp.exists() && !tmp.delete()) com.topodroid.util.TDLog.e("Cannot remove protection staging file "+tmp);
    }
  }

  BackupProtection(File work,String project,FileBackupTarget target) throws IOException,JSONException {
    this.project=project;
    this.target=target;
    require(BackupManifest.UUID.matcher(project).matches() && work.isDirectory(),"protection owner");
    index=new File(work.getCanonicalFile(),".backup-protection/"+project+".json");
    String text=read(index);
    root=text==null ? new JSONObject().put("format",1).put("project",project).put("locations",new JSONObject())
        : new JSONObject(text);
    require(root.getInt("format")==1 && project.equals(root.getString("project")),"protection index");
    locations=root.getJSONObject("locations");
    String key=target.location();
    if (!locations.has(key)) locations.put(key,new JSONObject().put("busy",false).put("hold",false));
    local=locations.getJSONObject(key);
  }

  boolean held() throws JSONException {
    for (Iterator<String> it=locations.keys();it.hasNext();) {
      JSONObject item=locations.getJSONObject(it.next());
      if (item.getBoolean("busy") || item.getBoolean("hold") || item.has("previous")) return true;
    }
    return false;
  }

  private File sidecar(String folder) throws IOException {
    require(folder.matches("[^/]+ \\["+project.substring(0,8)+"\\]"),"protection folder");
    return target.protection(folder);
  }

  JSONObject load() throws JSONException,IOException {
    require(!local.has("previous"),"pending protection update");
    if (!local.has("state")) return null;
    String body=local.getString("state");
    JSONObject state=new JSONObject(body);
    require(state.getInt("format")==1 && project.equals(state.getString("project"))
        && target.location().equals(state.getString("location")),"protection identity");
    require(body.equals(read(sidecar(state.getString("folder")))),"protection records disagree");
    return state;
  }

  void begin() throws IOException,JSONException {
    require(!local.has("previous"),"pending protection update");
    local.put("busy",true);
    write(index,root.toString());
  }

  void commit(JSONObject state,boolean hold) throws IOException,JSONException {
    String old=local.has("state") ? local.getString("state") : null;
    String folder=state.getString("folder");
    require(Objects.equals(old,read(sidecar(folder))),"protection changed or missing");
    local.put("previous",old==null ? "" : digest(old)).put("state",state.toString()).put("hold",hold);
    write(index,root.toString());
    retry();
  }

  /** Finish the exact recorded write after interruption. Never overwrite a third state. */
  void retry() throws IOException,JSONException {
    if (!local.has("previous")) return;
    String body=local.getString("state");
    File file=sidecar(new JSONObject(body).getString("folder"));
    String existing=read(file);
    if (!body.equals(existing)) {
      require(local.getString("previous").equals(existing==null ? "" : digest(existing)),
          "protection changed during retry");
      write(file,body);
    }
    local.remove("previous");
    local.put("busy",false);
    write(index,root.toString());
  }
}
