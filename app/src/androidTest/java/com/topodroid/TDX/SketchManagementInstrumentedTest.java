package com.topodroid.TDX;

import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.types.*;
import com.topodroid.util.TDStatus;
import com.topodroid.num.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@com.topodroid.TDX.qa.TestTier(com.topodroid.TDX.qa.TestTier.Tier.FAST)
@QaFixtureRule.Database
@com.topodroid.qa.TestFeatures({com.topodroid.qa.TestFeatures.Feature.DATA})
public class SketchManagementInstrumentedTest {
  @Rule public final QaFixtureRule fixture=new QaFixtureRule();
  private DataHelper data;
  private SketchManagementService service;
  private String name;
  private long sid;
  @Before public void prepare() {
    data=TopoDroidApp.mData;
    name="sketch_management_"+System.nanoTime(); sid=data.setSurvey(name,0);
    TDInstance.sid=sid; TDInstance.survey=name; TDInstance.isSurveyMutable=true; TDPath.setSurveyPaths(name);
    service=new SketchManagementService(data,sid); QaFixtureRule.ensureSymbols();
  }
  private SketchSummary create(String base) throws Exception { return service.create(SketchManagementFixtures.draft(base)); }
  private File drawing(String plot) { return SketchManagementService.drawingFile(name,plot); }
  private void write(PlotInfo plot,String section) throws Exception {
    byte[] original = SketchManagementFixtures.drawing(name+"-"+plot.name,plot.type,section,0,0,"A");
    LegacySketchJournalFixture.write(drawing(plot.name),original);
    try (com.topodroid.store.ProjectRegistry.Connection project = data.db(sid)) {
      com.topodroid.store.SketchImport.importPlot(project.store,plot.id,drawing(plot.name));
    }
  }
  private void assertItems(byte[] expected, PlotInfo plot) throws Exception {
    assertNotNull(plot);
    java.util.List<com.topodroid.store.TdrCodec.Item> items = com.topodroid.store.TdrCodec.split(expected).items;
    try (com.topodroid.store.ProjectRegistry.Connection project = data.db(sid);
         android.database.Cursor c = project.database.rawQuery("SELECT data,link_photo_id,link_audio_id,"
             +com.topodroid.store.SketchNameLinks.READ_COLUMNS+" FROM sketch_item_resolved WHERE plot_id=? AND deleted=0 ORDER BY scrap,ord,uuid",new String[]{Long.toString(plot.id)})) {
      for (com.topodroid.store.TdrCodec.Item item : items) {
        assertTrue(c.moveToNext());
        byte[] stored = c.getBlob(0);
        com.topodroid.store.TdrCodec.Item canonical=com.topodroid.store.SketchNameLinks.restore(
            new com.topodroid.store.TdrCodec.Item(item.codec,item.scrap,stored),c,3);
        assertArrayEquals(item.mediaBytes(0),canonical.data);
        assertEquals(item.kind == 'Y' ? item.mediaId() : 0,c.getLong(1));
        assertEquals(item.kind == 'Z' ? item.mediaId() : 0,c.getLong(2));
        assertArrayEquals(item.data,canonical.mediaBytes(c.getLong(1) + c.getLong(2)));
      }
      assertFalse(c.moveToNext());
    }
  }
  private long section(String section,int type,String parent) {
    return data.insertPlot(sid,-1,section,type,0,"A","B",0,0,1,45,0,parent,"",0);
  }
  private SketchDraft edit(SketchSummary sketch,String newName,String origin) {
    SketchDraft draft=SketchManagementFixtures.draft(newName); draft.id=sketch.id(); draft.origin=origin; return draft;
  }
  @Test public void pairPersistenceRetainsOrderFilesAndActualIds() throws Exception {
    long plan=data.insertPlot(sid,100,"oldp",PlotType.PLOT_PLAN,0,"A","",0,0,1,0,0,"","",0);
    long profile=data.insertPlot(sid,150,"olds",PlotType.PLOT_EXTENDED,0,"A","",0,0,1,0,0,"","",0);
    SketchSummary old=service.find(plan),second=create("second");
    assertEquals(profile,old.profile.id);
    write(old.plan,name+"-shared"); write(old.profile,name+"-shared");
    byte[] before=LegacySketchJournalFixture.read(drawing(old.plan.name));
    service.reorder(Arrays.asList(second.id(),old.id())); service.opened(old.id(),PlotType.PLOT_PLAN);
    service.setDeleted(old.id(),true); assertEquals(-1,service.recent()[0]);
    assertEquals(2,data.selectAllPlots(sid,TDStatus.DELETED).size());
    assertItems(before,old.plan);
    assertArrayEquals(before,LegacySketchJournalFixture.read(drawing(old.plan.name)));
    try { create("OLD"); fail("Deleted names must remain reserved case-insensitively"); } catch(IOException expected) { }
    assertEquals(4,data.selectAllPlots(sid).size());
    // A reopened database and the old recovery entry use the same pair IDs.
    data.closeDatabase(); data=new DataHelper(InstrumentationRegistry.getInstrumentation().getTargetContext()); TopoDroidApp.mData=data;
    service=new SketchManagementService(data,sid); data.undeletePlot(old.id(),sid);
    assertTrue(data.selectAllPlots(sid,TDStatus.DELETED).isEmpty());
    assertEquals(second.id(),service.list().get(0).id()); assertEquals(profile,service.find(plan).profile.id);
    assertArrayEquals(before,LegacySketchJournalFixture.read(drawing(old.plan.name)));
    // Roll back the first update when a transaction fails before the second view.
    try { data.writeSketch(sid,() -> { data.updateSketchRow(sid,old.plan,TDStatus.DELETED); throw new IOException("injected"); }); fail(); }
    catch(IOException expected) { }
    assertTrue(data.selectAllPlots(sid,TDStatus.DELETED).isEmpty());
    // Incomplete and file-only pairs must not produce a colliding suggestion.
    data.insertPlot(sid,-1,"1s",PlotType.PLOT_EXTENDED,0,"A","",0,0,1,0,0,"","",0);
    LegacySketchJournalFixture.write(drawing("2p"),new byte[]{1});
    assertEquals("3",service.suggestedName());
  }
  @Test public void restoringADeletedPlotPreservesEarlierErasures() throws Exception {
    SketchSummary sketch = create("recoverable");
    write(sketch.plan,name+"-xx0");
    try (com.topodroid.store.ProjectRegistry.Connection project = data.db(sid)) {
      String[] args = {Long.toString(sketch.plan.id)};
      String rows = "SELECT id,deleted FROM sketch_item WHERE plot_id=? ORDER BY id";
      long erased;
      try (android.database.Cursor c = project.database.rawQuery(rows,args)) {
        assertTrue(c.moveToFirst()); erased = c.getLong(0); assertTrue(c.moveToNext());
      }
      project.store.write(tx -> { tx.remove("sketch_item",erased); return null; });
      service.setDeleted(sketch.id(),true);
      service.setDeleted(sketch.id(),false);
      try (android.database.Cursor c = project.database.rawQuery(rows,args)) {
        while (c.moveToNext()) assertEquals(c.getLong(0) == erased ? 1 : 0,c.getInt(1));
      }
      data.dropPlot(sketch.plan.id,sid);
      try (android.database.Cursor c = project.database.rawQuery(rows,args)) {
        assertTrue(c.getCount()>1);
        while (c.moveToNext()) assertEquals(1,c.getInt(1));
      }
      assertTrue(drawing(sketch.plan.name).isFile());
    }
  }

