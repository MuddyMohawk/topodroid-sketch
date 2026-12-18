package com.topodroid.TDX;

import android.content.*;
import android.os.Environment;
import com.topodroid.store.*;
import org.json.*;
import java.io.*;
import java.util.*;

/** Per-survey plan. Editors own a detached draft until Save. No survey writes. */
final class BackupPlan {
  static final String TABLET="tablet", INTERVAL="interval", CLOSE="close", LEAVE="leave", MANUAL="manual";
  static final String[] FORMATS={"csv","raw","dat","notes","png"};
  static final String[] LABELS={"Survey CSV","Raw CSV","Compass DAT","Survey notes","Sketch PNGs"};
  static final String DIRECTORY="TopoDroid Sketch Backups";
  final List<Trigger> triggers=new ArrayList<>();

  static final class Trigger {
    final JSONObject json;
    final String id,kind;
    Trigger(JSONObject obj) throws JSONException {
      json=obj;
      id=obj.getString("id");
      kind=obj.getString("kind");
    }
    Trigger(String kind) {
      this(kind,kind.equals(INTERVAL)?UUID.randomUUID().toString():kind);
    }
    Trigger(String kind,String id) {
      this.kind=kind;
      this.id=id;
      json=new JSONObject();
      set("kind",kind);
      set("id",id);
    }
    void set(String key,Object value) {
      try { json.put(key,value); } catch (JSONException e) { throw new IllegalArgumentException(e); }
    }
    boolean on(String key) {
      switch (key) {
        case "pin": case "check": case "swap": case "splays": case "prefix": return json.optBoolean(key,false);
        default: return json.optBoolean(key,true);
      }
    }
    boolean full() { return on("photos") && on("audio"); }
    int minutes() { return json.optInt("minutes",10); }
    String card() { return json.optString("card",""); }
    List<String> destinations() {
      List<String> result=new ArrayList<>();
      if (on(TABLET)) result.add(TABLET);
      if (!card().isEmpty()) result.add(card());
      return result;
    }
    BackupRetention.Rule rule() {
      return new BackupRetention.Rule(id,json.optInt("newest",10),json.optInt("days",30),on("pin"));
    }
    String when() {
      switch(kind) {
        case INTERVAL: return minutes()==1?"Every minute of active use":"Every "+minutes()+" minutes of active use";
        case CLOSE: return "When you close the survey";
        case LEAVE: return "When you leave Sketch";
        default: return "Back up now";
      }
    }
    String scope() {
      if (full()) return "Full survey";
      if (on("photos")) return "Survey without audio";
      if (on("audio")) return "Survey without photos";
      return "Survey without photos or audio";
    }
    String where() {
      if (card().isEmpty()) return "tablet";
      return (on(TABLET)?"tablet and ":"")+label(card());
    }
    String formats() {
      List<String> active=new ArrayList<>();
      for (int i=0;i<FORMATS.length;i++) if (on(FORMATS[i])) active.add(LABELS[i]);
      return active.isEmpty()?"README only":android.text.TextUtils.join(", ",active);
    }
    String option(String format) {
      if (format.equals("dat")) return on("datSplays")+" "+on("swap")+" "+on("prefix")+" "+json.optString("datName","{survey}");
      if (format.equals("png")) return json.optDouble("scale",1)+" "+on("transparent")+" "+on("legs")+" "+on("splays")+" "+
          on("stations")+" "+on("grid")+" "+on("north")+" "+on("bar")+" "+json.optString("pngName","{sketch}-{view}");
      return "";
    }
  }

  BackupPlan() {
    for (String kind : new String[]{INTERVAL,CLOSE,LEAVE,MANUAL}) triggers.add(new Trigger(kind,kind));
  }
  BackupPlan(String text) throws JSONException {
    JSONArray a=new JSONArray(text);
    for (int i=0;i<a.length();i++) triggers.add(new Trigger(a.getJSONObject(i)));
  }
  String encode() {
    JSONArray a=new JSONArray();
    for (Trigger t : triggers) a.put(t.json);
    return a.toString();
  }
  Trigger find(String id) {
    for (Trigger t : triggers) if (t.id.equals(id)) return t;
    return null;
  }
  String summary() {
    Map<String,List<String>> groups=new LinkedHashMap<>();
    boolean removable=false,full=false;
    for (Trigger t : triggers) if (t.on("enabled") && !MANUAL.equals(t.kind)) {
      removable|=!t.card().isEmpty();
      full|=t.full();
      String key=(t.on("pin")?"pins a backup of the ":"backs up the ")+
          t.scope().toLowerCase(Locale.US)+" to the "+t.where()+". "+
          ("README only".equals(t.formats())?"Only the README is updated.":"Human readable files include "+t.formats()+".");
      if (!groups.containsKey(key)) groups.put(key,new ArrayList<>());
      groups.get(key).add(LEAVE.equals(t.kind)?"when you leave the app":t.when().toLowerCase(Locale.US));
    }
    StringBuilder result=new StringBuilder();
    for (Map.Entry<String,List<String>> group : groups.entrySet()) {
      String when=android.text.TextUtils.join(", ",group.getValue());
      int comma=when.lastIndexOf(", ");
      if (comma>=0) when=when.substring(0,comma)+" and "+when.substring(comma+2);
      result.append(Character.toUpperCase(when.charAt(0))).append(when.substring(1)).append(", Sketch ").append(group.getKey()).append("\n\n");
    }
    if (groups.isEmpty()) result.append("Automatic backups are off.\n\n");
    else {
      if (!full) result.append("No automatic backup includes all media. ");
      if (!removable) result.append("All automatic copies are on this tablet. ");
    }
    return result.append("This QA build keeps every version. It won’t delete backups automatically.").toString();
  }

  static String label(String location) { return TABLET.equals(location)?"Tablet":"SD / USB "+location; }

  // Only bind a removable target discovered on this tablet. Never recreate a missing
  // mount point, redirect to another drive, or put field backups under Android/data.
  static Map<String,File> cards(Context context) {
    Map<String,File> result=new LinkedHashMap<>();
    for (File f : context.getExternalFilesDirs(null)) {
      if (f==null) continue;
      try {
        if (!Environment.isExternalStorageRemovable(f) ||
            !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState(f))) continue;
      } catch (IllegalArgumentException gone) { continue; }
      File root=f;
      while (root!=null && !"Android".equals(root.getName())) root=root.getParentFile();
      if (root==null || (root=root.getParentFile())==null || !root.isDirectory()) continue;
      if (!root.getName().matches("[a-zA-Z0-9-]+")) continue;
      result.put(root.getName(),new File(root,Environment.DIRECTORY_DOCUMENTS+"/"+DIRECTORY));
    }
    return result;
  }

  static FileBackupTarget destination(Context context,String location) throws IOException {
    File dir=TABLET.equals(location)?new File(Environment.getExternalStoragePublicDirectory(
        Environment.DIRECTORY_DOCUMENTS),DIRECTORY):cards(context).get(location);
    if (dir==null) throw new IOException("Reconnect "+label(location)+" and try again.");
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot open "+dir);
    return new FileBackupTarget(dir);
  }
}
