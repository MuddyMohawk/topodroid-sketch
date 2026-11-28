package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.geo.ProjectionBasis;
import com.topodroid.num.NumStation;
import com.topodroid.num.TDNum;
import com.topodroid.prefs.TDSetting;
import com.topodroid.store.OrderKey;
import com.topodroid.store.SketchImport;
import com.topodroid.store.SketchNameLinks;
import com.topodroid.store.Tx;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDStatus;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import android.graphics.RectF;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchCutover;
import com.topodroid.store.TdrCodec;
import com.topodroid.util.TDFile;
import com.topodroid.util.TDVersion;
import java.io.*;

/** TDR interchange for consumers that read a second plot without opening an editing session. */
public final class ProjectDrawings {
  private ProjectDrawings() { }

  static void insertItem(Tx tx,long plot,String order,TdrCodec.Item item,String sourceSurvey) throws IOException {
    ContentValues values = new ContentValues();
    values.put("plot_id",plot); values.put("scrap",item.scrap); values.put("ord",order);
    values.put("kind",(int)item.kind); values.put("codec",item.codec); values.put("symbol",item.symbol);
    com.topodroid.store.SketchMediaLinks.store(tx,values,item,item.mediaId(),sourceSurvey);
    tx.insert("sketch_item",values);
  }

  static void shift(Tx tx, long plot, float dx, float dy)
      throws IOException {
    if (dx == 0 && dy == 0) return;
    try (Cursor c = tx.db().rawQuery("SELECT id,codec,data FROM sketch_item_live WHERE plot_id=? ORDER BY id",
        new String[]{Long.toString(plot)})) {
      while (c.moveToNext()) {
        byte[] before = c.getBlob(2);
        byte[] after = SketchDrawingRewrite.shiftItem(c.getInt(1),before,dx,dy);
        if (before != after) {
          ContentValues values = new ContentValues();
          values.put("data",after);
          tx.update("sketch_item",c.getLong(0),values);
        }
      }
    }
  }

  static void removeItems(Tx tx,long plot) {
    try (Cursor c = tx.db().rawQuery("SELECT id FROM sketch_item_live WHERE plot_id=? ORDER BY id",
        new String[]{Long.toString(plot)})) {
      while (c.moveToNext()) tx.remove("sketch_item",c.getLong(0));
    }
  }

  static void replace(Tx tx,long plot, List<TdrCodec.Item> items) throws IOException {
    replace(tx,plot,items,null);
  }

  private static void replace(Tx tx,long plot,List<TdrCodec.Item> items,String sourceSurvey) throws IOException {
    removeItems(tx,plot);
    Map<Integer,String> last = new HashMap<>();
    for (TdrCodec.Item item : items) {
      String prev = last.get(item.scrap);
      String order = prev == null ? OrderKey.first() : OrderKey.after(prev);
      last.put(item.scrap,order);
      insertItem(tx,plot,order,item,sourceSurvey);
    }
  }

  static void restoreBackup(ProjectStore store, long plot, File backup) throws IOException {
    byte[] bytes = SketchImport.readFile(backup);
    if (bytes == null) throw new IOException("Missing sketch backup " + backup.getName());
    TdrCodec.Drawing drawing=TdrCodec.split(bytes);
    store.sketchSaves().flush();
    store.write(tx -> {
      try (Cursor c = tx.db().rawQuery("SELECT id FROM plot_live WHERE id=? AND status=0",new String[]{Long.toString(plot)})) {
        if (!c.moveToFirst()) throw new IOException("Sketch is no longer available");
      }
      replace(tx,plot,drawing.items,SketchNameLinks.sourceSurvey(tx,plot,drawing.name));
      return null;
    });
  }

  static String backupBase(ProjectStore store,long plot,String fallback) {
    try (Cursor c = store.db().rawQuery("SELECT source FROM sketch_import WHERE plot_id=?",new String[]{Long.toString(plot)})) {
      if (c.moveToFirst()) {
        String source = c.getString(0);
        if (source.endsWith(".tdr") && new File(source).getName().equals(source)) return source.substring(0,source.length()-4);
      }
    }
    return fallback;
  }

  public static void importPair(long sid,String base,byte[] plan,byte[] profile) throws IOException {
    DataHelper data = TopoDroidApp.mData;
    try (ProjectRegistry.Connection project = data.db(sid)) {
      project.store.write(tx -> {
        for (boolean isPlan : new boolean[]{true,false}) {
          byte[] drawing = isPlan ? plan : profile;
          if (drawing == null) continue;
          PlotInfo plot = data.getPlotInfo(sid,base + (isPlan ? "p" : "s"));
          SketchImport.importPlot(project.store,plot.id,
              data.getSurveyFromId(sid)+"-"+plot.name+".tdr",drawing);
        }
        return null;
      });
    }
  }

