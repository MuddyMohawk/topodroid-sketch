package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import java.io.IOException;

/** Stored sketch records have stable geometry bytes and separate project-local media links. */
public final class SketchMediaLinks {
  private SketchMediaLinks() { }

  public static void store(Tx tx, ContentValues values, TdrCodec.Item record, long mediaId) throws IOException {
    store(tx,values,record,mediaId,null);
  }

  public static void store(Tx tx, ContentValues values, TdrCodec.Item record,long mediaId,String sourceSurvey) throws IOException {
    storeMedia(tx,values,record,mediaId);
    SketchNameLinks.store(tx,values,record,sourceSurvey);
  }

  private static void storeMedia(Tx tx, ContentValues values, TdrCodec.Item record,long mediaId) throws IOException {
    values.put("data",record.mediaBytes(0));
    if (record.kind == 'Y' || record.kind == 'Z') {
      String column = record.kind == 'Y' ? "link_photo_id" : "link_audio_id";
      if (mediaId == 0) values.putNull(column);
      else values.put(column,mediaId);
    }
    if (record.kind == 'P') {
      String name = record.referenceName();
      long asset = name == null ? 0 : AssetStore.namedAsset(tx.db(),name,AssetStore.REFERENCE_IMAGE);
      if (asset == 0) values.putNull("link_asset_id");
      else values.put("link_asset_id",asset);
    }
  }

  /** Preserve the bound asset when editing geometry on a reference imported under a legacy filename. */
  static void storeEdit(Tx tx, long id, ContentValues values, TdrCodec.Item record, long mediaId,
                        boolean keepOwner) throws IOException {
    storeMedia(tx,values,record,mediaId);
    DrawingItemName slot=DrawingItemName.read(record.codec,record.data);
    if (keepOwner && slot!=null) {
      // The label on an open canvas can predate a rename. A geometry edit retains the actual owner.
      values.put("data",slot.geometry(record.data));
    } else {
      if (id!=0) {
        values.putNull("link_station_id");
        values.putNull("link_plot_id");
        values.putNull("unresolved_section_name");
        values.put("link_plot_qualified",0);
      }
      SketchNameLinks.store(tx,values,record,null);
    }
    if (id == 0 || record.kind != 'P') return;
    String source = record.referenceName();
    if (source == null) return;
    try (Cursor c = tx.db().rawQuery("SELECT codec,scrap,data,link_asset_id FROM sketch_item WHERE id=?",
        new String[]{Long.toString(id)})) {
      if (c.moveToFirst() && !c.isNull(3)
          && source.equals(new TdrCodec.Item(c.getInt(0),c.getInt(1),c.getBlob(2)).referenceName()))
        values.put("link_asset_id",c.getLong(3));
    }
  }

  public static void updateExisting(Tx tx, long id, ContentValues changes) {
    boolean deleted;
    try (Cursor c = tx.db().rawQuery("SELECT deleted FROM sketch_item WHERE id=?",new String[]{Long.toString(id)})) {
      if (!c.moveToFirst()) throw new StoreException("Drawing item disappeared during conversion");
      deleted = c.getInt(0) != 0;
    }
    if (deleted) tx.restore("sketch_item",id);
    tx.update("sketch_item",id,changes);
    if (deleted) tx.remove("sketch_item",id);
  }

  public static void convert(ProjectStore project) {
    project.write(tx -> {
      try (Cursor c = tx.db().rawQuery("SELECT id,scrap,codec,data FROM sketch_item"
          + " WHERE (kind=89 AND link_photo_id IS NULL) OR (kind=90 AND link_audio_id IS NULL) ORDER BY id",null)) {
        while (c.moveToNext()) {
          TdrCodec.Item record = new TdrCodec.Item(c.getInt(2),c.getInt(1),c.getBlob(3));
          if (record.mediaId() == 0) continue;
          ContentValues changes = new ContentValues();
          store(tx,changes,record,record.mediaId());
          updateExisting(tx,c.getLong(0),changes);
        }
      }
      return null;
    });
  }
}
