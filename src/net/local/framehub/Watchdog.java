package net.local.framehub;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;

/**
 * Notices when the app's screen thread stops responding and gets the frame going again by itself.
 *
 * Once, after a day and a half, the WebView's graphics thread hung inside the GPU driver and Android showed
 * "app not responding" on a frame nobody was watching. A helper thread checks every 20 seconds that the main
 * thread still answers. If it has not for 90 seconds, the app process is killed and started again. If the
 * process cannot be killed (stuck in the driver), a root helper restarts the whole frame 30 seconds later,
 * at most once every 6 hours so a persistent fault cannot cause a reboot loop.
 */
final class Watchdog {
  private Watchdog() { }

  private static volatile long beat = SystemClock.uptimeMillis();
  private static boolean started;

  static synchronized void start(final Context ctx, final Store store) {
    if (started) return;
    started = true;
    final Handler ui = new Handler(Looper.getMainLooper());
    ui.post(new Runnable() { public void run() { beat = SystemClock.uptimeMillis(); ui.postDelayed(this, 5000); } });
    Thread t = new Thread(new Runnable() {
      public void run() {
        while (true) {
          try { Thread.sleep(20000); } catch (InterruptedException e) { return; }
          if (SystemClock.uptimeMillis() - beat > 90000) recover(ctx, store);
        }
      }
    }, "watchdog");
    t.setDaemon(true);
    t.start();
  }

  /** What the screen thread was doing, for the log. */
  private static String mainStack() {
    StringBuilder sb = new StringBuilder();
    for (StackTraceElement e : Looper.getMainLooper().getThread().getStackTrace()) sb.append("    at ").append(e).append('\n');
    return sb.toString();
  }

  private static void recover(Context ctx, Store store) {
    int pid = Process.myPid();
    // If the GPU drew for us, assume it was the cause: next start draws in software, and keep a note of what happened.
    boolean wasHw = !"0".equals(store.get(Store.HW_RENDER));
    String stack = mainStack();
    try {
      java.io.FileWriter w = new java.io.FileWriter(new java.io.File(ctx.getFilesDir(), "watchdog.log"), true);
      w.write(new java.util.Date() + "  main thread frozen > 90 s (hardware drawing " + (wasHw ? "was on" : "was off") + ")\n" + stack + "\n");
      w.close();
    } catch (Exception ignored) { }
    if (wasHw) {
      store.put(Store.HW_RENDER, "0");
      store.put(Store.HW_TRIP, String.valueOf(System.currentTimeMillis()));
    }
    long last = 0;
    try { last = Long.parseLong(store.get("wd_reboot")); } catch (NumberFormatException ignored) { }
    long wall = System.currentTimeMillis();
    if (wall - last > 6L * 3600 * 1000) {
      store.put("wd_reboot", String.valueOf(wall));
      try {
        new ProcessBuilder("su", "-c", "(sleep 30; grep -q net.local.framehub /proc/" + pid + "/cmdline 2>/dev/null && reboot) </dev/null >/dev/null 2>&1 &").start();
      } catch (Exception ignored) { }
    }
    Restart.relaunchSoon(ctx, 3000);
    Process.killProcess(pid);
  }
}
