package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.SketchCutover;
import com.topodroid.store.SketchSaveQueue;
import com.topodroid.store.StoreException;
import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA, TestFeatures.Feature.DRAWING})
public class SketchPersistenceInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private ProjectStore store;
  private DrawingCommandManager manager;
  private long plotId;

  @Before public void openPlot() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Demo");
    File directory = new File(TDPath.getSurveyDir("Demo"));
    store = ProjectStore.open(new File(directory, ProjectStore.FILE_NAME));
    SketchCutover.run(store, new File(directory, "tdr"), "Demo", () -> {}, null);
    // The Demo profile is an existing plot with no drawing file.
    for (PlotInfo plot : TopoDroidApp.mData.selectAllPlots(sid))
      if (com.topodroid.types.PlotType.isProfile(plot.type)) plotId = plot.id;
    assertTrue(plotId > 0);
    manager = new DrawingCommandManager(DrawingSurface.DRAWING_PROFILE, "profile");
    manager.loadSketchRows(store, plotId, "Demo");
  }

  @After public void close() { if (store != null) store.close(); }

  private long scalar(String sql) {
    try (Cursor c = store.db().rawQuery(sql, null)) { assertTrue(c.moveToFirst()); return c.getLong(0); }
  }
  private int live() { return (int)scalar("SELECT count(*) FROM sketch_item WHERE deleted=0 AND plot_id=" + plotId); }

  @Test public void editingAnOpenMarkerAfterARenameKeepsItsStationIdentity() throws Exception {
    DrawingStationUser marker=new DrawingStationUser("Old marker",12,34,1,0);
    manager.addUserStation(marker);
    manager.saveSketchRows(store);
    long owner=scalar("SELECT link_station_id FROM sketch_item WHERE id="+marker.itemId());
    long stamp=scalar("SELECT local_seq FROM sketch_item WHERE id="+marker.itemId());
    TopoDroidApp.mData.remapStationNames(TopoDroidApp.mData.getSurveyId("Demo"),
        java.util.Collections.singletonList(new StationMap("Old marker","New marker")));
    manager.saveSketchRows(store);
    assertEquals(stamp,scalar("SELECT local_seq FROM sketch_item WHERE id="+marker.itemId()));
    marker.cx+=5;
    manager.saveSketchRows(store);
    assertEquals(owner,scalar("SELECT link_station_id FROM sketch_item WHERE id="+marker.itemId()));
    assertEquals(0,scalar("SELECT count(*) FROM station WHERE label='Old marker'"));
    DrawingCommandManager reopened=new DrawingCommandManager(DrawingSurface.DRAWING_PROFILE,"profile");
    reopened.loadSketchRows(store,plotId,"Demo");
    java.util.List<com.topodroid.store.SketchPersistence.Capture> frame=reopened.captureSketch();
    assertEquals(1,frame.size());
    DrawingStationUser visible=(DrawingStationUser)frame.get(0).object;
    assertEquals("New marker",visible.name());
    assertEquals(17f,visible.cx,0f);
    long before=seq();
    reopened.saveSketchRows(store);
    assertEquals(before,seq());
  }
  private long seq() { return scalar("SELECT value FROM meta WHERE key='local_seq'"); }
  private DrawingLinePath addLine(int y) {
    DrawingLinePath line = new DrawingLinePath(BrushManager.getLineWallIndex(), 0);
    line.addStartPoint(0, y);
    for (int x = 10; x <= 100; x += 10) line.addPoint(x, y);
    manager.addCommand(line);
    return line;
  }

  @Test public void eraseUndoRedoReuseTheOriginalIdentity() throws Exception {
    DrawingLinePath line = addLine(0);
    manager.saveSketchRows(store);
    long id = line.itemId(), seq = seq();
    assertTrue(id > 0);
    EraseCommand erase = new EraseCommand();
    manager.deletePath(line, erase);
    erase.completeCommand();
    manager.addEraseCommand(erase);
    manager.saveSketchRows(store);
    assertEquals(0, live());
    manager.undo();
    manager.saveSketchRows(store);
    assertEquals(1, live());
    assertEquals(id, scalar("SELECT id FROM sketch_item WHERE deleted=0 AND plot_id=" + plotId));
    manager.redo();
    manager.saveSketchRows(store);
    assertEquals(0, live());
    assertEquals(seq + 3, seq());
  }

  @Test public void eraserSplitsLineAndUndoRestoresOriginalAndTombstonesPieces() throws Exception {
    DrawingLinePath line = addLine(0);
    manager.saveSketchRows(store);
    EraseCommand erase = new EraseCommand();
    assertTrue(manager.eraseAt(50, -2, 50, 2, 1, erase, Drawing.FILTER_LINE, 2));
    erase.completeCommand();
    manager.addEraseCommand(erase);
    manager.saveSketchRows(store);
    assertEquals(2, live());
    assertEquals(1, scalar("SELECT deleted FROM sketch_item WHERE id=" + line.itemId()));
    manager.undo();
    manager.saveSketchRows(store);
    assertEquals(1, live());
    assertEquals(0, scalar("SELECT deleted FROM sketch_item WHERE id=" + line.itemId()));
    assertEquals(2, scalar("SELECT count(*) FROM sketch_item WHERE deleted=1 AND plot_id=" + plotId));
  }

  @Test public void movingAPointRestylingALineAndErasingAnAreaChangeOnlyThoseThreeRows() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    try (com.topodroid.store.ProjectRegistry.Connection project = TopoDroidApp.mData.db(sid)) {
      PlotInfo plot = TopoDroidApp.mData.getPlotInfo(sid,"mainp");
      DrawingCommandManager kitchen = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      kitchen.openSketch(project.store,plot.id,"Kitchen");
      DrawingPointPath point = null;
      DrawingLinePath line = null;
      DrawingAreaPath area = null;
      for (Scrap scrap : kitchen.getScraps()) for (ICanvasCommand command : scrap.mCurrentStack) {
        if (command.getClass() == DrawingPointPath.class) point = (DrawingPointPath)command;
        if (command instanceof DrawingLinePath) line = (DrawingLinePath)command;
        if (command instanceof DrawingAreaPath) area = (DrawingAreaPath)command;
      }
      assertNotNull(point); assertNotNull(line); assertNotNull(area);
      long sequence;
      try (Cursor c = project.database.rawQuery("SELECT value FROM meta WHERE key='local_seq'",null)) {
        assertTrue(c.moveToFirst()); sequence = c.getLong(0);
      }
      point.shiftBy(8,5);
      int wall = BrushManager.getLineWallIndex();
      line.setLineType(line.mLineType == wall ? BrushManager.getLineIndexByThName("user") : wall);
      EraseCommand erase = new EraseCommand();
      kitchen.deletePath(area,erase);
      erase.completeCommand(); kitchen.addEraseCommand(erase);
      // Simulate an editing tool that forgot to notify the autosave timer.
      kitchen.closeSketch();
      java.util.Set<Long> changed = new java.util.HashSet<>();
      try (Cursor c = project.database.rawQuery("SELECT id,deleted FROM sketch_item WHERE local_seq>?",
          new String[]{Long.toString(sequence)})) {
        while (c.moveToNext()) {
          changed.add(c.getLong(0));
          assertEquals(c.getLong(0) == area.itemId() ? 1 : 0,c.getInt(1));
        }
      }
      assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(point.itemId(),line.itemId(),area.itemId())),changed);
    }
  }

  @Test public void failedSavePreservesBaselineAndRetriesNewAndEditedRows() throws Exception {
    DrawingLinePath first = addLine(0);
    manager.saveSketchRows(store);
    long seq = seq(), rev = store.revision();
    DrawingLinePath second = addLine(25);
    first.setOptions("-test edited");
    store.db().execSQL("CREATE TEMP TRIGGER reject_stroke BEFORE INSERT ON sketch_item"
        + " BEGIN SELECT RAISE(ABORT,'injected stroke failure'); END");
    try { manager.saveSketchRows(store); fail(); }
    catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected stroke failure")); }
    assertEquals(0, second.itemId());
    assertEquals(seq, seq()); assertEquals(rev, store.revision());
    store.db().execSQL("DROP TRIGGER reject_stroke");
    manager.saveSketchRows(store);
    assertEquals(seq + 2, seq());
    assertTrue(second.itemId() > 0);
    manager.saveSketchRows(store);
    assertEquals(seq + 2, seq());
  }

  @Test public void legacyBackupReplacesRowsAtomicallyAndPreservesTheFile() throws Exception {
    DrawingLinePath first = addLine(3);
    manager.saveSketchRows(store);
    File backup = new File(QaFixtureRule.root(),"profile.tdr.bck2");
    byte[] bytes = SketchManagementFixtures.drawing("Demo-profile",(int)com.topodroid.types.PlotType.PLOT_EXTENDED,"Demo-xx0",0,0,"1");
    ProjectDumpFixtures.write(backup,bytes);
    store.db().execSQL("CREATE TEMP TRIGGER reject_restore BEFORE INSERT ON sketch_item BEGIN SELECT RAISE(ABORT,'injected restore failure'); END");
    try { ProjectDrawings.restoreBackup(store,plotId,backup); fail("Expected injected failure"); }
    catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected restore")); }
    assertEquals(1,live());
    assertEquals(0,scalar("SELECT deleted FROM sketch_item WHERE id="+first.itemId()));
    store.db().execSQL("DROP TRIGGER reject_restore");
    ProjectDrawings.restoreBackup(store,plotId,backup);
    assertEquals(1,scalar("SELECT deleted FROM sketch_item WHERE id="+first.itemId()));
    java.util.List<com.topodroid.store.TdrCodec.Item> expected = com.topodroid.store.TdrCodec.split(bytes).items;
    try (Cursor rows = store.db().rawQuery("SELECT data,link_photo_id,link_audio_id,"+com.topodroid.store.SketchNameLinks.READ_COLUMNS
        +" FROM sketch_item_resolved WHERE deleted=0 AND plot_id=? ORDER BY scrap,ord,uuid",
        new String[]{Long.toString(plotId)})) {
      for (com.topodroid.store.TdrCodec.Item item : expected) {
        assertTrue(rows.moveToNext());
        byte[] stored = rows.getBlob(0);
        com.topodroid.store.TdrCodec.Item canonical=com.topodroid.store.SketchNameLinks.restore(
            new com.topodroid.store.TdrCodec.Item(item.codec,item.scrap,stored),rows,3);
        assertArrayEquals(item.mediaBytes(0),canonical.data);
        assertEquals(item.kind == 'Y' ? item.mediaId() : 0,rows.getLong(1));
        assertEquals(item.kind == 'Z' ? item.mediaId() : 0,rows.getLong(2));
        assertArrayEquals(item.data,canonical.mediaBytes(rows.getLong(1) + rows.getLong(2)));
      }
      assertFalse(rows.moveToNext());
    }
    assertArrayEquals(bytes,LegacySketchJournalFixture.read(backup));
  }

  @Test public void editsDuringACommitStayDirtyForTheNextSave() throws Exception {
    CountDownLatch captured = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger();
    com.topodroid.store.SketchPersistence baseline = com.topodroid.store.SketchPersistence.load(
        store, plotId, com.topodroid.util.TDVersion.compatCode(), (id, item, asset) -> { throw new AssertionError(); });
    SketchSaveQueue.Session session = store.sketchSaves().open(plotId, () -> {
      java.util.List<com.topodroid.store.SketchPersistence.Capture> frame = manager.captureSketch();
      if (calls.incrementAndGet() == 1) {
        captured.countDown();
        try { if (!release.await(4, TimeUnit.SECONDS)) throw new java.io.IOException("Test release timed out"); }
        catch (InterruptedException e) { throw new java.io.IOException(e); }
      }
      baseline.reconcile(store, frame);
    });
    addLine(0); session.changed();
    try {
      assertTrue(captured.await(3, TimeUnit.SECONDS));
      addLine(25); session.changed();
      assertEquals(0, live());
    } finally { release.countDown(); }
    session.flush();
    assertEquals(2, live());
    assertEquals(2, calls.get());
  }

  @Test public void restoringADrawingFromBeforeASurveyRenameKeepsItsSection() throws Exception {
    DataHelper data=TopoDroidApp.mData;
    long sid=data.getSurveyId("Demo");
    long section=data.insertPlot(sid,-1,"xs-K",0,0,"K","",0,0,1,0,0,"","",0);
    String profile=data.getPlotInfo(sid,plotId).name;
    byte[] wire=SketchManagementFixtures.drawing("Old-Trip-"+profile,2,"Old-Trip-xs-K",0,0,"K");
    File backup=new File(QaFixtureRule.root(),"original-profile.tdr.bck");
    ProjectDumpFixtures.write(backup,wire);
    ProjectDrawings.restoreBackup(store,plotId,backup);
    assertEquals(2,scalar("SELECT count(*) FROM sketch_item_live WHERE plot_id="+plotId+" AND link_plot_id="+section));
    assertEquals(1,scalar("SELECT count(*) FROM sketch_item_resolved WHERE kind=80 AND section_name='xs-K' AND survey_name='Demo' AND link_plot_qualified=1"));
    assertArrayEquals(wire,LegacySketchJournalFixture.read(backup));
    // A drawing can also have an old header and a section token that already uses the current prefix.
    long other=data.insertPlot(sid,-1,"pairp",1,0,"K","",0,0,1,0,0,"","",0);
    byte[] mixed=SketchManagementFixtures.drawing("Old-Trip-pairp",1,"Demo-xs-K",0,0,"K");
    com.topodroid.store.SketchImport.importPlot(store,other,"pairp.tdr",mixed);
    assertEquals(2,scalar("SELECT count(*) FROM sketch_item_live WHERE plot_id="+other+" AND link_plot_id="+section));
  }
}
