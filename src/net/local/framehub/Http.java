package net.local.framehub;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Map;

/** Minimal HTTPS helper. Only https:// URLs are accepted. */
final class Http {
  static final class Resp {
    int code;
    byte[] body;
    String contentType;
    String text() { try { return new String(body, "UTF-8"); } catch (Exception e) { return ""; } }
  }

  static Resp request(String method, String url, Map<String, String> headers, byte[] body)
      throws IOException {
    if (!url.startsWith("https://")) throw new IOException("Only https:// addresses are allowed");
    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    try {
      c.setRequestMethod(method);
      c.setConnectTimeout(15000);
      c.setReadTimeout(30000);
      c.setInstanceFollowRedirects(true);
      c.setRequestProperty("User-Agent", "FrameHub");
      if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
      if (body != null) {
        c.setDoOutput(true);
        c.setFixedLengthStreamingMode(body.length);
        OutputStream os = c.getOutputStream();
        os.write(body);
        os.close();
      }
      Resp r = new Resp();
      r.code = c.getResponseCode();
      r.contentType = c.getContentType();
      InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      if (in != null) {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
      }
      r.body = out.toByteArray();
      return r;
    } finally {
      c.disconnect();
    }
  }

  static String enc(String s) {
    try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
  }
}