  @Test public void failedPairCreationAndReorderLeaveBothViewsAndTheListIntact() throws Exception {
    SketchSummary first=create("first"),second=create("second");
    try (com.topodroid.store.ProjectRegistry.Connection p=data.db(sid)) {
      p.database.execSQL("CREATE TEMP TRIGGER fail_profile BEFORE INSERT ON plot WHEN NEW.name='thirds'"
          +" BEGIN SELECT RAISE(ABORT,'injected profile failure'); END");
      try { create("third"); fail("Pair creation should fail"); } catch (IOException expected) { }
      assertNull(data.getPlotInfo(sid,"thirdp"));
      assertNull(data.getPlotInfo(sid,"thirds"));
      p.database.execSQL("CREATE TEMP TRIGGER fail_order BEFORE UPDATE OF ord ON plot WHEN NEW.id="+first.id()
          +" BEGIN SELECT RAISE(ABORT,'injected reorder failure'); END");
      String before=SketchManagementService.exportArchive(data,sid);
      try { service.reorder(Arrays.asList(second.id(),first.id())); fail("Reorder should fail"); }
      catch (IOException expected) { }
      assertEquals(before,SketchManagementService.exportArchive(data,sid));
    }
  }

  @Test public void permanentSectionRemovalKeepsHistoryAndExcludesTheOwnerFromNativeZip() throws Exception {
    create("main");
    long id=section("xx0",(int)PlotType.PLOT_SECTION,"mainp");
    PlotInfo plot=data.getPlotInfo(sid,id);
    write(plot,name+"-xx0");
    try (com.topodroid.store.ProjectRegistry.Connection p=data.db(sid)) {
      p.database.execSQL("CREATE TEMP TRIGGER fail_retire BEFORE UPDATE OF deleted ON plot"
          +" BEGIN SELECT RAISE(ABORT,'injected removal failure'); END");
      try { data.dropPlot(id,sid); fail("Removal should fail"); } catch (com.topodroid.store.StoreException expected) { }
      assertNotNull(data.getPlotInfo(sid,id));
      assertItems(LegacySketchJournalFixture.read(drawing("xx0")),plot);
      p.database.execSQL("DROP TRIGGER fail_retire");
      data.dropPlot(id,sid);
      assertNull(data.getPlotInfo(sid,id));
      try (android.database.Cursor c=p.database.rawQuery("SELECT count(*),min(s.deleted),min(p.deleted) FROM sketch_item s"
          +" JOIN plot p ON p.id=s.plot_id WHERE p.id=?",new String[]{Long.toString(id)})) {
        assertTrue(c.moveToFirst()); assertTrue(c.getInt(0)>0);
        assertEquals(1,c.getInt(1)); assertEquals(1,c.getInt(2));
      }
    }
    File archive=new File(QaFixtureRule.root(),"removed-section.zip");
    assertTrue(new Archiver().archiveSurvey((TopoDroidApp)InstrumentationRegistry.getInstrumentation()
        .getTargetContext().getApplicationContext(),android.net.Uri.fromFile(archive)));
    try (java.util.zip.ZipFile zip=new java.util.zip.ZipFile(archive)) {
      assertNull(zip.getEntry(name+"-xx0.tdr"));
      try (InputStream in=zip.getInputStream(zip.getEntry("survey.sql"))) {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        ProjectDumpFixtures.copy(in,bytes);
        String sql=bytes.toString("UTF-8");
        assertTrue(sql.contains("INSERT into plots"));
        assertFalse(sql.contains("\"xx0\""));
      }
    }
    long replacement=section("xx0",(int)PlotType.PLOT_SECTION,"mainp");
    assertTrue(replacement>id);
  }

