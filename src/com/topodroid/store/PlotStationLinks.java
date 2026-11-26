package com.topodroid.store;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.TDX.SectionReferenceRepository;
import com.topodroid.types.PlotType;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Convert name-based plot edits into project-local links, respecting the meaning of each plot field. */
public final class PlotStationLinks {
  static final int HIDDEN=0, BARRIER=1, SELECTED=2, HIDDEN_SPLAYS=3;
  static final String MEMBERS = "plot_hidden_station";
  private static final Pattern TOKEN = Pattern.compile("\\S+");
  final ContentValues fields;
  final Map<Integer,List<Member>> roles = new java.util.LinkedHashMap<>();

  static final class Member {
    final String label, prefix;
    Member(String name,String space) { label=name; prefix=space; }
  }

  interface Lookup { Long find(String name); }

  static Long parent(SQLiteDatabase db,String name,boolean historical) {
    if (name==null || name.isEmpty()) return null;
    String table = historical ? "plot" : "plot_live";
    try (Cursor c=db.rawQuery("SELECT id FROM "+table+" WHERE name=? ORDER BY deleted,id",new String[]{name})) {
      if (!c.moveToFirst()) throw new StoreException("Missing parent plot "+name);
      long id=c.getLong(0);
      if (c.moveToNext()) throw new StoreException("Ambiguous parent plot "+name);
      return id;
    }
  }

  PlotStationLinks(ContentValues supplied,long type,String view,Lookup stations,Lookup parents) {
    fields=new ContentValues(supplied);
    if (fields.containsKey("start")) {
      String start=take("start");
      boolean multi=PlotType.isMultilegSection(type,view);
      fields.put("origin_station",multi ? null : stations.find(start));
      fields.put("start_value",multi ? start : emptyValue(start));
    }
    if (fields.containsKey("view")) {
      take("view");
      if (PlotType.isSketch2D(type)) list("view_value",BARRIER,view);
      else if (PlotType.isLegSection(type)) {
        fields.put("view_station",stations.find(view));
        fields.put("view_value",emptyValue(view));
      } else fields.put("view_value",view);
    }
    if (fields.containsKey("hide")) {
      String hide=take("hide");
      if (PlotType.isSketch2D(type)) list("hide_value",HIDDEN,hide);
      else if (PlotType.isAnySectionOrPhoto(type)) {
        if (!fields.containsKey("parent_plot")) fields.put("parent_plot",parents.find(hide));
        fields.put("hide_value",emptyValue(hide));
      } else fields.put("hide_value",hide);
    }
    if (fields.containsKey("section_refs")) {
      String raw=take("section_refs");
      Set<String> selected=new LinkedHashSet<>(),hidden=new LinkedHashSet<>();
      Boolean show=SectionReferenceRepository.stationChoices(raw,selected,hidden);
      fields.put("section_show_out_of_plane",show);
      fields.put("section_opaque",show==null ? raw : null);
      choices(SELECTED,selected);
      choices(HIDDEN_SPLAYS,hidden);
    }
  }

  private String take(String key) {
    String value=fields.getAsString(key);
    fields.remove(key);
    return value;
  }

  private static String emptyValue(String value) { return value==null ? null : ""; }

  // Store separators independently so returning names to the legacy interface preserves whitespace and order.
  private void list(String tail,int role,String value) {
    List<Member> members=new ArrayList<>();
    int end=0;
    if (value!=null) {
      Matcher m=TOKEN.matcher(value);
      while (m.find()) {
        members.add(new Member(m.group(),value.substring(end,m.start())));
        end=m.end();
      }
    }
    fields.put(tail,value==null ? null : value.substring(end));
    roles.put(role,members);
  }

  private void choices(int role,Set<String> labels) {
    List<Member> members=new ArrayList<>();
    for (String name : labels) members.add(new Member(name,""));
    roles.put(role,members);
  }

