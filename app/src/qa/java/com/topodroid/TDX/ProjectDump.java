package com.topodroid.TDX;

import android.database.Cursor;
import io.requery.android.database.sqlite.SQLiteDatabase;
import com.topodroid.types.PlotType;
import java.io.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import org.json.JSONException;

/** Canonical survey facts. This lives in the QA source set and never writes the project. */
final class ProjectDump {
  private final SQLiteDatabase db;
  private final long sid;
  private final SketchItemSource sketches;
  private final StringBuilder text = new StringBuilder();
  private final Map<Long,Integer> shotPositions = new HashMap<>();
  private final Map<Long,String> plotNames = new HashMap<>();
  private final Map<Long,String> photos = new HashMap<>(), audios = new HashMap<>();
  private final Map<Long,String> stationPhotos = new HashMap<>();
  private final Map<String,Integer> plotOrder = new HashMap<>();
  private final List<String> config = new ArrayList<>(), references = new ArrayList<>();
  private String survey;
  private File directory;

  static String dump(long sid) throws IOException {
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      return dump(sid, com.topodroid.store.SketchCutover.usesRows(project.database)
          ? new RowItemSource(project.database) : new TdrFileItemSource());
    }
  }

  static String dump(long sid, SketchItemSource sketches) throws IOException {
    File project = com.topodroid.store.ProjectRegistry.file(com.topodroid.store.ProjectRegistry.workFolder(),
        TopoDroidApp.mData.getSurveyFromId(sid));
    try (SQLiteDatabase db = com.topodroid.store.ProjectStore.openReader(project)) {
      return new ProjectDump(db, sid, sketches).read();
    }
  }

  private ProjectDump(SQLiteDatabase db, long sid, SketchItemSource sketches) {
    this.db = db;
    this.sid = sid;
    this.sketches = sketches;
  }

  private Cursor rows(String table, String order) {
    return db.query(table+"_live", null, null, null, null, null, order);
  }

  static String escape(String value) {
    if (value == null) return "\\N";
    return value.replace("\\", "\\\\").replace("\r", "\\r").replace("\n", "\\n")
        .replace("\t", "\\t").replace(" ", "\\s").replace(",", "\\,");
  }

  private static String fields(Cursor row, String mapping) {
    StringBuilder result = new StringBuilder();
    for (String spec : mapping.split(" ")) {
      String[] parts = spec.split("=");
      int col = row.getColumnIndexOrThrow(parts[parts.length-1]);
      String value;
      switch (row.getType(col)) {
        case Cursor.FIELD_TYPE_NULL: value = "\\N"; break;
        case Cursor.FIELD_TYPE_FLOAT: value = Double.toString(row.getDouble(col)); break;
        case Cursor.FIELD_TYPE_INTEGER: value = Long.toString(row.getLong(col)); break;
        case Cursor.FIELD_TYPE_STRING: value = escape(row.getString(col)); break;
        default: throw new IllegalStateException("Unexpected storage type for " + spec);
      }
      result.append(' ').append(parts[0]).append('=').append(value);
    }
    return result.toString();
  }

  private static long number(Cursor row, String column) {
    return row.getLong(row.getColumnIndexOrThrow(column));
  }

  private static String string(Cursor row, String column) {
    return row.getString(row.getColumnIndexOrThrow(column));
  }

  private void line(String fact) { text.append(fact).append('\n'); }

  private String read() throws IOException {
    try (Cursor row = db.query("survey_live", null, "id=1", null, null, null, null)) {
      if (!row.moveToFirst()) throw new IOException("Survey missing");
      survey = string(row, "name");
      directory = new File(TDPath.getSurveyDir(survey));
      line("SURVEY" + fields(row, "name day team declination comment init_station xsections datamode extend created immutable"));
    }
    try (Cursor row = db.query("shot_live",null,null,null,null,null, com.topodroid.store.ShotOrder.ASC)) {
      while (row.moveToNext()) {
        int position = row.getPosition() + 1;
        shotPositions.put(number(row,"id"), position);
        StringJoiner raw = new StringJoiner(",");
        for (String col : new String[]{"rawMx","rawMy","rawMz","rawGx","rawGy","rawGz"}) {
          raw.add(escape(string(row, col)));
        }
        line("SHOT " + position + fields(row, "from=fStation to=tStation d=distance b=bearing c=clino roll acc=acceleration mag=magnetic dip extend flag leg status type millis color stretch address")
            + " raw=" + raw + fields(row, "idx time comment"));
      }
    }
    try (Cursor row = db.query("shot_original_live",null,null,null,null,null, "shot_id, distance, bearing, clino, depth, datamode")) {
      while (row.moveToNext()) line("ORIGINAL shot=" + shot(number(row,"shot_id")) + fields(row,"d=distance b=bearing c=clino depth datamode"));
    }
    try (Cursor row = db.query("plot_live",null,null,null,null,null,"name")) {
      while (row.moveToNext()) plotNames.put(number(row,"id"), string(row,"name"));
    }
    try (Cursor row = rows("stations", "name")) {
      while (row.moveToNext()) {
        long photo = number(row,"photoId");
        if (photo > 0) stationPhotos.put(photo, string(row,"name"));
      }
    }
    List<String> media = new ArrayList<>();
    try (Cursor row = db.rawQuery("SELECT label,hex(uuid) FROM station_live WHERE label IN"
        +" (SELECT label FROM station_live GROUP BY label HAVING count(*)>1) ORDER BY label,uuid",null)) {
      while (row.moveToNext()) line("STATION_COLLISION label="+escape(row.getString(0))+" uuid="+row.getString(1));
    }
    for (String table : new String[]{"photo", "audio", "sensor"}) media.addAll(media(table));
    try (Cursor row = rows("stations", "name")) {
      while (row.moveToNext()) {
        long photo = number(row,"photoId");
        line("STATION" + fields(row,"name comment flag presentation code")
            + " photo=" + (row.isNull(row.getColumnIndexOrThrow("photoId")) ? "\\N" :
                photo == 0 ? "NONE" : photos.getOrDefault(photo,"MISSING")));
      }
    }
    try (Cursor row = rows("fixed", "station, longitude, latitude, altitude, altimetric, comment, status, source, cs_name, cs_longitude, cs_latitude, cs_altitude, cs_decimals, convergence, accuracy, accuracy_v, m_to_units, m_to_vunits")) {
      while (row.moveToNext()) line("FIXED" + fields(row,"station lon=longitude lat=latitude alt=altitude altimetric comment status source cs_name cs_longitude cs_latitude cs_altitude cs_decimals convergence accuracy accuracy_v m_to_units m_to_vunits"));
    }
    sketchOrder();
    try (Cursor row = db.query("plot_live",null,null,null,null,null,"name")) {
      while (row.moveToNext()) {
        String name = string(row,"name");
        String start = string(row,"start");
        if (PlotType.isMultilegSection(number(row,"type"), string(row,"view")) && start != null && !start.trim().isEmpty()) {
          StringJoiner positions = new StringJoiner(",");
          for (String id : start.trim().split("\\s+")) positions.add(shot(Long.parseLong(id)));
          start = positions.toString();
        }
        line("PLOT" + fields(row,"name type status") + " start=" + escape(start)
            + fields(row,"view xoffset yoffset zoom azimuth clino hide nick orientation maxscrap intercept center_x center_y center_z")
            + " order=" + (plotOrder.containsKey(name) ? plotOrder.get(name) : "NONE"));
        drawing(name);
      }
    }
    Collections.sort(references);
    for (String ref : references) line(ref);
    for (String fact : media) line(fact);
    if (SurveyAssets.ready(db)) {
      String note = SurveyAssets.note(db);
      line("NOTE sha256=" + (note == null ? "NONE" : hex(sha().digest(note.getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
    } else {
      File note = new File(new File(directory,"note"),survey + ".txt");
      line("NOTE sha256=" + (note.exists() ? hash(note) : "NONE"));
    }
    projectConfig();
    Collections.sort(config);
    for (String fact : config) line("CONFIG " + fact);
    return text.toString();
  }

  private String shot(long id) {
    Integer position = shotPositions.get(id);
    return position == null ? "MISSING" : position.toString();
  }

  private void sketchOrder() {
    StringJoiner names = new StringJoiner(",");
    int position = 0;
    for (SketchSummary pair : new SketchManagementService(TopoDroidApp.mData,sid).list()) {
      ++position;
      if (pair.plan != null) plotOrder.put(pair.plan.name,position);
      if (pair.profile != null) plotOrder.put(pair.profile.name,position);
      names.add(escape(plotNames.get(pair.id())));
    }
    config.add("sketch_order=" + names);
  }

  private void projectConfig() throws IOException {
    DataHelper data = TopoDroidApp.mData;
    for (Map.Entry<Long,String> plot : plotNames.entrySet()) {
      String stored = data.getValue(SectionReferenceRepository.key(sid,plot.getKey()));
      if (stored == null) continue;
      try {
        SectionReferenceSelection selection = SectionReferenceRepository.decode(new org.json.JSONObject(stored));
        config.add("section_refs=" + escape(plot.getValue()) + " stations=" + list(selection.stations)
            + " hiddenSplays=" + list(selection.hiddenSplays) + " showOutOfPlane=" + selection.showOutOfPlane);
      } catch (JSONException e) { throw new IOException("Invalid saved section choices",e); }
    }
    for (String prefix : new String[]{"sketch_symbol_preferences:","sketch_text_style:","sketch_profile_survey_"}) {
      String value = data.getValue(prefix + sid);
      if (value != null) config.add(prefix.substring(0,prefix.length()-1) + "=" + escape(value));
    }
  }

  private static String list(Set<String> names) {
    StringJoiner result = new StringJoiner(",");
    for (String name : new TreeSet<>(names)) result.add(escape(name));
    return result.toString();
  }

  private List<String> media(String table) throws IOException {
    boolean photo = table.equals("photo"), audio = table.equals("audio");
    List<String[]> entries = new ArrayList<>();
    try (Cursor row = db.query(table+"_live",null,null,null,null,null,null)) {
      while (row.moveToNext()) {
        long id = number(row,"id");
        int type = (int)number(row,"reftype");
        String ref;
        switch (type) {
          case MediaInfo.TYPE_SHOT: ref = "shot:" + shot(number(row,"shot_id")); break;
          case MediaInfo.TYPE_PLOT: case MediaInfo.TYPE_XSECTION:
            ref = "plot:" + escape(row.isNull(row.getColumnIndexOrThrow("plot_id")) ? "MISSING" : plotNames.getOrDefault(number(row,"plot_id"),"MISSING")); break;
          case MediaInfo.TYPE_STATION: ref = "station:" + escape(photo ? stationPhotos.getOrDefault(id,"MISSING") : "MISSING"); break;
          case MediaInfo.TYPE_UNDEFINED: ref = "none"; break;
          default: throw new IOException("Unknown media reference type " + type);
        }
        String fact;
        if (photo || audio) {
          File file = SurveyAssets.ready(db) ? assetFile(number(row,"asset_id")) : photo
              ? new File(new File(directory,"photo"),id + (number(row,"format")==PhotoInfo.FORMAT_PNG ? ".png" : ".jpg"))
              : new File(new File(directory,"audio"),MediaInfo.getMediaName(id,type)+".wav");
          String digest = hash(file);
          (photo ? photos : audios).put(id,digest);
          fact = (photo ? "PHOTO" : "AUDIO") + " ref=" + ref
              + fields(row,photo ? "title date comment camera code format status" : "date") + " file_sha256=" + digest;
        } else {
          fact = "SENSOR ref=" + ref + fields(row,"title date comment type value status");
        }
        entries.add(new String[]{ref, escape(string(row,"date")), audio ? "" : escape(string(row,"title")), fact});
      }
    }
    entries.sort(Comparator.comparing((String[] entry) -> entry[0]).thenComparing(entry -> entry[1])
        .thenComparing(entry -> entry[2]).thenComparing(entry -> entry[3]));
    List<String> facts = new ArrayList<>();
    for (String[] entry : entries) facts.add(entry[3]);
    return facts;
  }

  private void drawing(String plot) throws IOException {
    SketchItemSource.Drawing drawing = sketches.read(survey,plot);
    String label = " plot=" + escape(plot);
    line("TDR" + label + " version=" + (drawing == null ? "MISSING" : drawing.version));
    if (drawing == null) return;
    Map<Integer,Integer> counts = new HashMap<>();
    for (SketchItemSource.Item item : drawing.items) {
      char kind = (char)item.bytes[0];
      byte[] bytes = item.bytes;
      String link = "";
      if (item.mediaIdOffset >= 0) {
        bytes = bytes.clone();
        ByteBuffer record = ByteBuffer.wrap(bytes);
        long id = record.getInt(item.mediaIdOffset);
        record.putInt(item.mediaIdOffset,0);
        String digest = (kind == 'Y' ? photos : audios).getOrDefault(id,"MISSING");
        link = " link=" + (digest.equals("MISSING") ? digest : (kind == 'Y' ? "photo:" : "audio:") + digest);
      }
      int position = counts.getOrDefault(item.scrap,0) + 1;
      counts.put(item.scrap,position);
      line("ITEM" + label + " scrap=" + item.scrap + " n=" + position + " kind=" + kind
          + " sha256=" + hex(sha().digest(bytes)) + " len=" + bytes.length + link);
      if (kind == 'P') reference(label, item.codec == 0 ? drawing.version : item.codec, item);
    }
  }

  /** Read the persisted point values independently of the installed symbol library. */
  private void reference(String label, int version, SketchItemSource.Item item) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(item.bytes,1,item.bytes.length-1));
    float x = in.readFloat(), y = in.readFloat();
    String symbol = in.readUTF();
    if (!symbol.equals("reference") && !symbol.endsWith(":reference")) return;
    if (version >= 401147) in.readUTF();
    float angle = in.readFloat();
    int scale = in.readInt();
    if (version >= 401090) in.readInt();
    if (version >= 401160) in.readInt();
    if (version >= 303066) in.readUTF();
    List<String> options = Arrays.asList(in.readUTF().trim().split("\\s+"));
    String src = option(options,ReferencePointHelper.OPTION_REF_SRC);
    if (src != null) SurveyAssets.checkName(src);
    File file = src == null ? null : (!SurveyAssets.ready(db) || !(sketches instanceof RowItemSource)) ? new File(new File(directory,"photo"),src) : assetFile(item.referenceAsset);
    references.add("REFIMAGE" + label + " file_sha256=" + hash(file) + " size=" + (file == null ? 0 : file.length())
        + " scrap=" + item.scrap + " x=" + x + " y=" + y + " orientation=" + angle + " scale=" + scale
        + " width=" + escape(option(options,ReferencePointHelper.OPTION_REF_W))
        + " height=" + escape(option(options,ReferencePointHelper.OPTION_REF_H))
        + " alpha=" + escape(option(options,ReferencePointHelper.OPTION_REF_ALPHA))
        + " show=" + escape(option(options,ReferencePointHelper.OPTION_REF_SHOW)));
  }

  private static String option(List<String> options,String key) {
    int index = options.indexOf(key);
    return index >= 0 && index+1 < options.size() ? options.get(index+1) : null;
  }

  private static MessageDigest sha() {
    try { return MessageDigest.getInstance("SHA-256"); }
    catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
  }

  private static String hex(byte[] digest) {
    StringBuilder out = new StringBuilder(digest.length * 2);
    for (byte value : digest) {
      out.append(Character.forDigit((value & 255) >>> 4,16)).append(Character.forDigit(value & 15,16));
    }
    return out.toString();
  }

  private File assetFile(long id) {
    try (Cursor c = db.rawQuery("SELECT lower(hex(uuid)),ext FROM asset WHERE id=?",new String[]{Long.toString(id)})) {
      return c.moveToFirst() ? new File(new File(directory,"assets"),c.getString(0)+"."+c.getString(1)) : null;
    }
  }

  private static String hash(File file) throws IOException {
    if (file == null || !file.exists()) return "MISSING";
    MessageDigest digest = sha();
    try (InputStream input = new FileInputStream(file)) {
      byte[] buffer = new byte[8192];
      int count;
      while ((count = input.read(buffer)) != -1) digest.update(buffer,0,count);
    }
    return hex(digest.digest());
  }
}
