package com.topodroid.store;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;
import static com.topodroid.store.BackupManifest.*;

/** Rebuilt from the database image both at publication and at verification. */
final class BackupInventory {
  final String name, projectId, replicaId;
  final int schema;
  final boolean photos, audio;
  final long revision, localSequence, lamport;
  final BackupSummary summary;
  final Map<String,Entry> assets = new LinkedHashMap<>();
  final Map<String,Integer> omitted = new LinkedHashMap<>();
  final Set<String> pending = new LinkedHashSet<>();
  final Set<String> unlinked = new LinkedHashSet<>();
  final Set<String> optional = new HashSet<>();
  final Set<String> symbols = new LinkedHashSet<>();

  BackupInventory(File image, BackupEngine.Source source, boolean photos, boolean audio) throws IOException {
    this.photos = photos;
    this.audio = audio;
    try (SQLiteDatabase db = ProjectStore.openReader(image)) {
      schema = db.getVersion();
      require(schema==Migrations.VERSION,"unexpected snapshot schema " + schema);
      ProjectStore.check(db,"integrity_check");
      try (Cursor c = db.rawQuery("PRAGMA foreign_key_check",null)) {
        require(!c.moveToFirst(),"broken snapshot references");
      }
      require(SketchCutover.usesRows(db),"sketch conversion still pending");
      try (Cursor c = db.rawQuery("SELECT survey_live.name, lower(hex(value)), lower(hex(replica.uuid)) "
          + "FROM survey_live, meta, replica WHERE survey_live.id=1 AND meta.key='project_uuid' "
          + "AND replica.idx=(SELECT value FROM meta WHERE key='self_replica')",null)) {
        require(c.moveToFirst(),"project identity");
        name = c.getString(0);
        projectId = c.getString(1);
        replicaId = c.getString(2);
        require(!name.isEmpty() && !name.contains("/") && !name.contains("\\") && name.indexOf(0)<0
            && BackupManifest.UUID.matcher(projectId).matches() && UUID.matcher(replicaId).matches(),"project identity");
      }
      revision = WriteTransaction.meta(db,"revision");
      localSequence = WriteTransaction.meta(db,"local_seq");
      lamport = WriteTransaction.meta(db,"lamport");
      summary = source.summarize(db);
      collectAssets(db);
      try (Cursor c = db.rawQuery("SELECT DISTINCT kind,symbol FROM sketch_item "
          + "WHERE symbol IS NOT NULL AND symbol<>'' ORDER BY kind,symbol",null)) {
        while (c.moveToNext()) {
          char kind = (char)c.getInt(0);
          String type = kind=='L' ? "line" : kind=='A' ? "area" : "point";
          symbols.add(type + "/" + c.getString(1));
        }
      }
    } catch (RuntimeException e) {
      throw new IOException("Cannot check database snapshot: " + e.getMessage(),e);
    }
  }

  private void collectAssets(SQLiteDatabase db) throws IOException {
    // Missing legacy files can leave live owners without any asset row. The one-time
    // conversion notice may already have been consumed, so use the actual links.
    if (photos) collectUnlinked(db,"photo");
    if (audio) collectUnlinked(db,"audio");
    try (Cursor c = db.rawQuery("SELECT lower(hex(uuid)),codec,scrap,data FROM sketch_item_live "
        + "WHERE link_asset_id IS NULL AND kind=80 AND (symbol='reference' OR symbol LIKE '%:reference')",null)) {
      while (c.moveToNext()) {
        TdrCodec.Item item = new TdrCodec.Item(c.getInt(1),c.getInt(2),c.getBlob(3));
        if (item.referenceName()!=null) unlinked.add("reference/"+c.getString(0));
      }
    }
    // Include historical references. A section image can double as a survey photo.
    Set<Long> required = new HashSet<>();
    try (Cursor c = db.rawQuery("SELECT link_asset_id FROM sketch_item WHERE link_asset_id IS NOT NULL "
        + "UNION SELECT section_jpg_asset_id FROM plot WHERE section_jpg_asset_id IS NOT NULL "
        + "UNION SELECT section_png_asset_id FROM plot WHERE section_png_asset_id IS NOT NULL",null)) {
      while (c.moveToNext()) required.add(c.getLong(0));
    }
    // A recovered copy tombstones excluded assets. Their bytes are intentionally absent.
    try (Cursor c = db.rawQuery("SELECT id,lower(hex(uuid)),kind,ext,size,lower(hex(sha256)) FROM asset_live ORDER BY id",null)) {
      while (c.moveToNext()) {
        String id = c.getString(1), ext = c.getString(3);
        int kind = c.getInt(2);
        require(UUID.matcher(id).matches() && ext.matches("[a-z0-9]+"),"invalid asset identity");
        Entry e = new Entry("assets/"+id+"."+ext,c.getLong(4),c.getString(5));
        if (!required.remove(c.getLong(0)) && (kind==AssetStore.PHOTO || kind==AssetStore.AUDIO))
          optional.add(id);
        if (optional.contains(id) && (kind==AssetStore.PHOTO ? !photos : !audio)) omitted.put(id,kind);
        else assets.put(id,e);
      }
    }
    require(required.isEmpty(),"missing drawing asset row");
  }

  private void collectUnlinked(SQLiteDatabase db,String table) {
    try (Cursor c = db.rawQuery("SELECT lower(hex(m.uuid)) FROM "+table+"_live m "
        +"LEFT JOIN asset_live a ON a.id=m.asset_id WHERE a.id IS NULL ORDER BY m.id",null)) {
      while (c.moveToNext()) unlinked.add(table+"/"+c.getString(0));
    }
  }

  void check(BackupManifest m) throws IOException {
    require(m.schema==schema && projectId.equals(m.projectId) && replicaId.equals(m.replicaId)
        && name.equals(m.name) && revision==m.revision && localSequence==m.localSequence
        && lamport==m.lamport,"manifest does not describe this snapshot");
    require(m.summary.shots==summary.shots && m.summary.traverseLegs==summary.traverseLegs
        && m.summary.photos==summary.photos && summary.lastStations.equals(m.summary.lastStations)
        && summary.sketches.equals(m.summary.sketches) && summary.populated.equals(m.summary.populated),
        "survey summary differs from snapshot");
    require(unlinked.equals(m.unlinked) && omitted.equals(m.omitted) && assets.size()==m.assets.size()
        && symbols.equals(m.symbols.keySet()),
        "manifest inventory differs from snapshot");
    for (Map.Entry<String,Entry> asset : assets.entrySet()) asset.getValue().check(m.assets.get(asset.getKey()));
  }
}
