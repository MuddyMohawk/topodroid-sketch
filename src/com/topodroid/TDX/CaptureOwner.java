package com.topodroid.TDX;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import org.json.JSONException;
import org.json.JSONObject;

/** The local IDs used by camera and recorder callbacks are valid only in the original
 * database. Bind once, then resolve stable identities inside each attempted commit. */
final class CaptureOwner {
  private CaptureOwner() { }

  static String replica(SQLiteDatabase db) throws IOException {
    try (Cursor c=db.rawQuery("SELECT lower(hex(uuid)) FROM replica WHERE idx="
        +"(SELECT value FROM meta WHERE key='self_replica')",null)) {
      if (!c.moveToFirst()) throw new IOException("Cannot identify capture replica");
      return c.getString(0);
    }
  }

  private static String table(int role) throws IOException {
    switch (role) {
      case MediaInfo.TYPE_SHOT: return "shot_live";
      case MediaInfo.TYPE_PLOT:
      case MediaInfo.TYPE_XSECTION: return "plot_live";
      case MediaInfo.TYPE_STATION: return "station_live";
      default: throw new IOException("Unknown capture owner type");
    }
  }

  static void bind(SQLiteDatabase db,JSONObject job) throws IOException,JSONException {
    String replica=replica(db);
    String file=job.getString("file");
    // The camera may have been launched before the replacement, with its result delivered later.
    if (file.contains("_") && !file.startsWith(replica+"_"))
      throw new IOException("Capture belongs to a different survey replica");
    int role=job.getInt("role");
    boolean station=role==MediaInfo.TYPE_STATION;
    String column=station ? "label" : "id";
    String value=job.getString(station ? "title" : "owner");
    try (Cursor c=db.rawQuery("SELECT id,lower(hex(uuid)) FROM "+table(role)+" WHERE "+column+"=?",new String[]{value})) {
      if (!c.moveToFirst()) throw new IOException("Missing capture owner");
      if (station) job.put("station",c.getLong(0));
      job.put("ownerUuid",c.getString(1)).put("ownerRole",role).put("replica",replica);
      if (c.moveToNext()) throw new IOException("Ambiguous capture owner");
    }
    job.put("expectedMedia",media(db,job));
  }

  static void resolve(SQLiteDatabase db,JSONObject job,boolean committed) throws IOException,JSONException {
    int role=job.getInt("role");
    if (role!=job.getInt("ownerRole") || !replica(db).equals(job.getString("replica")))
      throw new IOException("Capture owner or replica changed");
    boolean station=role==MediaInfo.TYPE_STATION;
    try (Cursor c=db.rawQuery("SELECT id"+(station ? ",label" : "")+" FROM "+table(role)
        +" WHERE lower(hex(uuid))=?",new String[]{job.getString("ownerUuid")})) {
      if (!c.moveToFirst()) throw new IOException("Capture owner no longer exists");
      job.put(station ? "station" : "owner",c.getLong(0));
      if (station) job.put("title",c.getString(1));
      if (c.moveToNext()) throw new IOException("Ambiguous capture owner");
    }
    // Station details and annotations still use the label for the final write.
    if (station) {
      try (Cursor c=db.rawQuery("SELECT id FROM station_live WHERE label=?",new String[]{job.getString("title")})) {
        if (!c.moveToFirst() || c.getLong(0)!=job.getLong("station") || c.moveToNext())
          throw new IOException("Ambiguous capture station");
      }
    }
    if (!committed && !job.getString("expectedMedia").equals(media(db,job)))
      throw new IOException("Capture would replace different media");
  }

  /** An empty expectation is significant. A new recording must never turn into a retake. */
  private static String media(SQLiteDatabase db,JSONObject job) throws JSONException,IOException {
    String kind=job.getString("kind");
    int role=job.getInt("role");
    String query;
    String[] args;
    if ("audio".equals(kind)) {
      query="SELECT id,lower(hex(uuid)) FROM audio_live WHERE id=?";
      args=new String[]{job.getString("id")};
    } else if ("section".equals(kind)) {
      query="SELECT f.id,lower(hex(f.uuid)) FROM photo_live f JOIN plot_live p ON p.id=f.plot_id"
          +" WHERE p.id=? AND f.reftype=? AND f.format=? AND f.asset_id IS p.section_jpg_asset_id";
      args=new String[]{job.getString("owner"),job.getString("role"),job.getString("format")};
    } else if (role==MediaInfo.TYPE_STATION && job.getInt("format")==PhotoInfo.FORMAT_JPEG) {
      query="SELECT f.id,lower(hex(f.uuid)) FROM stations_live s JOIN photo_live f ON f.id=s.photoId"
          +" WHERE s.station_id=? AND f.reftype=?";
      args=new String[]{job.getString("station"),job.getString("role")};
    } else return "";
    job.put("retakeId",-1);
    try (Cursor c=db.rawQuery(query,args)) {
      if (!c.moveToFirst()) return "";
      job.put("retakeId",c.getLong(0));
      String uuid=c.getString(1);
      if (c.moveToNext()) throw new IOException("Ambiguous capture retake");
      return uuid;
    }
  }
}
