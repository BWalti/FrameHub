package net.local.framehub;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.TreeMap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Microsoft Graph calendar access using the OAuth device code flow (no password on the frame). */
final class Graph {
  // The Entra app registration accepts personal Microsoft accounts only, which Microsoft serves from /consumers.
  private static final String AUTH = "https://login.microsoftonline.com/consumers/oauth2/v2.0/";
  /** Application (client) ID of the Entra app registration; not a secret. Can be changed on the frame. */
  static final String DEFAULT_CLIENT_ID = "97d0b4fc-9446-4301-aec9-d8742114ec6d";
  private static final String SCOPE = "Calendars.Read offline_access";

  private final Store store;
  private String accessToken = "";
  private long accessExpires;

  // device code sign-in state, read by the page through status()
  private volatile String state = "idle";   // idle | pending | done | error
  private volatile String error = "";
  private volatile Thread poller;

  Graph(Store s) { store = s; }

  boolean configured() { return !store.get(Store.MS_REFRESH).isEmpty(); }
  String state() { return state; }
  String error() { return error; }

  private static Map<String, String> form() {
    Map<String, String> h = new HashMap<String, String>();
    h.put("Content-Type", "application/x-www-form-urlencoded");
    h.put("Accept", "application/json");
    return h;
  }

  private static String msError(Http.Resp r) {
    try {
      JSONObject o = new JSONObject(r.text());
      String d = o.optString("error_description", o.optString("error", ""));
      if (!d.isEmpty()) return d.split("\r?\n")[0];
    } catch (Exception ignored) { }
    return "HTTP " + r.code;
  }

  /** Starts the sign-in; returns what to show the user. The token is collected in the background. */
  synchronized JSONObject startDeviceCode(String clientId) throws IOException, JSONException {
    clientId = clientId.trim();
    if (clientId.isEmpty()) throw new IOException("Enter the application (client) ID first");
    store.put(Store.MS_CLIENT, clientId);
    String body = "client_id=" + Http.enc(clientId) + "&scope=" + Http.enc(SCOPE);
    Http.Resp r = Http.request("POST", AUTH + "devicecode", form(), body.getBytes("UTF-8"));
    if (r.code != 200) throw new IOException(msError(r));
    final JSONObject o = new JSONObject(r.text());
    if (poller != null) poller.interrupt();
    state = "pending";
    error = "";
    final String cid = clientId;
    poller = new Thread(new Runnable() { public void run() { poll(cid, o); } });
    poller.setDaemon(true);
    poller.start();
    return new JSONObject().put("userCode", o.getString("user_code"))
        .put("url", o.optString("verification_uri", "https://www.microsoft.com/link"))
        .put("expiresIn", o.optInt("expires_in", 900));
  }

  private void poll(String clientId, JSONObject dc) {
    try {
      int interval = Math.max(2, dc.optInt("interval", 5));
      long deadline = System.currentTimeMillis() + dc.optInt("expires_in", 900) * 1000L;
      String body = "grant_type=" + Http.enc("urn:ietf:params:oauth:grant-type:device_code")
          + "&client_id=" + Http.enc(clientId) + "&device_code=" + Http.enc(dc.getString("device_code"));
      while (System.currentTimeMillis() < deadline) {
        Thread.sleep(interval * 1000L);
        Http.Resp r = Http.request("POST", AUTH + "token", form(), body.getBytes("UTF-8"));
        JSONObject o = new JSONObject(r.text());
        if (r.code == 200) {
          saveTokens(o);
          state = "done";
          return;
        }
        String e = o.optString("error", "");
        if ("authorization_pending".equals(e)) continue;
        if ("slow_down".equals(e)) { interval += 5; continue; }
        error = msError(r);
        state = "error";
        return;
      }
      error = "The code expired. Start again.";
      state = "error";
    } catch (InterruptedException ie) {
      // replaced by a newer sign-in attempt
    } catch (Exception e) {
      error = String.valueOf(e.getMessage());
      state = "error";
    }
  }

  private synchronized void saveTokens(JSONObject o) throws JSONException {
    accessToken = o.getString("access_token");
    accessExpires = System.currentTimeMillis() + o.optInt("expires_in", 3600) * 1000L;
    String refresh = o.optString("refresh_token", "");
    if (!refresh.isEmpty()) store.put(Store.MS_REFRESH, refresh);
  }

  private synchronized String token() throws IOException, JSONException {
    if (!accessToken.isEmpty() && System.currentTimeMillis() < accessExpires - 60000L) return accessToken;
    String refresh = store.get(Store.MS_REFRESH), cid = store.get(Store.MS_CLIENT);
    if (refresh.isEmpty() || cid.isEmpty()) throw new IOException("Microsoft account is not connected");
    String body = "grant_type=refresh_token&client_id=" + Http.enc(cid)
        + "&refresh_token=" + Http.enc(refresh) + "&scope=" + Http.enc(SCOPE);
    Http.Resp r = Http.request("POST", AUTH + "token", form(), body.getBytes("UTF-8"));
    if (r.code != 200) throw new IOException(msError(r));
    saveTokens(new JSONObject(r.text()));
    return accessToken;
  }

