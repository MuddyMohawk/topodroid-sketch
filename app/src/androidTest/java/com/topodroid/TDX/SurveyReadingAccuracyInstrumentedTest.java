package com.topodroid.TDX;

import static org.junit.Assert.*;

import androidx.test.platform.app.InstrumentationRegistry;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.inport.ParserShot;
import com.topodroid.inport.QaCompassParser;
import com.topodroid.num.NumStation;
import com.topodroid.num.TDNum;
import com.topodroid.prefs.TDSetting;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.ProjectRegistry;
import com.topodroid.store.ProjectStore;
import com.topodroid.store.StoreException;
import com.topodroid.store.TdrCodec;
import com.topodroid.types.LegType;
import com.topodroid.types.PlotType;
import com.topodroid.util.TDStatus;
import com.topodroid.util.TDUtil;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(QaJUnit4.class)
@TestTier(TestTier.Tier.FAST)
@QaFixtureRule.Database
@TestFeatures({TestFeatures.Feature.EXCHANGE, TestFeatures.Feature.DATA})
public class SurveyReadingAccuracyInstrumentedTest
{
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();
  private DataHelper data;
  private long sid;
  private SurveyInfo info;
  private static final String NAME = "field_accuracy";

  @Before public void createSurvey() {
    data = TopoDroidApp.mData;
    sid = data.setSurvey(NAME, SurveyInfo.DATAMODE_NORMAL);
    info = data.selectSurveyInfo(sid);
    TDSetting.mUnitLength = TDUtil.M2FT;
    TDSetting.mUnitAngle = 1;
    TDSetting.mCsvSeparator = ',';
    TDSetting.mLRUDcount = false;
    // The field DAT projects every eligible splay onto both the vertical and horizontal axes.
    TDSetting.mLRUDhorizontal = 90;
    TDSetting.mLRUDvertical = 0;
    TDSetting.mOrthogonalLRUD = TDSetting.mSwapLR = false;
  }

  private List<String[]> fixtureRows(String name) throws Exception {
    List<String[]> rows = new ArrayList<>();
    try (BufferedReader r = new BufferedReader(new InputStreamReader(
        InstrumentationRegistry.getInstrumentation().getContext().getAssets()
            .open("fixtures/survey_readings/" + name + ".tsv"), "UTF-8"))) {
      r.readLine();
      String line;
      while ((line = r.readLine()) != null) rows.add(line.split("\t", -1));
    }
    return rows;
  }

  // Use stored rows, including historically deleted heads with active repeats.
  private void seed(List<String[]> rows) {
    seedProject(sid, NAME, rows);
  }

  private void seedProject(long projectId, String name, List<String[]> rows) {
    try (ProjectRegistry.Connection project = data.db(projectId)) {
      assertNotNull(project.store);
      File databaseFile = new File(project.database.getPath());
      assertEquals(ProjectStore.FILE_NAME, databaseFile.getName());
      assertEquals(name, databaseFile.getParentFile().getName());
      project.store.write(tx -> {
        SQLiteDatabase db = tx.db();
        String key = com.topodroid.store.ShotOrder.append(db);
        for (String[] r : rows) {
          DataHelper.rowInsert(tx,"shot",FixtureRows.values(
              "id,fStation,tStation,distance,bearing,clino,leg,status,extend,flag,address,comment,ord",
              Long.parseLong(r[0]),r[1],r[2],Double.parseDouble(r[3]),Double.parseDouble(r[4]),Double.parseDouble(r[5]),
              Integer.parseInt(r[6]),Integer.parseInt(r[7]),Integer.parseInt(r[8]),Integer.parseInt(r[9]),device(r),"",key));
          key = com.topodroid.store.OrderKey.after(key);
        }
        return null;
      });
    }
  }

  @Test public void reversedIdentitiesPreserveEveryReadingAndExportAfterReopen() throws Exception {
    List<String[]> shots = fixtureRows("shots");
    for (String[] row : shots) row[0] = Integer.toString(10000 - Integer.parseInt(row[0]));
    seed(shots);
    reopen();
    TDSetting.mLoopClosure = TDSetting.LOOP_NONE;
    TDNum geometry = new TDNum(data.selectSurveyShots(sid), "S01", 0, null);
    assertStationVector(geometry, "S15", "S17", -.77432, 1.85047, .64874);
    assertCompassTraverse();
    assertProcessedCsv();
    List<String[]> raw = csv(true);
    assertEquals(shots.size(), raw.size());
    for (int i = 0; i < raw.size(); ++i) {
      assertEquals(shots.get(i)[0], raw.get(i)[0]);
      assertEquals(shots.get(i)[7], raw.get(i)[16]);
    }
  }

