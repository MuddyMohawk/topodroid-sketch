package com.topodroid.store;

/** Lexicographically sortable positions, using a six-digit base-62 integer and an optional fraction. */
public final class OrderKey {
  private static final String ALPHABET = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
  private static final int WIDTH = 6;
  private OrderKey() { }

  public static String first() { return "V00000"; }
  public static String after(String key) { return integerKey(integer(key) + 1); }
  public static String before(String key) { return integerKey(integer(key) - 1); }

  private static long integer(String key) {
    if (key.length() < WIDTH || (key.length() > WIDTH && key.endsWith("0")))
      throw new IllegalArgumentException("Invalid order key");
    long value = 0;
    for (int i = 0; i < key.length(); ++i) {
      int digit = ALPHABET.indexOf(key.charAt(i));
      if (digit < 0) throw new IllegalArgumentException("Invalid order key digit");
      if (i < WIDTH) value = value * 62 + digit;
    }
    return value;
  }

  private static String integerKey(long value) {
    if (value < 0) throw new IllegalArgumentException("Order key underflow");
    char[] digits = new char[WIDTH];
    for (int i = WIDTH - 1; i >= 0; --i) {
      digits[i] = ALPHABET.charAt((int)(value % 62));
      value /= 62;
    }
    if (value != 0) throw new IllegalArgumentException("Order key overflow");
    return new String(digits);
  }

  public static String between(String a, String b) {
    long low = integer(a), high = integer(b);
    if (a.compareTo(b) >= 0) throw new IllegalArgumentException("Expected increasing order keys");
    if (high - low >= 2) return integerKey(low + 1);
    StringBuilder result = new StringBuilder(a.substring(0, WIDTH));
    boolean bounded = low == high;
    int i = WIDTH;
    while (true) {
      int left = i < a.length() ? ALPHABET.indexOf(a.charAt(i)) : 0;
      int right = bounded ? ALPHABET.indexOf(b.charAt(i)) : 62;
      if (bounded && left == right) {
        result.append(b.charAt(i++));
      } else if (right - left > 1) {
        return result.append(ALPHABET.charAt((left + right) / 2)).toString();
      } else if (bounded && i + 1 < b.length()) {
        return result.append(b.charAt(i)).toString();
      } else {
        result.append(ALPHABET.charAt(left));
        bounded = false;
        ++i;
      }
    }
  }
}