  void signOut() {
    if (poller != null) poller.interrupt();
    synchronized (this) { accessToken = ""; accessExpires = 0; }
    store.remove(Store.MS_REFRESH);
    state = "idle";
    error = "";
  }

  private Map<String, String> authHeaders() throws IOException, JSONException {
    Map<String, String> h = new HashMap<String, String>();
    h.put("Authorization", "Bearer " + token());
    h.put("Accept", "application/json");
    h.put("Prefer", "outlook.timezone=\"UTC\"");
    return h;
  }

  /** The signed-in account's calendars (own ones; shared calendars need an extra Graph permission). */
  JSONArray calendars() throws IOException, JSONException {
    Http.Resp r = Http.request("GET", "https://graph.microsoft.com/v1.0/me/calendars?$select=id,name,isDefaultCalendar,owner&$top=50",
        authHeaders(), null);
    if (r.code != 200) throw new IOException(msError(r));
    JSONArray in = new JSONObject(r.text()).getJSONArray("value"), out = new JSONArray();
    for (int pass = 0; pass < 2; pass++) {            // the default calendar first
      for (int i = 0; i < in.length(); i++) {
        JSONObject c = in.getJSONObject(i);
        boolean def = c.optBoolean("isDefaultCalendar", false);
        if (def != (pass == 0)) continue;
        JSONObject owner = c.optJSONObject("owner");
        out.put(new JSONObject().put("id", c.getString("id")).put("name", c.optString("name", "(unnamed)"))
            .put("isDefault", def).put("owner", owner == null ? "" : owner.optString("name", "")));
      }
    }
    return out;
  }

  /**
   * Events for the next {@code days} days from the chosen calendars (none chosen = the default calendar),
   * grouped by local day in the shape the page expects.
   */
  JSONObject events(int days) throws IOException, JSONException {
    TimeZone tz = TimeZone.getDefault();
    Calendar start = Calendar.getInstance(tz);
    start.set(Calendar.HOUR_OF_DAY, 0); start.set(Calendar.MINUTE, 0);
    start.set(Calendar.SECOND, 0); start.set(Calendar.MILLISECOND, 0);
    Calendar end = (Calendar) start.clone();
    end.add(Calendar.DAY_OF_MONTH, days);

    SimpleDateFormat utc = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
    utc.setTimeZone(TimeZone.getTimeZone("UTC"));
    String query = "/calendarView?startDateTime=" + Http.enc(utc.format(start.getTime()))
        + "&endDateTime=" + Http.enc(utc.format(end.getTime()))
        + "&$select=subject,start,end,isAllDay,location,isCancelled,iCalUId,body,organizer,attendees,onlineMeeting&$orderby=" + Http.enc("start/dateTime")
        + "&$top=100";
    List<String> urls = new ArrayList<String>();
    for (String id : store.get(Store.MS_CALENDARS).split(","))
      if (!id.trim().isEmpty()) urls.add("https://graph.microsoft.com/v1.0/me/calendars/" + Http.enc(id.trim()) + query);
    if (urls.isEmpty()) urls.add("https://graph.microsoft.com/v1.0/me" + query);

    SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
    in.setTimeZone(TimeZone.getTimeZone("UTC"));
    SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
    day.setTimeZone(tz);
    SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.US);
    hm.setTimeZone(tz);
    long now = System.currentTimeMillis();
    String todayKey = day.format(start.getTime());   // yyyy-MM-dd of today in the frame's time zone

