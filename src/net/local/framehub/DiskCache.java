package net.local.framehub;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Photo and video cache on the frame's microSD card, so the frame keeps working when Immich is unreachable
 * and never has to fetch the same picture twice. It also keeps this traffic off the internal flash.
 *
 * The card is formatted ext4 with the label "framecache" and mounted with root at /data/framecache. Nothing
 * is cached unless that exact mount is present (made with su --mount-master, or apps would not see it): without the card (or with a stranger's card) the cache is
 * simply off, and never writes to the internal storage. Files are only copies of what Immich holds, so a
 * lost or corrupt card costs nothing. The oldest files go first when the size limit is reached.
 */
final class DiskCache {
  private DiskCache() { }

  static final String MOUNT = "/data/framecache";
  private static final String DEV = "/dev/block/mmcblk1";
  static final long DEFAULT_LIMIT_MB = 16384;

  private static volatile boolean ready;
  private static File photos, videos;
  private static long used;
  private static int count;
  private static Store store;
  private static final Object lock = new Object();
  private static final Set<String> filling = new HashSet<String>();

  static boolean ready() { return ready; }

  /** Mounts the card if needed (in the background) and starts the cache once the mount is there. */
  static void start(final Store s) {
    store = s;
    new Thread(new Runnable() {
      public void run() {
        try {
          if (!mounted()) {
            exec("[ -b " + DEV + " ] && blkid " + DEV + " | grep -q 'LABEL=\"framecache\"' && { mkdir -p " + MOUNT
                + "; e2fsck -p " + DEV + "; mount -t ext4 -o noatime,nodiratime,nosuid,nodev,noexec " + DEV + " " + MOUNT
                + " && chown " + android.os.Process.myUid() + ":" + android.os.Process.myUid() + " " + MOUNT + " && chmod 770 " + MOUNT + "; }", 180000);
          }
          if (!mounted()) return;
          File base = new File(MOUNT, "hub");
          photos = new File(base, "p");
          videos = new File(base, "v");
          if (!(photos.isDirectory() || photos.mkdirs()) || !(videos.isDirectory() || videos.mkdirs())) return;
          scan();
          ready = true;
          trim();
        } catch (Exception ignored) { }
      }
    }, "disk-cache-start").start();
  }

  private static boolean mounted() {
    try {
      java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/mounts"));
      try {
        String l;
        while ((l = r.readLine()) != null) if (l.startsWith(DEV + " " + MOUNT + " ext4")) return true;
      } finally { r.close(); }
    } catch (IOException ignored) { }
    return false;
  }

  private static int exec(String cmd, long timeoutMs) {
    try {
      Process p = new ProcessBuilder("su", "--mount-master", "-c", cmd).redirectErrorStream(true).start();
      p.getOutputStream().close();
      long end = System.currentTimeMillis() + timeoutMs;
      while (System.currentTimeMillis() < end) {
        try { return p.exitValue(); } catch (IllegalThreadStateException running) { Thread.sleep(200); }
      }
      p.destroy();
    } catch (Exception ignored) { }
    return -1;
  }

  private static void scan() {
    long total = 0; int n = 0;
    for (File dir : new File[] { photos, videos }) {
      File[] fs = dir.listFiles();
      if (fs == null) continue;
      for (File f : fs) {
        if (f.getName().endsWith(".part")) { f.delete(); continue; }   // an interrupted download
        total += f.length(); if (!f.getName().endsWith(".ct")) n++;
      }
    }
    synchronized (lock) { used = total; count = n; }
  }

  static long limitBytes() {
    long mb = DEFAULT_LIMIT_MB;
    try { String v = store.get("cache_mb"); if (!v.isEmpty()) mb = Long.parseLong(v); } catch (NumberFormatException ignored) { }
    return mb * 1048576L;
  }

  /* ---- photos ---- */

  private static final String[] EXT = { "jpg", "webp", "png" };

  static Http.Resp getPhoto(String id) {
    if (!ready) return null;
    for (String e : EXT) {
      File f = new File(photos, id + "." + e);
      if (!f.isFile()) continue;
      try {
        byte[] b = new byte[(int) f.length()];
        InputStream in = new FileInputStream(f);
        try {
          int off = 0, n;
          while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
          if (off != b.length) return null;
        } finally { in.close(); }
        f.setLastModified(System.currentTimeMillis());
        Http.Resp r = new Http.Resp();
        r.code = 200; r.body = b; r.contentType = e.equals("jpg") ? "image/jpeg" : "image/" + e;
        return r;
      } catch (IOException ex) { return null; }
    }
    return null;
  }

  static void putPhoto(String id, Http.Resp r) {
    if (!ready || r.body == null || r.body.length == 0) return;
    String ct = r.contentType == null ? "" : r.contentType;
    String ext = ct.contains("webp") ? "webp" : ct.contains("png") ? "png" : "jpg";
    File f = new File(photos, id + "." + ext), tmp = new File(photos, id + ".part");
    try {
      OutputStream o = new FileOutputStream(tmp);
      try { o.write(r.body); } finally { o.close(); }
      if (!tmp.renameTo(f)) { tmp.delete(); return; }
      added(r.body.length);
    } catch (IOException e) { tmp.delete(); }
  }

  /** An id we hold a photo (or video) of, chosen at random: what to show when Immich is unreachable. */
  static String randomId() {
    if (!ready) return null;
    String[] names = photos.list();
    if (names == null || names.length == 0) return null;
    String n = names[new Random().nextInt(names.length)];
    int dot = n.indexOf('.');
    return dot == 36 && !n.endsWith(".part") ? n.substring(0, 36) : null;
  }

  /* ---- videos ---- */

  /** The fully cached video, or null. */
  static File video(String id) {
    if (!ready) return null;
    File f = new File(videos, id + ".mp4");
    if (!f.isFile()) return null;
    f.setLastModified(System.currentTimeMillis());
    return f;
  }

  static String videoType(String id) {
    try {
      File t = new File(videos, id + ".ct");
      if (t.isFile()) {
        java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(t));
        try { String l = r.readLine(); if (l != null && l.startsWith("video/")) return l; } finally { r.close(); }
      }
    } catch (IOException ignored) { }
    return "video/mp4";
  }

  /** Downloads the whole video in the background so the next play comes from the card. */
  static void fillVideo(final String id, final Immich immich) {
    if (!ready) return;
    synchronized (lock) { if (filling.contains(id)) return; filling.add(id); }
    new Thread(new Runnable() {
      public void run() {
        java.net.HttpURLConnection up = null;
        File tmp = new File(videos, id + ".part");
        try {
          if (new File(videos, id + ".mp4").exists()) return;
          up = immich.openVideo(id, null);
          if (up.getResponseCode() != 200) return;
          long len = up.getContentLength();
          if (len > limitBytes() / 4) return;                 // too big to be worth it
          long done = 0;
          InputStream in = up.getInputStream();
          OutputStream o = new FileOutputStream(tmp);
          try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) { o.write(buf, 0, n); done += n; }
          } finally { o.close(); in.close(); }
          if (len > 0 && done != len) { tmp.delete(); return; }
          String type = up.getContentType() == null ? "video/mp4" : up.getContentType().split(";")[0];
          OutputStream t = new FileOutputStream(new File(videos, id + ".ct"));
          try { t.write(type.getBytes("UTF-8")); } finally { t.close(); }
          if (tmp.renameTo(new File(videos, id + ".mp4"))) added(done);
        } catch (IOException e) {
          tmp.delete();
        } finally {
          if (up != null) up.disconnect();
          synchronized (lock) { filling.remove(id); }
        }
      }
    }, "video-cache").start();
  }

  /* ---- housekeeping ---- */

  static void remove(String id) {
    if (!ready) return;
    long freed = 0; int n = 0;
    for (File f : new File[] { new File(photos, id + ".jpg"), new File(photos, id + ".webp"), new File(photos, id + ".png"),
        new File(videos, id + ".mp4"), new File(videos, id + ".ct") }) {
      long l = f.length();
      if (f.delete()) { freed += l; if (!f.getName().endsWith(".ct")) n++; }
    }
    synchronized (lock) { used = Math.max(0, used - freed); count = Math.max(0, count - n); }
  }

  private static void added(long bytes) {
    boolean over;
    synchronized (lock) { used += bytes; count++; over = used > limitBytes(); }
    if (over) trim();
  }

  /** Deletes the least recently used files until the cache is down to 90 % of its limit. */
  static void trim() {
    if (!ready) return;
    final long goal = limitBytes() / 10 * 9;
    synchronized (lock) { if (used <= limitBytes()) return; }
    List<File> all = new ArrayList<File>();
    for (File dir : new File[] { photos, videos }) { File[] fs = dir.listFiles(); if (fs != null) all.addAll(Arrays.asList(fs)); }
    final java.util.Map<File, Long> age = new java.util.HashMap<File, Long>();
    for (File f : all) age.put(f, f.lastModified());
    Collections.sort(all, new Comparator<File>() {
      public int compare(File a, File b) { return age.get(a).compareTo(age.get(b)); }
    });
    long total = 0;
    for (File f : all) total += f.length();
    int n = all.size();
    for (File f : all) {
      if (total <= goal) break;
      if (f.getName().endsWith(".part")) continue;
      long l = f.length();
      if (f.delete()) { total -= l; if (!f.getName().endsWith(".ct")) n--; }
    }
    synchronized (lock) { used = total; count = n; }
  }

  static void clear() {
    if (!ready) return;
    for (File dir : new File[] { photos, videos }) {
      File[] fs = dir.listFiles();
      if (fs != null) for (File f : fs) if (!f.getName().endsWith(".part")) f.delete();
    }
    scan();
  }

  static long usedBytes() { synchronized (lock) { return used; } }
  static int fileCount() { synchronized (lock) { return count; } }
}
