package com.topodroid.store.sync;

import com.topodroid.store.Uuids;
import com.topodroid.store.VersionVector;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.UUID;

/** Pure row resolution. Vectors are translated to a common replica map before merging. */
public final class MergeRule {
  private MergeRule() { }
  public enum Action { SKIP, OVERWRITE, RESOLVE, JOIN }

  /** The authored edit is stable even as other deliveries extend the live version vector. */
  public static final class Edit<P> {
    public final P payload;
    public final long lamport;
    public final UUID writer;
    public final boolean deleted;

    private Edit(Version<P> source) {
      payload = source.payload;
      lamport = source.lamport;
      writer = source.writer;
      deleted = source.deleted;
    }

    @Override public boolean equals(Object other) {
      if (!(other instanceof Edit)) return false;
      Edit<?> that = (Edit<?>)other;
      return lamport == that.lamport && deleted == that.deleted && writer.equals(that.writer)
          && Objects.equals(payload, that.payload);
    }
    @Override public int hashCode() { return Objects.hash(payload, lamport, writer, deleted); }
  }

  /** Payload must be an immutable snapshot of the row's application columns. */
  public static final class Version<P> {
    public final P payload;
    public final long lamport;
    public final UUID writer;
    public final VersionVector vector;
    public final boolean deleted;

    public Version(P payload, long lamport, UUID writer, VersionVector vector, boolean deleted) {
      this.payload = payload;
      this.lamport = lamport;
      this.writer = Objects.requireNonNull(writer);
      this.vector = Objects.requireNonNull(vector);
      this.deleted = deleted;
    }

    public Edit<P> edit() { return new Edit<>(this); }

    @Override public boolean equals(Object other) {
      if (!(other instanceof Version)) return false;
      Version<?> that = (Version<?>)other;
      return lamport == that.lamport && deleted == that.deleted && writer.equals(that.writer)
          && vector.equals(that.vector) && Objects.equals(payload, that.payload);
    }
    @Override public int hashCode() { return Objects.hash(payload, lamport, writer, vector, deleted); }
  }

  public static final class Result<P> {
    public final Action action;
    public final Version<P> row;
    public final UUID conflictId;
    public final Edit<P> loser;

    private Result(Action action, Version<P> row, UUID conflictId, Edit<P> loser) {
      this.action = action;
      this.row = row;
      this.conflictId = conflictId;
      this.loser = loser;
    }
  }

  public static <P> Result<P> apply(UUID rowId, Version<P> local, Version<P> remote) {
    if (local == null) return new Result<>(Action.OVERWRITE, remote, null, null);
    boolean sameEdit = local.lamport == remote.lamport && local.writer.equals(remote.writer);
    if (sameEdit && (local.deleted != remote.deleted || !Objects.deepEquals(local.payload, remote.payload)))
      throw new IllegalArgumentException("Inconsistent versions of the same authored edit for row " + rowId);
    switch (remote.vector.compare(local.vector)) {
      case EQUAL:
      case BEFORE:
        return new Result<>(Action.SKIP, local, null, null);
      case AFTER:
        return new Result<>(Action.OVERWRITE, remote, null, null);
      case CONCURRENT:
        // The same edit can win on two peers against different losers. Only their histories differ.
        if (sameEdit) {
          Version<P> joined = new Version<>(local.payload, local.lamport, local.writer,
              local.vector.merge(remote.vector), local.deleted);
          return new Result<>(Action.JOIN, joined, null, null);
        }
        int clockOrder = Long.compare(local.lamport, remote.lamport);
        boolean localWins = clockOrder > 0 || (clockOrder == 0 && Uuids.compare(local.writer, remote.writer) >= 0);
        Version<P> winner = localWins ? local : remote;
        Version<P> loser = localWins ? remote : local;
        Version<P> joined = new Version<>(winner.payload, winner.lamport, winner.writer,
            local.vector.merge(remote.vector), winner.deleted);
        return new Result<>(Action.RESOLVE, joined, conflictId(rowId, local, remote), loser.edit());
      default:
        throw new AssertionError("Unknown vector order");
    }
  }

  private static UUID conflictId(UUID rowId, Version<?> a, Version<?> b) {
    // The digest sorts (writer UUID, Lamport) pairs. The winner sorts by (Lamport, writer).
    int writerOrder = Uuids.compare(a.writer, b.writer);
    boolean aFirst = writerOrder < 0 || (writerOrder == 0 && a.lamport <= b.lamport);
    Version<?> first = aFirst ? a : b;
    Version<?> second = aFirst ? b : a;
    ByteBuffer input = ByteBuffer.allocate(64).put(Uuids.toBytes(rowId))
        .put(Uuids.toBytes(first.writer)).putLong(first.lamport)
        .put(Uuids.toBytes(second.writer)).putLong(second.lamport);
    try {
      ByteBuffer digest = ByteBuffer.wrap(MessageDigest.getInstance("SHA-256").digest(input.array()));
      return new UUID(digest.getLong(), digest.getLong());
    } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
  }
}
