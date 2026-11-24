package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.util.Random;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class VersionVectorTest {
  @Test public void storedFormatAndPartialOrder() {
    VersionVector a = VersionVector.of(null, 5, 7);
    VersionVector b = new VersionVector().with(2, 9);
    assertEquals(VersionVector.Order.CONCURRENT, a.compare(b));
    assertEquals(VersionVector.Order.EQUAL, a.compare(a.with(5, 6)));
    assertEquals(VersionVector.Order.BEFORE, a.compare(a.merge(b)));
    assertEquals(VersionVector.Order.AFTER, a.merge(b).compare(b));
    byte[] expected = {2,0,0,0,2,0,0,0,0,0,0,0,9,0,0,0,5,0,0,0,0,0,0,0,7};
    assertArrayEquals(expected, a.merge(b).encode());
    assertEquals(a.merge(b), VersionVector.of(expected, 100, 101));
    VersionVector full = new VersionVector();
    for (int i = 0; i < 255; ++i) full = full.with(i, Long.MAX_VALUE);
    assertEquals(full, VersionVector.decode(full.encode()));
  }

  private VersionVector randomVector(Random random) {
    VersionVector vector = new VersionVector();
    for (int i = 0; i < 5; ++i) vector = vector.with(random.nextInt(12), random.nextInt(50));
    return vector;
  }

  @Test public void vectorAlgebraAndStoredRoundTrip() {
    Random random = new Random(4104L);
    for (int i = 0; i < 1000; ++i) {
      VersionVector a = randomVector(random), b = randomVector(random), c = randomVector(random);
      assertEquals(a, a.merge(a));
      assertEquals(a.merge(b), b.merge(a));
      assertEquals(a.merge(b).merge(c), a.merge(b.merge(c)));
      assertEquals(a, VersionVector.decode(a.encode()));
    }
  }

  @Test public void uuidBytesHexAndUnsignedOrdering() {
    UUID a = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff");
    UUID b = UUID.fromString("80000000-0000-0000-0000-000000000000");
    assertTrue(Uuids.compare(a,b) < 0);
    assertTrue(Uuids.compare(b,a) > 0);
    assertTrue(Uuids.compare(new UUID(17, Long.MAX_VALUE), new UUID(17, Long.MIN_VALUE)) < 0);
    assertEquals("7fffffffffffffffffffffffffffffff", Uuids.hex(a));
    assertEquals(b, Uuids.fromBytes(Uuids.toBytes(b)));
    byte[] bytes = Uuids.random();
    assertArrayEquals(bytes, Uuids.toBytes(Uuids.fromBytes(bytes)));
  }
}
