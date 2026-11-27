package net.local.framehub;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import java.util.Calendar;

/**
 * Night schedule: show images between two times of day and switch the display off outside them.
 *
 * Settings (in Store): night_enabled "1"/"0", night_on "HH:MM" (start showing), night_off "HH:MM" (go dark).
 * The display is switched off and on with the frame's root su ("input keyevent" SLEEP / WAKEUP), the same
 * thing the power button does. An exact alarm fires at each boundary, also while the frame is asleep.
 */
final class Night {
  private Night() { }

  static boolean enabled(Store s) { return "1".equals(s.get("night_enabled")); }

  static int minutes(String hhmm, int fallback) {
    try {
      String[] p = hhmm.split(":");
      int h = Integer.parseInt(p[0]), m = Integer.parseInt(p[1]);
      if (h >= 0 && h < 24 && m >= 0 && m < 60) return h * 60 + m;
    } catch (Exception ignored) { }
    return fallback;
  }

  static int onMin(Store s) { return minutes(s.get("night_on"), 7 * 60); }
  static int offMin(Store s) { return minutes(s.get("night_off"), 22 * 60); }

  /** True while the display should be dark. */
  static boolean darkNow(Store s) {
    if (!enabled(s)) return false;
    Calendar c = Calendar.getInstance();
    int m = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
    int on = onMin(s), off = offMin(s);
    if (on == off) return false;                         // no window: never dark
    return on < off ? (m < on || m >= off) : (m >= off && m < on);
  }

  private static long nextAt(int minuteOfDay) {
    Calendar c = Calendar.getInstance();
    c.set(Calendar.HOUR_OF_DAY, minuteOfDay / 60); c.set(Calendar.MINUTE, minuteOfDay % 60);
    c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
    if (c.getTimeInMillis() <= System.currentTimeMillis() + 1000) c.add(Calendar.DAY_OF_MONTH, 1);
    return c.getTimeInMillis();
  }

  private static PendingIntent pending(Context ctx) {
    return PendingIntent.getBroadcast(ctx, 4711, new Intent(ctx, NightReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT);
  }

  /** Sets (or cancels) the alarm for the next switch of the schedule. */
  static void arm(Context ctx, Store s) {
    AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
    PendingIntent pi = pending(ctx);
    am.cancel(pi);
    if (!enabled(s) || onMin(s) == offMin(s)) return;
    long when = Math.min(nextAt(onMin(s)), nextAt(offMin(s)));
    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
  }

  static boolean screenOn(Context ctx) {
    return ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE)).isInteractive();
  }

  private static void key(int code) {
    try {
      Process p = new ProcessBuilder("su", "-c", "input keyevent " + code).redirectErrorStream(true).start();
      p.getOutputStream().close();
      long end = System.currentTimeMillis() + 6000;
      while (System.currentTimeMillis() < end) {
        try { p.exitValue(); return; } catch (IllegalThreadStateException running) { Thread.sleep(100); }
      }
      p.destroy();
    } catch (Exception ignored) { }
  }

  static void sleepScreen() { key(223); }   // KEYCODE_SLEEP
  static void wakeScreen() { key(224); }    // KEYCODE_WAKEUP

  /** Brings the display in line with the schedule (blocking: run it off the UI thread). */
  static void apply(Context ctx, Store s) {
    if (!enabled(s)) return;
    boolean dark = darkNow(s), on = screenOn(ctx);
    if (dark && on) sleepScreen();
    else if (!dark && !on) wakeScreen();
  }
}
