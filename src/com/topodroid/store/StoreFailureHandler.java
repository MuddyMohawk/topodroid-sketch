package com.topodroid.store;

import com.topodroid.util.TDLog;
import java.util.concurrent.CopyOnWriteArrayList;

public final class StoreFailureHandler {
  public interface Handler { void failed(StoreException error); }
  private static final CopyOnWriteArrayList<Runnable> listeners = new CopyOnWriteArrayList<>();
  private static volatile boolean unsaved;
  private static final Handler DEFAULT = error -> {
    TDLog.e("Project store: " + error);
    unsaved = true;
    for (Runnable listener : listeners) listener.run();
  };
  private static volatile Handler handler = DEFAULT;
  private StoreFailureHandler() { }

  public static boolean hasUnsavedChanges() { return unsaved; }
  public static void observe(Runnable listener) {
    listeners.addIfAbsent(listener);
    if (unsaved) listener.run();
  }
  public static void stopObserving(Runnable listener) { listeners.remove(listener); }
  static void setHandler(Handler replacement) { handler = replacement == null ? DEFAULT : replacement; }
  static void report(StoreException error) { handler.failed(error); }
}
