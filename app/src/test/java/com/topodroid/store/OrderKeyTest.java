package com.topodroid.store;

import com.topodroid.qa.TestFeatures;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

@TestFeatures(TestFeatures.Feature.DATA)
public class OrderKeyTest {
  private String randomKey(Random random) {
    String digits = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
    int length = 6 + random.nextInt(12);
    StringBuilder key = new StringBuilder();
    for (int i = 0; i < length; ++i) key.append(digits.charAt(random.nextInt(62)));
    if (length > 6 && key.charAt(length-1) == '0') key.setCharAt(length-1, '1');
    return key.toString();
  }
  private String checkBetween(String a, String b) {
    String mid = OrderKey.between(a,b);
    assertTrue(a.compareTo(mid) < 0 && mid.compareTo(b) < 0);
    assertTrue(mid.length() == 6 || !mid.endsWith("0"));
    return mid;
  }

  @Test public void randomPairsAndAdjacentIntegerAndFractionRanges() {
    Random random = new Random(404L);
    for (int i = 0; i < 10000; ++i) {
      String a = randomKey(random), b = randomKey(random);
      if (i % 3 == 0) b = a.substring(0,6) + b.substring(6);
      if (i % 3 == 1 && !a.startsWith("zzzzzz")) b = OrderKey.after(a) + b.substring(6);
      if (a.compareTo(b) < 0) checkBetween(a,b);
      if (a.compareTo(b) > 0) checkBetween(b,a);
    }
    checkBetween("V00000", "V0000000001");
    checkBetween("V00000zzz", "V00001");
  }

  @Test public void repeatedInsertionsAndBoundaryErrors() {
    assertEquals("V00000",OrderKey.first());
    String next = OrderKey.first();
    for (int i = 0; i < 100000; ++i) {
      String after = OrderKey.after(next);
      assertEquals(6, after.length());
      assertEquals(next, OrderKey.before(after));
      next = after;
    }
    String left = OrderKey.first(), right = OrderKey.after(left);
    for (int i = 0; i < 2000; ++i) {
      String mid = checkBetween(left, right);
      assertTrue(mid.length() <= Math.max(left.length(),right.length())+1);
      right = mid;
    }
    assertThrows(IllegalArgumentException.class, () -> OrderKey.between("V00000","V00000"));
    assertThrows(IllegalArgumentException.class, () -> OrderKey.between("V00001","V00000"));
    assertThrows(IllegalArgumentException.class, () -> OrderKey.after("zzzzzz"));
    assertThrows(IllegalArgumentException.class, () -> OrderKey.before("000000"));
  }
}
