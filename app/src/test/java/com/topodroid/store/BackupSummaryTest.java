package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class BackupSummaryTest {
  private static BackupSummary counts(int shots, int legs) {
    return new BackupSummary(shots, legs, 0, Collections.emptyList(), Collections.emptySet(), Collections.emptySet());
  }

  @Test public void fixedThresholdsApplyIndependentlyToShotsAndLegs() {
    int[][] cases = {{2,0,0},{3,0,1},{20,16,0},{25,20,1},{26,21,0},{40,33,0},{40,32,1},
        {500,476,0},{500,475,1},{5000,4970,1},{5000,5000,0},{0,100,0},
        {Integer.MAX_VALUE,Integer.MAX_VALUE-24,0}};
    for (int[] c : cases) {
      assertEquals(Arrays.toString(c), c[2] == 1, counts(c[1],0).needsReviewSince(counts(c[0],0)));
      assertEquals(Arrays.toString(c), c[2] == 1, counts(Integer.MAX_VALUE,c[1])
          .needsReviewSince(counts(Integer.MAX_VALUE,c[0])));
    }
    assertFalse(counts(1,0).needsReviewSince(null));
  }

  @Test public void removalNotStrokeEditsAndNotJustNetCount() {
    BackupSummary before = new BackupSummary(1,1,3,Collections.emptyList(),
        Arrays.asList("A","empty"),Collections.singleton("A"));
    BackupSummary cleared = new BackupSummary(1,1,0,Collections.emptyList(),
        Collections.singleton("A"),Collections.emptySet());
    BackupSummary replaced = new BackupSummary(1,1,3,Collections.emptyList(),
        Arrays.asList("B","empty"), Collections.singleton("B"));
    assertFalse(cleared.needsReviewSince(before));
    assertTrue(replaced.needsReviewSince(before));
    assertFalse(replaced.needsReviewSince(replaced));
  }
}
