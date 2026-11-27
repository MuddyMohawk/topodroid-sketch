package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDStatus;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.File;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static com.topodroid.TDX.FoundationFolderInstrumentedTest.*;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures({TestFeatures.Feature.DATA,TestFeatures.Feature.DRAWING})
public class FoundationChangeInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  static List<String> versionedTables(SQLiteDatabase db) {
    List<String> tables = new ArrayList<>();
    try (Cursor c = db.rawQuery("SELECT name FROM sqlite_schema WHERE type='table' AND EXISTS "
        +"(SELECT 1 FROM pragma_table_info(sqlite_schema.name) WHERE name='local_seq') ORDER BY name",null)) {
      while (c.moveToNext()) tables.add(c.getString(0));
    }
    assertTrue(tables.contains("station") && tables.contains("sketch_item") && tables.contains("asset"));
    return tables;
  }

  private static final class Changes {
    final ProjectStore store;
    final List<String> tables;
    long revision, sequence;
    Changes(ProjectStore project) {
      store = project;
      tables = versionedTables(store.db());
      mark();
    }
    void mark() {
      revision = store.revision();
      sequence = meta(store,"local_seq");
    }
    void expect(String operation,String... expected) {
      Set<String> actual = new TreeSet<>();
      for (String table : tables) {
        try (Cursor c = store.db().rawQuery("SELECT id FROM "+table+" WHERE local_seq>?",
            new String[]{Long.toString(sequence)})) {
          while (c.moveToNext()) actual.add(table+"/"+c.getLong(0));
        }
      }
      assertEquals(operation,new TreeSet<>(Arrays.asList(expected)),actual);
      assertTrue(operation,store.revision()>revision && meta(store,"local_seq")>sequence);
      mark();
    }
  }

  @Test public void eachFieldEditStampsExactlyItsRowsAndViewingIsReadOnly() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    long sid = folders.importAsset("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long revision,sequence;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      Changes changes = new Changes(p.store);
      long shot = data.insertDistoXShot(sid,-1,3,40,5,0,1,0,"02:00:00:00:00:01",5);
      changes.expect("take an instrument shot","shot/"+shot);
      data.editShotMeasurement(sid,data.selectShot(shot,sid),4,42,6,false);
      long original = number(p.database,"SELECT id FROM shot_original_live WHERE shot_id="+shot);
      changes.expect("correct the instrument reading","shot/"+shot,"shot_original/"+original);
      long middle = data.insertManualShotAt(sid,shot,1700000000,0,2,12,1,0,0,0,0,0,1);
      changes.expect("insert before another shot","shot/"+middle);
      data.updateShotName(middle,sid,"A","NewEndpoint");
      long station = number(p.database,"SELECT id FROM station_live WHERE label='NewEndpoint'");
      changes.expect("assign an existing and a new station","shot/"+middle,"station/"+station);
      assertTrue(data.insertStation(sid,"B","revised comment",0,"",""));
      long details = number(p.database,"SELECT id FROM stations_live WHERE name='B'");
      changes.expect("edit a station comment","stations/"+details);
      long fixed = data.insertFixed(sid,-1,"NewEndpoint",2,4,6,8,"location",0,2,.1,.2);
      changes.expect("add a fixed point","fixed/"+fixed);
      data.updateFixedStatus(fixed,sid,TDStatus.DELETED);
      changes.expect("delete a fixed point","fixed/"+fixed);
      assertEquals(TDStatus.DELETED,number(p.database,"SELECT status FROM fixed_live WHERE id="+fixed));
      long replacement = data.insertFixed(sid,-1,"NewEndpoint",2,4,6,8,"new location",0,2,.1,.2);
      changes.expect("replace a deleted fix","fixed/"+fixed,"fixed/"+replacement);
      assertEquals(1,number(p.database,"SELECT deleted FROM fixed WHERE id="+fixed));
      long plot = data.insertPlot(sid,-1,"trialp",PlotType.PLOT_PLAN,0,"A","",0,0,1,0,0,"","",0);
      changes.expect("create a plot","plot/"+plot);
      data.updatePlotName(sid,plot,"reviewp");
      changes.expect("rename a plot","plot/"+plot);

      // Use an existing drawing so its first stroke and initial drawing header are already durable.
      long plan = data.getPlotInfo(sid,"mainp").id;
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      manager.loadSketchRows(p.store,plan,"Kitchen");
      DrawingLinePath stroke = wall(manager);
      manager.saveSketchRows(p.store);
      String item = "sketch_item/"+stroke.itemId();
      changes.expect("draw",item);
      EraseCommand erase = new EraseCommand();
      manager.deletePath(stroke,erase);
      erase.completeCommand();
      manager.addEraseCommand(erase);
      manager.saveSketchRows(p.store);
      changes.expect("erase",item);
      assertEquals(1,number(p.database,"SELECT deleted FROM sketch_item WHERE id="+stroke.itemId()));
      manager.undo();
      manager.saveSketchRows(p.store);
      changes.expect("undo erase",item);
      assertEquals(0,number(p.database,"SELECT deleted FROM sketch_item WHERE id="+stroke.itemId()));
      File staged = new File(QaFixtureRule.root(),"capture.jpg");
      long photo = 80;
      long existing = number(p.database,"SELECT asset_id FROM photo_live WHERE format="+PhotoInfo.FORMAT_JPEG+" AND asset_id IS NOT NULL LIMIT 1");
      copyFile(new AssetStore(p.store).file(existing),staged);
      assertTrue(SurveyAssets.savePhoto(sid,photo,shot,"capture","2026.01.01","",0,"",MediaInfo.TYPE_SHOT,PhotoInfo.FORMAT_JPEG,staged.getPath()));
      long asset = number(p.database,"SELECT asset_id FROM photo_live WHERE id="+photo);
      changes.expect("attach a shot photo","photo/"+photo,"asset/"+asset);
      SurveyAssets.writeNote("Kitchen","entry note",false);
      changes.expect("edit survey notes","survey/1");
      assertTrue(data.updateSurveyDeclination(sid,3.25));
      changes.expect("change the project declination","survey/1");
      revision = changes.revision;
      sequence = changes.sequence;
      DrawingCommandManager viewer = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"Kitchen-mainp");
      viewer.openSketch(p.store,plan,"Kitchen");
      try {
        assertFalse(data.selectSurveyShots(sid).isEmpty());
        SketchSerializationInstrumentedTest.render(viewer);
        viewer.saveSketchRows(p.store);
      } finally { viewer.closeSketch(); }
    }
    data.closeDatabase();
    folders.open();
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(TopoDroidApp.mData.getSurveyId("Kitchen"))) {
      assertEquals(revision,p.store.revision());
      assertEquals(sequence,meta(p.store,"local_seq"));
    }
  }
}
