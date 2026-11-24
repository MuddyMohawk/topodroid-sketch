package com.topodroid.store.sync;

import com.topodroid.store.VersionVector;
import com.topodroid.store.sync.MergeRule.Version;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** In-memory model of complete changesets, with the same canonical index for a UUID on all peers. */
final class ModelReplica {
  static final class Content {
    final String edit;
    final UUID target;
    final MergeRule.Edit<Content> loser;
    final boolean resolved;
    final int kind;

    private Content(String edit, UUID target, MergeRule.Edit<Content> loser, boolean resolved, int kind) {
      this.edit = edit;
      this.target = target;
      this.loser = loser;
      this.resolved = resolved;
      this.kind = kind;
    }
    static Content edit(String value) { return new Content(value, null, null, false, 0); }
    Content resolve() { return new Content(edit, target, loser, true, kind); }

    @Override public boolean equals(Object other) {
      if (!(other instanceof Content)) return false;
      Content that = (Content)other;
      return resolved == that.resolved && kind == that.kind && Objects.equals(edit, that.edit)
          && Objects.equals(target, that.target) && Objects.equals(loser, that.loser);
    }
    @Override public int hashCode() { return Objects.hash(edit, target, loser, resolved, kind); }
  }

  static final class Write {
    final UUID rowId;
    final Version<Content> before;
    final Version<Content> after;
    Write(UUID rowId, Version<Content> before, Version<Content> after) {
      this.rowId = rowId;
      this.before = before;
      this.after = after;
    }
  }

  final int index;
  final UUID writer;
  long clock;
  final Map<UUID, Version<Content>> rows = new LinkedHashMap<>();
  final List<Write> writes = new ArrayList<>();

  ModelReplica(int index) {
    this.index = index;
    writer = new UUID(0, index);
  }

  void write(UUID id, String edit, boolean deleted) {
    stamp(id, Content.edit(edit), deleted, ++clock);
  }

  void resolve(UUID conflictId, String edit) {
    Content conflict = rows.get(conflictId).payload;
    long time = ++clock;
    stamp(conflict.target, Content.edit(edit), false, time);
    stamp(conflictId, conflict.resolve(), false, time);
  }

  private void stamp(UUID id, Content payload, boolean deleted, long time) {
    Version<Content> before = rows.get(id);
    VersionVector context = before == null ? new VersionVector() : before.vector;
    Version<Content> after = new Version<>(payload, time, writer, context.with(index, time), deleted);
    rows.put(id, after);
    writes.add(new Write(id, before, after));
  }

  Map<UUID, Version<Content>> packet() { return new LinkedHashMap<>(rows); }

  boolean receive(Map<UUID, Version<Content>> packet) {
    boolean changed = false;
    // Application rows precede conflict records in the changeset.
    for (boolean conflictTable : new boolean[]{false, true}) {
      for (Map.Entry<UUID, Version<Content>> entry : packet.entrySet()) {
        UUID id = entry.getKey();
        Version<Content> remote = entry.getValue();
        if ((remote.payload.loser != null) != conflictTable) continue;
        changed |= clock < remote.lamport;
        clock = Math.max(clock, remote.lamport);
        MergeRule.Result<Content> result = MergeRule.apply(id, rows.get(id), remote);
        if (result.action == MergeRule.Action.SKIP) continue;
        changed = true;
        rows.put(id, result.row);
        if (result.conflictId != null && !rows.containsKey(result.conflictId)) {
          Version<Content> winner = result.row;
          int kind = winner.deleted != result.loser.deleted ? 2 : 1;
          Content content = new Content(null, id, result.loser, false, kind);
          int winnerIndex = (int)winner.writer.getLeastSignificantBits();
          VersionVector vector = VersionVector.of(null, winnerIndex, winner.lamport);
          rows.put(result.conflictId, new Version<>(content, winner.lamport, winner.writer, vector, false));
        }
      }
    }
    return changed;
  }

  static boolean sameWrite(Version<Content> a, Version<Content> b) {
    return a != null && b != null && a.lamport == b.lamport && a.writer.equals(b.writer)
        && a.deleted == b.deleted && a.payload.equals(b.payload);
  }
}
