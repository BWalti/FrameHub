package net.local.framehub;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;

/**
 * A tiny HTTP server on 127.0.0.1 that streams Immich videos to the page's <video> element.
 *
 * Why not the WebView's request interception: video playback needs proper byte-range streaming, and an
 * intercepted response did not play (the player kept re-requesting the end of the file). A real socket
 * server behaves like any web server. Only this device can reach it (loopback), and every URL contains a
 * random token chosen at start-up, so another app cannot just guess a path.
 */
final class VideoServer {
  private final Immich immich;
  private final ServerSocket server;
  final String token;
  volatile boolean running = true;

  VideoServer(Immich immich) throws IOException {
    this.immich = immich;
    byte[] raw = new byte[12];
    new SecureRandom().nextBytes(raw);
    StringBuilder sb = new StringBuilder();
    for (byte b : raw) sb.append(String.format("%02x", b));
    token = sb.toString();
    server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
    Thread t = new Thread(new Runnable() { public void run() { acceptLoop(); } }, "video-server");
    t.setDaemon(true);
    t.start();
  }

  int port() { return server.getLocalPort(); }

  /** Where the page should load videos from; append the asset id. */
  String base() { return "http://127.0.0.1:" + server.getLocalPort() + "/v/" + token + "/"; }

  void stop() {
    running = false;
    try { server.close(); } catch (IOException ignored) { }
  }

  private void acceptLoop() {
    while (running) {
      try {
        final Socket s = server.accept();
        Thread t = new Thread(new Runnable() { public void run() { handle(s); } }, "video-conn");
        t.setDaemon(true);
        t.start();
      } catch (IOException e) {
        if (!running) return;
      }
    }
  }

  private static void write(OutputStream out, String s) throws IOException { out.write(s.getBytes("ISO-8859-1")); }

  /** Serves a cached video from the card, with byte-range support. */
  private static void serveFile(OutputStream out, java.io.File f, String type, String range) throws IOException {
    long len = f.length(), start = 0, end = len - 1;
    boolean partial = false;
    if (range != null) {
      java.util.regex.Matcher m = java.util.regex.Pattern.compile("bytes=(\\d*)-(\\d*)").matcher(range);
      if (m.matches()) {
        try {
          if (m.group(1).isEmpty()) { long n = Long.parseLong(m.group(2)); start = Math.max(0, len - n); }
          else { start = Long.parseLong(m.group(1)); if (!m.group(2).isEmpty()) end = Math.min(end, Long.parseLong(m.group(2))); }
          partial = true;
        } catch (NumberFormatException ignored) { }
      }
    }
    if (start > end || start >= len) {
      write(out, "HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */" + len + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
      out.flush();
      return;
    }
    StringBuilder h = new StringBuilder(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
    h.append("Content-Type: ").append(type).append("\r\nContent-Length: ").append(end - start + 1).append("\r\n");
    if (partial) h.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(len).append("\r\n");
    h.append("Accept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
    write(out, h.toString());
    java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
    try {
      raf.seek(start);
      byte[] buf = new byte[65536];
      long left = end - start + 1;
      while (left > 0) {
        int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
        if (n <= 0) break;
        out.write(buf, 0, n);
        left -= n;
      }
    } finally { raf.close(); }
    out.flush();
  }

  private void handle(Socket s) {
    HttpURLConnection up = null;
    try {
      s.setSoTimeout(20000);
      BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
      String request = in.readLine();
      String range = null, line;
      while ((line = in.readLine()) != null && !line.isEmpty())
        if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
      OutputStream out = s.getOutputStream();
      String[] parts = request == null ? new String[0] : request.split(" ");
      String prefix = "/v/" + token + "/";
      if (parts.length < 2 || !parts[0].equals("GET") || !parts[1].startsWith(prefix)
          || !parts[1].substring(prefix.length()).matches("[0-9a-fA-F-]{36}")) {
        write(out, "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
        out.flush();
        return;
      }
      String id = parts[1].substring(prefix.length());
      java.io.File cached = DiskCache.video(id);
      if (cached != null) { serveFile(out, cached, DiskCache.videoType(id), range); return; }
      DiskCache.fillVideo(id, immich);                  // keep a copy on the card for the next play
      up = immich.openVideo(id, range);
      int code = up.getResponseCode();
      StringBuilder h = new StringBuilder("HTTP/1.1 " + code + " " + (code == 206 ? "Partial Content" : code == 200 ? "OK" : "Error") + "\r\n");
      String type = up.getContentType() == null ? "video/mp4" : up.getContentType().split(";")[0];
      h.append("Content-Type: ").append(type).append("\r\n");
      for (String k : new String[] { "Content-Length", "Content-Range" }) {
        String v = up.getHeaderField(k);
        if (v != null) h.append(k).append(": ").append(v).append("\r\n");
      }
      h.append("Accept-Ranges: bytes\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
      write(out, h.toString());
      InputStream body = code >= 400 ? up.getErrorStream() : up.getInputStream();
      if (body != null) {
        byte[] buf = new byte[32768];
        int n;
        while ((n = body.read(buf)) > 0) out.write(buf, 0, n);
        body.close();
      }
      out.flush();
    } catch (IOException e) {
      // the player closed the connection (it does that when it seeks): nothing to do
    } finally {
      if (up != null) up.disconnect();
      try { s.close(); } catch (IOException ignored) { }
    }
  }
}
