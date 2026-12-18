package com.topodroid.TDX;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import com.topodroid.store.OrderKey;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.TdrCodec;
import com.topodroid.store.Tx;
import com.topodroid.util.TDVersion;
import com.topodroid.store.StoreException;
import com.topodroid.util.TDLog;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Keep the bytes and intended owner until the project transaction commits, including across a restart. */
final class PendingCapture {
  private PendingCapture() { }

  private static File directory() { return TDInstance.context.getDir("captures",Context.MODE_PRIVATE); }

  static synchronized File scratch(String ext) {
    try (ProjectRegistry.Connection p=TopoDroidApp.mData.db(TDInstance.sid)) {
      if (p.store==null) throw StoreException.unavailable();
      return new File(directory(),CaptureOwner.replica(p.database)+"_"+UUID.randomUUID()+"."+ext);
    } catch (IOException e) { throw new StoreException(e.getMessage()); }
  }

  private static SharedPreferences journal(DataHelper data,long sid) {
    String localKey = data == null ? null : data.localProjectKey(sid);
    if (localKey == null) throw new StoreException("Cannot identify the survey for this capture");
    return TDInstance.context.getSharedPreferences("captures-"+localKey,Context.MODE_PRIVATE);
  }

  static synchronized boolean hasPending(DataHelper data, long sid) {
    return hasPending(journal(data,sid));
  }

  static synchronized boolean hasPending(String localKey) {
    return hasPending(TDInstance.context.getSharedPreferences("captures-"+localKey,Context.MODE_PRIVATE));
  }

  private static boolean hasPending(SharedPreferences prefs) {
    // The sequence counter survives the last completed job. Only strings are capture records.
    for (Object value : prefs.getAll().values()) if (value instanceof String) return true;
    return false;
  }

  private static File stage(File source,String extension) throws IOException {
    if (!source.isFile() || source.length()==0) throw new IOException("Capture is missing or empty");
    if (directory().equals(source.getParentFile())) return source;
    File file = new File(directory(),UUID.randomUUID()+"."+extension);
    try (FileInputStream in = new FileInputStream(source); FileOutputStream out = new FileOutputStream(file)) {
      byte[] buf = new byte[65536];
      int n;
      while ((n=in.read(buf))!=-1) out.write(buf,0,n);
      out.getFD().sync();
    } catch (IOException e) {
      if (file.exists() && !file.delete()) TDLog.e("Could not remove incomplete capture copy");
      throw e;
    }
    return file;
  }

  static synchronized long save(long sid,String kind,long id,long item,int role,int format,String title,String date,
                                String comment,int camera,String code,File source,DrawingPath point) {
    DataHelper data = TopoDroidApp.mData;
    try {
      SharedPreferences prefs = journal(data,sid);
      File file = stage(source,kind.equals("audio") ? "wav" : format==PhotoInfo.FORMAT_PNG ? "png" : "jpg");
      String key = file.getName();
      JSONObject job;
      String existing = prefs.getString(key,null);
      if (existing == null) {
        job = new JSONObject().put("file",key).put("kind",kind).put("id",id).put("owner",item).put("role",role)
            .put("format",format).put("title",title).put("date",date).put("comment",comment)
            .put("camera",camera).put("code",code);
        if (point != null) {
          job.put("point",android.util.Base64.encodeToString(DrawingIO.encodeItem(point,-1),android.util.Base64.NO_WRAP));
          job.put("scrap",point.mScrap).put("codec",TDVersion.compatCode());
        }
        String group = kind + "/" + (kind.equals("section") ? item : id);
        if (role == MediaInfo.TYPE_STATION && title != null && format == PhotoInfo.FORMAT_JPEG) group = "station/"+title;
        long order = prefs.getLong("sequence",0)+1;
        job.put("group",group).put("order",order).put("assetUuid",UUID.randomUUID().toString());
        // Preserve even an unidentifiable capture for manual recovery. Never add
        // evidence later by looking up a potentially reused number on reopen.
        Exception unresolved = null;
        try (ProjectRegistry.Connection p=data.db(sid)) {
          if (p.store==null) throw StoreException.unavailable();
          CaptureOwner.bind(p.database,job);
        } catch (Exception e) { unresolved=e; }
        if (!prefs.edit().putLong("sequence",order).putString(key,job.toString()).commit())
          throw new IOException("Could not record the pending capture for "+file);
        if (unresolved!=null) throw unresolved;
      } else job = new JSONObject(existing);
      // A second retake must never pass an earlier failed retake and then be overwritten on reopen.
      for (JSONObject earlier : jobs(prefs)) {
        if (earlier.getLong("order") >= job.getLong("order")) break;
        if (sameSlot(earlier,job)) install(data,sid,prefs,earlier,false);
      }
      return install(data,sid,prefs,job,false);
    } catch (Exception e) {
      throw new StoreException("Could not save capture. "+e.getMessage()
          +". Reopen this survey to retry pending captures.");
    }
  }

  private static boolean sameSlot(JSONObject a,JSONObject b) throws JSONException {
    if (a.getString("group").startsWith("station/") && b.getString("group").startsWith("station/")
        && a.has("ownerUuid") && b.has("ownerUuid")) return a.getString("ownerUuid").equals(b.getString("ownerUuid"));
    return a.getString("group").equals(b.getString("group"));
  }

