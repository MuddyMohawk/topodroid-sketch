package com.topodroid.TDX;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import com.topodroid.store.BackupTrace;
import java.util.UUID;

/** Debug field measurements. Each uninterrupted foreground interval has its own ID.
 * The existing survey clock drives sampling. No wakeups, scans or network requests. */
final class SurveyBattery extends BroadcastReceiver {
  private static final long PERIOD_MS=60000;
  private Context app;
  private BackupTrace trace;
  private String interval;
  private long last;
  private int sequence;
  private boolean listening;

  void start(Context context,BackupTrace trace,String screen,long now) {
    if (app!=null) stop();
    app=context.getApplicationContext();
    this.trace=trace;
    interval="id="+UUID.randomUUID()+" screen="+screen;
    sequence=0;
    last=now;
    // Split even when a power cable is attached and removed between ticks.
    IntentFilter changes=new IntentFilter(Intent.ACTION_POWER_CONNECTED);
    changes.addAction(Intent.ACTION_POWER_DISCONNECTED);
    changes.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
    try {
      if (Build.VERSION.SDK_INT>=33) app.registerReceiver(this,changes,Context.RECEIVER_NOT_EXPORTED);
      else app.registerReceiver(this,changes);
      listening=true;
    } catch (RuntimeException ignored) { /* Endpoint readings still work. */ }
    sample("start");
  }

  void tick(long now) {
    if (app!=null && now-last>=PERIOD_MS) {
      last=now;
      sample("tick");
    }
  }

  @Override public void onReceive(Context context,Intent intent) {
    if (app==null || isInitialStickyBroadcast()) return;
    last=SystemClock.elapsedRealtime();
    sample("change");
  }

  void stop() {
    if (app==null) return;
    sample("end");
    if (listening) {
      try { app.unregisterReceiver(this); } catch (RuntimeException ignored) { }
      listening=false;
    }
    app=null;
    trace=null;
  }

  private void sample(String edge) {
    Context context=app;
    String meta=interval+" seq="+sequence+++" edge="+edge;
    trace.sample("battery",()->meta+" "+read(context));
  }

  private static int extra(Intent state,String key,int fallback) {
    return state==null?fallback:state.getIntExtra(key,fallback);
  }

  private static String radio(Context app) {
    try {
      int state=((WifiManager)app.getSystemService(Context.WIFI_SERVICE)).getWifiState();
      if (state==WifiManager.WIFI_STATE_ENABLED) return "on";
      if (state==WifiManager.WIFI_STATE_DISABLED) return "off";
    } catch (RuntimeException ignored) { }
    return "unknown";
  }

  /** The default route can differ from a local survey LAN. Record it separately. */
  @SuppressWarnings("deprecation")
  private static String network(Context app) {
    try {
      ConnectivityManager manager=(ConnectivityManager)app.getSystemService(Context.CONNECTIVITY_SERVICE);
      NetworkInfo net=manager.getActiveNetworkInfo();
      if (net==null || !net.isConnected()) return "none";
      if (net.getType()==ConnectivityManager.TYPE_WIFI) return "wifi";
      if (net.getType()==ConnectivityManager.TYPE_MOBILE) return "mobile";
      return "other";
    } catch (RuntimeException ignored) { return "unknown"; }
  }

  private static int setting(Context app,String key) {
    try { return Settings.System.getInt(app.getContentResolver(),key,-1); }
    catch (RuntimeException ignored) { return -1; }
  }

  private static String read(Context app) {
    Intent state=null;
    try { state=app.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED)); }
    catch (RuntimeException ignored) { }
    long charge=-1;
    try {
      BatteryManager manager=(BatteryManager)app.getSystemService(Context.BATTERY_SERVICE);
      long value=manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
      if (value>0) charge=value;
    } catch (RuntimeException ignored) { }
    int interactive=-1,saver=-1;
    try {
      PowerManager power=(PowerManager)app.getSystemService(Context.POWER_SERVICE);
      interactive=power.isInteractive()?1:0;
      saver=power.isPowerSaveMode()?1:0;
    } catch (RuntimeException ignored) { }
    return "model="+Build.MODEL.replaceAll("[^A-Za-z0-9._-]","_")+" sdk="+Build.VERSION.SDK_INT+
        " build="+BuildConfig.VERSION_NAME+" sync=off wifi="+radio(app)+" network="+network(app)+
        " brightness="+setting(app,Settings.System.SCREEN_BRIGHTNESS)+
        " auto="+setting(app,Settings.System.SCREEN_BRIGHTNESS_MODE)+
        " saver="+saver+" interactive="+interactive+
        " plugged="+extra(state,BatteryManager.EXTRA_PLUGGED,-1)+
        " status="+extra(state,BatteryManager.EXTRA_STATUS,BatteryManager.BATTERY_STATUS_UNKNOWN)+
        " level="+extra(state,BatteryManager.EXTRA_LEVEL,-1)+" scale="+extra(state,BatteryManager.EXTRA_SCALE,-1)+
        " charge_uah="+charge+" temp_deci_c="+extra(state,BatteryManager.EXTRA_TEMPERATURE,-1000)+
        " voltage_mv="+extra(state,BatteryManager.EXTRA_VOLTAGE,-1);
  }
}
