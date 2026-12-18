package com.topodroid.TDX;

import android.database.Cursor;
import android.graphics.*;
import com.topodroid.geo.ProjectionBasis;
import com.topodroid.num.*;
import com.topodroid.prefs.TDSetting;
import com.topodroid.store.*;
import com.topodroid.types.PlotType;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.util.*;

/** Independent scene from a closed snapshot. No editor surface, active scrap or shared drawing locks. */
final class BackupPng {
  private final BackupPlan.Trigger options;
  private final PlotInfo plot;
  private final List<DrawingPath> paths=new ArrayList<>();
  private final List<DrawingReferencePath> images=new ArrayList<>();
  private final Map<String,PointF> stations=new LinkedHashMap<>();
  private final Path legs=new Path(),splays=new Path();
  private final RectF bounds=new RectF(-1,-1,1,1);
  private final ProjectionBasis basis;
  private final boolean plan,extended;
  private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);

  BackupPng(SQLiteDatabase db,SurveyInfo info,PlotInfo plot,List<PlotInfo> plots,BackupPlan.Trigger options,
            BackupManifest manifest,FileBackupTarget target,String folder) throws IOException {
    this.options=options;
    this.plot=plot;
    plan=PlotType.isPlan(plot.type);
    extended=PlotType.isExtended(plot.type);
    basis=ProjectionBasis.projectedProfile(plot.azimuth,plot.clino);
    String[] args={Long.toString(plot.id)};
    boolean section=PlotType.isAnySection(plot.type);
    List<DBlock> blocks=DataHelper.readSurveyShots(db,1,info.datamode);
    String origin=plot.start;
    if (section) {
      origin=info.initStation;
      for (PlotInfo p : plots) if (p.name.equals(plot.hide)) origin=p.start;
    }
    TDNum num=origin==null || blocks.isEmpty()?null:new TDNum(blocks,origin,0,null);
    if (section) {
      SectionReferenceSelection selection=null;
      try (Cursor c=db.rawQuery("SELECT section_refs FROM plot_live WHERE id=?",args)) {
        if (c.moveToFirst()) selection=SectionReferenceRepository.storedSelection(c.getString(0));
      }
      if (selection==null) selection=SectionReferenceRepository.defaults(plot,blocks);
      SectionReferenceBuilder geo=new SectionReferenceBuilder(plot,blocks,num,selection,
          TDSetting.mSectionSplay,TDSetting.mHThreshold);
      for (SectionReferenceBuilder.Shot s : geo.shots) line(point(s.from.x,s.from.y),point(s.to.x,s.to.y),s.splay);
      for (Map.Entry<String,SectionReferenceBuilder.Position> e : geo.stations.entrySet())
        station(e.getKey(),point(e.getValue().x,e.getValue().y));
    } else if (num!=null) {
      num.setBarrierAndHidden(plot.view,plot.hide);
      for (NumShot s : num.getShots()) if (visible(s.from) && visible(s.to)) line(project(s.from),project(s.to),false);
      if (options.on("splays")) for (NumSplay s : num.getSplays()) if (visible(s.from)) line(project(s.from),project(s),true);
      for (NumStation s : num.getStations()) if (visible(s) && !s.barriered()) station(s.name,project(s));
    }
    try (Cursor c=db.rawQuery("SELECT codec,scrap,data,coalesce(link_photo_id,link_audio_id,0),"+
        "(SELECT lower(hex(uuid)) FROM asset_live a WHERE a.id=link_asset_id),"+SketchNameLinks.READ_COLUMNS+
        " FROM sketch_item_resolved WHERE deleted=0 AND plot_id=? ORDER BY scrap,ord,uuid",args)) {
      while (c.moveToNext()) {
        TdrCodec.Item item=new TdrCodec.Item(c.getInt(0),c.getInt(1),c.getBlob(2)).withMediaLink(c.getLong(3));
        item=SketchNameLinks.restore(item,c,5);
        if (!c.isNull(4)) item=item.withReferenceLink();
        DrawingPath path=DrawingIO.decodeItem(item,0,0,null);
        if (path instanceof DrawingReferencePath) {
          DrawingReferencePath ref=(DrawingReferencePath)path;
          ref.bindAsset(manifest.reference(target,folder,c.getString(4)));
          images.add(ref);
        } else {
          if (path instanceof DrawingStationUser && !options.on("stations")) continue;
          paths.add(path);
        }
        Scrap.includeBitmapBounds(bounds,new RectF(),path,false);
      }
    }
    int padding=DrawingCommandManager.BITMAP_PADDING;
    bounds.inset(-padding,-padding);
  }

  private boolean visible(NumStation s) { return s!=null && s.show() && (!extended || s.hasExtend()); }
  private static PointF point(double x,double y) {
    return new PointF(DrawingUtil.toSceneX(x,y),DrawingUtil.toSceneY(x,y));
  }
  private PointF project(NumSurveyPoint p) {
    return point(plan?p.e:extended?p.h:p.e*basis.pageXEast()-p.s*basis.pageXNorth(),plan?p.s:p.v);
  }
  private void include(PointF p) { bounds.union(p.x-0.1f,p.y-0.1f,p.x+0.1f,p.y+0.1f); }
  private void station(String name,PointF p) {
    if (options.on("stations")) { stations.put(name,p); include(p); }
  }
  private void line(PointF a,PointF b,boolean splay) {
    if (!options.on(splay?"splays":"legs")) return;
    Path path=splay?splays:legs;
    path.moveTo(a.x,a.y);
    path.lineTo(b.x,b.y);
    include(a);
    include(b);
  }

  // Process-wide samples, including concurrent editor work. Never force a GC.
  private long javaPeak,nativePeak;
  private void sampleMemory() {
    Runtime runtime=Runtime.getRuntime();
    javaPeak=Math.max(javaPeak,runtime.totalMemory()-runtime.freeMemory());
    nativePeak=Math.max(nativePeak,android.os.Debug.getNativeHeapAllocatedSize());
  }

  void write(OutputStream out,BackupTrace trace,String detail,long started) throws IOException {
    float factor=(float)options.json.optDouble("scale",1), scale=10*factor;
    int width=Math.max(240,(int)Math.ceil(bounds.width()*scale));
    int height=Math.max(180,(int)Math.ceil(bounds.height()*scale));
    if (!(scale>0) || width>100000 || height>100000 || (long)width*height>600000000L)
      throw new IOException("Choose a smaller PNG scale for "+plot.name);
    // Stream full-resolution strips to the fast encoder. Bound the bitmap even for a large cave.
    int strip=Math.min(height,Math.max(1,2097152/width));
    sampleMemory();
    long javaStart=javaPeak,nativeStart=nativePeak;
    Bitmap bitmap=Bitmap.createBitmap(width,strip,Bitmap.Config.ARGB_8888);
    Canvas canvas=new Canvas(bitmap);
    Matrix matrix=new Matrix();
    matrix.setTranslate(-bounds.left,-bounds.top);
    matrix.postScale(scale,scale);
    int[] start={-strip};
    DrawingCommandManager.setBackgroundExportScale(factor);
    try {
      boolean ok=PngFastWriter.writeRows(width,height,true,out,(pixels,top,rows) -> {
        int y=top;
        while (y<top+rows) {
          if (y>=start[0]+strip) {
            start[0]=y;
            bitmap.eraseColor(options.on("transparent")?Color.TRANSPARENT:Color.BLACK);
            canvas.save();
            canvas.translate(0,-y);
            RectF clip=new RectF(bounds.left,bounds.top+y/scale,bounds.right,bounds.top+(y+strip)/scale);
            clip.inset(-10,-10);
            draw(canvas,matrix,clip,scale,width,height);
            canvas.restore();
            sampleMemory();
          }
          int count=Math.min(top+rows-y,start[0]+strip-y);
          bitmap.getPixels(pixels,(y-top)*width,width,0,y-start[0],width,count);
          y+=count;
        }
      });
      if (!ok) throw new IOException("Could not encode "+plot.name);
      trace.event("png_complete",started,detail+" width="+width+" height="+height+" strip="+strip+
          " java_start="+javaStart+" java_peak="+javaPeak+" native_start="+nativeStart+" native_peak="+nativePeak);
    } finally {
      DrawingCommandManager.setBackgroundExportScale(0);
      bitmap.recycle();
    }
  }

  private void draw(Canvas canvas,Matrix matrix,RectF clip,float scale,int width,int height) {
    for (DrawingReferencePath ref : images) ref.drawUnderlay(canvas,matrix,clip);
    paint.setStyle(Paint.Style.STROKE);
    if (options.on("grid")) {
      paint.setStrokeWidth(1);
      float step=DrawingUtil.SCALE_FIX*scale;
      float x=(DrawingUtil.CENTER_X-bounds.left)*scale%step,y=(DrawingUtil.CENTER_Y-bounds.top)*scale%step;
      paint.setColor(0x60939ca5);
      for (;x<width;x+=step) canvas.drawLine(x,0,x,height,paint);
      for (;y<height;y+=step) canvas.drawLine(0,y,width,y,paint);
    }
    paint.setStrokeWidth(1.5f);
    paint.setColor(0x9984819f);
    canvas.drawPath(transformed(splays,matrix),paint);
    paint.setStrokeWidth(2.5f);
    paint.setColor(0xff328aca);
    canvas.drawPath(transformed(legs,matrix),paint);
    paint.setStyle(Paint.Style.FILL);
    paint.setTextSize(Math.max(13,2.4f*scale));
    for (Map.Entry<String,PointF> entry : stations.entrySet()) {
      PointF p=entry.getValue();
      float x=(p.x-bounds.left)*scale,y=(p.y-bounds.top)*scale;
      canvas.drawCircle(x,y,4,paint);
      canvas.drawText(entry.getKey(),x+5,y-5,paint);
    }
    for (DrawingPath p : paths) p.draw(canvas,matrix,1/scale,clip);
    paint.setStrokeWidth(3);
    paint.setTextSize(22);
    paint.setColor(0xff508b98);
    if (options.on("bar")) {
      float len=DrawingUtil.SCALE_FIX*scale;
      canvas.drawLine(16,height-16,16+len,height-16,paint);
      canvas.drawText("1 m",16,height-24,paint);
    }
    if (plan && options.on("north")) {
      float x=width-34;
      canvas.drawLine(x,39,x,87,paint);
      canvas.drawLine(x-9,55,x,39,paint);
      canvas.drawLine(x+9,55,x,39,paint);
      canvas.drawText("N",x-8,31,paint);
    }
  }
  private static Path transformed(Path path,Matrix matrix) {
    Path result=new Path();
    path.transform(matrix,result);
    return result;
  }
}