  private static String device(String[] row) { return "02:00:00:00:00:0" + row[10]; }

  private String dat(boolean splays) {
    TDSetting.mCompassSplays = splays;
    StringWriter out = new StringWriter();
    assertEquals(1, TDExporter.exportSurveyAsDat(new BufferedWriter(out), sid, data, info, NAME, ""));
    return out.toString();
  }

  private List<String[]> csv(boolean raw) {
    StringWriter out = new StringWriter();
    BufferedWriter writer = new BufferedWriter(out);
    assertEquals(1, raw ? TDExporter.exportSurveyAsRawCsv(writer, sid, data, info, NAME)
                        : TDExporter.exportSurveyAsCsv(writer, sid, data, info, NAME));
    List<String[]> rows = new ArrayList<>();
    for (String line : out.toString().split("\r?\n")) {
      if (!line.isEmpty() && !line.startsWith("#")) rows.add(line.split(",", -1));
    }
    return rows;
  }

  private static List<String[]> datTraverse(String dat) {
    List<String[]> rows = new ArrayList<>();
    String body = dat.substring(dat.indexOf("FROM TO "));
    for (String line : body.split("\r?\n")) {
      if (line.trim().isEmpty() || line.startsWith("FROM TO ") || line.contains("#|LS#")) continue;
      String[] fields = line.trim().split("\\s+");
      if (!fields[0].equals(fields[1]) || Double.parseDouble(fields[2]) != 0) rows.add(fields);
    }
    return rows;
  }

  @Test public void processedCsvMatchesEveryTraverseLeg() throws Exception {
    seed(fixtureRows("shots"));
    assertProcessedCsv();
  }

  private void assertProcessedCsv() throws Exception {
    List<String[]> expected = fixtureRows("traverse");
    List<String[]> expectedSplays = activeSplays(fixtureRows("shots"));
    int legs = 0, splays = 0;
    for (String[] row : csv(false)) {
      if (row[0].equals("-") || row[1].equals("-")) {
        String[] source = expectedSplays.get(splays++);
        assertEquals(source[1]+"@"+NAME,row[0]);
        assertEquals("-",row[1]);
        assertEquals(Double.parseDouble(source[3])*TDUtil.M2FT,Double.parseDouble(row[2]),.0051);
        assertEquals(Double.parseDouble(source[4]),Double.parseDouble(row[3]),.0501);
        assertEquals(Double.parseDouble(source[5]),Double.parseDouble(row[4]),.0501);
        continue;
      }
      String[] ref = expected.get(legs++);
      assertEquals(ref[0] + "@" + NAME, row[0]);
      assertEquals(ref[1] + "@" + NAME, row[1]);
      assertArrayEquals(ref[0] + " to " + ref[1], Arrays.copyOfRange(ref, 2, 5), Arrays.copyOfRange(row, 2, 5));
    }
    assertEquals(21, legs);
    assertEquals(144, splays);
  }

  @Test public void compassDatMatchesEveryTraverseLegAndPassageDimension() throws Exception {
    seed(fixtureRows("shots"));
    assertCompassTraverse();
  }

