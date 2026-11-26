package com.topodroid.store;

import io.requery.android.database.sqlite.SQLiteDatabase;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** Registry of project tables that use the sync header and stamped writes. */
final class SyncTables {
  private static final Pattern IDENTIFIER = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*");
  private final Set<String> names = new HashSet<>();

  static final java.util.List<String> SURVEY = java.util.Collections.unmodifiableList(java.util.Arrays.asList(
      "survey","shot","shot_original","plot","fixed","photo","audio","sensor","stations"));

  static boolean isSurveyTable(String name) { return SURVEY.contains(name) || name.equals("station"); }

  SyncTables() {
    names.addAll(SURVEY);
    register("station");
    register("plot_hidden_station");
    register("sketch_item");
    register("asset");
  }

  static String identifier(String value) {
    if (value == null || !IDENTIFIER.matcher(value).matches()) throw new IllegalArgumentException("Invalid SQL identifier");
    return value;
  }

  void register(String table) { names.add(identifier(table)); }

  void require(String table) {
    if (!names.contains(table)) throw new StoreException("Table is not registered for stamped writes: " + table);
  }

  static void createGuards(SQLiteDatabase db, String table) {
    identifier(table);
    db.execSQL("CREATE INDEX " + table + "_by_seq ON " + table + "(local_seq)");
    db.execSQL("CREATE TRIGGER " + table + "_guard_update BEFORE UPDATE ON " + table
        + " WHEN NEW.local_seq <= OLD.local_seq OR NEW.uuid IS NOT OLD.uuid"
        + " BEGIN SELECT RAISE(ABORT, '" + table + ": unstamped or identity-changing write'); END");
    db.execSQL("CREATE TRIGGER " + table + "_guard_delete BEFORE DELETE ON " + table
        + " BEGIN SELECT RAISE(ABORT, '" + table + ": hard delete not allowed'); END");
  }

  static void createRevisionTriggers(SQLiteDatabase db, String table) {
    identifier(table);
    for (String operation : new String[]{"insert", "update", "delete"}) {
      db.execSQL("CREATE TRIGGER " + table + "_revision_" + operation + " AFTER " + operation + " ON " + table
          + " BEGIN UPDATE meta SET value = value + 1 WHERE key='revision'; END");
    }
  }
}
