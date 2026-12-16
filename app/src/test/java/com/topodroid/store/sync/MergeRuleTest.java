package com.topodroid.store.sync;

import com.topodroid.qa.TestFeatures;
import com.topodroid.store.VersionVector;
import com.topodroid.store.sync.MergeRule.Version;
import com.topodroid.store.sync.ModelReplica.Content;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class MergeRuleTest {
  static final UUID ROW = new UUID(1, 1);

  static ModelReplica[] setup(int count) {
    ModelReplica[] peers = new ModelReplica[count];
    for (int i = 0; i < count; ++i) peers[i] = new ModelReplica(i+1);
    peers[0].write(ROW, "initial", false);
    for (int i = 1; i < count; ++i) peers[i].receive(peers[0].packet());
    return peers;
  }

  static void settle(ModelReplica[] peers) {
    for (int round = 0; round < 8; ++round) {
      boolean changed = false;
      for (ModelReplica src : peers) {
        for (ModelReplica dst : peers) if (src != dst) changed |= dst.receive(src.packet());
      }
      if (!changed) return;
    }
    fail("All-pairs exchange did not settle in eight rounds");
  }

  @Test public void causalDeleteAtSixAndIndependentEditAtFour() {
    ModelReplica[] peers = setup(3);
    ModelReplica a = peers[0], b = peers[1], c = peers[2];
    a.clock = 4;
    a.write(ROW, "A", false);
    b.receive(a.packet());
    b.write(ROW, "A", true);
    c.clock = 3;
    c.write(ROW, "C", false);
    ModelReplica left = new ModelReplica(4), right = new ModelReplica(5);
    for (ModelReplica src : Arrays.asList(a,c,b)) left.receive(src.packet());
    for (ModelReplica src : Arrays.asList(a,b,c)) right.receive(src.packet());
    assertEquals(left.rows.get(ROW), right.rows.get(ROW));
    assertEquals(6, left.rows.get(ROW).lamport);
    assertTrue(left.rows.get(ROW).deleted);
  }

  private void concurrentDelete(boolean deletionWins) {
    ModelReplica[] peers = setup(2);
    ModelReplica edit = peers[0], deletion = peers[1];
    (deletionWins ? deletion : edit).clock++;
    edit.write(ROW, "edit", false);
    deletion.write(ROW, "initial", true);
    Version<Content> loser = (deletionWins ? edit : deletion).rows.get(ROW);
    settle(peers);
    assertEquals(edit.rows, deletion.rows);
    assertEquals(deletionWins, edit.rows.get(ROW).deleted);
    assertEquals(2, edit.rows.size());
    Content conflict = edit.rows.values().stream().filter(r -> r.payload.loser != null).findFirst().get().payload;
    assertEquals(2, conflict.kind);
    assertEquals(loser.edit(), conflict.loser);
  }

  @Test public void higherDeleteWinsAndRetainsEdit() { concurrentDelete(true); }
  @Test public void higherEditWinsAndRetainsDelete() { concurrentDelete(false); }

  @Test public void twoHistoriesOfTheSameWinnerJoinWithoutAThirdConflict() {
    ModelReplica[] peers = setup(3);
    ModelReplica a = peers[0], b = peers[1], c = peers[2];
    a.write(ROW, "A", false);
    b.write(ROW, "B", false);
    c.write(ROW, "C", false);
    Version<Content> originalA = a.rows.get(ROW), originalB = b.rows.get(ROW), winner = c.rows.get(ROW);
    a.receive(c.packet());
    b.receive(c.packet());
    Map<UUID,Version<Content>> ca = a.packet(), cb = b.packet();
    assertEquals(VersionVector.Order.CONCURRENT, ca.get(ROW).vector.compare(cb.get(ROW).vector));
    MergeRule.Result<Content> joined = MergeRule.apply(ROW, ca.get(ROW), cb.get(ROW));
    assertEquals(MergeRule.Action.JOIN, joined.action);
    assertNull(joined.conflictId);
    assertNull(joined.loser);
    assertTrue(a.receive(cb));
    assertTrue(b.receive(ca));
    assertEquals(a.rows, b.rows);
    assertEquals(winner.edit(), a.rows.get(ROW).edit());
    assertEquals(ca.get(ROW).vector.merge(cb.get(ROW).vector), a.rows.get(ROW).vector);
    assertEquals(3, a.rows.size()); // The row and exactly the two real losing edits.
    for (Version<Content> lost : Arrays.asList(originalA, originalB)) {
      UUID conflict = MergeRule.apply(ROW, lost, winner).conflictId;
      assertEquals(lost.edit(), a.rows.get(conflict).payload.loser);
    }
    assertFalse(a.receive(cb));
    assertFalse(b.receive(ca));
  }

  @Test public void equalPayloadsFromDistinctAuthorsAreStillCompetingEdits() {
    ModelReplica[] peers = setup(2);
    for (ModelReplica peer : peers) peer.write(ROW, "same value", false);
    Version<Content> first = peers[0].rows.get(ROW), second = peers[1].rows.get(ROW);
    MergeRule.Result<Content> result = MergeRule.apply(ROW, first, second);
    assertEquals(MergeRule.Action.RESOLVE, result.action);
    assertEquals(second.edit(), result.row.edit());
    assertEquals(first.edit(), result.loser);
    assertNotNull(result.conflictId);
  }

  @Test public void oneAuthorAndClockCannotDescribeDifferentEditsOfTheSameRow() {
    UUID author = new UUID(0, 3);
    VersionVector common = new VersionVector().with(3, 2);
    Version<String> left = new Version<>("C", 2, author, common.with(1, 2), false);
    Version<String> changed = new Version<>("other", 2, author, common.with(2, 2), false);
    Version<String> deleted = new Version<>("C", 2, author, left.vector, true);
    assertThrows(IllegalArgumentException.class, () -> MergeRule.apply(ROW, left, changed));
    assertThrows(IllegalArgumentException.class, () -> MergeRule.apply(ROW, left, deleted));
  }

  @Test public void observedDeleteThenRestore() {
    ModelReplica[] peers = setup(2);
    peers[0].write(ROW, "initial", true);
    peers[1].receive(peers[0].packet());
    peers[1].write(ROW, "initial", false);
    settle(peers);
    assertFalse(peers[0].rows.get(ROW).deleted);
    assertEquals(peers[0].rows, peers[1].rows);
    assertEquals(1, peers[1].rows.size());
  }

  @Test public void forwardResolvedRowToNewReplicaAndDeliverItTwice() {
    ModelReplica[] peers = setup(2);
    peers[0].write(ROW, "edit A", false);
    peers[1].write(ROW, "edit B", false);
    peers[0].receive(peers[1].packet());
    ModelReplica rowOnly = new ModelReplica(4);
    assertTrue(rowOnly.receive(Collections.singletonMap(ROW, peers[0].rows.get(ROW))));
    assertEquals(peers[0].rows.get(ROW), rowOnly.rows.get(ROW));
    assertEquals(1, rowOnly.rows.size());
    UUID conflict = peers[0].rows.keySet().stream().filter(id -> !id.equals(ROW)).findFirst().get();
    peers[0].resolve(conflict, "human choice");
    ModelReplica next = new ModelReplica(3);
    assertTrue(next.receive(peers[0].packet()));
    assertFalse(next.receive(peers[0].packet()));
    assertEquals(peers[0].rows, next.rows);
    assertEquals("human choice", next.rows.get(ROW).payload.edit);
    assertTrue(next.rows.get(conflict).payload.resolved);
  }

  private static List<Version<Content>> groupings(List<Version<Content>> order) {
    if (order.size() == 1) return Collections.singletonList(order.get(0));
    List<Version<Content>> results = new ArrayList<>();
    for (int cut = 1; cut < order.size(); ++cut) {
      for (Version<Content> a : groupings(order.subList(0, cut))) {
        for (Version<Content> b : groupings(order.subList(cut, order.size()))) {
          results.add(MergeRule.apply(ROW, a, b).row);
        }
      }
    }
    return results;
  }

  private static void permutations(List<Version<Content>> order, int start, Version<Content> expected) {
    if (start == order.size()) {
      for (Version<Content> actual : groupings(order)) assertEquals(expected, actual);
      return;
    }
    for (int i = start; i < order.size(); ++i) {
      Collections.swap(order, i, start);
      permutations(order, start + 1, expected);
      Collections.swap(order, i, start);
    }
  }

  @Test public void everyRowMergeOrderAndGroupingThroughFourVersions() {
    for (int count = 2; count <= 4; ++count) {
      for (int mask = 0; mask < 1 << (count*(count-1)/2); ++mask) {
        ModelReplica[] peers = setup(count);
        List<Version<Content>> versions = new ArrayList<>();
        Version<Content> winner = null;
        VersionVector joined = new VersionVector();
        int edge = 0;
        for (int i = 0; i < count; ++i) {
          for (int j = 0; j < i; ++j) if ((mask & (1 << edge++)) != 0) peers[i].receive(peers[j].packet());
          peers[i].write(ROW, "edit "+i, i % 2 == 0);
          Version<Content> v = peers[i].rows.get(ROW);
          versions.add(v);
          if (winner == null || v.lamport >= winner.lamport) winner = v; // writer UUID increases with i
          joined = joined.merge(v.vector);
        }
        permutations(versions, 0, new Version<>(winner.payload, winner.lamport, winner.writer, joined, winner.deleted));
      }
    }
  }

  @Test public void sameConflictRetainsIdenticalLosingVersionAfterExchange() {
    ModelReplica[] peers = setup(3);
    ModelReplica a = peers[0], b = peers[1], c = peers[2];
    a.write(ROW, "A", false);
    b.write(ROW, "B", false);
    c.write(ROW, "C", false);
    Map<UUID, Version<Content>> originalC = c.packet();
    Version<Content> originalB = b.rows.get(ROW);
    UUID conflict = MergeRule.apply(ROW, b.rows.get(ROW), c.rows.get(ROW)).conflictId;
    c.receive(b.packet());
    b.receive(a.packet());
    assertNotEquals(originalB.vector, b.rows.get(ROW).vector);
    b.receive(originalC);
    settle(peers);
    assertEquals(b.rows.get(ROW), c.rows.get(ROW));
    assertEquals(b.rows.keySet(), c.rows.keySet());
    assertEquals(originalB.edit(), b.rows.get(conflict).payload.loser);
    assertEquals(originalB.edit(), c.rows.get(conflict).payload.loser);
    assertEquals(c.rows, b.rows);
  }
}
