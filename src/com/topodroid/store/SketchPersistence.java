package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Per-open-plot baseline. Captures are reconciled serially after releasing drawing locks. */
public final class SketchPersistence {
  public interface Identity {
    long itemId();
    void setItemId(long id);
  }

  public static final class Capture {
    public final Identity object;
    public final int scrap;
    public final byte[] bytes;
    final long mediaId;
    public Capture(Identity object, int scrap, byte[] bytes) {
      this(object,scrap,bytes,0);
    }

    public Capture(Identity object, int scrap, byte[] bytes, long mediaId) {
      this.object = object; this.scrap = scrap; this.bytes = bytes; this.mediaId = mediaId;
    }
  }

  /** Returns the decoded object's untouched bytes as the current writer encodes them. */
  public interface Loader { byte[] load(long id, TdrCodec.Item item, long referenceAsset) throws java.io.IOException; }

  private static final class State {
    final int scrap;
    final String order;
    final byte[] hash;
    final boolean deleted;
    final long mediaId;
    final String name;
    State(int scrap, String order, byte[] hash, boolean deleted, long mediaId,String name) {
      this.name=name;
      this.mediaId = mediaId;
      this.scrap = scrap; this.order = order; this.hash = hash; this.deleted = deleted;
    }
  }
  private static final class Edit {
    long id;
    final Identity object;
    final State state;
    final ContentValues values;
    final boolean restore;
    boolean keepOwner;
    Edit(long id, Identity object, State state, ContentValues values, boolean restore) {
      this.id = id; this.object = object; this.state = state; this.values = values; this.restore = restore;
    }
  }

  private final long plot;
  private final int codec;
  private final Map<Long,State> baseline = new HashMap<>();

  private SketchPersistence(long plot, int codec) { this.plot = plot; this.codec = codec; }

  public static SketchPersistence load(ProjectStore store, long plot, int currentCodec, Loader loader) {
    SketchPersistence sketch = new SketchPersistence(plot, currentCodec);
    store.read(db -> {
      if (!SketchCutover.usesRows(db)) throw new StoreException("Drawing conversion has not completed");
      String[] args = {Long.toString(plot)};
      try (Cursor c = db.rawQuery("SELECT id,scrap,ord,codec,data,coalesce(link_photo_id,link_audio_id,0),link_asset_id,"
          +SketchNameLinks.READ_COLUMNS+" FROM sketch_item_resolved WHERE plot_id=? AND deleted=0"
          + " ORDER BY scrap,ord,uuid", args)) {
        while (c.moveToNext()) {
          long id = c.getLong(0);
          TdrCodec.Item item = new TdrCodec.Item(c.getInt(3), c.getInt(1), c.getBlob(4)).withMediaLink(c.getLong(5));
          item=SketchNameLinks.forCanvas(item,c,7);
          byte[] decoded=loader.load(id,item,c.getLong(6));
          sketch.baseline.put(id,sketch.state(item.scrap,c.getString(2),decoded,item.mediaId()));
        }
      } catch (java.io.IOException e) { throw StoreException.wrap(e); }
      try (Cursor c = db.rawQuery("SELECT id,scrap,ord FROM sketch_item WHERE plot_id=? AND deleted=1", args)) {
        while (c.moveToNext()) sketch.baseline.put(c.getLong(0), new State(c.getInt(1), c.getString(2), null, true,0,null));
      }
      return null;
    });
    return sketch;
  }

  private State state(int scrap,String order,byte[] bytes,long mediaId) throws java.io.IOException {
    DrawingItemName slot=DrawingItemName.read(codec,bytes);
    return new State(scrap,order,SketchImport.sha256(slot==null ? bytes : slot.geometry(bytes)),
        false,mediaId,slot==null ? null : slot.name);
  }

