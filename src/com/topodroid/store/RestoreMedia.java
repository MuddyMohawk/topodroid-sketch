package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.*;
import static com.topodroid.store.BackupManifest.require;

/** Only for an isolated, new project. No writes to the source survey or backup. */
final class RestoreMedia {
  private RestoreMedia() { }

  static void omit(Tx tx,Set<String> omitted) throws IOException {
    if (omitted.isEmpty()) return;
    SQLiteDatabase db = tx.db();
    Map<Long,Integer> assets = new LinkedHashMap<>();
    try (Cursor rows = db.rawQuery("SELECT id,lower(hex(uuid)),kind FROM asset_live",null)) {
      while (rows.moveToNext()) {
        if (!omitted.contains(rows.getString(1))) continue;
        int kind = rows.getInt(2);
        require(kind==AssetStore.PHOTO || kind==AssetStore.AUDIO,"required asset "+rows.getString(1));
        assets.put(rows.getLong(0),kind);
      }
    }
    require(assets.size()==omitted.size(),"unknown omitted asset");

    // Read each owner table once, including deleted records and earlier retakes.
    // Collect IDs before writing so edits cannot move rows underneath a live cursor.
    Set<Long> photos = owners(db,assets,"photo",AssetStore.PHOTO);
    Set<Long> audio = owners(db,assets,"audio",AssetStore.AUDIO);
    try (Cursor rows = db.rawQuery("SELECT section_jpg_asset_id,section_png_asset_id FROM plot",null)) {
      while (rows.moveToNext()) require(!assets.containsKey(rows.getLong(0)) && !assets.containsKey(rows.getLong(1)),
          "section depends on omitted media");
    }
    Map<Long,Boolean> stations = new LinkedHashMap<>();
    try (Cursor rows = db.rawQuery("SELECT id,photoId,deleted FROM stations WHERE photoId>0",null)) {
      while (rows.moveToNext()) if (photos.contains(rows.getLong(1)))
        stations.put(rows.getLong(0),rows.getInt(2)!=0);
    }
    Set<Long> pictures = new LinkedHashSet<>(), recordings = new LinkedHashSet<>();
    try (Cursor rows = db.rawQuery("SELECT id,kind,link_photo_id,link_audio_id,link_asset_id FROM sketch_item "
        +"WHERE link_photo_id IS NOT NULL OR link_audio_id IS NOT NULL OR link_asset_id IS NOT NULL",null)) {
      while (rows.moveToNext()) {
        require(!assets.containsKey(rows.getLong(4)),"drawing depends on omitted media");
        if (!rows.isNull(2) && photos.contains(rows.getLong(2))) {
          require(rows.getInt(1)=='Y' && rows.isNull(3),"unexpected drawing photo link");
          pictures.add(rows.getLong(0));
        }
        if (!rows.isNull(3) && audio.contains(rows.getLong(3))) {
          require(rows.getInt(1)=='Z' && rows.isNull(2),"unexpected drawing audio link");
          recordings.add(rows.getLong(0));
        }
      }
    }
    ContentValues clear = new ContentValues();
    clear.put("photoId",0);
    for (Map.Entry<Long,Boolean> station : stations.entrySet()) {
      if (station.getValue()) tx.remove("stations",station.getKey(),clear);
      else tx.update("stations",station.getKey(),clear);
    }
    unlink(tx,"sketch_item","link_photo_id",pictures);
    unlink(tx,"sketch_item","link_audio_id",recordings);
    unlink(tx,"photo","asset_id",photos);
    unlink(tx,"audio","asset_id",audio);
    for (long id : assets.keySet()) tx.remove("asset",id);
  }

  private static Set<Long> owners(SQLiteDatabase db,Map<Long,Integer> assets,String table,int kind) throws IOException {
    Set<Long> result = new LinkedHashSet<>();
    try (Cursor rows = db.rawQuery("SELECT id,asset_id FROM "+table+" WHERE asset_id IS NOT NULL",null)) {
      while (rows.moveToNext()) {
        Integer actual = assets.get(rows.getLong(1));
        if (actual==null) continue;
        require(actual==kind,"unexpected media owner in "+table);
        result.add(rows.getLong(0));
      }
    }
    return result;
  }

  private static void unlink(Tx tx,String table,String column,Set<Long> ids) {
    ContentValues clear = new ContentValues();
    clear.putNull(column);
    for (long id : ids) tx.remove(table,id,clear);
  }

  /** SQLite foreign keys alone do not cover station photos or drawing media markers. */
  static void check(SQLiteDatabase db) throws IOException {
    try (Cursor invalid = db.rawQuery("SELECT s.id FROM stations_live s LEFT JOIN photo_live p ON p.id=s.photoId"
        +" WHERE s.photoId>0 AND (p.id IS NULL OR (p.station_id IS NOT NULL AND p.station_id!=s.station_id))"
        +" UNION ALL SELECT i.id FROM sketch_item_live i LEFT JOIN photo_live p ON p.id=i.link_photo_id"
        +" WHERE i.link_photo_id IS NOT NULL AND p.id IS NULL"
        +" UNION ALL SELECT i.id FROM sketch_item_live i LEFT JOIN audio_live a ON a.id=i.link_audio_id"
        +" WHERE i.link_audio_id IS NOT NULL AND a.id IS NULL LIMIT 1",null)) {
      require(!invalid.moveToFirst(),"unresolved station or sketch media");
    }
  }
}
