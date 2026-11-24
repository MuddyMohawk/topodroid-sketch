package com.topodroid.TDX;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.TextView;
import com.topodroid.store.StoreFailureHandler;

/** Keeps both windows informed of a write failure, including one reported by a background thread. */
public final class ProjectWriteWarning extends TextView {
  private final Runnable showWarning = () -> post(() -> setVisibility(VISIBLE));

  public ProjectWriteWarning(Context context, AttributeSet attrs) { super(context, attrs); }

  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    StoreFailureHandler.observe(showWarning);
  }

  @Override protected void onDetachedFromWindow() {
    StoreFailureHandler.stopObserving(showWarning);
    super.onDetachedFromWindow();
  }
}
