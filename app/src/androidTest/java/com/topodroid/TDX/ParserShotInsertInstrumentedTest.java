package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.DatabaseUtils.InsertHelper;
import com.topodroid.store.StoreException;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.inport.ParserShot;
import com.topodroid.qa.TestFeatures;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(QaJUnit4.class)
@QaFixtureRule.Database
@TestTier(TestTier.Tier.FAST)
@TestFeatures(TestFeatures.Feature.DATA)
public class ParserShotInsertInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  @SuppressWarnings("deprecation")
  @Test public void importedRowsMatchPlatformInsertHelper() throws Exception {
    ParserShot leg = new ParserShot("A", "B", 12.345678f, 123.4567f, -7.654321f, 3.75f,
        -1, 2, true, true, true, "cafÃ© \u201cA\u201d");
    leg.noPlot = true;
    ParserShot splay = new ParserShot("B", "", 0.125f, 90.0f, 0.0f, 0.0f, 1, 0);
    ParserShot nullable = new ParserShot(null, null, 1, 0, 0, 0, 0, 0, false, false, false, null);
    ArrayList<ParserShot> shots = new ArrayList<>(Arrays.asList(leg, splay, nullable));
    long sid = TopoDroidApp.mData.setSurvey("Parser",0);
    java.io.File project = com.topodroid.store.ProjectRegistry.file(com.topodroid.store.ProjectRegistry.workFolder(),"Parser");
    java.io.File previous = new java.io.File(QaFixtureRule.root(),"payload-schema.sqlite");
    try (java.io.InputStream in = ProjectDumpFixtures.asset("fixtures/schema/kitchen-v10.sqlite");
         java.io.OutputStream out = new java.io.FileOutputStream(previous)) { ProjectDumpFixtures.copy(in,out); }
    try (SQLiteDatabase db = SQLiteDatabase.openDatabase(project.getPath(),null,SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
         android.database.sqlite.SQLiteDatabase old = android.database.sqlite.SQLiteDatabase.create(null);
         SQLiteDatabase previousDb = com.topodroid.store.ProjectStore.openReader(previous);
         Cursor schema = previousDb.rawQuery("SELECT sql FROM sqlite_master WHERE name='shot'", null)) {
      assertTrue(schema.moveToFirst());
      old.execSQL(schema.getString(0).replace(" STRICT",""));
      InsertHelper helper = new InsertHelper(old, "shot");
      try {
        long id = 40;
        String order = com.topodroid.store.OrderKey.first();
        for (ParserShot shot : shots) {
          ContentValues row = new ContentValues();
          row.put("id", id++);
          row.put("ord", order);
          order = com.topodroid.store.OrderKey.after(order);
          row.put("fStation", shot.from);
          row.put("tStation", shot.to);
          row.put("distance", shot.len);
          row.put("bearing", shot.ber);
          row.put("clino", shot.cln);
          row.put("roll", shot.rol);
          row.put("extend", shot.extend);
          row.put("leg", shot.leg);
          row.put("comment", shot.comment);
          row.put("flag", shot == leg
              ? DBlock.FLAG_DUPLICATE | DBlock.FLAG_SURFACE | DBlock.FLAG_BACKSHOT | DBlock.FLAG_NONE : 0L);
          for (String col : new String[]{"acceleration", "magnetic", "dip", "stretch"}) row.put(col, 0.0);
          for (String col : new String[]{"status", "type", "millis", "color", "rawMx", "rawMy",
              "rawMz", "rawGx", "rawGy", "rawGz"}) row.put(col, 0);
          row.put("address", "");
          assertTrue(helper.insert(row) > 0);
        }
      } finally {
        helper.close();
      }
      assertEquals(43L, TopoDroidApp.mData.insertImportShots(sid, 40L, shots));
      String query;
      try (Cursor fields = old.rawQuery("SELECT * FROM shot LIMIT 0",null)) {
        query = "SELECT "+android.text.TextUtils.join(",",fields.getColumnNames())+" FROM shot ORDER BY id";
      }
      try (Cursor expected = old.rawQuery(query, null); Cursor actual = db.rawQuery(query.replace("FROM shot ","FROM shot_live "), null)) {
        assertArrayEquals(expected.getColumnNames(), actual.getColumnNames());
        while (expected.moveToNext()) {
          assertTrue(actual.moveToNext());
          for (int i = 0; i < expected.getColumnCount(); ++i) {
            String col = expected.getColumnName(i);
            if (expected.isNull(i) && (col.equals("fStation") || col.equals("tStation"))) {
              assertEquals("",actual.getString(i));
              continue;
            }
            assertEquals(col, expected.getType(i), actual.getType(i));
            if (expected.getType(i) == Cursor.FIELD_TYPE_FLOAT) {
              assertEquals(col, expected.getDouble(i), actual.getDouble(i), 0.0);
            } else {
              assertEquals(col, expected.getString(i), actual.getString(i));
            }
          }
        }
        assertFalse(actual.moveToNext());
      }
      db.execSQL("CREATE TRIGGER refuse_second AFTER INSERT ON shot WHEN NEW.id=51 " +
          "BEGIN SELECT RAISE(ABORT,'test import failure'); END");
      try {
        TopoDroidApp.mData.insertImportShots(sid, 50L, shots);
        fail("Expected the import failure");
      } catch (StoreException expected) {
        assertTrue(expected.getMessage().contains("test import failure"));
      }
      try (Cursor count = db.rawQuery("SELECT count(*) FROM shot WHERE id>=50", null)) {
        assertTrue(count.moveToFirst());
        assertEquals(0, count.getInt(0));
      }
    }
  }
}
