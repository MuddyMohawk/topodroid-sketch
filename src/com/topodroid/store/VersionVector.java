package com.topodroid.store;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.TreeMap;

/** Immutable version vector. Both operands must use the same replica index mapping. */
public final class VersionVector {
  public enum Order { EQUAL, BEFORE, AFTER, CONCURRENT }
  private final TreeMap<Integer, Long> entries;
  public VersionVector() { this(new TreeMap<Integer, Long>()); }
  private VersionVector(TreeMap<Integer, Long> entries) { this.entries = entries; }

  public long clock(int replica) {
    Long value = entries.get(replica);
    return value == null ? 0 : value;
  }

  public VersionVector with(int replica, long value) {
    if (value < 0) throw new IllegalArgumentException("Negative clock");
    if (clock(replica) >= value) return this;
    TreeMap<Integer, Long> copy = new TreeMap<>(entries);
    copy.put(replica, value);
    return new VersionVector(copy);
  }

  public VersionVector merge(VersionVector other) {
    TreeMap<Integer, Long> joined = new TreeMap<>(entries);
    for (Map.Entry<Integer, Long> e : other.entries.entrySet()) {
      if (clock(e.getKey()) < e.getValue()) joined.put(e.getKey(), e.getValue());
    }
    return new VersionVector(joined);
  }

  private boolean includes(VersionVector other) {
    for (Map.Entry<Integer, Long> e : other.entries.entrySet()) {
      if (clock(e.getKey()) < e.getValue()) return false;
    }
    return true;
  }

  public Order compare(VersionVector other) {
    boolean after = includes(other);
    boolean before = other.includes(this);
    if (before) return after ? Order.EQUAL : Order.BEFORE;
    return after ? Order.AFTER : Order.CONCURRENT;
  }

  public static VersionVector of(byte[] stored, int writer, long lamport) {
    return stored == null ? new VersionVector().with(writer, lamport) : decode(stored);
  }

  public byte[] encode() {
    if (entries.size() > 255) throw new IllegalStateException("Too many replicas to encode");
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(1 + 12 * entries.size());
    try (DataOutputStream out = new DataOutputStream(bytes)) {
      out.writeByte(entries.size());
      for (Map.Entry<Integer, Long> e : entries.entrySet()) {
        out.writeInt(e.getKey());
        out.writeLong(e.getValue());
      }
    } catch (IOException impossible) { throw new AssertionError(impossible); }
    return bytes.toByteArray();
  }

  public static VersionVector decode(byte[] bytes) {
    if (bytes.length == 0) throw new IllegalArgumentException("Missing vector count");
    ByteBuffer input = ByteBuffer.wrap(bytes);
    int count = input.get() & 255;
    if (input.remaining() != count * 12) throw new IllegalArgumentException("Invalid vector length");
    TreeMap<Integer, Long> entries = new TreeMap<>();
    for (int i = 0; i < count; ++i) {
      int replica = input.getInt();
      long value = input.getLong();
      if (value <= 0 || (!entries.isEmpty() && replica <= entries.lastKey()))
        throw new IllegalArgumentException("Invalid vector entry");
      entries.put(replica, value);
    }
    return new VersionVector(entries);
  }

  @Override public boolean equals(Object other) {
    return other instanceof VersionVector && entries.equals(((VersionVector)other).entries);
  }
  @Override public int hashCode() { return entries.hashCode(); }
  @Override public String toString() { return entries.toString(); }
}
