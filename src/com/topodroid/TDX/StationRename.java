package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.store.StoreException;
import com.topodroid.store.TdrCodec;
import com.topodroid.store.Tx;
import com.topodroid.types.PlotType;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;

/** Apply the final mapping at once. Every linked shot keeps its endpoint and stamp. */
final class StationRename {
  private StationRename() { }

  static void apply(Tx tx,String survey,List<StationMap> edits,String prefix) throws IOException,JSONException {
    Map<String,Long> owners = new HashMap<>();
    Set<String> ambiguous = new HashSet<>();
    try (Cursor rows = tx.db().rawQuery("SELECT id,label FROM station_live",null)) {
      while (rows.moveToNext()) {
        String label = rows.getString(1);
        if (owners.put(label,rows.getLong(0))!=null) ambiguous.add(label);
      }
    }
    Map<String,String> names = new LinkedHashMap<>();
    if (prefix!=null) {
      if (prefix.isEmpty()) return;
      for (String label : owners.keySet()) names.put(label,prefix+label);
    } else {
      for (StationMap edit : edits) {
        if (edit.mFrom.equals(edit.mTo)) continue;
        if (!owners.containsKey(edit.mFrom)) throw new StoreException("Station no longer exists: "+edit.mFrom);
        if (edit.mTo==null || edit.mTo.isEmpty()) throw new StoreException("Enter a name for station "+edit.mFrom);
        if (names.put(edit.mFrom,edit.mTo)!=null) throw new StoreException("Repeated station rename: "+edit.mFrom);
      }
    }
    if (names.isEmpty()) return;
    Set<String> destinations = new HashSet<>();
    for (Map.Entry<String,String> edit : names.entrySet()) {
      if (ambiguous.contains(edit.getKey())) throw new StoreException("Multiple stations have the name "+edit.getKey());
      String dest = edit.getValue();
      if (!destinations.add(dest) || (owners.containsKey(dest) && !names.containsKey(dest)))
        throw new StoreException("Station name already in use: "+dest);
    }
    for (Map.Entry<String,String> edit : names.entrySet()) {
      ContentValues label = new ContentValues();
      label.put("label",edit.getValue());
      tx.update("station",owners.get(edit.getKey()),label);
    }
    renamePlotReferences(tx,survey,names);
    try (Cursor rows = tx.db().rawQuery("SELECT id,codec,data FROM sketch_item_live WHERE kind=85",null)) {
      while (rows.moveToNext()) {
        byte[] data = rows.getBlob(2);
        byte[] renamed = TdrCodec.renameUserStation(rows.getInt(1),data,names);
        if (renamed==data) continue;
        ContentValues change = new ContentValues();
        change.put("data",renamed);
        tx.update("sketch_item",rows.getLong(0),change);
      }
    }
  }

  private static void renamePlotReferences(Tx tx,String survey,Map<String,String> names) throws IOException,JSONException {
    Map<String,String> sections = new HashMap<>();
    try (Cursor rows = tx.db().rawQuery("SELECT name,type,hide FROM plot_live",null)) {
      while (rows.moveToNext()) {
        String plot = rows.getString(0);
        if (!PlotType.isStationSection(rows.getLong(1)) || !(plot.startsWith("xs-") || plot.startsWith("xh-"))) continue;
        String parent=rows.getString(2);
        String suffix=parent!=null && !parent.isEmpty() && plot.endsWith("-"+parent) ? "-"+parent : "";
        String label = names.get(plot.substring(3,plot.length()-suffix.length()));
        if (label!=null) sections.put(plot,plot.substring(0,3)+label+suffix);
      }
    }
    Map<String,String> drawingNames = new HashMap<>(sections);
    for (Map.Entry<String,String> plot : sections.entrySet()) drawingNames.put(survey+"-"+plot.getKey(),survey+"-"+plot.getValue());
    if (sections.isEmpty()) return;
    try (Cursor rows = tx.db().rawQuery("SELECT id,name FROM plot_live",null)) {
      while (rows.moveToNext()) {
        long id=rows.getLong(0);
        String renamed=sections.get(rows.getString(1));
        if (renamed!=null) {
          ContentValues change=new ContentValues();
          change.put("name",renamed);
          tx.update("plot",id,change);
        }
        ProjectDrawings.patch(tx,id,drawingNames,0,0);
      }
    }
  }
}