  static boolean hasDrawing(String survey,long plot) {
    DataHelper data = TopoDroidApp.mData;
    try (ProjectRegistry.Connection project = data.db(data.getSurveyId(survey))) {
      return project.store != null && hasDrawing(project.store,plot);
    }
  }

  static boolean hasDrawing(ProjectStore store, long plot) {
    String id = Long.toString(plot);
    try (Cursor c = store.db().rawQuery("SELECT EXISTS(SELECT 1 FROM sketch_item WHERE plot_id=?)"
        + " OR EXISTS(SELECT 1 FROM sketch_import WHERE plot_id=? AND source_codec IS NOT NULL)",new String[]{id,id})) {
      c.moveToFirst();
      return c.getInt(0) != 0;
    }
  }

  static void write(ProjectStore store, String survey, PlotInfo plot, OutputStream stream, boolean stationReferences) throws IOException {
    write(store, survey, plot, stream, stationReferences, null);
  }

  static void write(ProjectStore store, String survey, PlotInfo plot, OutputStream stream,
                    boolean stationReferences, ShotIdMap shots) throws IOException {
    TdrCodec.Drawing drawing = new TdrCodec.Drawing(TDVersion.compatCode());
    drawing.name = survey + "-" + plot.name;
    drawing.type = (int)plot.type;
    drawing.projection = (int)plot.azimuth;
    RectF bounds = new RectF();
    Map<Integer,RectF> scrapBounds = new HashMap<>();
    try (Cursor c = store.db().rawQuery("SELECT codec,scrap,data,coalesce(link_photo_id,link_audio_id,0),link_asset_id,"
        +SketchNameLinks.READ_COLUMNS+" FROM sketch_item_resolved WHERE deleted=0 AND plot_id=?"
        + " ORDER BY scrap,ord,uuid",new String[]{Long.toString(plot.id)})) {
      while (c.moveToNext()) {
        TdrCodec.Item item = new TdrCodec.Item(c.getInt(0), c.getInt(1), c.getBlob(2)).withMediaLink(c.getLong(3));
        item=SketchNameLinks.restore(item,c,5);
        if (!c.isNull(4)) item = item.withReferenceLink();
        if (shots != null && (BeddingAttitudePointBehavior.THERION_NAME.equals(item.symbol)
            || BeddingAttitudePointBehavior.FULL_THERION_NAME.equals(item.symbol))) {
          byte[] data = SketchDrawingRewrite.translateShotReferences(item.codec, item.data, shots);
          item = new TdrCodec.Item(item.codec, item.scrap, data);
        }
        drawing.items.add(item);
        DrawingPath path = DrawingIO.decodeItem(item,0,0,null);
        RectF scrap = scrapBounds.get(item.scrap);
        if (scrap == null) {
          scrap = new RectF(1000000,1000000,-1000000,-1000000);
          scrapBounds.put(item.scrap,scrap);
        }
        if (!(path instanceof DrawingStationUser)) include(scrap,path);
        if (path instanceof DrawingPhotoPath) {
          DrawingPicturePath picture = ((DrawingPhotoPath)path).getPicture();
          if (picture != null) include(scrap,picture);
        }
      }
    }
    for (RectF scrap : scrapBounds.values()) bounds.union(scrap);
    if (drawing.items.isEmpty()) drawing.scraps.add(0);
    ByteArrayOutputStream record = new ByteArrayOutputStream();
    DataOutputStream out = new DataOutputStream(record);
    out.writeByte('I');
    out.writeFloat(bounds.left); out.writeFloat(bounds.top);
    out.writeFloat(bounds.right); out.writeFloat(bounds.bottom);
    float north = stationReferences ? addReferences(plot, drawing, bounds) : 0;
    out.writeInt(north > 0 ? 1 : 0);
    if (north > 0) {
      out.writeFloat(DrawingUtil.toSceneX(0,-north)); out.writeFloat(DrawingUtil.toSceneY(0,-north));
      out.writeFloat(DrawingUtil.toSceneX(0,0)); out.writeFloat(DrawingUtil.toSceneY(0,0));
    }
    drawing.bounds = record.toByteArray();
    record.reset();
    out.writeByte('D');
    out.writeFloat(plot.xoffset); out.writeFloat(plot.yoffset); out.writeFloat(plot.azimuth);
    out.writeFloat(plot.clino); out.writeFloat(plot.intercept);
    String start = shots == null ? plot.start : shots.plotStart(plot.type, plot.view, plot.start);
    for (String field : new String[]{start,plot.view,plot.hide,plot.nick}) out.writeUTF(field == null ? "" : field);
    drawing.plotInfo = record.toByteArray();
    TdrCodec.write(stream,drawing,TDVersion.compatCode(),DrawingIO::encodeCurrentItem);
  }

