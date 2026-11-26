package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.StationSchema;
import com.topodroid.store.StoreException;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Extra station owners which the v60 station-photo backlink cannot carry. */
final class StationMediaArchive {
  static final String ENTRY="station_media.json";
  private static final String[] TABLES={"photo","audio","sensor"};
  private StationMediaArchive() { }

  static String export(DataHelper data,long sid) throws JSONException {
    JSONObject map=new JSONObject();
    try (ProjectRegistry.Connection p=data.db(sid)) {
      for (String table : TABLES) {
        String covered=table.equals("photo") ? " AND NOT EXISTS(SELECT 1 FROM stations_live d WHERE d.photoId=m.id AND m.id>0 AND d.station_id=s.id)" : "";
        try (Cursor c=p.database.rawQuery("SELECT m.id,s.label FROM "+table+"_live m JOIN station_live s ON s.id=m.station_id"
            +" WHERE m.reftype=4"+covered+" ORDER BY m.id",null)) {
          JSONArray items=new JSONArray();
          while (c.moveToNext()) items.put(new JSONArray().put(c.getLong(0)).put(c.getString(1)));
          if (items.length()>0) map.put(table,items);
        }
      }
    }
    return map.length()==0 ? null : map.put("version",1).toString();
  }

  static void restore(ProjectStore project,String text) throws IOException {
    if (text==null) return;
    try {
      JSONObject map=new JSONObject(text);
      if (map.getInt("version")!=1) throw new IOException("Unknown station media map version");
      project.write(tx -> {
        for (String table : TABLES) {
          if (!map.has(table)) continue;
          JSONArray entries=map.getJSONArray(table);
          Set<Long> seen=new HashSet<>();
          for (int i=0;i<entries.length();i++) {
            JSONArray entry=entries.getJSONArray(i);
            if (entry.length()!=2 || !(entry.get(0) instanceof Integer || entry.get(0) instanceof Long)
                || !(entry.get(1) instanceof String)) throw new IOException("Invalid "+table+" station mapping");
            long id=entry.getLong(0);
            String label=entry.getString(1);
            if (id<0 || label.isEmpty() || !seen.add(id)) throw new IOException("Invalid "+table+" station mapping");
            try (Cursor c=tx.db().rawQuery("SELECT station_id FROM "+table+"_live WHERE id=? AND reftype=4",new String[]{Long.toString(id)})) {
              if (!c.moveToFirst()) throw new IOException("Missing station "+table+" "+id);
              long owner=StationSchema.stationId(tx,label);
              if (!c.isNull(0) && c.getLong(0)!=owner) throw new IOException("Conflicting station for "+table+" "+id);
              if (c.isNull(0)) {
                ContentValues link=new ContentValues();
                link.put("station_id",owner);
                tx.update(table,id,link);
              }
            }
          }
        }
        return null;
      });
    } catch (JSONException | StoreException e) { throw new IOException("Invalid station media map",e); }
  }
}