  // Retain production exports on the test device for independent processing in desktop Compass.
  private static void retainDat(String name, String payload) throws Exception {
    java.io.File dir = InstrumentationRegistry.getInstrumentation().getTargetContext().getExternalFilesDir(null);
    try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, name))) {
      out.write(payload.getBytes("UTF-8"));
    }
  }

  private static com.topodroid.c3in.ParserDat viewDat(String file) throws Exception {
    return new com.topodroid.c3in.ParserDat(null,
        new InputStreamReader(new java.io.ByteArrayInputStream(file.getBytes("UTF-8")), "UTF-8"), "check");
  }

  private void assertCompassTraverse() throws Exception {
    List<String[]> expected = fixtureRows("traverse");
    for (boolean splays : new boolean[]{false, true}) {
      String payload = dat(splays);
      retainDat(splays ? "field-splays.dat" : "field.dat", payload);
      com.topodroid.c3in.ParserDat viewer = viewDat(payload);
      assertEquals(21, viewer.getShotNumber());
      assertEquals(50.74569, viewer.getCaveLength(), .0051 * .3048 * 21);
      List<String[]> rows = datTraverse(payload);
      assertEquals(21, rows.size());
      for (int i = 0; i < rows.size(); ++i) {
        String[] ref = expected.get(i), row = rows.get(i);
        assertArrayEquals(Arrays.copyOf(ref, 3), Arrays.copyOf(row, 3));
        assertArrayEquals(Arrays.copyOfRange(ref, 5, 9), Arrays.copyOfRange(row, 5, 9));
        assertArrayEquals(new String[]{ref[9],ref[10],ref[11],ref[12]}, new String[]{row[3],row[4],row[9],row[10]});
      }
    }
  }

  @Test public void compassRoundTripPreservesEachFieldSplay() throws Exception {
    List<String[]> shots = fixtureRows("shots");
    seed(shots);
    assertCompassSplays(shots);
  }

  private static List<String[]> activeSplays(List<String[]> shots) {
    List<String[]> splays = new ArrayList<>();
    for (String[] r : shots) if (!r[1].isEmpty() && r[2].isEmpty() && r[7].equals("0")) splays.add(r);
    return splays;
  }

  private void assertCompassSplays(List<String[]> shots) throws Exception {
    List<String[]> splays = activeSplays(shots);
    assertEquals(21, QaCompassParser.parse(dat(false)).size());
    int count = 0, legs = 0;
    for (ParserShot shot : QaCompassParser.parse(dat(true))) {
      if (!shot.to.isEmpty()) { ++legs; continue; }
      String[] ref = splays.get(count++);
      assertEquals(ref[1], shot.from);
      assertEquals(Double.parseDouble(ref[3]), shot.len, .0051 * .3048);
      assertEquals(Double.parseDouble(ref[4]), shot.ber, .0501);
      assertEquals(Double.parseDouble(ref[5]), shot.cln, .0501);
    }
    assertEquals(21, legs);
    assertEquals(144, count);
  }

  private void reopen() {
    data.closeDatabase();
    data = new DataHelper(InstrumentationRegistry.getInstrumentation().getTargetContext());
    TopoDroidApp.mData = data;
  }

  @Test public void rawCsvAfterProcessedExportAndReopenPreservesAll324StoredRows() throws Exception {
    List<String[]> shots = fixtureRows("shots");
    seed(shots);
    csv(false);
    dat(true);
    reopen();
    assertRawShots(shots);
  }

  @Test public void rawCsvAfterNativeArchiveRoundTripPreservesAll324StoredRows() throws Exception {
    List<String[]> shots = fixtureRows("shots");
    seed(shots);
    csv(false);
    dat(true);
    TDInstance.sid = sid;
    TDInstance.survey = NAME;
    TDPath.setSurveyPaths(NAME);
    TopoDroidApp app = (TopoDroidApp) InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
    java.io.File archive = new java.io.File(QaFixtureRule.root(), "field.zip");
    assertTrue(new Archiver().archiveSurvey(app, android.net.Uri.fromFile(archive)));
    data.doDeleteSurvey(sid);
    try (java.io.FileInputStream input = new java.io.FileInputStream(archive)) {
      assertTrue(Archiver.getOkManifest(app, input) >= 0);
    }
    try (java.io.FileInputStream input = new java.io.FileInputStream(archive)) {
      assertTrue(Archiver.unArchive(app, input) >= 0);
    }
    reopen();
    sid = data.getSurveyIdFromName(NAME);
    assertTrue(sid > 0);
    info = data.selectSurveyInfo(sid);
    assertCompassTraverse();
    assertProcessedCsv();
    assertRawShots(shots);
  }

  private void assertRawShots(List<String[]> shots) {
    List<String[]> raw = csv(true);
    assertEquals(324, raw.size());
    for (int i = 0; i < raw.size(); ++i) {
      String[] r = shots.get(i), out = raw.get(i);
      assertArrayEquals(Arrays.copyOf(r, 3), Arrays.copyOf(out, 3));
      for (int j = 3; j <= 5; ++j) assertEquals(Double.parseDouble(r[j]), Double.parseDouble(out[j]), .00001);
      assertArrayEquals(new String[]{device(r), r[8], r[9], r[6], r[7]}, Arrays.copyOfRange(out, 12, 17));
    }
  }

  @Test public void directSharedDatabaseUpgradePreservesFieldSequenceAndBothProcessedExports() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    File root = folders.switchFolder("released-readings");
    ProjectDumpFixtures.unpack(root, ProjectDumpFixtures.asset("fixtures/legacy-workdir-v60.zip"));
    List<String[]> shots = fixtureRows("shots");
    File legacy = new File(root, "distox14.sqlite");
    // Populate a third survey in the released database shape, before the production converter opens it.
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(legacy.getPath(), null, SQLiteDatabase.OPEN_READWRITE)) {
      assertEquals(60, db.getVersion());
      db.beginTransaction();
      try {
        db.execSQL("INSERT INTO surveys(id,name,day,team,comment,declination,init_station,xsections,datamode,extend,created,immutable)"
            + " SELECT 25,?,day,team,comment,0,'S01',xsections,datamode,extend,created,immutable FROM surveys WHERE name='Kitchen'",
            new Object[]{NAME});
        for (String[] r : shots) {
          db.execSQL("INSERT INTO shots(surveyId,id,fStation,tStation,distance,bearing,clino,leg,status,extend,flag,address,comment,"
              + "roll,acceleration,magnetic,dip,type,millis,color) VALUES(25,?,?,?,?,?,?,?,?,?,?,?,'',0,0,0,0,0,0,0)",
              new Object[]{r[0],r[1],r[2],r[3],r[4],r[5],r[6],r[7],r[8],r[9],device(r)});
        }
        db.setTransactionSuccessful();
      } finally { db.endTransaction(); }
    }
    folders.open();
    data = TopoDroidApp.mData;
    assertTrue(data.getSurveyId(NAME) > 0);
    sid = folders.activate(NAME);
    info = data.selectSurveyInfo(sid);
    assertRawShots(shots);
    assertProcessedCsv();
    assertCompassTraverse();
    assertCompassSplays(shots);
  }

  @Test public void reopenedSketchUsesOnlyTheOwningHeadsActiveRepeats() throws Exception {
    seed(fixtureRows("shots"));
    reopen();
    TDSetting.mLoopClosure = TDSetting.LOOP_NONE;
    List<DBlock> blocks = data.selectSurveyShots(sid);
    TDNum num = new TDNum(blocks, "S01", 0, null);
    // Independent mean vectors of the reviewed observation groups, in meters (east, south, down).
    assertStationVector(num, "S15", "S17", -.77432, 1.85047, .64874);
    assertStationVector(num, "S04", "S20", .51420, -1.50873, .08716);
    assertStationVector(num, "S06", "S07", 1.18666, -2.07651, -.59224);
    // Twenty distinct passages plus the separate late observation at shot 322.
    assertEquals(21, num.shotsNr());
    assertEquals(50.74569, num.surveyLength(), .0001);
    SurveyStat stats = data.getSurveyStat(sid, Collections.emptyList());
    assertEquals(21, stats.countLeg);
    assertEquals(20, stats.countStation);
    assertEquals(2, stats.countLoop);
    assertEquals(50.74569, stats.lengthSurvey, .0001);
    assertEquals(254, blocks.size());
    assertEquals(282, data.selectAllShots(sid, TDStatus.NORMAL).size());
  }

  @Test public void exportedPlanStationLabelsRespectDeletedShotBoundaries() throws Exception {
    String[] hidden = row(2,"B","C",30,90,0,0);
    hidden[7] = String.valueOf(TDStatus.DELETED);
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), hidden, row(3,"","",30,90,0,1)));
    long plotId = data.insertPlot(sid,-1,"plan",PlotType.PLOT_PLAN,0,"A","",0,0,1,0,0,"","",0);
    PlotInfo plot = data.getPlotInfo(sid,"plan");
    TDSetting.mAutoStations = true;
    try (ProjectRegistry.Connection project = data.db(sid)) {
      // Include both the correct and the contaminated station positions within the drawing bounds.
      DrawingCommandManager manager = new DrawingCommandManager(DrawingSurface.DRAWING_PLAN,"plan");
      manager.loadSketchRows(project.store, plotId, NAME);
      DrawingLinePath wall = new DrawingLinePath(BrushManager.getLineWallIndex(),0);
      wall.addStartPoint(0,0);
      wall.addPoint(600,300);
      manager.addCommand(wall);
      manager.saveSketchRows(project.store);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      ProjectDrawings.write(project.store, NAME, plot, bytes, true);
      TdrCodec.Drawing exported = TdrCodec.split(bytes.toByteArray());
      assertEquals(2, exported.stations.size());
      for (byte[] record : exported.stations) {
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(record))) {
          assertEquals('X', in.readUnsignedByte());
          DrawingStationName station = DrawingStationName.loadDataStream(exported.version, in);
          assertNotNull(station);
          if ("B".equals(station.getName())) {
            assertEquals(DrawingUtil.toSceneX(10,0), station.cx, .001);
            assertEquals(DrawingUtil.toSceneY(10,0), station.cy, .001);
            return;
          }
        }
      }
      fail("The exported plan must contain station B");
    }
  }

  private static void assertStationVector(TDNum num, String from, String to, double east, double south, double down) {
    NumStation a = num.getStation(from), b = num.getStation(to);
    assertNotNull(from, a);
    assertNotNull(to, b);
    assertArrayEquals(from + " to " + to, new double[]{east,south,down},
        new double[]{b.e - a.e,b.s - a.s,b.v - a.v}, .0001);
  }

  @Test public void unequalBlocksWeightEveryReadingAndKeepSeparateObservations() {
    // 3 forward and 4 reverse readings give 10.06 m. A second named back observation starts a new record.
    seed(Arrays.asList(
        row(1,"A","B",9.96,90,15,0), row(2,"","",10,90,15,1), row(3,"","",10.04,90,15,1),
        row(4,"B","A",10,270,-15,3), row(5,"","",10.06,270,-15,1), row(6,"","",10.12,270,-15,1),
        row(7,"","",10.24,270,-15,1), row(8,"B","A",12,270,-15,3),
        row(9,"A","B",7,90,15,0), row(10,"B","A",8,270,-15,0),
        row(11,"B","",2,15,0,0), row(12,"A","B",9,90,15,3)));
    TDSetting.mUnitLength = 1;
    List<String[]> metric = csv(false);
    assertEquals(6, metric.size());
    assertEquals("10.06", metric.get(0)[2]);
    List<String[]> rows = datTraverse(dat(false));
    assertEquals(5, rows.size());
    assertArrayEquals(new String[]{"A","B","33.01","90.0","15.0"}, Arrays.copyOf(rows.get(0),5));
    assertArrayEquals(new String[]{"39.37","22.97","26.25","29.53"},
        new String[]{rows.get(1)[2],rows.get(2)[2],rows.get(3)[2],rows.get(4)[2]});
  }

  private static String[] row(int id, String from, String to, double length, double bearing, double clino, int leg) {
    return new String[]{String.valueOf(id),from,to,String.valueOf(length),String.valueOf(bearing),
        String.valueOf(clino),String.valueOf(leg),"0","1","0","1"};
  }

  @Test public void manualBackFirstAcrossSplayCountsOnceInEveryView() throws Exception {
    String[] back = row(1,"B","A",10,272,-6,0);
    back[9] = "32";
    seed(Arrays.asList(back, row(2,"B","",2,180,0,0), row(3,"A","B",10,90,4,0)));
    TDSetting.mUnitLength = 1;
    for (boolean splays : new boolean[]{false,true}) {
      String payload = dat(splays);
      if (!splays) retainDat("terminal.dat", payload);
      String terminal = Arrays.stream(payload.split("\\r?\\n")).filter(line -> line.startsWith("B B ")).findFirst().get();
      assertTrue("Terminal dimensions must not create a Compass loop", terminal.endsWith(" -999 -999 #|X#"));
      List<String[]> rows = datTraverse(payload);
      assertEquals(1, rows.size());
      String[] leg = rows.get(0);
      assertArrayEquals(new String[]{"A","B","32.80","90.0","4.0"}, Arrays.copyOf(leg,5));
      assertArrayEquals(new String[]{"272.0","-6.0"}, Arrays.copyOfRange(leg,9,11));
    }
    String[] leg = csv(false).get(0);
    assertArrayEquals(new String[]{"A@" + NAME,"B@" + NAME,"10.00","91.0","5.0"}, Arrays.copyOf(leg,5));
    TDNum sketch = new TDNum(data.selectSurveyShots(sid), "A", 0, null);
    assertEquals(1, sketch.shotsNr());
    assertEquals(9.997, sketch.surveyLength(), .001);
    SurveyStat stats = data.getSurveyStat(sid, Collections.emptyList());
    assertEquals(0, stats.countLoop);
    assertEquals(sketch.surveyLength(), stats.lengthSurvey, .0001);
  }

  @Test public void excludedConnectionsRetainTheirStationsWithoutAddingPassageLoops() {
    String[] surface = row(2,"X","Y",7,0,0,0), duplicate = row(3,"B","A",10,270,0,0);
    surface[9] = "1";
    duplicate[9] = "2";
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), surface, duplicate));
    SurveyStat stats = data.getSurveyStat(sid, Collections.emptyList());
    assertEquals(4, stats.countStation);
    assertEquals(2, stats.countComponent);
    assertEquals(0, stats.countLoop);
    assertEquals(1, stats.countSurface);
    assertEquals(1, stats.countDuplicate);
    assertEquals(10, stats.lengthSurvey, .0001);
  }

  @Test public void editorCollectsMatchingBlanksOnlyUpToTheNextStoredHead() {
    String[] hiddenHead = row(4,"C","D",10,90,0,0);
    hiddenHead[7] = "1";
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), row(2,"","",10,90,0,1),
        row(3,"","",10,90,0,0), hiddenHead, row(5,"","",10,90,0,0), row(6,"C","D",10,90,0,0)));
    DBlock head = data.selectShot(1, sid);
    data.updateShotNameAndData(1, sid, "A", "B", 1, DBlock.FLAG_BACKSHOT, LegType.BACK, "field \"check\"", head);
    assertEquals("field \"check\"", data.selectShot(1, sid).mComment);
    assertTrue(data.selectShot(3, sid).isSecLeg());
    assertTrue(data.selectShot(5, sid).isTypeBlank());
    assertTrue(data.selectShot(6, sid).isMainLeg());
  }

  @Test public void reverseOnlyLegAndRealClosureSurviveInSketchAndExports() {
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), row(2,"B","A",10,270,0,3),
        row(3,"B","C",10,0,0,3), row(4,"C","A",10,225,0,0)));
    TDNum sketch = new TDNum(data.selectSurveyShots(sid), "A", 0, null);
    assertEquals(3, sketch.shotsNr());
    assertEquals(30, sketch.surveyLength(), .0001);
    assertEquals(1, data.getSurveyStat(sid, Collections.emptyList()).countLoop);
    assertEquals(3, csv(false).size());
    assertEquals(3, datTraverse(dat(false)).size());
  }

  @Test public void unequalRepeatCountsRetainBothDirectionsAcrossNorth() throws Exception {
    seed(Arrays.asList(row(1,"A","B",10,357,10,0), row(2,"","",10,357,10,1),
        row(3,"","",10,357,10,1), row(5,"B","A",10,181,-2,3)));
    String payload = dat(false);
    retainDat("across-north.dat", payload);
    List<String[]> file = datTraverse(payload);
    assertEquals(1, file.size());
    assertArrayEquals(new String[]{"357.0","10.0"}, Arrays.copyOfRange(file.get(0),3,5));
    assertArrayEquals(new String[]{"181.0","-2.0"}, Arrays.copyOfRange(file.get(0),9,11));
    assertArrayEquals(new String[]{"359.0","6.0"}, Arrays.copyOfRange(csv(false).get(0),3,5));
    ParserShot parsed = QaCompassParser.parse(payload).get(0);
    assertEquals(359, parsed.ber, .001);
    assertEquals(6, parsed.cln, .001);
  }

  @Test public void oneEndedBackCheckStaysASplayAndNeverAddsLength() {
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), row(2,"B","",10,270,0,3)));
    assertEquals(1, datTraverse(dat(true)).size());
    assertTrue(dat(true).contains("#|LS#"));
    assertEquals("-", csv(false).get(1)[1]);
    TDNum sketch = new TDNum(data.selectSurveyShots(sid), "A", 0, null);
    assertEquals(1, sketch.shotsNr());
    assertEquals(10, sketch.surveyLength(), .0001);
  }

  @Test public void markingDeletingAndRestoringBacksightUpdatesEveryOutput() {
    seed(Arrays.asList(row(1,"A","B",10,90,0,0), row(2,"B","A",12,270,0,0)));
    assertTraverse(2, 22);
    data.updateShotLegFlag(2, sid, 3, DBlock.FLAG_BACKSHOT);
    assertTraverse(1, 11);
    data.deleteShotSelection(sid, Collections.singletonList(data.selectShot(2,sid)), TDStatus.DELETED, true);
    assertTraverse(1, 10);
    data.undeleteShot(2, sid);
    reopen();
    assertTraverse(1, 11);
  }

  private void assertTraverse(int count, double metres) {
    TDSetting.mUnitLength = 1;
    TDNum sketch = new TDNum(data.selectSurveyShots(sid), "A", 0, null);
    assertEquals(count, sketch.shotsNr());
    assertEquals(metres, sketch.surveyLength(), .0001);
    List<String[]> csvRows = csv(false), datRows = datTraverse(dat(false));
    assertEquals(count, csvRows.size());
    assertEquals(count, datRows.size());
    double csvTotal = 0, datTotal = 0;
    for (String[] r : csvRows) csvTotal += Double.parseDouble(r[2]);
    for (String[] r : datRows) datTotal += Double.parseDouble(r[2]) * .3048;
    assertEquals(metres, csvTotal, .005 * count);
    assertEquals(metres, datTotal, .0051 * .3048 * count);
  }

  @Test public void directDatViewerCombinesBacksightsAndHonorsLengthFlags() throws Exception {
    String file = "Test\nSURVEY NAME: Test\nDECLINATION: 2 FORMAT: DDDDLUDRLADadBF\n"
        + "FROM TO LENGTH BEARING INC LEFT UP DOWN RIGHT AZM2 INC2 FLAGS COMMENTS\n"
        + "A B 10 90 4 -9 -9 -9 -9 272 -6\nB A 10 270 0 -9 -9 -9 -9 -999 -999 #|L#\n"
        + "B wall 8 0 0 -9 -9 -9 -9 -999 -999 #|S#\nB C 3 0 0 -9 -9 -9 -9 -999 -999 #|X#\n";
    com.topodroid.c3in.ParserDat viewer = viewDat(file);
    assertEquals(2, viewer.getShotNumber());
    assertEquals(3.048, viewer.getCaveLength(), .0001);
    assertEquals(93, Math.toDegrees(viewer.getShots().get(0).ber), .001);
    assertEquals(5, Math.toDegrees(viewer.getShots().get(0).cln), .001);
    assertTrue(viewer.getShots().get(1).isDuplicate());
  }

  @Test public void deletingRepeatsOnlyChangesTheirOwningProject() {
    seed(Arrays.asList(row(1,"B","A",10,270,0,3), row(2,"","",10,270,0,1)));
    String otherName = "second_accuracy";
    long other = data.setSurvey(otherName, SurveyInfo.DATAMODE_NORMAL);
    seedProject(other, otherName, Arrays.asList(row(1,"X","Y",4,15,0,0), row(2,"","",4,15,0,1)));
    assertEquals(2, data.deleteShotSelection(sid, Collections.singletonList(data.selectShot(1,sid)),
        TDStatus.DELETED, true).size());
    reopen();
    assertTrue(data.selectSurveyShots(sid).isEmpty());
    List<DBlock> untouched = data.selectSurveyShots(other);
    assertEquals(2, untouched.size());
    assertEquals("X", untouched.get(0).mFrom);
    assertEquals(4, untouched.get(1).mLength, 0);
  }

  @Test public void deletedLastBlockCannotDonateItsRepeatsToThePreviousLeg() {
    String[] rejected = row(3,"C","B",30,180,0,3);
    rejected[7] = "1";
    seed(Arrays.asList(row(1,"A","B",10,359,0,0), row(2,"","",10,1,0,1),
        rejected, row(4,"","",30,180,0,1)));
    List<String[]> rows = datTraverse(dat(false));
    assertEquals(1, rows.size());
    assertEquals("32.80", rows.get(0)[2]);
    assertEquals(0, Double.parseDouble(rows.get(0)[3]) % 360, .01);
    assertEquals(0, Double.parseDouble(rows.get(0)[4]), .01);
    TDSetting.mUnitLength = 1;
    assertEquals("10.00", csv(false).get(0)[2]);
  }

  @Test public void orthogonalFilterUsesThreeDimensionalSeparationInDat() {
    seed(Arrays.asList(row(1,"A","B",10,0,0,0), row(2,"A","",3,90,0,0), row(3,"A","",9,20,0,0),
        row(4,"A","",10,160,0,0), row(5,"A","",2,270,0,0), row(6,"A","",4,0,90,0),
        row(7,"A","",5,0,-90,0), row(8,"C","D",10,0,60,0),
        row(9,"C","",6,0,-30,0), row(10,"C","",11,0,55,0)));
    TDSetting.mOrthogonalLRUD = true;
    TDSetting.mOrthogonalLRUDCosine = (float)Math.cos(Math.toRadians(45));
    List<String[]> rows = datTraverse(dat(false));
    assertArrayEquals(new String[]{"6.56","13.12","16.40","9.84"}, Arrays.copyOfRange(rows.get(0),5,9));
    assertEquals("0.00", rows.get(1)[6]); // The near-parallel uphill splay must be rejected.
    assertEquals("9.84", rows.get(1)[7]); // Its perpendicular downhill neighbor is accepted.
  }

  @Test public void deleteBacksightPromotesFirstSurvivingRepeatWithItsInstrumentFlags() {
    for (boolean multi : new boolean[]{false, true}) {
      int base = multi ? 100 : 0;
      String[] head = row(base+1,"B","A",10,270,-15,3);
      head[9] = "32";
      String[] repeat = row(base+17,"","",12,271,-16,1);
      repeat[9] = "131072";
      String[] old = row(base+2,"","",98,1,2,1);
      old[7] = "1";
      List<String[]> rows = new ArrayList<>(Arrays.asList(head,old,repeat,row(base+9,"","",12,272,-17,1)));
      if (multi) rows.add(row(base+5,"","",11,270,-15,1));
      seed(rows);
      data.updateShotComment(base+1, sid, "surveyor's note");
      data.updateShotExtend(base+1, sid, -1, .25f);
      DBlock owner = data.selectShot(base+1,sid);
      List<DBlock> selected = multi ? Arrays.asList(owner, data.selectShot(base+5,sid)) : Collections.singletonList(owner);
      assertEquals(selected.size(), data.deleteShotSelection(sid, selected, TDStatus.DELETED, false).size());
      reopen();
      DBlock promoted = data.selectShot(base+17,sid);
      assertTrue(promoted.isBackLeg());
      assertEquals("B", promoted.mFrom);
      assertEquals("A", promoted.mTo);
      assertEquals("surveyor's note", promoted.mComment);
      assertEquals(131072 | 32, promoted.getFlagFully());
      assertEquals(-1, promoted.getIntExtend());
      assertEquals(.25f, promoted.getStretch(), 0);
      assertEquals(12, promoted.mLength, 0);
      assertEquals(271, promoted.mBearing, 0);
      assertEquals(-16, promoted.mClino, 0);
      assertTrue(data.selectShot(base+9,sid).isSecLeg());
    }
    assertEquals(4, data.selectAllShots(sid, TDStatus.NORMAL).size());
    assertEquals(2, datTraverse(dat(false)).size());
  }

  @Test public void failedRepeatPromotionRollsBackHeadDeletion() {
    seed(Arrays.asList(row(1,"B","A",10,270,0,3), row(2,"","",11,271,0,1)));
    try (ProjectRegistry.Connection project = data.db(sid)) {
      project.database.execSQL("CREATE TEMP TRIGGER reject_promotion BEFORE UPDATE OF from_station ON shot "
          + "BEGIN SELECT RAISE(ABORT,'injected repeat promotion failure'); END");
      try {
        data.deleteShotSelection(sid, Collections.singletonList(data.selectShot(1,sid)), TDStatus.DELETED, false);
        fail("The rejected promotion should fail the entire deletion");
      } catch (StoreException expected) {
        assertTrue(expected.getMessage().contains("injected repeat promotion failure"));
      }
    }
    reopen();
    List<DBlock> shots = data.selectSurveyShots(sid);
    assertEquals(2, shots.size());
    assertTrue(shots.get(0).isBackLeg());
    assertTrue(shots.get(1).isSecLeg());
  }

  @Test public void wholeBacksightDeletionStopsAtNextHeadAndRetainsPriorStatuses() {
    String[] old = row(4,"","",11,270,-15,1);
    old[7] = Long.toString(TDStatus.CHECK);
    seed(Arrays.asList(row(1,"B","A",10,270,-15,3),row(2,"","",10,270,-15,1),
        old,row(16,"","",10,270,-15,1),row(9,"B","C",4,0,0,0),row(10,"","",4,0,0,1),
        row(11,"C","D",5,60,0,0),row(12,"","",5,60,0,1)));
    List<DBlock> removed = data.deleteShotSelection(sid, Arrays.asList(data.selectShot(1,sid),
        data.selectShot(2,sid),data.selectShot(11,sid)), TDStatus.DELETED, true);
    List<Long> cutIds = new ArrayList<>();
    for (DBlock shot : removed) cutIds.add(shot.mId);
    assertEquals(Arrays.asList(1L,2L,16L,11L,12L), cutIds);
    reopen();
    assertEquals(5, data.selectAllShots(sid, TDStatus.DELETED).size());
    assertEquals(4, data.selectAllShots(sid, TDStatus.CHECK).get(0).mId);
    List<String[]> rows = datTraverse(dat(false));
    assertEquals(1, rows.size());
    assertArrayEquals(new String[]{"B","C","13.12","0.0","0.0"}, Arrays.copyOf(rows.get(0),5));
  }
}
