package net.local.framehub;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

import org.json.JSONObject;

import java.util.Calendar;
import java.util.Random;

/**
 * Optional nightly update check (Store "auto_update" = "1"; off by default).
 *
 * The alarm goes off at a random time between 01:00 and 03:00, picked once per night and remembered, so that
 * many frames do not all ask GitHub at the same moment. If a newer release is out, it is installed right away
 * (the app restarts itself). Failures are only logged; the next night tries again.
 */
public final class UpdateReceiver extends BroadcastReceiver {
  private static final String AT = "update_at";   // epoch millis of the planned check

  private static PendingIntent trigger(Context ctx) {
    return PendingIntent.getBroadcast(ctx, 4714, new Intent(ctx, UpdateReceiver.class), PendingIntent.FLAG_UPDATE_CURRENT);
  }

  static boolean enabled(Store s) { return "1".equals(s.get("auto_update")); }

  /** Sets the alarm if the feature is on, cancels it if not. Safe to call often: an existing future time is kept. */
  static void arm(Context ctx, Store s) {
    AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
    if (!enabled(s)) { am.cancel(trigger(ctx)); s.remove(AT); return; }
    long now = System.currentTimeMillis(), at = 0;
    try { at = Long.parseLong(s.get(AT)); } catch (NumberFormatException ignored) { }
    if (at <= now) {
      Calendar c = Calendar.getInstance();
      c.set(Calendar.HOUR_OF_DAY, 1); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
      c.add(Calendar.MINUTE, new Random().nextInt(120));
      if (c.getTimeInMillis() <= now + 60000) {          // today's window has passed: tomorrow
        c.set(Calendar.HOUR_OF_DAY, 1); c.set(Calendar.MINUTE, 0);
        c.add(Calendar.DAY_OF_MONTH, 1);
        c.add(Calendar.MINUTE, new Random().nextInt(120));
      }
      at = c.getTimeInMillis();
      s.put(AT, String.valueOf(at));
    }
    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, trigger(ctx));
  }

  @Override
  public void onReceive(final Context ctx, Intent intent) {
    final PendingResult result = goAsync();
    final Store store = new Store(ctx);
    store.remove(AT);
    arm(ctx, store);                                      // tomorrow's check, before anything can go wrong
    PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
    final PowerManager.WakeLock wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "framehub:update");
    wl.acquire(4 * 60 * 1000L);
    new Thread(new Runnable() {
      public void run() {
        try {
          if (!enabled(store)) return;
          JSONObject r = Updater.check(ctx);
          if (r.optBoolean("newer")) Updater.install(ctx, r.getString("apkUrl"), r.getString("shaUrl"));
        } catch (Exception e) {
          store.put("update_error", new java.util.Date() + ": " + e.getMessage());
        } finally {
          if (wl.isHeld()) wl.release();
          result.finish();
        }
      }
    }, "auto-update").start();
  }
}