  private List<Edit> diff(List<Capture> capture) throws java.io.IOException {
    List<Edit> edits = new ArrayList<>();
    Set<Long> seen = new HashSet<>();
    Map<Integer,String> last = new HashMap<>();
    // Precompute the next known neighbour. Appending a long run of new strokes stays linear.
    int[] next = new int[capture.size()];
    Map<Integer,Integer> following = new HashMap<>();
    for (int i = capture.size() - 1; i >= 0; --i) {
      Capture item = capture.get(i);
      Integer index = following.get(item.scrap);
      next[i] = index == null ? -1 : index;
      State state = baseline.get(item.object.itemId());
      if (state != null && state.scrap == item.scrap) following.put(item.scrap, i);
    }
    for (int i = 0; i < capture.size(); ++i) {
      Capture item = capture.get(i);
      long id = item.object.itemId();
      State old = baseline.get(id);
      if (id != 0 && (old == null || !seen.add(id))) throw new StoreException("Unexpected drawing item identity " + id);
      String prev = last.get(item.scrap);
      String order = old != null && old.scrap == item.scrap ? old.order : null;
      if (order == null || (prev != null && order.compareTo(prev) <= 0)) {
        String upper = null;
        for (int j = next[i]; j >= 0; j = next[j]) {
          String candidate = baseline.get(capture.get(j).object.itemId()).order;
          if (prev == null || candidate.compareTo(prev) > 0) { upper = candidate; break; }
        }
        if (prev == null) order = upper == null ? OrderKey.first() : OrderKey.before(upper);
        else order = upper == null ? OrderKey.after(prev) : OrderKey.between(prev, upper);
      }
      last.put(item.scrap, order);
      State current=state(item.scrap,order,item.bytes,item.mediaId);
      boolean sameName=old!=null && java.util.Objects.equals(old.name,current.name);
      boolean dataChanged = old==null || !sameName || item.mediaId != old.mediaId || !Arrays.equals(current.hash, old.hash);
      boolean moved = old == null || item.scrap != old.scrap || !order.equals(old.order);
      if (!dataChanged && !moved && !old.deleted) continue;
      ContentValues values = new ContentValues();
      if (old == null) values.put("plot_id", plot);
      if (moved) { values.put("scrap", item.scrap); values.put("ord", order); }
      if (dataChanged) {
        TdrCodec.Item record = new TdrCodec.Item(codec, item.scrap, item.bytes);
        values.put("codec", codec); values.put("data", item.bytes);
        values.put("kind", (int)record.kind); values.put("symbol", record.symbol);
      }
      Edit edit=new Edit(id,item.object,current,values,old!=null && old.deleted);
      edit.keepOwner=sameName && current.name!=null;
      edits.add(edit);
    }
    for (Map.Entry<Long,State> entry : baseline.entrySet()) {
      State old = entry.getValue();
      if (!old.deleted && !seen.contains(entry.getKey()))
        edits.add(new Edit(entry.getKey(), null, new State(old.scrap, old.order, old.hash, true,old.mediaId,old.name), null, false));
    }
    return edits;
  }

  public synchronized void reconcile(ProjectStore store, List<Capture> capture) {
    List<Edit> edits;
    try { edits = diff(capture); }
    catch (Exception error) {
      StoreException failure = StoreException.wrap(error);
      StoreFailureHandler.report(failure);
      throw failure;
    }
    if (edits.isEmpty()) return;
    store.write(tx -> {
      try (Cursor c = tx.db().rawQuery("SELECT 1 FROM plot_live WHERE id=? AND status=0", new String[]{Long.toString(plot)})) {
        if (!c.moveToFirst() || !SketchCutover.usesRows(tx.db())) throw new StoreException("Sketch is no longer editable");
      }
      for (Edit edit : edits) {
        if (edit.values != null && edit.values.containsKey("data")) {
          TdrCodec.Item record = new TdrCodec.Item(codec,edit.state.scrap,edit.values.getAsByteArray("data"));
          SketchMediaLinks.storeEdit(tx,edit.id,edit.values,record,edit.state.mediaId,edit.keepOwner);
        }
        if (edit.id == 0) edit.id = tx.insert("sketch_item", edit.values);
        else if (edit.state.deleted) tx.remove("sketch_item", edit.id);
        else {
          if (edit.restore) tx.restore("sketch_item", edit.id);
          if (edit.values.size() > 0) tx.update("sketch_item", edit.id, edit.values);
        }
      }
      return null;
    });
    for (Edit edit : edits) {
      baseline.put(edit.id, edit.state);
      if (edit.object != null) edit.object.setItemId(edit.id);
    }
  }
}