  private static void include(RectF bounds, DrawingPath item) {
    bounds.left = Math.min(bounds.left, item.left);
    bounds.right = Math.max(bounds.right, item.right);
    bounds.top = Math.min(bounds.top, item.top);
    bounds.bottom = Math.max(bounds.bottom, item.bottom);
  }

  /** Rebuild the optional station labels and section north arrow from current survey data. */
  private static float addReferences(PlotInfo plot, TdrCodec.Drawing drawing, RectF bounds) throws IOException {
    boolean section = PlotType.isAnySection(plot.type);
    if (!section && (!TDSetting.mAutoStations || !PlotType.isSketch2D(plot.type))) return 0;
    DataHelper data = TopoDroidApp.mData;
    long sid = plot.surveyId;
    String origin = plot.start;
    if (section) {
      PlotInfo parent = plot.hide == null || plot.hide.isEmpty() ? null : data.getPlotInfo(sid,plot.hide);
      if (parent != null) origin = parent.start;
      else if (PlotType.isMultilegSection(plot.type,plot.view)) origin = data.getSurveyInitStation(sid);
    }
    List<DBlock> blocks = data.selectSurveyShots(sid);
    TDNum num = origin == null || blocks.isEmpty() ? null : new TDNum(blocks,origin,0,null);
    if (section) {
      SectionReferenceBuilder geometry = new SectionReferenceBuilder(plot,blocks,num,
          SectionReferenceRepository.load(data,sid,plot,blocks),TDSetting.mSectionSplay,TDSetting.mHThreshold);
      if (TDSetting.mAutoStations) for (Map.Entry<String,SectionReferenceBuilder.Position> entry : geometry.stations.entrySet()) {
        SectionReferenceBuilder.Position p = entry.getValue();
        addStation(drawing,bounds,new DrawingStationName(entry.getKey(),DrawingUtil.toSceneX(p.x,p.y),
            DrawingUtil.toSceneY(p.x,p.y),0));
      }
      return geometry.northLength;
    }
    if (num == null) return 0;
    num.setBarrierAndHidden(plot.view,plot.hide);
    boolean plan = PlotType.isPlan(plot.type), extended = PlotType.isExtended(plot.type);
    ProjectionBasis basis = ProjectionBasis.projectedProfile(plot.azimuth,plot.clino);
    String parent = data.getSurveyXSectionsMode(sid) == SurveyInfo.XSECTION_SHARED ? null : plot.name;
    List<PlotInfo> sections = data.selectAllPlotSectionsWithType(sid,TDStatus.NORMAL,
        plan ? PlotType.PLOT_X_SECTION : PlotType.PLOT_XH_SECTION,parent);
    for (NumStation station : num.getStations()) {
      if (!station.show() || station.barriered() || (extended && !station.hasExtend())) continue;
      double x = plan ? station.e : extended ? station.h : station.e*basis.pageXEast() - station.s*basis.pageXNorth();
      double y = plan ? station.s : station.v;
      DrawingStationName label = new DrawingStationName(station,DrawingUtil.toSceneX(x,y),DrawingUtil.toSceneY(x,y),0);
      for (PlotInfo linked : sections) if (station.name.equals(linked.start)) {
        label.setXSection(linked.azimuth,linked.clino,plot.type);
        break;
      }
      addStation(drawing,bounds,label);
    }
    return 0;
  }

  private static void addStation(TdrCodec.Drawing drawing, RectF bounds, DrawingStationName station) throws IOException {
    if (station.cx < bounds.left || station.cx > bounds.right || station.cy < bounds.top || station.cy > bounds.bottom) return;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    station.toDataStream(new DataOutputStream(bytes),-1);
    drawing.stations.add(bytes.toByteArray());
  }

  public static DataInputStream open(String filename) throws IOException {
    File file = new File(filename);
    File dir = file.getParentFile();
    File project = dir == null ? null : dir.getParentFile();
    DataHelper data = TopoDroidApp.mData;
    if (data != null && project != null && "tdr".equals(dir.getName()) && file.getName().endsWith(".tdr")) {
      String survey = project.getName(), prefix = survey + "-";
      if (project.getCanonicalFile().equals(new File(TDPath.getSurveyDir(survey)).getCanonicalFile())) {
        long sid = data.getSurveyId(survey);
        try (ProjectRegistry.Connection connection = data.db(sid)) {
          if (connection.store != null && SketchCutover.usesRows(connection.database)) {
            if (!file.getName().startsWith(prefix)) return null;
            String name = file.getName().substring(prefix.length(),file.getName().length()-4);
            PlotInfo plot = data.getPlotInfo(sid,name);
            if (plot == null || !hasDrawing(connection.store,plot.id)) return null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            write(connection.store,survey,plot,bytes,false);
            return new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
          }
        }
      }
    }
    return TDFile.getTopoDroidFileInputStream(filename);
  }
}
