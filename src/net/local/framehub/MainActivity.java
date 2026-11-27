package net.local.framehub;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.json.JSONObject;

/**
 * Full-screen native UI: the picture screen (Dashboard) and the settings pages (Settings), plain Android
 * views drawn in software. There is no WebView, so no GPU context lives in this process.
 */
public class MainActivity extends Activity {
  private FrameLayout root;
  private Dashboard dash;
  private Settings settings;
  private Bridge bridge;
  private Immich immich;
  private Orient orient;
  private VideoServer videoServer;
  private JSONObject status;
  private boolean inSettings;

  @Override
  protected void onCreate(Bundle b) {
    super.onCreate(b);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
    Ui.init(this);
    Store store = new Store(this);
    // The app is declared as software-drawn; hardware drawing is switched on here per window, and the watchdog
    // switches it back off for good if the screen thread ever freezes.
    if (!"0".equals(store.get(Store.HW_RENDER)))
      getWindow().setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED);
    immich = new Immich(store);
    Graph graph = new Graph(store);
    ExecutorService pool = Executors.newFixedThreadPool(4);

    SystemTweaks.run();
    DiskCache.start(store);
    Watchdog.start(getApplicationContext(), store);
    Restart.arm(getApplicationContext());
    UpdateReceiver.arm(getApplicationContext(), store);

    orient = new Orient(this, store);
    try { videoServer = new VideoServer(immich); } catch (java.io.IOException e) { videoServer = null; }
    bridge = new Bridge(this, store, immich, graph, pool, orient, videoServer);
    String savedBrightness = store.get("brightness");
    if (!savedBrightness.isEmpty()) try { Bridge.applyBrightness(this, Integer.parseInt(savedBrightness)); } catch (NumberFormatException ignored) { }

    root = new FrameLayout(this);
    root.setBackgroundColor(Color.BLACK);
    dash = new Dashboard(this, bridge, new Dashboard.Host() { public void openSettings() { showSettings("menu"); } });
    settings = new Settings(this, bridge, dash, new Settings.Closer() { public void close(JSONObject st) { showDashboard(st); } });
    root.addView(dash, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    root.addView(settings, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    dash.setVisibility(View.GONE);
    settings.setVisibility(View.GONE);
    setContentView(root);
    hideBars();

    bridge.call("status", null, new Bridge.Cb() { public void done(JSONObject r) {
      status = r;
      if (!r.optBoolean("immich", false)) showSettings("immich"); else showDashboard(r);
    } });
  }

  private void showDashboard(JSONObject st) {
    if (st != null) status = st;
    inSettings = false;
    settings.setVisibility(View.GONE);
    dash.setVisibility(View.VISIBLE);
    // a fresh status: video base, sound and the like may have changed in the settings
    bridge.call("status", null, new Bridge.Cb() { public void done(JSONObject r) { status = r; if (!inSettings) dash.start(r); } });
  }

  private void showSettings(String view) {
    inSettings = true;
    dash.pause();
    dash.setVisibility(View.GONE);
    settings.setVisibility(View.VISIBLE);
    settings.show(status, view);
  }

  @Override
  protected void onResume() {
    super.onResume(); hideBars(); orient.start();
    if (status != null && !inSettings && dash.getVisibility() == View.VISIBLE) dash.start(status);
    final Store st = new Store(this);
    Night.arm(this, st);
    if (Night.darkNow(st)) {
      // someone woke the frame during the dark hours: give them a few minutes, then switch off again
      graceHandler.removeCallbacksAndMessages(null);
      graceHandler.postDelayed(new Runnable() { public void run() {
        if (Night.darkNow(st)) new Thread(new Runnable() { public void run() { Night.apply(MainActivity.this, st); } }).start();
      } }, 3 * 60 * 1000L);
    }
  }

  private final android.os.Handler graceHandler = new android.os.Handler(android.os.Looper.getMainLooper());

  @Override
  protected void onPause() { graceHandler.removeCallbacksAndMessages(null); dash.pause(); orient.stop(); super.onPause(); }

  @Override
  protected void onDestroy() { if (videoServer != null) videoServer.stop(); super.onDestroy(); }

  @Override
  public void onWindowFocusChanged(boolean hasFocus) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideBars(); }

  @Override
  public void onBackPressed() { /* kiosk: stay */ }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i); setIntent(i);
    if (inSettings && status != null && status.optBoolean("immich", false)) showDashboard(null);
  }

  private void hideBars() {
    getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
  }
}
