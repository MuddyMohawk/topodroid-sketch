package com.topodroid.store;

import java.util.*;

/** Facts about live survey contents at capture, independent of the number of files copied. */
public final class BackupSummary {
  private static final int MIN_DROP = 5;
  private static final int DROP_PERCENT = 20;
  private static final int LARGE_DROP = 25;
  private static final int EMPTY_MINIMUM = 3;

  public final int shots, traverseLegs, photos;
  public final List<String> lastStations;
  // One stable owner UUID per logical sketch, even if only its profile contains strokes.
  public final Set<String> sketches, populated;

  public BackupSummary(int shots, int traverseLegs, int photos, Collection<String> lastStations,
                       Collection<String> sketches, Collection<String> populated) {
    if (shots < 0 || traverseLegs < 0 || traverseLegs > shots || photos < 0 ||
        lastStations.size() > 3 || !sketches.containsAll(populated))
      throw new IllegalArgumentException("Invalid snapshot summary");
    this.shots = shots;
    this.traverseLegs = traverseLegs;
    this.photos = photos;
    this.lastStations = Collections.unmodifiableList(new ArrayList<>(lastStations));
    this.sketches = Collections.unmodifiableSet(new LinkedHashSet<>(sketches));
    this.populated = Collections.unmodifiableSet(new LinkedHashSet<>(populated));
  }

  private static boolean dropped(int before, int after) {
    long lost = (long)before - after;
    return lost >= LARGE_DROP || (lost >= MIN_DROP && 100L * lost >= (long)DROP_PERCENT * before)
        || (before >= EMPTY_MINIMUM && after == 0);
  }

  /** Compare with the last checked or explicitly acknowledged baseline before any pruning. */
  public boolean needsReviewSince(BackupSummary before) {
    return before != null && (dropped(before.shots, shots) || dropped(before.traverseLegs, traverseLegs)
        || !sketches.containsAll(before.populated));
  }
}
