package com.topodroid.TDX;

import android.database.Cursor;
import com.topodroid.store.ShotOrder;
import com.topodroid.types.LegType;
import com.topodroid.types.PlotType;
import io.requery.android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Translation for a copy of a survey. Each existing shot keeps one destination ID across all references. */
final class ShotIdMap {
  final Map<Long,Long> ids = new HashMap<>();
  private final Map<Long,Long> missing = new HashMap<>();

  private long absentPlot = Long.MAX_VALUE;

  static ShotIdMap forArchive(SQLiteDatabase db) throws IOException {
    ShotIdMap result = new ShotIdMap();
    try (Cursor rows = db.rawQuery("SELECT id FROM shot_live ORDER BY " + ShotOrder.ASC, null)) {
      long position = 0;
      while (rows.moveToNext()) {
        long id = rows.getLong(0);
        if (result.ids.put(id, ++position) != null) throw new IOException("Duplicate shot ID " + id);
      }
    }
    // Pick an unused plot ID even when a historical project used zero or Long.MAX_VALUE.
    try (Cursor plots = db.rawQuery("SELECT id FROM plot_live ORDER BY id DESC",null)) {
      while (plots.moveToNext() && plots.getLong(0)==result.absentPlot) --result.absentPlot;
    }
    return result;
  }

  long reference(long id) {
    Long destination = ids.get(id);
    if (destination != null) return destination;
    if (id < 0) return id;
    // A missing historical target must still be missing on import. In particular, its old ID
    // could now be a valid archive position. Keep repeated references to it consistent.
    Long absent = missing.get(id);
    if (absent == null) {
      absent = Long.MAX_VALUE - missing.size();
      missing.put(id, absent);
    }
    return absent;
  }

  long mediaOwner(Cursor row,int ownerColumn,int roleColumn) {
    int type = row.getInt(roleColumn);
    if (row.isNull(ownerColumn)) {
      if (type == MediaInfo.TYPE_SHOT) return Long.MAX_VALUE;
      if (type == MediaInfo.TYPE_PLOT || type == MediaInfo.TYPE_XSECTION) return absentPlot;
      return 0;
    }
    long id = row.getLong(ownerColumn);
    return type == MediaInfo.TYPE_SHOT ? reference(id) : id;
  }

  long scanIndex(long index, long leg) {
    return index > 0 && leg >= LegType.SCAN && leg <= LegType.VSCAN ? reference(index) : index;
  }

  String plotStart(long type, String view, String start) {
    if (start == null || start.isEmpty() || !PlotType.isMultilegSection(type, view)) return start;
    java.util.regex.Matcher tokens = java.util.regex.Pattern.compile("\\S+").matcher(start);
    StringBuffer result = new StringBuffer();
    while (tokens.find()) {
      try {
        tokens.appendReplacement(result, Long.toString(reference(Long.parseLong(tokens.group()))));
      } catch (NumberFormatException ignored) { /* Preserve unrecognized legacy tokens. */ }
    }
    tokens.appendTail(result);
    return result.toString();
  }
}
