package com.topodroid.store;

import java.nio.ByteBuffer;
import java.util.UUID;

/** The 16-byte UUID representation used in projects and across replicas. */
public final class Uuids {
  private static final String HEX = "0123456789abcdef";
  private Uuids() { }

  public static byte[] random() { return toBytes(UUID.randomUUID()); }

  public static byte[] toBytes(UUID id) {
    return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
        .putLong(id.getLeastSignificantBits()).array();
  }

  public static UUID fromBytes(byte[] bytes) {
    if (bytes.length != 16) throw new IllegalArgumentException("Expected a 16-byte UUID");
    ByteBuffer input = ByteBuffer.wrap(bytes);
    return new UUID(input.getLong(), input.getLong());
  }

  public static String hex(UUID id) {
    StringBuilder text = new StringBuilder(32);
    for (byte b : toBytes(id)) text.append(HEX.charAt((b & 255) >>> 4)).append(HEX.charAt(b & 15));
    return text.toString();
  }

  public static int compare(UUID a, UUID b) {
    int high = Long.compare(a.getMostSignificantBits() ^ Long.MIN_VALUE, b.getMostSignificantBits() ^ Long.MIN_VALUE);
    return high != 0 ? high : Long.compare(a.getLeastSignificantBits() ^ Long.MIN_VALUE, b.getLeastSignificantBits() ^ Long.MIN_VALUE);
  }
}
