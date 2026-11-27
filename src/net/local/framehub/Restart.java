package net.local.framehub;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.util.Calendar;

/**
 * Restarts the app's own process once a night (04:00) and brings it straight back up.
 *
 * Why: a WebView that has been drawing full-screen photos and videos for days slowly piles up graphics
 * memory, and on this frame the GPU driver once hung after about a day and a half. A fresh process every
 * night keeps that from building up; at 04:00 nobody is looking, and the restart takes a few seconds.
 */
public final class Restart extends BroadcastReceiver {
  private static final int HOUR = 4;

  private static PendingIntent trigger(Context ctx) {
    return PendingIntent.getBroadcast(ctx, 4712, new Intent(ctx, Restart.class), PendingIntent.FLAG_UPDATE_CURRENT);
  }

  /** Sets the alarm for the next 04:00 (safe to call as often as you like). */
  static void arm(Context ctx) {
    Calendar c = Calendar.getInstance();
    c.set(Calendar.HOUR_OF_DAY, HOUR); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
    if (c.getTimeInMillis() <= System.currentTimeMillis() + 60000) c.add(Calendar.DAY_OF_MONTH, 1);
    AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), trigger(ctx));
  }

  /** Starts the app again shortly (the alarm outlives this process). */
  static void relaunchSoon(Context ctx, long delayMs) {
    Intent i = new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    PendingIntent pi = PendingIntent.getActivity(ctx, 4713, i, PendingIntent.FLAG_UPDATE_CURRENT);
    AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
    am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, android.os.SystemClock.elapsedRealtime() + delayMs, pi);
  }

  @Override
  public void onReceive(Context ctx, Intent intent) {
    arm(ctx);                       // tomorrow's alarm
    relaunchSoon(ctx, 3000);
    android.os.Process.killProcess(android.os.Process.myPid());
  }
}