    TreeMap<String, List<JSONObject>> byDay = new TreeMap<String, List<JSONObject>>();
    java.util.HashSet<String> seen = new java.util.HashSet<String>();   // the same invite can sit in two calendars
    int failed = 0;
    String firstError = "";
    for (String url : urls) {
      Map<String, String> hdr = authHeaders();
      hdr.put("Prefer", "outlook.timezone=\"UTC\", outlook.body-content-type=\"text\"");   // notes as plain text
      Http.Resp r = Http.request("GET", url, hdr, null);
      if (r.code != 200) { failed++; if (firstError.isEmpty()) firstError = msError(r); continue; }
      JSONArray value = new JSONObject(r.text()).getJSONArray("value");
      for (int i = 0; i < value.length(); i++) {
        JSONObject e = value.getJSONObject(i);
        if (e.optBoolean("isCancelled", false)) continue;
        boolean allDay = e.optBoolean("isAllDay", false);
        String s = e.getJSONObject("start").getString("dateTime"), en = e.getJSONObject("end").getString("dateTime");
        String uid = e.optString("iCalUId", "");
        if (!uid.isEmpty() && !seen.add(uid + "|" + s)) continue;
        String title = e.optString("subject", "(no title)");
        String loc = e.optJSONObject("location") == null ? "" : e.getJSONObject("location").optString("displayName", "");
        JSONObject extra = details(e);
        try {
          if (allDay) {
            // all-day events carry a plain date; show them on each day they cover
            Calendar d = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            d.setTime(in.parse(s.substring(0, 19)));
            Calendar last = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            last.setTime(in.parse(en.substring(0, 19)));
            Calendar lastIncl = (Calendar) last.clone(); lastIncl.add(Calendar.DAY_OF_MONTH, -1);   // the end date is exclusive
            String lastDay = String.format(Locale.US, "%04d-%02d-%02d", lastIncl.get(Calendar.YEAR), lastIncl.get(Calendar.MONTH) + 1, lastIncl.get(Calendar.DAY_OF_MONTH));
            int guard = 0;
            boolean first = true;
            while (d.before(last) && guard++ < 60) {
              String key = String.format(Locale.US, "%04d-%02d-%02d", d.get(Calendar.YEAR), d.get(Calendar.MONTH) + 1, d.get(Calendar.DAY_OF_MONTH));
              if (key.compareTo(todayKey) >= 0) add(byDay, key, title, loc, true, "", "", !first, 0, 0, extra.put("startDate", s.substring(0, 10)).put("endDate", lastDay));   // never list a day that is over
              d.add(Calendar.DAY_OF_MONTH, 1);
              first = false;
            }
          } else {
            Date sd = in.parse(s.substring(0, 19)), ed = in.parse(en.substring(0, 19));
            if (ed.getTime() > sd.getTime() && ed.getTime() <= now) continue;  // already over
            // timed events are listed on the day they start; a start before today shows on today
            String key = day.format(sd.getTime() < start.getTimeInMillis() ? start.getTime() : sd);
            add(byDay, key, title, loc, false, hm.format(sd), hm.format(ed), sd.getTime() < start.getTimeInMillis(), sd.getTime(), ed.getTime(), extra);
          }
        } catch (java.text.ParseException pe) {
          // skip an event we cannot read rather than failing the whole list
        }
      }
    }
    if (failed == urls.size()) throw new IOException(firstError);   // nothing could be read at all

    JSONArray out = new JSONArray();
    for (Map.Entry<String, List<JSONObject>> en : byDay.entrySet()) {
      List<JSONObject> list = en.getValue();
      java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {   // all-day first, then by time
        public int compare(JSONObject x, JSONObject y) {
          boolean ax = x.optBoolean("allDay"), ay = y.optBoolean("allDay");
          if (ax != ay) return ax ? -1 : 1;
          int c = x.optString("start").compareTo(y.optString("start"));
          return c != 0 ? c : x.optString("title").compareToIgnoreCase(y.optString("title"));
        }
      });
      out.put(new JSONObject().put("date", en.getKey()).put("events", new JSONArray(list)));
    }
    SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
    iso.setTimeZone(tz);
    return new JSONObject().put("tz", tz.getID()).put("now", iso.format(new Date()))
        .put("error", failed > 0 ? "Some calendars could not be read: " + firstError : "").put("days", out);
  }

  /** Notes, organizer, guests and meeting link of one event, trimmed for the detail view. */
  private static JSONObject details(JSONObject e) throws JSONException {
    JSONObject x = new JSONObject();
    JSONObject b = e.optJSONObject("body");
    String body = b == null ? "" : b.optString("content", "");
    body = body.replace("\r", "").replaceAll("[ \\t]+\n", "\n").replaceAll("\n{3,}", "\n\n").trim();
    if (body.length() > 1500) body = body.substring(0, 1500) + "...";
    x.put("body", body);
    JSONObject org = e.optJSONObject("organizer");
    JSONObject orgAddr = org == null ? null : org.optJSONObject("emailAddress");
    x.put("organizer", orgAddr == null ? "" : orgAddr.optString("name", orgAddr.optString("address", "")));
    JSONArray who = e.optJSONArray("attendees");
    JSONArray names = new JSONArray();
    for (int i = 0; who != null && i < who.length() && names.length() < 15; i++) {
      JSONObject a = who.getJSONObject(i).optJSONObject("emailAddress");
      String n = a == null ? "" : a.optString("name", a.optString("address", ""));
      if (!n.isEmpty()) names.put(n);
    }
    x.put("attendees", names).put("attendeeCount", who == null ? 0 : who.length());
    JSONObject om = e.optJSONObject("onlineMeeting");
    x.put("meetingUrl", om == null ? "" : om.optString("joinUrl", ""));
    return x;
  }

  private static void add(TreeMap<String, List<JSONObject>> m, String key, String title, String loc,
      boolean allDay, String s, String e, boolean earlier, long startMs, long endMs, JSONObject extra) throws JSONException {
    List<JSONObject> l = m.get(key);
    if (l == null) { l = new ArrayList<JSONObject>(); m.put(key, l); }
    JSONObject o = new JSONObject().put("title", title).put("location", loc).put("allDay", allDay)
        .put("start", s).put("end", e).put("ongoingFromEarlier", earlier).put("startMs", startMs).put("endMs", endMs);
    java.util.Iterator<String> keys = extra.keys();
    while (keys.hasNext()) { String k = keys.next(); o.put(k, extra.get(k)); }
    l.add(o);
  }
}
