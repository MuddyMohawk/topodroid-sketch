/* @file SurveyShotPairing.java
 *
 * @brief Direction normalization for a named foresight/backsight pair.
 */
package com.topodroid.TDX;

import com.topodroid.util.TDMath;
import com.topodroid.util.TDString;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class SurveyShotPairing
{
  private SurveyShotPairing() { }

  /** A named observation and the consecutive unnamed readings belonging to it. */
  public static final class Observation
  {
    public final DBlock head;
    public final List<DBlock> readings = new ArrayList<>();
    public final AverageLeg mean = new AverageLeg(0);

    final int firstIndex;
    int lastIndex;

    Observation(DBlock head, int index) {
      this.head = head;
      firstIndex = index;
      add(head, index);
    }
    void add(DBlock shot, int index) {
      readings.add(shot);
      mean.add(shot);
      lastIndex = index;
    }
    boolean isBack() { return head.isBackLeg() || head.isBackshot(); }
  }

  public static final class Leg
  {
    public final Observation forward;
    public final Observation back;
    public final AverageLeg measurement;

    Leg(Observation first, Observation second)
    {
      forward = second != null && first.isBack() ? second : first;
      back = second == null ? null : forward == first ? second : first;
      if (back == null) {
        measurement = forward.mean;
      } else {
        // Tape retains the historic mean displacement, weighted by every reading.
        AverageLeg all = new AverageLeg(0);
        for (DBlock shot : forward.readings) all.add(shot);
        for (DBlock shot : back.readings) all.add(shot.mLength, forwardBearing(shot.mBearing), -shot.mClino);
        float azimuth = forward.mean.bearing();
        float reverse = forwardBearing(back.mean.bearing());
        float direction = (azimuth + TDMath.around(reverse, azimuth)) / 2;
        measurement = new AverageLeg(0);
        measurement.set(all.length(), direction, (forward.mean.clino() - back.mean.clino()) / 2);
      }
    }

    public String comment()
    {
      String front = forward.head.mComment;
      String rear = back == null ? null : back.head.mComment;
      if (rear == null || rear.isEmpty() || rear.equals(front)) return front;
      return front == null || front.isEmpty() ? rear : front + " / " + rear;
    }
  }

  public static boolean hasOneStation(DBlock shot)
  {
    return TDString.isNullOrEmpty(shot.mFrom) != TDString.isNullOrEmpty(shot.mTo);
  }

  /** Index by first stored head so consumers can interleave legs and splays in field order. */
  public static Map<DBlock, Leg> resolve(List<DBlock> shots)
  {
    List<Observation> observations = new ArrayList<>();
    Observation owner = null;
    for (int index = 0; index < shots.size(); ++index) {
      DBlock shot = shots.get(index);
      if (!TDString.isNullOrEmpty(shot.mFrom) && !TDString.isNullOrEmpty(shot.mTo)) {
        owner = new Observation(shot, index);
        observations.add(owner);
      } else if (hasOneStation(shot)) {
        owner = null;
      } else if (owner != null && (shot.isSecLeg() || (shot.isTypeBlank() && shot.isRelativeDistance(owner.head)))) {
        owner.add(shot, index);
      } else {
        owner = null;
      }
    }
    Map<DBlock, Leg> legs = new LinkedHashMap<>();
    for (int i = 0; i < observations.size(); ++i) {
      Observation first = observations.get(i);
      Observation next = i+1 < observations.size() ? observations.get(i+1) : null;
      boolean pair = next != null && first.isBack() != next.isBack()
          && isNamedBacksightPair(first.head.mFrom, first.head.mTo, next.head.mFrom, next.head.mTo, true)
          && first.head.isSurface() == next.head.isSurface()
          && first.head.isDuplicate() == next.head.isDuplicate()
          && first.head.isCommented() == next.head.isCommented();
      // Multiple consecutive visits to the same leg can be independent reshoots.
      // Only the established front-then-typed-back sequence is explicit in that case.
      if (pair && ((i > 0 && sameStations(first.head, observations.get(i-1).head))
          || (i+2 < observations.size() && sameStations(first.head, observations.get(i+2).head)))) {
        pair = !first.isBack() && next.head.isBackLeg() && next.firstIndex == first.lastIndex + 1
            && !(i+2 < observations.size() && !observations.get(i+2).isBack()
                && sameStations(first.head, observations.get(i+2).head));
      }
      legs.put(first.head, new Leg(first, pair ? next : null));
      if (pair) ++i;
    }
    return legs;
  }

  private static boolean sameStations(DBlock a, DBlock b)
  {
    return (a.mFrom.equals(b.mFrom) && a.mTo.equals(b.mTo))
        || (a.mFrom.equals(b.mTo) && a.mTo.equals(b.mFrom));
  }

  static boolean isNamedBacksightPair( String forwardFrom, String forwardTo,
                                       String candidateFrom, String candidateTo,
                                       boolean candidateIsBackLeg )
  {
    return candidateIsBackLeg
        && !TDString.isNullOrEmpty(forwardFrom) && !TDString.isNullOrEmpty(forwardTo)
        && !forwardFrom.equals(forwardTo)
        && forwardFrom.equals( candidateTo )
        && forwardTo.equals( candidateFrom );
  }

  static float forwardBearing( float reverseBearing )
  {
    float bearing = reverseBearing + 180.0f;
    while ( bearing >= 360.0f ) bearing -= 360.0f;
    while ( bearing < 0.0f ) bearing += 360.0f;
    return bearing;
  }

  static float forwardClino( float reverseClino )
  {
    return - reverseClino;
  }
}
