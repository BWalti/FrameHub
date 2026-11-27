package net.local.framehub;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Over-the-air updates from GitHub Releases (public repo, no credentials).
 *
 * A release is tagged vMAJOR.MINOR.PATCH and carries two assets: framehub.apk and framehub.apk.sha256.
 * The version code is MAJOR*10000 + MINOR*100 + PATCH (see build.sh). The APK is only installed when it is
 * newer, its SHA-256 matches the published one, and it is signed with the same key as the running app.
 * Installing needs root (the frame has su): "pm install -r" run from a detached root shell, which then
 * starts the app again.
 */
final class Updater {
  /** Change this when the repository moves. */
  static final String REPO = "BWalti/FrameHub";
  private static final String APK = "framehub.apk";
  private static final String SHA = "framehub.apk.sha256";

  private Updater() { }

  static int currentCode(Context c) throws Exception {
    return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
  }

  static String currentName(Context c) {
    try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
  }

  /** Asks GitHub for the latest release. Returns current, latest, newer, apkUrl, shaUrl. */
  static JSONObject check(Context c) throws Exception {
    Http.Resp r = Http.request("GET", "https://api.github.com/repos/" + REPO + "/releases/latest",
        java.util.Collections.singletonMap("Accept", "application/vnd.github+json"), null);
    if (r.code == 404) return new JSONObject().put("current", currentName(c)).put("latest", currentName(c)).put("newer", false);
    if (r.code != 200) throw new IOException("GitHub answered " + r.code);
    JSONObject rel = new JSONObject(r.text());
    String tag = rel.optString("tag_name", "");
    int code = codeOf(tag);
    String apk = null, sha = null;
    JSONArray assets = rel.optJSONArray("assets");
    if (assets != null) for (int i = 0; i < assets.length(); i++) {
      JSONObject a = assets.getJSONObject(i);
      if (APK.equals(a.optString("name"))) apk = a.optString("browser_download_url");
      if (SHA.equals(a.optString("name"))) sha = a.optString("browser_download_url");
    }
    boolean newer = code > currentCode(c) && apk != null && sha != null;
    return new JSONObject().put("current", currentName(c)).put("latest", tag.replaceFirst("^v", ""))
        .put("newer", newer).put("apkUrl", apk == null ? "" : apk).put("shaUrl", sha == null ? "" : sha)
        .put("notes", rel.optString("body", ""));
  }

  static int codeOf(String tag) {
    java.util.regex.Matcher m = java.util.regex.Pattern.compile("^v?(\\d+)\\.(\\d+)\\.(\\d+)$").matcher(tag.trim());
    if (!m.matches()) return -1;
    return Integer.parseInt(m.group(1)) * 10000 + Integer.parseInt(m.group(2)) * 100 + Integer.parseInt(m.group(3));
  }

  /** Downloads, verifies and installs. On success the process is replaced by the new version; returns only on failure. */
  static void install(Context c, String apkUrl, String shaUrl) throws Exception {
    if (!apkUrl.startsWith("https://github.com/" + REPO + "/") || !shaUrl.startsWith("https://github.com/" + REPO + "/"))
      throw new IOException("Update address is not from the expected repository");
    String want = new String(download(shaUrl, null), "UTF-8").trim().split("\\s+")[0].toLowerCase(java.util.Locale.US);
    File f = new File(c.getCacheDir(), "update.apk");
    download(apkUrl, f);
    if (!sha256(f).equals(want)) { f.delete(); throw new IOException("Checksum of the download does not match"); }
    if (!sameSigner(c, f)) { f.delete(); throw new IOException("Update is signed with a different key"); }
    f.setReadable(true, false);
    String path = f.getAbsolutePath();
    String cmd = "nohup sh -c 'pm install -r " + path + " > " + path + ".log 2>&1; am start -n "
        + c.getPackageName() + "/.MainActivity' >/dev/null 2>&1 &";
    Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
    p.getOutputStream().close();
    if (p.waitFor() != 0) throw new IOException("Root access (su) is not available on this frame");
    // pm install replaces this process within a few seconds; if we are still here, it did not work
    try { Thread.sleep(60000); } catch (InterruptedException ignored) { }
    throw new IOException("Install did not complete (see " + path + ".log)");
  }

  private static boolean sameSigner(Context c, File apk) throws Exception {
    PackageManager pm = c.getPackageManager();
    PackageInfo mine = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
    PackageInfo theirs = pm.getPackageArchiveInfo(apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
    if (theirs == null || theirs.signatures == null || mine.signatures == null) return false;
    return Arrays.equals(mine.signatures[0].toByteArray(), theirs.signatures[0].toByteArray());
  }

  private static byte[] download(String url, File to) throws IOException {
    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
    try {
      h.setConnectTimeout(15000); h.setReadTimeout(60000); h.setInstanceFollowRedirects(true);
      h.setRequestProperty("User-Agent", "FrameHub-Updater");
      if (h.getResponseCode() != 200) throw new IOException("Download failed: " + h.getResponseCode());
      InputStream in = h.getInputStream();
      java.io.OutputStream out = to == null ? new java.io.ByteArrayOutputStream() : new FileOutputStream(to);
      byte[] buf = new byte[16384]; int n;
      while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
      in.close(); out.close();
      return to == null ? ((java.io.ByteArrayOutputStream) out).toByteArray() : null;
    } finally { h.disconnect(); }
  }

  private static String sha256(File f) throws Exception {
    MessageDigest md = MessageDigest.getInstance("SHA-256");
    FileInputStream in = new FileInputStream(f);
    byte[] buf = new byte[16384]; int n;
    while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
    in.close();
    StringBuilder sb = new StringBuilder();
    for (byte b : md.digest()) sb.append(String.format(java.util.Locale.US, "%02x", b));
    return sb.toString();
  }
}
