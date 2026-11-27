package net.local.framehub;

/**
 * One-time fixes to the frame's own system, run in the background when the app starts.
 *
 * The firmware starts SuperSU's "daemonsu --auto-daemon" from init.rc as a normal service. That program
 * does its work and exits, and because the service is not marked "oneshot" Android restarts it every
 * five seconds, forever. Each run remounts /system read-write and back, which rewrites the filesystem
 * superblock and journal on the eMMC about 20,000 times a day for nothing.
 *
 * Once root works (so the daemon is already up) we tell init to stop restarting that service. Root keeps
 * working: the daemon itself runs on its own. The change lasts until the next restart of the frame; the
 * app does it again at every start.
 */
final class SystemTweaks {
  private SystemTweaks() { }

  static void run() {
    new Thread(new Runnable() {
      public void run() {
        try {
          Thread.sleep(20000);                       // let the system finish booting first
          if (exec("id") != 0) return;               // no root: leave everything as it is
          exec("[ \"$(getprop init.svc.daemonsu)\" = running ] || [ \"$(getprop init.svc.daemonsu)\" = restarting ] && stop daemonsu");
        } catch (InterruptedException ignored) { }
      }
    }, "system-tweaks").start();
  }

  private static int exec(String cmd) {
    try {
      Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
      p.getOutputStream().close();
      long end = System.currentTimeMillis() + 8000;
      while (System.currentTimeMillis() < end) {
        try { return p.exitValue(); } catch (IllegalThreadStateException running) { Thread.sleep(100); }
      }
      p.destroy();
    } catch (Exception ignored) { }
    return -1;
  }
}
