package com.topodroid.TDX;

import android.content.ContentValues;
import android.database.Cursor;
import com.topodroid.TDX.qa.TestTier;
import com.topodroid.num.TDNum;
import com.topodroid.qa.TestFeatures;
import com.topodroid.store.*;
import com.topodroid.store.sync.MergeRule;
import com.topodroid.types.PlotType;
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
@TestFeatures({TestFeatures.Feature.DATA})
public class FoundationReplicaInstrumentedTest {
  @Rule public final QaFixtureRule fixture = new QaFixtureRule();

  private static UUID identity(SQLiteDatabase db,String query) {
    try (Cursor c = db.rawQuery(query,null)) {
      assertTrue(query,c.moveToFirst());
      return Uuids.fromBytes(c.getBlob(0));
    }
  }

  private static UUID self(ProjectStore p) {
    return identity(p.db(),"SELECT uuid FROM replica WHERE idx=(SELECT value FROM meta WHERE key='self_replica')");
  }

  private static Map<UUID,MergeRule.Version<String>> versions(ProjectStore store) {
    Map<UUID,MergeRule.Version<String>> rows = new HashMap<>();
    for (String table : FoundationChangeInstrumentedTest.versionedTables(store.db())) {
      // Only shot comments are edited in this experiment. Include them in the winner comparison.
      String payload = table.equals("shot") ? "s.comment" : "''";
      try (Cursor c = store.db().rawQuery("SELECT s.uuid,s.writer,s.lamport,s.vv,r.uuid,s.deleted,s.id,"+payload
          +" FROM "+table+" s JOIN replica r ON r.idx=s.writer",null)) {
        while (c.moveToNext()) {
          UUID id = Uuids.fromBytes(c.getBlob(0));
          VersionVector vector = VersionVector.of(c.isNull(3) ? null : c.getBlob(3),c.getInt(1),c.getLong(2));
          assertNull("duplicate UUID in "+table,rows.put(id,new MergeRule.Version<>(table+"/"+c.getLong(6)+"/"+c.getString(7),
              c.getLong(2),Uuids.fromBytes(c.getBlob(4)),vector,c.getInt(5)!=0)));
        }
      }
    }
    return rows;
  }

