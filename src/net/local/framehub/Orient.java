package net.local.framehub;

import android.app.Activity;
import android.content.pm.ActivityInfo;
import android.graphics.Point;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Screen orientation that follows the frame's accelerometer.
 *
 * Why not just let Android do it: this frame's accelerometer is mounted differently from what Android's
 * stock mapping expects (it reads z negative while the screen faces up), so Android rotates the
 * screen the wrong way up. So we read the sensor ourselves and let the user calibrate once: put the
 * frame the way it is normally used, rotate the view until it looks right, then press "use the sensor".
 *
 * Rotation indices are Android's Surface.ROTATION_*: 0, 1 (device turned 90 degrees counter-clockwise),
 * 2, 3. The index the sensor implies is where the "up" direction points in the device's plane,
 * angle measured from +y towards +x, in 90 degree steps.
 *
 * Modes (stored in Store): "system" = the old behaviour (landscape, either way up, by Android's sensor),
 * "fixed" = one chosen rotation, "auto" = our own sensor logic plus the calibration offset.
 */
final class Orient implements SensorEventListener {
  private final Activity act;
  private final Store store;
  private final SensorManager sm;
  private final Sensor acc;

  private final Handler ui = new Handler(Looper.getMainLooper());
  private boolean probing;
  private float x, y, z;
  private boolean have;
  private int cand = -1, applied = -1;
  private long candSince;

  Orient(Activity act, Store store) {
    this.act = act;
    this.store = store;
    sm = (SensorManager) act.getSystemService(Activity.SENSOR_SERVICE);
    acc = sm == null ? null : sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
  }

  void start() {
    if (acc != null) sm.registerListener(this, acc, SensorManager.SENSOR_DELAY_NORMAL);
    applyMode();
  }

  void stop() {
    if (sm != null) sm.unregisterListener(this);
  }

  String mode() {
    String m = store.get("orient_mode");
    return m.isEmpty() ? "system" : m;
  }

  private int geti(String key) {
    try { return Integer.parseInt(store.get(key)); } catch (NumberFormatException e) { return 0; }
  }

  /** Where the display is turned right now (0..3). */
  int displayRotation() {
    return act.getWindowManager().getDefaultDisplay().getRotation();
  }

  /**
   * Which display rotation each orientation constant produces differs between devices (here "portrait"
   * ends up at 270 degrees, not 90), so we ask the device once: apply landscape and portrait, read back the
   * rotation, and remember it. Reverse landscape / reverse portrait are the opposite rotations (+2).
   */
  private int[] map() {
    String m = store.get("orient_map");
    if (m.isEmpty()) return null;
    try {
      String[] p = m.split(",");
      return new int[] { Integer.parseInt(p[0]), Integer.parseInt(p[1]) };
    } catch (Exception e) { return null; }
  }

  private void ensureMap(final Runnable then) {
    if (map() != null) { then.run(); return; }
    probing = true;
    act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
    ui.postDelayed(new Runnable() { public void run() {
      final int land = displayRotation();
      act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
      ui.postDelayed(new Runnable() { public void run() {
        int port = displayRotation();
        if (port == land) { port = (land + 1) % 4; }     // portrait did not change anything: fall back to the usual
        store.put("orient_map", land + "," + port);
        probing = false;
        then.run();
      } }, 1200);
    } }, 1200);
  }

  private int constantFor(int idx) {
    idx = ((idx % 4) + 4) % 4;
    int[] m = map();
    int land = m == null ? 0 : m[0], port = m == null ? 1 : m[1];
    if (idx == land) return ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
    if (idx == (land + 2) % 4) return ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE;
    if (idx == port) return ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
    return ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT;
  }

  /** Applies the stored mode (called on start and after any change). */
  void applyMode() {
    final String m = mode();
    if (!m.equals("system") && map() == null) { ensureMap(new Runnable() { public void run() { applyMode(); } }); return; }
    if (m.equals("fixed")) {
      applied = geti("orient_fixed");
      act.setRequestedOrientation(constantFor(applied));
    } else if (m.equals("auto")) {
      int idx = sensorIndex();
      applied = idx >= 0 ? (idx + geti("orient_offset")) % 4 : geti("orient_fixed");
      act.setRequestedOrientation(constantFor(applied));
    } else {
      applied = -1;
      act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }
  }

  /** The rotation index the accelerometer implies, or -1 if the frame lies too flat to tell. */
  int sensorIndex() {
    if (!have) return -1;
    boolean flip = "1".equals(store.get("orient_flip"));
    float wx = x, wy = flip ? -y : y;
    if (Math.hypot(wx, wy) < 4.0) return -1;
    int r = Math.round((float) Math.toDegrees(Math.atan2(wx, wy)) / 90f);
    r = ((r % 4) + 4) % 4;
    if ("1".equals(store.get("orient_rev"))) r = (4 - r) % 4;
    return r;
  }

  @Override
  public void onSensorChanged(SensorEvent e) {
    float a = have ? 0.2f : 1f;                     // smooth the readings
    x += a * (e.values[0] - x); y += a * (e.values[1] - y); z += a * (e.values[2] - z);
    have = true;
    if (probing || !mode().equals("auto")) return;
    int idx = sensorIndex();
    if (idx < 0) return;
    int want = (idx + geti("orient_offset")) % 4;
    if (want == applied) { cand = -1; return; }
    long now = System.currentTimeMillis();
    if (want != cand) { cand = want; candSince = now; return; }
    if (now - candSince > 1200) {                   // only turn once the frame has stayed there a moment
      applied = want;
      act.setRequestedOrientation(constantFor(want));
      cand = -1;
    }
  }

  @Override public void onAccuracyChanged(Sensor s, int accuracy) { }

  /* ---- called by the settings screen, on the UI thread ---- */

  void rotateStep() {
    final int next = (displayRotation() + 1) % 4;
    ensureMap(new Runnable() { public void run() {
      store.put("orient_mode", "fixed");
      store.put("orient_fixed", String.valueOf(next));
      applyMode();
    } });
  }

  /** The view looks upright right now: remember how the sensor reads in this position. */
  boolean calibrateHere() {
    if (!have) return false;
    store.put("orient_flip", z < 0 ? "1" : "0");     // decided here, where the frame faces up on its stand
    int idx = sensorIndex();
    if (idx < 0) return false;                       // lying flat: no direction to learn from
    store.put("orient_offset", String.valueOf((displayRotation() - idx + 4) % 4));
    store.put("orient_mode", "auto");
    cand = -1;
    final int keep = displayRotation();
    ensureMap(new Runnable() { public void run() {
      store.put("orient_fixed", String.valueOf(keep));
      applied = keep;
      act.setRequestedOrientation(constantFor(keep));   // go back to what the user confirmed as upright
    } });
    return true;
  }

  void toggleReverse() {
    store.put("orient_rev", "1".equals(store.get("orient_rev")) ? "0" : "1");
    if (mode().equals("auto")) calibrateHere();      // keep what is on screen as upright
  }

  void setSystemDefault() {
    store.put("orient_mode", "system");
    applyMode();
  }

  JSONObject status() throws JSONException {
    return new JSONObject().put("mode", mode()).put("rotation", displayRotation()).put("sensorIndex", sensorIndex())
        .put("reverse", "1".equals(store.get("orient_rev"))).put("hasSensor", acc != null)
        .put("x", Math.round(x * 10) / 10.0).put("y", Math.round(y * 10) / 10.0).put("z", Math.round(z * 10) / 10.0);
  }
}