  public static PlotStationLinks edit(Tx tx,Long plot,ContentValues supplied) {
    ContentValues change=new ContentValues(supplied);
    long type=change.containsKey("type") ? change.getAsLong("type") : -1;
    String view=change.getAsString("view");
    if (plot!=null && (change.containsKey("type") || change.containsKey("start") ||
        change.containsKey("view") || change.containsKey("hide"))) {
      try (Cursor old=tx.db().rawQuery("SELECT type,start,view,hide FROM plot_live WHERE id=?",new String[]{plot.toString()})) {
        if (!old.moveToFirst()) throw new StoreException("Missing plot "+plot);
        if (type<0) type=old.getLong(0);
        if (!change.containsKey("view")) view=old.getString(2);
        boolean newType=type!=old.getLong(0);
        boolean newStartRole=PlotType.isMultilegSection(type,view)!=PlotType.isMultilegSection(old.getLong(0),old.getString(2));
        if (newType || newStartRole) {
          if (!change.containsKey("start")) change.put("start",old.getString(1));
        }
        if (!newType) {
          if (!newStartRole) omitUnchanged(change,"start",old.getString(1));
          omitUnchanged(change,"view",old.getString(2));
          omitUnchanged(change,"hide",old.getString(3));
        }
        if (newType) {
          if (!change.containsKey("hide")) change.put("hide",old.getString(3));
          change.put("view",view);
          change.putNull("view_station");
          if (!PlotType.isAnySectionOrPhoto(type)) change.putNull("parent_plot");
        }
        PlotStationLinks edit=new PlotStationLinks(change,type,view,s->StationSchema.stationId(tx,s),s->parent(tx.db(),s,false));
        if (newType && !PlotType.isSketch2D(type) && PlotType.isSketch2D(old.getLong(0))) {
          edit.roles.put(HIDDEN,new ArrayList<>());
          edit.roles.put(BARRIER,new ArrayList<>());
        }
        return edit;
      }
    }
    return new PlotStationLinks(change,type,view,s->StationSchema.stationId(tx,s),s->parent(tx.db(),s,false));
  }

  public ContentValues fields() { return fields; }

  private static void omitUnchanged(ContentValues fields,String key,String current) {
    if (fields.containsKey(key) && java.util.Objects.equals(current,fields.getAsString(key))) fields.remove(key);
  }

  /** Reuse each existing membership's identity across reorders and edits of the other members. */
  public void writeMembers(Tx tx,long plot) {
    for (Map.Entry<Integer,List<Member>> group : roles.entrySet()) {
      Map<String,java.util.ArrayDeque<ContentValues>> byLabel=new HashMap<>();
      try (Cursor c=tx.db().rawQuery("SELECT m.id,s.label,m.position,m.prefix FROM plot_hidden_station_live m"
          +" JOIN station s ON s.id=m.station_id WHERE m.plot_id=? AND m.role=? ORDER BY m.position,m.uuid",
          new String[]{Long.toString(plot),group.getKey().toString()})) {
        while (c.moveToNext()) {
          ContentValues old=new ContentValues();
          old.put("id",c.getLong(0)); old.put("position",c.getInt(2)); old.put("prefix",c.getString(3));
          byLabel.computeIfAbsent(c.getString(1),k->new java.util.ArrayDeque<>()).add(old);
        }
      }
      int position=0;
      for (Member member : group.getValue()) {
        java.util.ArrayDeque<ContentValues> matches=byLabel.get(member.label);
        ContentValues old=matches==null ? null : matches.poll();
        if (old==null || old.getAsInteger("position")!=position || !member.prefix.equals(old.getAsString("prefix"))) {
          ContentValues values=new ContentValues();
          values.put("position",position); values.put("prefix",member.prefix);
          if (old==null) {
            values.put("plot_id",plot); values.put("station_id",StationSchema.stationId(tx,member.label)); values.put("role",group.getKey());
            tx.insert(MEMBERS,values);
          } else tx.update(MEMBERS,old.getAsLong("id"),values);
        }
        position++;
      }
      for (java.util.ArrayDeque<ContentValues> unused : byLabel.values())
        for (ContentValues old : unused) tx.remove(MEMBERS,old.getAsLong("id"));
    }
  }
}
