package com.topodroid.store.sync;

import com.topodroid.qa.SlowChecks;
import com.topodroid.qa.TestFeatures;
import org.junit.Test;
import org.junit.experimental.categories.Category;

@Category(SlowChecks.class)
@TestFeatures(TestFeatures.Feature.DATA)
public class MergeModelSlowTest {
  @Test public void slowReplicaHistories() { MergeModelTest.run(10000); }
}
