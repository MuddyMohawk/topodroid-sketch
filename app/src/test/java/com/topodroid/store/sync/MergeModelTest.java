package com.topodroid.store.sync;

import com.topodroid.qa.TestFeatures;
import com.topodroid.store.sync.MergeRule.Version;
import com.topodroid.store.sync.ModelReplica.Content;
import com.topodroid.store.sync.ModelReplica.Write;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class MergeModelTest {
  private static final long SEED = 12345L;
  private enum Failure { SURVEY_ROW, CONFLICT_RECORD, UNACCOUNTED_WRITE }

  @Test public void fastReplicaHistories() { run(400); }
  static void run(int count) {
    Random seeds = new Random(SEED);
    int failures = 0;
    String first = null;
    Map<Failure, Integer> totals = new EnumMap<>(Failure.class);
    for (int i = 0; i < count; ++i) {
      long seed = seeds.nextLong();
      List<String> steps = new ArrayList<>();
      try {
        EnumSet<Failure> failed = scenario(new Random(seed), steps);
        for (Failure property : failed) totals.put(property, totals.getOrDefault(property, 0) + 1);
        assertTrue("Failed properties " + failed, failed.isEmpty());
      } catch (AssertionError failure) {
        ++failures;
        if (first == null) first = "scenario " + i + ", seed " + seed + ", steps " + steps + ": " + failure.getMessage();
      }
    }
    if (failures != 0) fail(failures + "/" + count + " failed with master seed " + SEED + " " + totals + ". First: " + first);
  }

  private static EnumSet<Failure> scenario(Random random, List<String> steps) {
    ModelReplica[] peers = MergeRuleTest.setup(2 + random.nextInt(3));
    steps.add(peers.length + " replicas share initial rows");
    List<UUID> ids = new ArrayList<>();
    ids.add(MergeRuleTest.ROW);
    if (random.nextBoolean()) {
      UUID second = new UUID(1,2);
      peers[0].write(second, "initial 2", false);
      for (int i = 1; i < peers.length; ++i) peers[i].receive(peers[0].packet());
      ids.add(second);
    }
    List<Map<UUID, Version<Content>>> held = new ArrayList<>();
    int length = 10 + random.nextInt(30);
    for (int i = 0; i < length; ++i) {
      int actor = random.nextInt(peers.length);
      ModelReplica dst = peers[actor];
      ModelReplica src = peers[(actor + 1 + random.nextInt(peers.length-1)) % peers.length];
      UUID id = ids.get(random.nextInt(ids.size()));
      int op = random.nextInt(10);
      if (op < 4) {
        Version<Content> before = dst.rows.get(id);
        boolean delete = !before.deleted && op == 0;
        String value = delete || before.deleted ? before.payload.edit : "edit " + i;
        dst.write(id, value, delete);
        steps.add(dst.index + (delete ? " delete " : before.deleted ? " restore " : " edit ") + id.getLeastSignificantBits());
      } else if (op < 7) {
        Map<UUID, Version<Content>> packet = src.packet();
        steps.add(src.index + " -> " + dst.index + (op == 6 ? " twice" : ""));
        dst.receive(packet);
        if (op == 6) assertFalse("Duplicate delivery changed state", dst.receive(packet));
      } else if (op == 7 || (op == 8 && held.isEmpty())) {
        held.add(src.packet());
        steps.add("snapshot " + (held.size()-1) + " from " + src.index);
      } else if (op == 8) {
        int which = random.nextInt(held.size());
        steps.add("snapshot " + which + " -> " + dst.index);
        dst.receive(held.get(which));
      } else {
        for (Map.Entry<UUID, Version<Content>> row : dst.rows.entrySet()) {
          Content conflict = row.getValue().payload;
          if (conflict.loser != null && !conflict.resolved && ids.contains(conflict.target)) {
            steps.add(dst.index + " resolves " + row.getKey());
            dst.resolve(row.getKey(), "human " + i);
            break;
          }
        }
      }
    }

    MergeRuleTest.settle(peers);
    EnumSet<Failure> failed = EnumSet.noneOf(Failure.class);
    for (ModelReplica replica : peers) {
      if (!peers[0].rows.keySet().equals(replica.rows.keySet())) failed.add(Failure.CONFLICT_RECORD);
      for (UUID id : peers[0].rows.keySet()) {
        Version<Content> reference = peers[0].rows.get(id);
        Version<Content> actual = replica.rows.get(id);
        if (!reference.equals(actual)) failed.add(reference.payload.loser == null ? Failure.SURVEY_ROW : Failure.CONFLICT_RECORD);
      }
      for (ModelReplica author : peers) {
        for (Write write : author.writes) {
          if (!ModelReplica.sameWrite(replica.rows.get(write.rowId), write.after)
              && !directlySuperseded(peers, write) && !retainedLoser(replica, write))
            failed.add(Failure.UNACCOUNTED_WRITE);
        }
      }
    }
    return failed;
  }

  private static boolean directlySuperseded(ModelReplica[] peers, Write write) {
    // The before-image at the author proves which exact write was present. A higher clock alone does not.
    for (ModelReplica peer : peers) {
      for (Write next : peer.writes) {
        if (next.rowId.equals(write.rowId) && ModelReplica.sameWrite(next.before, write.after)) return true;
      }
    }
    return false;
  }

  private static boolean retainedLoser(ModelReplica replica, Write write) {
    for (Version<Content> record : replica.rows.values()) {
      if (write.rowId.equals(record.payload.target) && write.after.edit().equals(record.payload.loser))
        return true;
    }
    return false;
  }
}
