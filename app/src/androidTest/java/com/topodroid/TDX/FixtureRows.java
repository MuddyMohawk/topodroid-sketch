package com.topodroid.TDX;

import android.content.ContentValues;
import com.topodroid.store.ProjectStore;

/** Write the exact payload of a synthetic record through the project gateway. */
public final class FixtureRows {
  private FixtureRows() { }

  public static ContentValues values(String columns,Object... fields) {
    String[] names = columns.split(",");
    if (names.length!=fields.length) throw new IllegalArgumentException("Wrong number of fixture fields");
    ContentValues result = new ContentValues();
    for (int i=0;i<names.length;i++) {
      Object v = fields[i];
      if (v==null) result.putNull(names[i]);
      else if (v instanceof Double || v instanceof Float) result.put(names[i],((Number)v).doubleValue());
      else if (v instanceof Number) result.put(names[i],((Number)v).longValue());
      else result.put(names[i],(String)v);
    }
    return result;
  }

  public static long insert(ProjectStore store,String table,String columns,Object... fields) {
    return store.write(tx -> DataHelper.rowInsert(tx,table,values(columns,fields)));
  }

  public static void update(ProjectStore store,String table,ContentValues changes,long... ids) {
    store.write(tx -> {
      for (long id : ids) DataHelper.rowUpdate(tx,table,id,changes);
      return null;
    });
  }
}
