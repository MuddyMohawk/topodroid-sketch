package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Import and verify one legacy plot. Both the item writes and the receipt commit together. */
public final class SketchImport {
  private SketchImport() { }

  public static void importPlot(ProjectStore store, long plotId, File file) throws IOException {
    importPlot(store, plotId, file.getName(), readFile(file));
  }

  public static byte[] readFile(File file) throws IOException {
    byte[] bytes = null;
    if (file.exists()) {
      try (FileInputStream in = new FileInputStream(file);
           ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        bytes = out.toByteArray();
      }
    } else if (file.getParentFile().exists() && file.getParentFile().list() == null) {
      throw new IOException("Cannot inspect drawing directory for " + file.getName());
    }
    return bytes;
  }

  public static void importPlot(ProjectStore store, long plotId, String name, byte[] bytes) throws IOException {
    TdrCodec.Drawing drawing = null;
    if (bytes != null) {
      try { drawing = TdrCodec.split(bytes); }
      catch (IOException e) { throw new IOException("Cannot import " + name + ": " + e.getMessage(), e); }
    }
    List<TdrCodec.Item> items = drawing == null ? Collections.emptyList() : drawing.items;
    Integer codec = drawing == null ? null : drawing.version;
    String drawingName = drawing==null ? null : drawing.name;
    String source = bytes == null ? "none" : name;
    byte[] hash = bytes == null ? null : sha256(bytes);
    String[] plot = {Long.toString(plotId)};
    store.write(tx -> {
      SQLiteDatabase db = tx.db();
      try (Cursor c = db.rawQuery("SELECT 1 FROM plot_live WHERE id=?", plot)) {
        if (!c.moveToFirst() || c.moveToNext()) throw new IOException("Expected one plot for " + name);
      }
      boolean present;
      try (Cursor c = db.rawQuery("SELECT source,source_sha256,source_size,item_count,source_codec FROM sketch_import WHERE plot_id=?", plot)) {
        present = c.moveToFirst();
        if (present && (!source.equals(c.getString(0)) || !Arrays.equals(hash, c.getBlob(1))
            || (bytes == null ? !c.isNull(2) : c.isNull(2) || bytes.length != c.getLong(2))
            || items.size() != c.getLong(3)
            || (codec == null ? !c.isNull(4) : c.isNull(4) || codec != c.getInt(4))))
          throw new IOException("Source changed after import: " + name);
      }
      String sourceSurvey=SketchNameLinks.sourceSurvey(tx,plotId,drawingName);
      if (!present) {
        Map<Integer,String> last = new HashMap<>();
        for (TdrCodec.Item item : items) {
          String previous = last.get(item.scrap);
          String key = previous == null ? OrderKey.first() : OrderKey.after(previous);
          last.put(item.scrap, key);
          ContentValues values = new ContentValues();
          values.put("plot_id", plotId); values.put("scrap", item.scrap); values.put("ord", key);
          values.put("codec", item.codec); values.put("kind", (int)item.kind);
          values.put("symbol", item.symbol);
          SketchMediaLinks.store(tx,values,item,item.mediaId(),sourceSurvey);
          tx.insert("sketch_item", values);
        }
        ContentValues receipt = new ContentValues();
        receipt.put("plot_id", plotId); receipt.put("source", source);
        receipt.put("source_sha256", hash); receipt.put("item_count", items.size());
        receipt.put("source_codec", codec);
        if (bytes != null) receipt.put("source_size", bytes.length);
        db.insertOrThrow("sketch_import", null, receipt);
      }
      try (Cursor c = db.rawQuery("SELECT scrap,kind,data,codec,symbol,deleted,coalesce(link_photo_id,link_audio_id,0),"
          +SketchNameLinks.READ_COLUMNS+" FROM sketch_item_resolved WHERE plot_id=?"
          + " ORDER BY scrap,ord,uuid", plot)) {
        for (TdrCodec.Item item : items) {
          if (!c.moveToNext() || c.getInt(0) != item.scrap || c.getInt(1) != item.kind
              || !matchesRecord(c,item,sourceSurvey) || c.getInt(3) != item.codec
              || !java.util.Objects.equals(c.getString(4), item.symbol) || c.getInt(5) != 0)
            throw new IOException("Imported item differs from " + name);
        }
        if (c.moveToNext()) throw new IOException("Unexpected extra item in " + name);
      }
      return null;
    });
  }

  /** Retained drawings can carry their original survey prefix or the current one. */
  private static boolean matchesRecord(Cursor row,TdrCodec.Item input,String sourceSurvey) throws IOException {
    TdrCodec.Item stored=new TdrCodec.Item(row.getInt(3),row.getInt(0),row.getBlob(2)).withMediaLink(row.getLong(6));
    if (Arrays.equals(SketchNameLinks.restore(stored,row,7).data,input.data)) return true;
    return sourceSurvey!=null && !sourceSurvey.equals(row.getString(9))
        && Arrays.equals(SketchNameLinks.restore(stored,row,7,sourceSurvey).data,input.data);
  }

  static byte[] sha256(byte[] data) {
    try { return MessageDigest.getInstance("SHA-256").digest(data); }
    catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
  }
}