  @Test public void copiedFolderDoesNotReplaceTheRegisteredProjectOrRewriteEitherReplica() throws Exception {
    ProjectDumpFixtures fixtures = new ProjectDumpFixtures();
    long sid = fixtures.importAsset("Kitchen");
    File copy = new File(ProjectRegistry.workFolder(),"AnotherFolder");
    assertTrue(copy.mkdir());
    File file = new File(copy,ProjectStore.FILE_NAME);
    UUID author;
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      author = self(p.store);
      p.store.snapshotTo(file);
    }
    TopoDroidApp.mData.closeDatabase();
    fixtures.open();
    assertEquals(sid,TopoDroidApp.mData.getSurveyId("Kitchen"));
    assertTrue(TopoDroidApp.mData.getSurveyId("AnotherFolder")<0);
    assertTrue(TopoDroidApp.mData.conversionProblems().toString().contains("already registered"));
    try (ProjectStore b = ProjectStore.open(file); ProjectRegistry.Connection a = TopoDroidApp.mData.db(sid)) {
      assertEquals(author,self(a.store));
      assertEquals(author,self(b));
    }
  }

  @Test public void forkRetainsAllIdentitiesAndResolvesBothKindsOfConcurrentEditSymmetrically() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    long sid = folders.importAsset("Kitchen");
    File file = new File(QaFixtureRule.root(),"fork.sqlite");
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) {
      ProjectStore a = p.store;
      a.snapshotTo(file);
      try (ProjectStore b = ProjectStore.open(file)) {
        Map<UUID,MergeRule.Version<String>> baseline = versions(a);
        long rev = b.revision(), seq = meta(b,"local_seq"), clock = meta(b,"lamport");
        UUID author = self(a);
        assertEquals(author,self(b));
        String project = "SELECT value FROM meta WHERE key='project_uuid'";
        assertEquals(identity(a.db(),project),identity(b.db(),project));
        long replicas = number(b.db(),"SELECT count(*) FROM replica");
        b.db().execSQL("CREATE TRIGGER fail_adoption BEFORE UPDATE ON meta WHEN NEW.key='self_replica' "
            +"BEGIN SELECT RAISE(ABORT,'injected adoption failure'); END");
        try { b.adoptAsNewReplica(); fail("adoption should roll back"); }
        catch (StoreException expected) { assertTrue(expected.getMessage().contains("injected adoption failure")); }
        b.db().execSQL("DROP TRIGGER fail_adoption");
        assertEquals(replicas,number(b.db(),"SELECT count(*) FROM replica"));
        assertEquals(author,self(b));
        b.adoptAsNewReplica();
        assertNotEquals(author,self(b));
        assertEquals(author,self(a));
        assertEquals(replicas+1,number(b.db(),"SELECT count(*) FROM replica"));
        assertEquals(identity(a.db(),project),identity(b.db(),project));
        assertEquals(rev,b.revision());
        assertEquals(seq,meta(b,"local_seq"));
        assertEquals(clock,meta(b,"lamport"));
        assertEquals(baseline,versions(b));
        List<Long> shots = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        try (Cursor c = a.db().rawQuery("SELECT id,uuid FROM shot_live ORDER BY ord LIMIT 4",null)) {
          while (c.moveToNext()) { shots.add(c.getLong(0)); ids.add(Uuids.fromBytes(c.getBlob(1))); }
        }
        assertEquals(4,shots.size());
        a.write(tx -> {
          for (int i : new int[]{0,2,3}) tx.update("shot",shots.get(i),FixtureRows.values("comment","A"+i));
          return null;
        });
        b.write(tx -> {
          for (int i : new int[]{1,2}) tx.update("shot",shots.get(i),FixtureRows.values("comment","B"+i));
          tx.remove("shot",shots.get(3));
          return null;
        });
        Map<UUID,MergeRule.Version<String>> left = versions(a), right = versions(b);
        assertEquals(baseline.keySet(),left.keySet());
        assertEquals(baseline.keySet(),right.keySet());
        assertTrue(baseline.size()>ids.size());
        for (UUID id : baseline.keySet()) {
          MergeRule.Version<String> av = left.get(id), bv = right.get(id);
          int i = ids.indexOf(id);
          VersionVector.Order expected = i<0 ? VersionVector.Order.EQUAL : i==0 ? VersionVector.Order.AFTER
              : i==1 ? VersionVector.Order.BEFORE : VersionVector.Order.CONCURRENT;
          assertEquals(id.toString(),expected,av.vector.compare(bv.vector));
          if (i<0 || i==1) assertEquals(baseline.get(id),av);
          if (i<0 || i==0) assertEquals(baseline.get(id),bv);
          if (i>=2) {
            assertEquals(i==3,bv.deleted);
            assertFalse(av.deleted);
            MergeRule.Result<String> ab = MergeRule.apply(id,av,bv), ba = MergeRule.apply(id,bv,av);
            assertEquals(MergeRule.Action.RESOLVE,ab.action);
            assertEquals(ab.row,ba.row);
            assertEquals(ab.loser,ba.loser);
            assertEquals(ab.conflictId,ba.conflictId);
          }
        }
      }
    }
  }

  private static ContentValues record(SQLiteDatabase db,String sql) {
    try (Cursor c = db.rawQuery(sql,null)) {
      assertTrue(sql,c.moveToFirst());
      ContentValues values = new ContentValues();
      for (int i=0;i<c.getColumnCount();i++) {
        String column = c.getColumnName(i);
        switch (c.getType(i)) {
          case Cursor.FIELD_TYPE_NULL: values.putNull(column); break;
          case Cursor.FIELD_TYPE_BLOB: values.put(column,c.getBlob(i)); break;
          case Cursor.FIELD_TYPE_INTEGER: values.put(column,c.getLong(i)); break;
          case Cursor.FIELD_TYPE_FLOAT: values.put(column,c.getDouble(i)); break;
          default: values.put(column,c.getString(i));
        }
      }
      return values;
    }
  }

  private static long newStationAndPlot(DataHelper data,long sid) {
    return data.insertPlot(sid,-1,"collisionp",PlotType.PLOT_PLAN,0,"Duplicate","",0,0,1,0,0,"","",0);
  }

  @Test public void twoIdenticallyNamedStationsAndPlotsRemainRepresentableAfterReopen() throws Exception {
    ProjectDumpFixtures folders = new ProjectDumpFixtures();
    folders.switchFolder("original");
    folders.open();
    long sid = folders.importAsset("Kitchen");
    File snapshot = new File(QaFixtureRule.root(),"collision.sqlite");
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(sid)) { p.store.snapshotTo(snapshot); }
    newStationAndPlot(TopoDroidApp.mData,sid);
    File directory = new File(folders.switchFolder("fork"),"Kitchen");
    assertTrue(directory.mkdirs());
    File copy = new File(directory,ProjectStore.FILE_NAME);
    copyFile(snapshot,copy);
    try (ProjectStore b = ProjectStore.open(copy)) { b.adoptAsNewReplica(); }
    folders.open();
    long fork = folders.activate("Kitchen");
    long plot = newStationAndPlot(TopoDroidApp.mData,fork);
    ContentValues stationRow,plotRow,replica;
    try (ProjectRegistry.Connection p = TopoDroidApp.mData.db(fork)) {
      stationRow = record(p.database,"SELECT * FROM station WHERE label='Duplicate'");
      plotRow = record(p.database,"SELECT * FROM plot WHERE id="+plot);
      replica = record(p.database,"SELECT * FROM replica WHERE idx="+meta(p.store,"self_replica"));
    }
    folders.switchFolder("original");
    folders.open();
    sid = folders.activate("Kitchen");
    DataHelper data = TopoDroidApp.mData;
    long shot1 = data.insertDistoXShot(sid,-1,2,35,0,0,1,0,"",1);
    long shot2 = data.insertDistoXShot(sid,-1,3,54,0,0,1,0,"",1);
    data.updateShotName(shot1,sid,"A","Duplicate");
    data.updateShotName(shot2,sid,"B","Duplicate");
    try (ProjectRegistry.Connection p = data.db(sid)) {
      // Hand-insert these two fixture rows only. Both use the fork's new, single-author compact vector.
      p.store.write(tx -> {
        replica.remove("idx");
        long writer = tx.db().insertOrThrow("replica",null,replica);
        long sequence = meta(p.store,"local_seq");
        for (ContentValues row : Arrays.asList(stationRow,plotRow)) {
          row.remove("id");
          row.put("writer",writer);
          row.put("local_seq",++sequence);
          assertTrue(row.getAsByteArray("vv")==null);
        }
        long station = tx.db().insertOrThrow("station",null,stationRow);
        plotRow.put("origin_station",station);
        tx.db().insertOrThrow("plot",null,plotRow);
        tx.db().execSQL("UPDATE meta SET value=? WHERE key='local_seq'",new Object[]{sequence});
        tx.db().execSQL("UPDATE meta SET value=max(value,?) WHERE key='lamport'",new Object[]{plotRow.getAsLong("lamport")});
        tx.update("shot",shot2,FixtureRows.values("to_station",station));
        return null;
      });
    }
    data.closeDatabase();
    folders.open();
    data = TopoDroidApp.mData;
    try (ProjectRegistry.Connection p = data.db(sid)) {
      assertEquals(2,number(p.database,"SELECT count(DISTINCT hex(uuid)) FROM station_live WHERE label='Duplicate'"));
      assertEquals(2,number(p.database,"SELECT count(DISTINCT hex(uuid)) FROM plot_live WHERE name='collisionp'"));
      assertEquals(2,number(p.database,"SELECT count(DISTINCT to_station) FROM shot WHERE id IN ("+shot1+","+shot2+")"));
      assertFalse(p.database.inTransaction());
    }
    assertEquals("Duplicate",data.selectShot(shot1,sid).mTo);
    assertEquals("Duplicate",data.selectShot(shot2,sid).mTo);
    TDNum reduction = new TDNum(data.selectSurveyShots(sid),"A",0,null);
    assertNotNull(reduction.getStation("Duplicate"));
    int reducedStations = 0;
    for (com.topodroid.num.NumStation station : reduction.getStations())
      if (station.name.equals("Duplicate")) reducedStations++;
    assertEquals(1,reducedStations);
    int groups = 0;
    for (SketchSummary summary : new SketchManagementService(data,sid).list()) {
      if (!summary.name.equals("collision")) continue;
      assertEquals("Inconsistent sketch pair",summary.problem);
      assertFalse(summary.available());
      groups++;
    }
    assertEquals(1,groups);
    assertTrue(ProjectDump.dump(sid).contains("Duplicate"));
  }
}