  @Test public void renamePreservesSectionsBackupsAndRollsBackFileFailure() throws Exception {
    SketchSummary sketch=create("old"),retained=create("retained");
    long privateId=section("xs-A-oldp",(int)PlotType.PLOT_X_SECTION,"oldp");
    long lineId=section("xx0",(int)PlotType.PLOT_SECTION,"oldp");
    long sharedId=section("xs-B",(int)PlotType.PLOT_X_SECTION,"");
    SectionReferenceSelection choices=new SectionReferenceSelection(); choices.setStation("C",true);
    assertTrue(SectionReferenceRepository.save(data,sid,privateId,choices));
    write(sketch.plan,name+"-xs-A-oldp"); write(sketch.profile,name+"-xs-B"); write(retained.plan,name+"-xs-A-oldp");
    PlotInfo privateSection=data.getPlotInfo(sid,privateId); write(privateSection,name+"-xs-B");
    byte[] before=LegacySketchJournalFixture.read(drawing("oldp"));
    File backup=new File(drawing("oldp").getPath()+".bck2"); LegacySketchJournalFixture.write(backup,before);
    File photos=new File(TDPath.getSurveyDir(name),"photo");
    File photo=new File(photos,"xs-A-oldp.jpg"); LegacySketchJournalFixture.write(photo,new byte[]{1,2,3});
    service.setDeleted(retained.id(),true);
    try (com.topodroid.store.ProjectRegistry.Connection project=data.db(sid)) {
      project.database.execSQL("CREATE TEMP TRIGGER fail_edit BEFORE UPDATE ON plot BEGIN SELECT RAISE(ABORT,'injected rename failure'); END");
    try { service.edit(edit(sketch,"new","A")); fail(); } catch(IOException expected) { }
      project.database.execSQL("DROP TRIGGER fail_edit");
    }
    assertNotNull(data.getPlotInfo(sid,"oldp")); assertNull(data.getPlotInfo(sid,"newp"));
    assertArrayEquals(before,LegacySketchJournalFixture.read(drawing("oldp"))); assertFalse(drawing("newp").exists());
    try (com.topodroid.store.ProjectRegistry.Connection project=data.db(sid)) {
      project.database.execSQL("CREATE TEMP TRIGGER reject_stroke_edit BEFORE UPDATE ON sketch_item "
          +"BEGIN SELECT RAISE(ABORT,'rename rewrote a drawing item'); END");
      try { service.edit(edit(sketch,"new","A")); }
      finally { project.database.execSQL("DROP TRIGGER reject_stroke_edit"); }
    }
    byte[] expected=SketchManagementFixtures.drawing(name+"-newp",1,name+"-xs-A-newp",0,0,"A");
    assertItems(expected,data.getPlotInfo(sid,"newp"));
    try (com.topodroid.store.ProjectRegistry.Connection project=data.db(sid)) {
      DrawingCommandManager reopened=new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"newp");
      reopened.loadSketchRows(project.store,sketch.plan.id,name);
      int resolved=0;
      for (com.topodroid.store.SketchPersistence.Capture capture : reopened.captureSketch()) {
        DrawingPath path=(DrawingPath)capture.object;
        if (path instanceof DrawingPointPath && (path.getOption("-scrap")!=null)) {
          assertEquals(name+"-xs-A-newp",path.getOption("-scrap"));
          ++resolved;
        } else if (path instanceof DrawingLinePath && path.getOption("-id")!=null) {
          assertEquals("xs-A-newp",path.getOption("-id"));
          ++resolved;
        }
      }
      assertEquals(2,resolved);
    }
    assertArrayEquals(before,LegacySketchJournalFixture.read(backup));
    assertItems(SketchManagementFixtures.drawing(name+"-retainedp",1,name+"-xs-A-newp",0,0,"A"),retained.plan);
    assertEquals(privateId,data.getPlotInfo(sid,"xs-A-newp").id);
    assertItems(SketchManagementFixtures.drawing(name+"-xs-A-newp",privateSection.type,name+"-xs-B",0,0,"A"),privateSection);
    assertEquals("newp",data.getPlotInfo(sid,lineId).hide); assertEquals("",data.getPlotInfo(sid,sharedId).hide);
    assertNotNull(data.getValue(SectionReferenceRepository.key(sid,privateId)));
    assertArrayEquals(before,LegacySketchJournalFixture.read(drawing("oldp"))); assertFalse(drawing("newp").exists());
    assertArrayEquals(new byte[]{1,2,3},LegacySketchJournalFixture.read(photo)); // The frozen source file retains its original name.
    // Reopen through the production point reader, not just a byte comparison.
    try (DataInputStream input=ProjectDrawings.open(drawing("newp").getPath())) {
      int version=DrawingIO.skipTdrHeader(input); assertEquals('N',input.read()); input.readInt();
      assertEquals('P',input.read()); DrawingPointPath ordinary=DrawingPointPath.loadDataStream(version,input,0,0);
      assertNotNull(ordinary); assertEquals(10,ordinary.cx,0); assertEquals(20,ordinary.cy,0);
      assertEquals('P',input.read()); DrawingPointPath placement=DrawingPointPath.loadDataStream(version,input,0,0);
      assertNotNull(placement); assertTrue(placement.getOption("-scrap").contains("xs-A-newp"));
    }
  }
  @Test public void originChangesPreserveStrokesAndExistingSectionAdjustment() throws Exception {
    DBlock leg=new DBlock("A","B",10,90,15,0,1,BlockType.MAIN_LEG,0);
    assertTrue(data.insertDBlockShot(sid,leg)>=0);
    TDNum number=new TDNum(data.selectAllShots(sid,TDStatus.NORMAL),"B",0,null); NumStation old=number.getStation("A"); assertNotNull(old);
    for (int type : new int[]{(int)PlotType.PLOT_EXTENDED,(int)PlotType.PLOT_PROJECTED}) {
      SketchDraft create=SketchManagementFixtures.draft("type"+type); create.projected=type==PlotType.PLOT_PROJECTED; create.azimuth=45;
      SketchSummary sketch=service.create(create);
      write(sketch.plan,name+"-xs-A"); write(sketch.profile,name+"-xs-A");
      service.edit(edit(sketch,sketch.name,"B"));
      assertEquals("B",service.find(sketch.id()).origin());
      assertItems(SketchManagementFixtures.drawing(name+"-"+sketch.plan.name,1,name+"-xs-A",(float)(20*old.e),(float)(20*old.s),"B"),sketch.plan);
      assertItems(SketchManagementFixtures.drawing(name+"-"+sketch.profile.name,type,name+"-xs-A",(float)(20*old.h),(float)(20*old.v),"B"),sketch.profile);
    }
  }
}