  private static List<JSONObject> jobs(SharedPreferences prefs) throws JSONException {
    List<JSONObject> result = new ArrayList<>();
    for (Map.Entry<String,?> entry : prefs.getAll().entrySet())
      if (entry.getValue() instanceof String) result.add(new JSONObject((String)entry.getValue()));
    Collections.sort(result,(a,b) -> Long.compare(a.optLong("order"),b.optLong("order")));
    return result;
  }

  private static long install(DataHelper data,long sid,SharedPreferences prefs,JSONObject job,boolean reopening) throws Exception {
    String key = job.getString("file");
    File file = new File(directory(),key);
    String receipt = "capture_committed:"+key;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      if (p.store == null) throw StoreException.unavailable();
      if (p.database.inTransaction()) throw new StoreException("Capture requires its own commit");
      long asset = p.store.write(tx -> {
        try (Cursor c = tx.db().rawQuery("SELECT value FROM meta WHERE key=?",new String[]{receipt})) {
          if (c.moveToFirst()) {
            CaptureOwner.resolve(tx.db(),job,true);
            if (reopening) restorePoint(tx,job);
            return c.getLong(0);
          }
        }
        CaptureOwner.resolve(tx.db(),job,false);
        if (!file.isFile() || file.length()==0) throw new IOException("Missing capture bytes");
        try (java.io.RandomAccessFile capture = new java.io.RandomAccessFile(file,"rw")) { capture.getFD().sync(); }
        long result = SurveyAssets.installCapture(data,p.store,tx,sid,job,file);
        if (reopening) restorePoint(tx,job);
        tx.db().execSQL("INSERT INTO meta(key,value) VALUES(?,?)",new Object[]{receipt,result});
        return result;
      });
      if ((!file.exists() || file.delete()) && prefs.edit().remove(key).commit()) {
        // If the process dies during cleanup, a surviving journal entry sees the committed receipt.
        try { p.database.delete("meta","key=?",new String[]{receipt}); }
        catch (RuntimeException e) { TDLog.e("Could not retire committed capture receipt: "+e.getMessage()); }
      }
      return asset;
    }
  }

  private static void restorePoint(Tx tx,JSONObject job) throws Exception {
    if (!job.has("point")) return;
    byte[] bytes = android.util.Base64.decode(job.getString("point"),android.util.Base64.DEFAULT);
    TdrCodec.Item item = new TdrCodec.Item(job.getInt("codec"),job.getInt("scrap"),bytes);
    if ((item.kind!='Y' && item.kind!='Z') || item.mediaId()!=job.getLong("id")) throw new IOException("Invalid capture marker");
    long plot = job.getLong("owner");
    String link = item.kind=='Y' ? "link_photo_id" : "link_audio_id";
    try (Cursor c = tx.db().rawQuery("SELECT 1 FROM sketch_item WHERE plot_id=? AND "+link+"=?",
        new String[]{Long.toString(plot),Long.toString(job.getLong("id"))})) {
      if (c.moveToFirst()) return;
    }
    String order = OrderKey.first();
    try (Cursor c = tx.db().rawQuery("SELECT ord FROM sketch_item_live WHERE plot_id=? AND scrap=? ORDER BY ord DESC LIMIT 1",
        new String[]{Long.toString(plot),Integer.toString(item.scrap)})) {
      if (c.moveToFirst()) order = OrderKey.after(c.getString(0));
    }
    ProjectDrawings.insertItem(tx,plot,order,item,null);
  }

  /** Survey selection already attempted recovery. A permanent owner conflict must be dismissible. */
  static void showPending(android.app.Activity activity,DataHelper data,long sid) {
    try {
      SharedPreferences prefs = journal(data,sid);
      List<JSONObject> pending = jobs(prefs);
      if (pending.isEmpty()) return;
      JSONObject job = pending.get(0);
      String description = job.getString("kind")+" for "+(job.getInt("role")==MediaInfo.TYPE_STATION
          ? "station "+job.optString("title") : "item "+job.getLong("owner"));
      String text = "Pending captures in this survey: "+pending.size()+". The oldest is a "+description
          +". Reopen the survey to retry saving it.";
      TopoDroidAlertDialog.makeAlert(activity,activity.getResources(),text,"Keep for retry","Discard…",null,(dialog,button) ->
          TopoDroidAlertDialog.makeAlert(activity,activity.getResources(),
              "Permanently discard the captured "+description+"?","Keep","Discard",null,(d,b) -> {
                String key = job.optString("file");
                synchronized (PendingCapture.class) {
                  if (!prefs.contains(key) || !prefs.edit().remove(key).commit()) return;
                  File file = new File(directory(),key);
                  if (file.exists() && !file.delete()) TDLog.e("Could not remove discarded capture");
                }
                showPending(activity,data,sid);
              }));
    } catch (JSONException | StoreException e) { TDToast.makeBad("Cannot read pending captures: "+e.getMessage()); }
  }

  static synchronized int retry(DataHelper data,long sid) {
    SharedPreferences prefs = journal(data,sid);
    int pending = 0;
    List<JSONObject> blocked = new ArrayList<>();
    try {
      for (JSONObject job : jobs(prefs)) {
        boolean waiting = false;
        for (JSONObject prior : blocked) if (sameSlot(prior,job)) { waiting = true; break; }
        if (waiting) { ++pending; continue; }
        try { install(data,sid,prefs,job,true); }
        catch (Exception e) {
          TDLog.e("Pending capture: "+e.getMessage());
          blocked.add(job);
          ++pending;
        }
      }
    } catch (JSONException e) { TDLog.e("Unreadable capture journal: "+e.getMessage()); ++pending; }
    return pending;
  }
}
