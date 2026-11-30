package net.local.framehub;

import android.app.Activity;
import android.content.Intent;
import android.provider.Settings;
import android.view.WindowManager;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONObject;

/** Backend calls for the native screens: runs a named call off the UI thread and hands the JSON result back on it. */
final class Bridge {
  private final Activity act;
  private final Handler ui = new Handler(Looper.getMainLooper());
  private final Store store;
  final Immich immich;
  private final Graph graph;
  private final ExecutorService pool;

  private final Orient orient;

  private final VideoServer videoServer;

  Bridge(Activity act, Store store, Immich immich, Graph graph, ExecutorService pool, Orient orient, VideoServer videoServer) {
    this.videoServer = videoServer; this.orient = orient; this.act = act; this.store = store; this.immich = immich; this.graph = graph; this.pool = pool;
  }

  interface Cb { void done(JSONObject r); }

  /** Runs the call on a worker thread; cb gets the result (with "ok") on the UI thread. */
  void call(final String name, final JSONObject args, final Cb cb) {
    pool.execute(new Runnable() {
      public void run() {
        JSONObject res;
        try {
          res = dispatch(name, args == null ? new JSONObject() : args);
          res.put("ok", true);
        } catch (Exception e) {
          try { res = new JSONObject().put("ok", false).put("error", String.valueOf(e.getMessage())); }
          catch (Exception e2) { res = new JSONObject(); }
        }
        final JSONObject out = res;
        if (cb != null) ui.post(new Runnable() { public void run() { cb.done(out); } });
      }
    });
  }

  ExecutorService pool() { return pool; }

  /** True while the night schedule says the display should be dark. */
  boolean nightNow() { return Night.darkNow(store); }

  /** Orientation and sensor state belong to the UI thread. */
  private JSONObject orientOnUi(final Callable<JSONObject> job) throws Exception {
    final FutureTask<JSONObject> task = new FutureTask<JSONObject>(job);
    act.runOnUiThread(task);
    return task.get(5, TimeUnit.SECONDS);
  }

  static void applyBrightness(Activity act, int percent) {
    WindowManager.LayoutParams lp = act.getWindow().getAttributes();
    lp.screenBrightness = Math.max(5, Math.min(100, percent)) / 100f;
    act.getWindow().setAttributes(lp);
  }

  private static String fmtMin(int m) { return String.format(java.util.Locale.US, "%02d:%02d", m / 60, m % 60); }

  /** "auto" = only while an event is coming up, "always", or "never". Older installs: the old switch meant "always". */
  private String panelMode() {
    String m = store.get("panel_mode");
    if (!m.isEmpty()) return m;
    return "1".equals(store.get("opt_panel")) ? "always" : "auto";
  }

  private int lookaheadDays() {
    try { return Integer.parseInt(store.get("lookahead_days")); } catch (NumberFormatException e) { return 7; }
  }

  private int prefetchCount() {
    try { return Math.max(1, Math.min(20, Integer.parseInt(store.get("prefetch")))); } catch (NumberFormatException e) { return 10; }
  }

  private int slideSeconds() {
    try { return Integer.parseInt(store.get(Store.SLIDE_SECONDS)); } catch (NumberFormatException e) { return 30; }
  }

  private int volumePercent() {
    android.media.AudioManager am = (android.media.AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
    int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
    return max == 0 ? 0 : Math.round(am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) * 100f / max);
  }

  /** Saved value, otherwise the system's current level. */
  private int currentBrightnessPercent() {
    String saved = store.get("brightness");
    if (!saved.isEmpty()) try { return Integer.parseInt(saved); } catch (NumberFormatException ignored) { }
    try { return Math.round(Settings.System.getInt(act.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS) * 100f / 255f); }
    catch (Exception e) { return 80; }
  }

  /** Runs a command, waits up to 8 seconds, returns its exit code (or -1 if it could not run). */
  private static int run(String... cmd) {
    try {
      Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
      p.getOutputStream().close();
      long end = System.currentTimeMillis() + 8000;
      while (System.currentTimeMillis() < end) {
        try { return p.exitValue(); } catch (IllegalThreadStateException running) { Thread.sleep(100); }
      }
      p.destroy();
      return 0;   // still running after 8s: the system is most likely already going down
    } catch (Exception e) {
      return -1;
    }
  }

  private static String checkId(String id) {
    if (!id.matches("[0-9a-fA-F-]{36}")) throw new IllegalArgumentException("bad photo id");
    return id;
  }

