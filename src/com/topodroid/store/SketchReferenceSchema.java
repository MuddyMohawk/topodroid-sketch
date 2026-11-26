package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.IOException;

/** Schema 14. Keep original item identities, clocks and geometry while binding their named owners. */
final class SketchReferenceSchema {
  private SketchReferenceSchema() { }

  static void rebuild(SQLiteDatabase db) {
    db.execSQL("CREATE TABLE new_sketch_item(id INTEGER PRIMARY KEY,uuid BLOB NOT NULL UNIQUE,"
        +"lamport INTEGER NOT NULL,writer INTEGER NOT NULL REFERENCES replica(idx),vv BLOB,"
        +"deleted INTEGER NOT NULL DEFAULT 0 CHECK(deleted IN (0,1)),local_seq INTEGER NOT NULL,"
        +"plot_id INTEGER NOT NULL REFERENCES plot(id) ON DELETE RESTRICT,scrap INTEGER NOT NULL,"
        +"kind INTEGER NOT NULL,ord TEXT NOT NULL,codec INTEGER NOT NULL,symbol TEXT,data BLOB NOT NULL,"
        +"link_photo_id INTEGER,link_audio_id INTEGER,link_plot_id INTEGER REFERENCES plot(id),"
        +"link_station_id INTEGER REFERENCES station(id),link_asset_id INTEGER REFERENCES asset(id),"
        +"link_plot_qualified INTEGER NOT NULL DEFAULT 0 CHECK(link_plot_qualified IN (0,1)),"
        +"unresolved_section_name TEXT CHECK(link_plot_id IS NULL OR unresolved_section_name IS NULL)) STRICT");
    db.execSQL("INSERT INTO new_sketch_item SELECT i.*,0,NULL FROM sketch_item i");
    WriteTransaction tx=new WriteTransaction(db,new SyncTables());
    try (Cursor rows=db.rawQuery("SELECT id,codec,scrap,data,deleted FROM sketch_item WHERE kind=85 "
        +"OR (kind IN (76,80) AND (symbol='section' OR symbol GLOB '*:section')) ORDER BY id",null)) {
      while (rows.moveToNext()) {
        long id=rows.getLong(0);
        try {
          ContentValues values=new ContentValues();
          SketchNameLinks.store(tx,values,new TdrCodec.Item(rows.getInt(1),rows.getInt(2),rows.getBlob(3)),null,rows.getInt(4)!=0);
          if (values.size()>0 && db.update("new_sketch_item",values,"id=?",new String[]{Long.toString(id)})!=1)
            throw new StoreException("Drawing item disappeared during conversion: "+id);
        } catch (IOException error) { throw new StoreException("Cannot convert drawing item "+id+": "+error.getMessage()); }
      }
    } finally { tx.finish(); }
    db.execSQL("DROP VIEW sketch_item_live");
    db.execSQL("DROP TABLE sketch_item");
    db.execSQL("ALTER TABLE new_sketch_item RENAME TO sketch_item");
    db.execSQL("CREATE INDEX sketch_item_by_plot ON sketch_item(plot_id,scrap,ord)");
    db.execSQL("CREATE VIEW sketch_item_live AS SELECT * FROM sketch_item WHERE deleted=0");
    db.execSQL("CREATE VIEW sketch_item_resolved AS SELECT i.*,s.label AS station_label,p.name AS section_name,"
        +"(SELECT name FROM survey WHERE id=1) AS survey_name FROM sketch_item i "
        +"LEFT JOIN station s ON s.id=i.link_station_id LEFT JOIN plot p ON p.id=i.link_plot_id");
    SyncTables.createGuards(db,"sketch_item");
    SyncTables.createRevisionTriggers(db,"sketch_item");
  }
}
