package com.topodroid.TDX;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import com.topodroid.store.TdrCodec;
import com.topodroid.store.SketchNameLinks;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Reads one project's imported rows for comparison with the Phase 01 file-backed dump. */
final class RowItemSource implements SketchItemSource {
  private final SQLiteDatabase db;

  RowItemSource(SQLiteDatabase db) { this.db = db; }

  public Drawing read(String survey, String plot) throws IOException {
    String id;
    int version;
    boolean hasItems;
    try (Cursor c = db.rawQuery("SELECT p.id,EXISTS(SELECT 1 FROM sketch_item s WHERE s.plot_id=p.id),i.source_codec FROM plot_live p LEFT JOIN sketch_import i ON i.plot_id=p.id"
        + " WHERE p.name=?", new String[]{plot})) {
      if (!c.moveToFirst()) throw new IOException("Unknown plot: " + plot);
      id = c.getString(0);
      hasItems = c.getInt(1) != 0;
      version = c.isNull(2) ? 0 : c.getInt(2);
    }
    List<Item> items = new ArrayList<>();
    try (Cursor c = db.rawQuery("SELECT scrap,codec,data,coalesce(link_photo_id,link_audio_id,0),link_asset_id,"
        +SketchNameLinks.READ_COLUMNS+" FROM sketch_item_resolved WHERE plot_id=? AND deleted=0"
        + " ORDER BY scrap,ord,uuid", new String[]{id})) {
      while (c.moveToNext()) {
        int codec = c.getInt(1);
        TdrCodec.Item item = new TdrCodec.Item(codec, c.getInt(0), c.getBlob(2)).withMediaLink(c.getLong(3));
        item=SketchNameLinks.restore(item,c,5);
        items.add(new Item(item.scrap, item.data, item.mediaIdOffset, codec,c.getLong(4)));
      }
    }
    if (version == 0 && !hasItems) return null;
    return new Drawing(version == 0 ? com.topodroid.util.TDVersion.compatCode() : version, items);
  }
}