  private JSONObject dispatch(String name, JSONObject a) throws Exception {
    JSONObject o = new JSONObject();
    switch (name) {
      case "status":
        return o.put("immich", immich.configured()).put("microsoft", graph.configured())
            .put("immichUrl", store.get(Store.IMMICH_URL)).put("clientId", store.get(Store.MS_CLIENT).isEmpty() ? Graph.DEFAULT_CLIENT_ID : store.get(Store.MS_CLIENT))
            .put("sources", immich.sourcesString()).put("onlyFav", immich.onlyFavorites()).put("includeVideos", immich.includeVideos()).put("mediaMode", immich.mediaMode()).put("matchOrientation", immich.matchOrientation())
            .put("nightEnabled", Night.enabled(store)).put("nightOn", fmtMin(Night.onMin(store))).put("nightOff", fmtMin(Night.offMin(store)))
            .put("panelMode", panelMode()).put("lookaheadDays", lookaheadDays())
            .put("slideSeconds", slideSeconds()).put("prefetch", prefetchCount()).put("volume", volumePercent())
            .put("optSound", "1".equals(store.get("opt_sound"))).put("videoBase", videoServer == null ? "" : videoServer.base())
            .put("cacheReady", DiskCache.ready()).put("cacheUsedMb", DiskCache.usedBytes() / 1048576).put("cacheFiles", DiskCache.fileCount()).put("cacheLimitMb", DiskCache.limitBytes() / 1048576)
            .put("calendarIds", store.get(Store.MS_CALENDARS)).put("brightness", currentBrightnessPercent()).put("autoUpdate", UpdateReceiver.enabled(store)).put("hwRender", !"0".equals(store.get(Store.HW_RENDER))).put("hwActive", act.getWindow().getDecorView().isHardwareAccelerated()).put("hwTrip", store.get(Store.HW_TRIP)).put("optClock", "1".equals(store.get("opt_clock"))).put("optPanel", "1".equals(store.get("opt_panel")));
      case "setAutoUpdate":
        store.put("auto_update", a.getBoolean("value") ? "1" : "0");
        UpdateReceiver.arm(act.getApplicationContext(), store);
        return o;
      case "updateCheck":
        return Updater.check(act);
      case "updateInstall":
        Updater.install(act, a.getString("apkUrl"), a.getString("shaUrl"));
        return o;
      case "power": {
        // Goes through Android's own shutdown path (ShutdownActivity), run as root with the frame's su.
        String kind = a.getString("kind");
        String act;
        if (kind.equals("reboot")) act = "android.intent.action.REBOOT";
        else if (kind.equals("shutdown")) act = "android.intent.action.ACTION_REQUEST_SHUTDOWN";
        else throw new IllegalArgumentException("unknown power action");
        if (run("su", "-c", "am start -a " + act) != 0)
          if (run("su", "-c", kind.equals("reboot") ? "reboot" : "reboot -p") != 0)
            throw new java.io.IOException("Root access (su) is not available on this frame");
        return o;
      }
      case "setHw": {
        // Takes effect when the app process starts again, so restart it right away.
        store.put(Store.HW_RENDER, a.getBoolean("value") ? "1" : "0");
        store.remove(Store.HW_TRIP);
        Restart.relaunchSoon(act.getApplicationContext(), 1500);
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() { public void run() { android.os.Process.killProcess(android.os.Process.myPid()); } }, 400);
        return o;
      }
      case "setNight": {
        String on = a.getString("on"), off = a.getString("off");
        if (!on.matches("\\d\\d:\\d\\d") || !off.matches("\\d\\d:\\d\\d")) throw new IllegalArgumentException("times look like 07:30");
        store.put("night_on", on); store.put("night_off", off);
        store.put("night_enabled", a.getBoolean("enabled") ? "1" : "0");
        Night.arm(act, store);
        return o.put("dark", Night.darkNow(store));
      }
      case "setPanelMode": {
        String m = a.getString("mode");
        if (!m.equals("auto") && !m.equals("always") && !m.equals("never")) throw new IllegalArgumentException("unknown mode");
        store.put("panel_mode", m);
        return o;
      }
      case "setLookahead": {
        store.put("lookahead_days", String.valueOf(Math.max(1, Math.min(31, a.getInt("days")))));
        return o;
      }
      case "setSlide": {
        int sec = Math.max(3, Math.min(3600, a.getInt("seconds")));
        store.put(Store.SLIDE_SECONDS, String.valueOf(sec));
        return o;
      }
      case "setPrefetch":
        store.put("prefetch", String.valueOf(Math.max(1, Math.min(20, a.getInt("count")))));
        return o;
      case "setVolume": {
        // The system music volume (what <video> plays on); Android keeps it between restarts itself.
        final android.media.AudioManager am = (android.media.AudioManager) act.getSystemService(Activity.AUDIO_SERVICE);
        int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.round(Math.max(0, Math.min(100, a.getInt("value"))) / 100f * max), 0);
        return o;
      }
      case "setBrightness": {
        // Only affects this app's window (which is always in front as the home app); needs no permission.
        final int v = Math.max(5, Math.min(100, a.getInt("value")));
        if (a.optBoolean("save", false)) store.put("brightness", String.valueOf(v));
        act.runOnUiThread(new Runnable() { public void run() { applyBrightness(act, v); } });
        return o;
      }
      case "calendars":
        return o.put("calendars", graph.calendars());
      case "setCalendars": {
        JSONArray sel = a.optJSONArray("ids");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; sel != null && i < sel.length(); i++) {
          String id = sel.getString(i);
          if (!id.matches("[A-Za-z0-9_=\\-]{1,400}")) continue;      // Graph ids; never commas or slashes
          if (sb.length() > 0) sb.append(',');
          sb.append(id);
        }
        store.put(Store.MS_CALENDARS, sb.toString());
        return o;
      }
      case "orientStatus":
        return orientOnUi(new Callable<JSONObject>() { public JSONObject call() throws Exception { return orient.status(); } });
      case "orientRotate":
        return orientOnUi(new Callable<JSONObject>() { public JSONObject call() throws Exception { orient.rotateStep(); return orient.status(); } });
      case "orientCalibrate":
        return orientOnUi(new Callable<JSONObject>() { public JSONObject call() throws Exception {
          boolean ok = orient.calibrateHere();
          return orient.status().put("calibrated", ok); } });
      case "orientReverse":
        return orientOnUi(new Callable<JSONObject>() { public JSONObject call() throws Exception { orient.toggleReverse(); return orient.status(); } });
      case "orientDefault":
        return orientOnUi(new Callable<JSONObject>() { public JSONObject call() throws Exception { orient.setSystemDefault(); return orient.status(); } });
      case "setCacheLimit": {
        long mb = a.getLong("mb");
        if (mb < 256 || mb > 200000) throw new IllegalArgumentException("limit out of range");
        store.put("cache_mb", String.valueOf(mb));
        DiskCache.trim();
        return o;
      }
      case "markHeavy":
        immich.markHeavy(checkId(a.getString("id")));
        return o;
      case "clearCache":
        DiskCache.clear();
        immich.clearHeavy();
        return o;
      case "setOption": {
        String name2 = a.getString("name");
        if (!name2.equals("clock") && !name2.equals("panel") && !name2.equals("sound")) throw new IllegalArgumentException("unknown option");
        store.put("opt_" + name2, a.getBoolean("value") ? "1" : "0");
        return o;
      }
      case "immichLogin":
        immich.loginAndCreateKey(a.getString("url"), a.getString("email"), a.getString("password"), a.optBoolean("edit", true));
        return o.put("albums", immich.albums());
      case "immichKey":
        immich.setKey(a.getString("url"), a.getString("key"));
        return o.put("albums", immich.albums());
      case "albums":
        return o.put("albums", immich.albums());
      case "people":
        return o.put("people", immich.people());
      case "moments":
        return o.put("moments", immich.moments());
      case "setSources": {
        JSONArray sel = a.optJSONArray("ids");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; sel != null && i < sel.length(); i++) {
          String t = sel.getString(i);
          if (!t.matches("(album|person|memory):([0-9a-fA-F-]{36}|all)") || (t.startsWith("album:") && t.endsWith("all"))
              || (t.startsWith("person:") && t.endsWith("all"))) continue;
          if (sb.length() > 0) sb.append(',');
          sb.append(t);
        }
        store.put(Store.SOURCES, sb.toString());
        if (a.has("onlyFav")) store.put(Store.ONLY_FAV, a.getBoolean("onlyFav") ? "1" : "0");
        if (a.has("mediaMode")) store.put(Store.INCLUDE_VIDEOS, String.valueOf(Math.max(0, Math.min(2, a.getInt("mediaMode")))));
        else if (a.has("includeVideos")) store.put(Store.INCLUDE_VIDEOS, a.getBoolean("includeVideos") ? "1" : "0");
        if (a.has("matchOrientation")) store.put(Store.MATCH_ORIENT, a.getBoolean("matchOrientation") ? "1" : "0");
        store.remove(Store.ALBUM_ID);
        immich.setKey(store.get(Store.IMMICH_URL), store.get(Store.IMMICH_KEY));  // reset the photo list
        return o;
      }
      case "immichForget":
        store.remove(Store.IMMICH_KEY, Store.ALBUM_ID, Store.SOURCES);
        immich.setKey(store.get(Store.IMMICH_URL), "");
        return o;
      case "nextPhoto": {
        String id = immich.nextId(a.optBoolean("landscape", true));
        return o.put("src", id == null ? JSONObject.NULL : "/photo/" + id).put("id", id == null ? JSONObject.NULL : id)
            .put("video", id != null && immich.isVideo(id));
      }
      case "info":
        return immich.details(checkId(a.getString("id")));
      case "favorite":
        immich.setFavorite(checkId(a.getString("id")), a.getBoolean("value"));
        return o;
      case "trash":
        immich.trash(checkId(a.getString("id")));
        return o;
      case "msStart":
        return graph.startDeviceCode(a.getString("clientId"));
      case "msStatus":
        return o.put("state", graph.state()).put("error", graph.error()).put("connected", graph.configured());
      case "msForget":
        graph.signOut();
        store.remove(Store.MS_CALENDARS);
        return o;
      case "events":
        if (!graph.configured()) return new JSONObject().put("tz", java.util.TimeZone.getDefault().getID())
            .put("now", "").put("error", "").put("days", new JSONArray()).put("notConnected", true);
        return graph.events(a.optInt("days", 7));
      default:
        throw new IllegalArgumentException("unknown call: " + name);
    }
  }
}
