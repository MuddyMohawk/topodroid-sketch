package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import java.io.IOException;

/** Translates between names in TDR interchange and the two project-local drawing links. */
public final class SketchNameLinks {
  private SketchNameLinks() { }

  public static final String READ_COLUMNS="station_label,section_name,survey_name,link_plot_qualified,unresolved_section_name";

  /** A retained TDR can predate a survey rename. Its header identifies the source prefix. */
  public static String sourceSurvey(Tx tx,long plot,String header) {
    if (header==null) return null;
    try (Cursor owner=tx.db().rawQuery("SELECT name FROM plot WHERE id=?",new String[]{Long.toString(plot)})) {
      if (!owner.moveToFirst()) return null;
      String suffix="-"+owner.getString(0);
      return header.endsWith(suffix) ? header.substring(0,header.length()-suffix.length()) : null;
    }
  }

  /** The section dialog may finish after autosave persisted its two provisional markers. */
  public static void confirmSection(Tx tx,long drawing,long section,long item,String plot,String survey) {
    if (item==0) return;
    String[] args={Long.toString(item),Long.toString(drawing)};
    try (Cursor c=tx.db().rawQuery("SELECT unresolved_section_name FROM sketch_item_live WHERE id=? AND plot_id=?",args)) {
      if (!c.moveToFirst() || c.isNull(0)) return;
      String original=c.getString(0);
      boolean qualified=original.equals(survey+"-"+plot);
      if (!qualified && !original.equals(plot)) return;
      ContentValues link=new ContentValues();
      link.put("link_plot_id",section);
      link.put("link_plot_qualified",qualified ? 1 : 0);
      link.putNull("unresolved_section_name");
      tx.update("sketch_item",item,link);
    }
  }

  public static TdrCodec.Item restore(TdrCodec.Item item,Cursor row,int first) throws IOException {
    return restore(item,row,first,null);
  }

  /** The editor opens points by survey-qualified scrap and lines by the bare plot name. */
  static TdrCodec.Item forCanvas(TdrCodec.Item item,Cursor row,int first) throws IOException {
    if (row.isNull(first+1)) return restore(item,row,first);
    DrawingItemName slot=DrawingItemName.read(item.codec,item.data);
    if (slot==null || slot.station) throw new IOException("Section link has no section option");
    String plot=row.getString(first+1);
    String name=item.kind=='P' ? row.getString(first+2)+"-"+plot : plot;
    return new TdrCodec.Item(item.codec,item.scrap,slot.replace(item.data,name));
  }

  static TdrCodec.Item restore(TdrCodec.Item item,Cursor row,int first,String sourceSurvey) throws IOException {
    if (row.isNull(first) && row.isNull(first+1) && row.isNull(first+4)) return item;
    DrawingItemName slot=DrawingItemName.read(item.codec,item.data);
    if (slot==null) throw new IOException("Linked drawing item has no name field");
    String value;
    if (!row.isNull(first+4)) value=row.getString(first+4);
    else if (slot.station) value=row.getString(first);
    else {
      value=row.getString(first+1);
      if (value!=null && row.getInt(first+3)!=0) value=(sourceSurvey==null ? row.getString(first+2) : sourceSurvey)+"-"+value;
    }
    if (value==null) throw new IOException("Drawing item has the wrong kind of link");
    return new TdrCodec.Item(item.codec,item.scrap,slot.replace(item.data,value));
  }

  static void store(Tx tx,ContentValues values,TdrCodec.Item item,String sourceSurvey) throws IOException {
    store(tx,values,item,sourceSurvey,false);
  }

  static void store(Tx tx,ContentValues values,TdrCodec.Item item,String sourceSurvey,boolean includeRetired) throws IOException {
    DrawingItemName slot=DrawingItemName.read(item.codec,item.data);
    if (slot==null || slot.name.isEmpty()) return;
    if (slot.station) {
      values.put("link_station_id",StationSchema.stationId(tx,slot.name));
      values.put("data",slot.replace(item.data,""));
      return;
    }
    // Only the owner survey's prefix may be removed. Section names can themselves contain hyphens.
    String sql="SELECT p.id,p.name FROM plot p LEFT JOIN survey s ON s.id=1 "
        +"WHERE p.type IN (0,3,4,5,7) "+(includeRetired ? "" : "AND p.deleted=0 ")
        +"AND (p.name=? OR s.name||'-'||p.name=? OR ?||'-'||p.name=?) LIMIT 2";
    try (Cursor c=tx.db().rawQuery(sql,new String[]{slot.name,slot.name,sourceSurvey==null ? "" : sourceSurvey,slot.name})) {
      if (!c.moveToFirst()) {
        values.put("unresolved_section_name",slot.name);
        values.put("data",slot.geometry(item.data));
        return;
      }
      long id=c.getLong(0);
      boolean qualified=!slot.name.equals(c.getString(1));
      if (c.moveToNext()) throw new IOException("Ambiguous cross-section "+slot.name);
      values.put("link_plot_id",id);
      values.put("link_plot_qualified",qualified ? 1 : 0);
      values.put("data",slot.geometry(item.data));
    }
  }
}
