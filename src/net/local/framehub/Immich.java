package net.local.framehub;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Immich client (API written against the 3.x OpenAPI spec; see README in frame-app).
 * The password is only used once to create a read-only API key and is never stored.
 */
final class Immich {
  private final Store store;
  private final List<String> ids = new ArrayList<String>();
  private final List<String> queue = new ArrayList<String>();
  private long fetched;
  private final LinkedHashMap<String, Http.Resp> cache = new LinkedHashMap<String, Http.Resp>();

  Immich(Store s) { store = s; }

  static String normalizeBase(String url) {
    url = url.trim();
    if (url.isEmpty()) return url;
    if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://" + url;
    while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
    return url;
  }

  private static Map<String, String> json(String key, String bearer) {
    Map<String, String> h = new HashMap<String, String>();
    h.put("Accept", "application/json");
    h.put("Content-Type", "application/json");
    if (key != null) h.put("x-api-key", key);
    if (bearer != null) h.put("Authorization", "Bearer " + bearer);
    return h;
  }

  private static String errorOf(Http.Resp r) {
    try {
      JSONObject o = new JSONObject(r.text());
      String m = o.optString("message", "");
      if (!m.isEmpty()) return m;
    } catch (Exception ignored) { }
    return "HTTP " + r.code;
  }

  /** Logs in with a password, creates a read-only API key, stores it, and signs out again. */
  void loginAndCreateKey(String base, String email, String password, boolean edit) throws IOException, JSONException {
    base = normalizeBase(base);
    JSONObject cred = new JSONObject().put("email", email).put("password", password);
    Http.Resp r = Http.request("POST", base + "/api/auth/login", json(null, null), cred.toString().getBytes("UTF-8"));
    if (r.code != 200 && r.code != 201) throw new IOException("Login failed: " + errorOf(r));
    String token = new JSONObject(r.text()).getString("accessToken");

    JSONArray perms = new JSONArray().put("asset.read").put("asset.view").put("album.read")
        .put("person.read").put("memory.read");
    if (edit) perms.put("asset.update").put("asset.delete");   // favorites, and move-to-trash
    JSONObject body = new JSONObject().put("name", "Frame Hub").put("permissions", perms);
    Http.Resp k = Http.request("POST", base + "/api/api-keys", json(null, token), body.toString().getBytes("UTF-8"));
    if (k.code != 200 && k.code != 201) throw new IOException("Could not create an API key: " + errorOf(k));
    JSONObject made = new JSONObject(k.text());
    String secret = made.getString("secret");
    String newId = made.optString("id", made.optJSONObject("apiKey") == null ? "" : made.getJSONObject("apiKey").optString("id", ""));

    // remove older "Frame Hub" keys so signing in again does not pile them up in Immich
    try {
      Http.Resp list = Http.request("GET", base + "/api/api-keys", json(null, token), null);
      if (list.code == 200 && !newId.isEmpty()) {
        JSONArray keys = new JSONArray(list.text());
        for (int i = 0; i < keys.length(); i++) {
          JSONObject key = keys.getJSONObject(i);
          if ("Frame Hub".equals(key.optString("name")) && !newId.equals(key.optString("id")))
            Http.request("DELETE", base + "/api/api-keys/" + Http.enc(key.getString("id")), json(null, token), null);
        }
      }
    } catch (Exception ignored) { }

    try { Http.request("POST", base + "/api/auth/logout", json(null, token), "{}".getBytes("UTF-8")); }
    catch (Exception ignored) { }
    setKey(base, secret);
  }

  void setKey(String base, String key) {
    store.put(Store.IMMICH_URL, normalizeBase(base));
    store.put(Store.IMMICH_KEY, key.trim());
    synchronized (this) { ids.clear(); queue.clear(); fetched = 0; cache.clear(); }
  }

  boolean configured() {
    return !store.get(Store.IMMICH_URL).isEmpty() && !store.get(Store.IMMICH_KEY).isEmpty();
  }

  private Map<String, String> auth() { return json(store.get(Store.IMMICH_KEY), null); }

  /** Also checks that the stored key works. */
  JSONArray albums() throws IOException, JSONException {
    Http.Resp r = Http.request("GET", store.get(Store.IMMICH_URL) + "/api/albums", auth(), null);
    if (r.code != 200) throw new IOException("Could not list albums: " + errorOf(r));
    JSONArray in = new JSONArray(r.text()), out = new JSONArray();
    for (int i = 0; i < in.length(); i++) {
      JSONObject a = in.getJSONObject(i);
      out.put(new JSONObject().put("id", a.getString("id"))
          .put("name", a.optString("albumName", "(unnamed)")).put("count", a.optInt("assetCount", 0)));
    }
    return out;
  }

  /** The chosen sources as tokens: album:ID, person:ID, memory:ID or memory:all. Empty = the whole library. */
  List<String> sources() {
    List<String> out = new ArrayList<String>();
    String raw = store.get(Store.SOURCES);
    if (raw.isEmpty()) {                                   // settings saved by an older version: albums only
      for (String a : store.get(Store.ALBUM_ID).split(",")) if (!a.trim().isEmpty()) out.add("album:" + a.trim());
      return out;
    }
    for (String t : raw.split(",")) if (!t.trim().isEmpty()) out.add(t.trim());
    return out;
  }

  String sourcesString() {
    StringBuilder sb = new StringBuilder();
    for (String t : sources()) { if (sb.length() > 0) sb.append(','); sb.append(t); }
    return sb.toString();
  }

  private static String permError(Http.Resp r, String what) {
    if (r.code == 401 || r.code == 403)
      return "This key may not read " + what + ". Open Settings, Immich, and sign in again (new keys include it).";
    return errorOf(r);
  }

  boolean onlyFavorites() { return "1".equals(store.get(Store.ONLY_FAV)); }
  /** 0 = photos only, 1 = photos and videos, 2 = videos only. */
  int mediaMode() {
    String m = store.get(Store.INCLUDE_VIDEOS);
    return m.equals("2") ? 2 : m.equals("1") ? 1 : 0;
  }
  boolean includeVideos() { return mediaMode() != 0; }
  boolean matchOrientation() { return "1".equals(store.get(Store.MATCH_ORIENT)); }

  // Shape of every photo we have seen: L = landscape (width at least 1.25 x height), P = portrait (at most 0.8),
  // S = nearly square, ? = unknown. Immich cannot filter by shape, so we sort the results ourselves.
  private final HashMap<String, Character> kinds = new HashMap<String, Character>();

  private static char kindOf(JSONObject asset) {
    JSONObject e = asset.optJSONObject("exifInfo");
    if (e == null) return '?';
    double w = e.optDouble("exifImageWidth", 0), h = e.optDouble("exifImageHeight", 0);
    if (w <= 0 || h <= 0) return '?';
    String o = e.optString("orientation", "");
    if (o.equals("5") || o.equals("6") || o.equals("7") || o.equals("8")) { double t = w; w = h; h = t; }   // EXIF rotation
    double ratio = w / h;
    return ratio >= 1.25 ? 'L' : ratio <= 0.8 ? 'P' : 'S';
  }

  private synchronized boolean fits(String id, boolean landscape) {
    Character k = kinds.get(id);
    return k == null || k == '?' || (landscape ? k == 'L' : k == 'P');
  }

  private synchronized int countFitting(boolean landscape) {
    int n = 0;
    for (String id : ids) if (fits(id, landscape)) n++;
    return n;
  }

  private final java.util.HashSet<String> videoIds = new java.util.HashSet<String>();
  synchronized boolean isVideo(String id) { return videoIds.contains(id) || DiskCache.video(id) != null; }
  private synchronized void noteType(JSONObject asset) {
    try { if ("VIDEO".equals(asset.optString("type"))) videoIds.add(asset.getString("id")); } catch (JSONException ignored) { }
  }

  /** Immich 3.x no longer returns an album's assets with the album, so ask for random ones inside it. */
  private void randomBatches(List<String> found, String filterKey, String filterId, int batches) throws IOException, JSONException {
    randomBatches(found, filterKey, filterId, batches, 0, true);
  }

  /** With matching on, keeps fetching (up to {@code batches}) until {@code wantFitting} photos of the wanted shape are in. */
  private void randomBatches(List<String> found, String filterKey, String filterId, int batches, int wantFitting, boolean landscape)
      throws IOException, JSONException {
    String base = store.get(Store.IMMICH_URL);
    boolean match = matchOrientation();
    int fitting = 0;
    for (int b = 0; b < batches && (!match || fitting < wantFitting || b == 0); b++) {
      JSONObject body = new JSONObject().put("size", 50);
      if (match) body.put("withExif", true);
      if (mediaMode() == 0) body.put("type", "IMAGE");          // without a type Immich returns photos and videos
      else if (mediaMode() == 2) body.put("type", "VIDEO");
      if (filterKey != null) body.put(filterKey, new JSONArray().put(filterId));
      if (onlyFavorites()) body.put("isFavorite", true);
      Http.Resp r = Http.request("POST", base + "/api/search/random", auth(), body.toString().getBytes("UTF-8"));
      if (r.code != 200 && r.code != 201) throw new IOException(
          filterKey != null && filterKey.equals("personIds") ? permError(r, "people") : errorOf(r));
      JSONArray arr = new JSONArray(r.text());
      for (int i = 0; i < arr.length(); i++) {
        JSONObject a = arr.getJSONObject(i);
        noteType(a);
        String id = a.getString("id");
        if (match) synchronized (this) { kinds.put(id, kindOf(a)); }
        if (!found.contains(id)) { found.add(id); if (match && fits(id, landscape)) fitting++; }
      }
    }
  }

  /** Photos of one moment (memory), or of all current moments. They arrive embedded in the memory. */
  private void memoryAssets(List<String> found, String which) throws IOException, JSONException {
    String base = store.get(Store.IMMICH_URL);
    boolean all = which.equals("all");
    Http.Resp r = Http.request("GET", base + (all ? "/api/memories" : "/api/memories/" + Http.enc(which)), auth(), null);
    if (r.code != 200) throw new IOException(permError(r, "moments"));
    JSONArray memories = all ? new JSONArray(r.text()) : new JSONArray().put(new JSONObject(r.text()));
    for (int m = 0; m < memories.length(); m++) {
      JSONArray assets = memories.getJSONObject(m).optJSONArray("assets");
      for (int i = 0; assets != null && i < assets.length(); i++) {
        JSONObject a = assets.getJSONObject(i);
        if (onlyFavorites() && !a.optBoolean("isFavorite", false)) continue;
        String type = a.optString("type", "IMAGE");
        int mode = mediaMode();
        boolean wanted = ("IMAGE".equals(type) && mode != 2) || ("VIDEO".equals(type) && mode != 0);
        if (wanted && !found.contains(a.getString("id"))) {
          noteType(a);
          if (matchOrientation()) synchronized (this) { kinds.put(a.getString("id"), kindOf(a)); }
          found.add(a.getString("id"));
        }
      }
    }
  }

  private void refreshIds(boolean landscape) throws IOException, JSONException {
    List<String> tokens = sources();
    int n = Math.max(1, tokens.size());
    int batches = Math.max(1, 18 / n);                             // roughly 900 photos in total, shared between sources
    boolean match = matchOrientation();
    if (match) batches = 20;                                       // most photos have the wrong shape: look at more of them
    int wantFitting = Math.max(20, 80 / n);                        // ... until enough fit this screen
    List<String> found = new ArrayList<String>();
    if (tokens.isEmpty()) randomBatches(found, null, null, batches, wantFitting, landscape);
    for (String t : tokens) {
      if (t.startsWith("album:")) randomBatches(found, "albumIds", t.substring(6), batches, wantFitting, landscape);
      else if (t.startsWith("person:")) randomBatches(found, "personIds", t.substring(7), batches, wantFitting, landscape);
      else if (t.startsWith("memory:")) memoryAssets(found, t.substring(7));
    }
    ids.clear();
    ids.addAll(found);
    queue.clear();
    fetched = System.currentTimeMillis();
  }

  /** Named people (unnamed face clusters are left out). */
  JSONArray people() throws IOException, JSONException {
    JSONArray out = new JSONArray();
    String base = store.get(Store.IMMICH_URL);
    for (int page = 1; page <= 5; page++) {
      Http.Resp r = Http.request("GET", base + "/api/people?withHidden=false&size=200&page=" + page, auth(), null);
      if (r.code != 200) throw new IOException(permError(r, "people"));
      JSONObject o = new JSONObject(r.text());
      JSONArray list = o.getJSONArray("people");
      for (int i = 0; i < list.length(); i++) {
        JSONObject p = list.getJSONObject(i);
        String name = p.optString("name", "").trim();
        if (!name.isEmpty()) out.put(new JSONObject().put("id", p.getString("id")).put("name", name));
      }
      if (!o.optBoolean("hasNextPage", false)) break;
    }
    return out;
  }

  /** Moments = Immich memories (for example "on this day"). Only some exist at any time. */
  JSONArray moments() throws IOException, JSONException {
    Http.Resp r = Http.request("GET", store.get(Store.IMMICH_URL) + "/api/memories", auth(), null);
    if (r.code != 200) throw new IOException(permError(r, "moments"));
    JSONArray in = new JSONArray(r.text()), out = new JSONArray();
    int thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR);
    for (int i = 0; i < in.length(); i++) {
      JSONObject m = in.getJSONObject(i);
      String type = m.optString("type", ""), title;
      JSONObject data = m.optJSONObject("data");
      int year = data == null ? 0 : data.optInt("year", 0);
      if (type.equals("on_this_day") && year > 0) { int y = thisYear - year; title = y == 1 ? "1 year ago" : y + " years ago"; }
      else if (type.equals("birthday")) title = "Birthday";
      else title = type.isEmpty() ? "Moment" : type.replace('_', ' ');
      JSONArray assets = m.optJSONArray("assets");
      out.put(new JSONObject().put("id", m.getString("id")).put("title", title).put("count", assets == null ? 0 : assets.length()));
    }
    return out;
  }

  /** Opens Immich's video playback stream (a ranged request when the player asks for one). Caller must disconnect. */
  java.net.HttpURLConnection openVideo(String id, String range) throws IOException {
    String url = store.get(Store.IMMICH_URL) + "/api/assets/" + Http.enc(id) + "/video/playback";
    if (!url.startsWith("https://")) throw new IOException("Only https:// addresses are allowed");
    java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
    c.setConnectTimeout(15000);
    c.setReadTimeout(30000);
    c.setRequestProperty("x-api-key", store.get(Store.IMMICH_KEY));
    c.setRequestProperty("Accept", "*/*");
    if (range != null) c.setRequestProperty("Range", range);
    c.getResponseCode();                       // connect now so errors surface here
    return c;
  }

  private final LinkedHashMap<String, Http.Resp> faces = new LinkedHashMap<String, Http.Resp>();

  Http.Resp personThumbnail(String id) throws IOException {
    synchronized (this) { Http.Resp c = faces.get(id); if (c != null) return c; }
    Map<String, String> h = auth();
    h.put("Accept", "image/*");
    Http.Resp r = Http.request("GET", store.get(Store.IMMICH_URL) + "/api/people/" + Http.enc(id) + "/thumbnail", h, null);
    if (r.code != 200) throw new IOException("HTTP " + r.code);
    synchronized (this) {
      faces.put(id, r);
      while (faces.size() > 80) faces.remove(faces.keySet().iterator().next());
    }
    return r;
  }

  private Boolean queueLandscape;     // which shape the current queue was built for (matching on)
  private long lastShapeRefresh;

  /** Videos this frame cannot play smoothly (too big, or an unsupported format): never shown again. */
  private java.util.LinkedHashSet<String> heavy;
  private synchronized java.util.LinkedHashSet<String> heavySet() {
    if (heavy == null) {
      heavy = new java.util.LinkedHashSet<String>();
      for (String id : store.get("heavy_videos").split(",")) if (id.length() == 36) heavy.add(id);
    }
    return heavy;
  }
  synchronized void markHeavy(String id) {
    java.util.LinkedHashSet<String> h = heavySet();
    h.add(id); queue.remove(id);
    while (h.size() > 300) h.remove(h.iterator().next());
    store.put("heavy_videos", android.text.TextUtils.join(",", h));
  }
  synchronized void clearHeavy() { heavySet().clear(); store.remove("heavy_videos"); }

  synchronized String nextId(boolean landscape) throws IOException, JSONException {
    if (!configured()) return null;
    boolean match = matchOrientation();
    long now = System.currentTimeMillis();
    boolean stale = ids.isEmpty() || now - fetched > 3600000L;
    // switching to a shape we hold few photos of: look for more (at most every 30 seconds)
    boolean thin = match && countFitting(landscape) < 15 && now - lastShapeRefresh > 30000L;
    if (stale || thin) {
      lastShapeRefresh = now;
      try { refreshIds(landscape); }
      catch (IOException e) { if (ids.isEmpty()) return DiskCache.randomId(); }   // Immich unreachable: fall back to the card
    }
    if (ids.isEmpty()) return DiskCache.randomId();
    if (queue.isEmpty() || (match && (queueLandscape == null || queueLandscape != landscape)) || (!match && queueLandscape != null)) {
      rebuildQueue(match, landscape, true);
      if (queue.isEmpty() && !stale && !thin && now - lastShapeRefresh > 30000L) {
        // everything we hold has been shown lately: draw a fresh sample instead of showing the same photos again
        lastShapeRefresh = now;
        try { refreshIds(landscape); rebuildQueue(match, landscape, true); } catch (IOException ignored) { }
      }
      if (queue.isEmpty()) rebuildQueue(match, landscape, false);   // nothing new anywhere (small library or offline): repeat
    }
    if (queue.isEmpty()) return null;
    for (int guard = 0; guard < 50 && !queue.isEmpty(); guard++) {
      String id = queue.remove(queue.size() - 1);
      if (!heavySet().contains(id)) { markSeen(id); return id; }
    }
    return null;
  }

  private void rebuildQueue(boolean match, boolean landscape, boolean skipSeen) {
    queue.clear();
    java.util.Set<String> seen = seenSet();
    for (String id : ids) if ((!match || fits(id, landscape)) && !(skipSeen && seen.contains(id))) queue.add(id);
    Collections.shuffle(queue);
    queueLandscape = match ? Boolean.valueOf(landscape) : null;
  }

  /** Photos shown recently (kept across restarts), so a fresh draw does not hand the same ones back. */
  private static final int SEEN_MAX = 4000;
  private java.util.LinkedHashSet<String> seen;
  private int seenUnsaved;
  private synchronized java.util.LinkedHashSet<String> seenSet() {
    if (seen == null) {
      seen = new java.util.LinkedHashSet<String>();
      for (String id : store.get("seen_ids").split(",")) if (id.length() == 36) seen.add(id);
    }
    return seen;
  }
  private synchronized void markSeen(String id) {
    java.util.LinkedHashSet<String> s = seenSet();
    s.remove(id); s.add(id);                                   // moves it to the newest end
    while (s.size() > SEEN_MAX) s.remove(s.iterator().next());
    if (++seenUnsaved >= 20) { seenUnsaved = 0; store.put("seen_ids", android.text.TextUtils.join(",", s)); }
  }

  private static String editError(Http.Resp r) {
    if (r.code == 401 || r.code == 403)
      return "This key may not edit photos. Open Settings, Immich, and sign in again with the edit option ticked.";
    return errorOf(r);
  }

  /** File name, date, people and albums of a photo, for the info overlay. Missing pieces are left out. */
  JSONObject details(String id) throws IOException, JSONException {
    String base = store.get(Store.IMMICH_URL);
    Http.Resp r = Http.request("GET", base + "/api/assets/" + Http.enc(id), auth(), null);
    if (r.code != 200) throw new IOException(errorOf(r));
    JSONObject a = new JSONObject(r.text());
    JSONObject out = new JSONObject().put("favorite", a.optBoolean("isFavorite", false))
        .put("fileName", a.optString("originalFileName", ""))
        .put("takenAt", a.optString("localDateTime", a.optString("fileCreatedAt", "")))
        .put("video", "VIDEO".equals(a.optString("type")));
    JSONArray names = new JSONArray();
    JSONArray people = a.optJSONArray("people");
    for (int i = 0; people != null && i < people.length(); i++) {
      String n = people.getJSONObject(i).optString("name", "").trim();
      if (!n.isEmpty()) names.put(n);
    }
    out.put("people", names);
    JSONArray albumNames = new JSONArray();
    try {
      Http.Resp ar = Http.request("GET", base + "/api/albums?assetId=" + Http.enc(id), auth(), null);
      if (ar.code == 200) {
        JSONArray albums = new JSONArray(ar.text());
        for (int i = 0; i < albums.length(); i++) albumNames.put(albums.getJSONObject(i).optString("albumName", ""));
      }
    } catch (Exception ignored) { }
    return out.put("albums", albumNames);
  }

  /** Whether the photo is currently a favorite in Immich. */
  boolean isFavorite(String id) throws IOException, JSONException {
    Http.Resp r = Http.request("GET", store.get(Store.IMMICH_URL) + "/api/assets/" + Http.enc(id), auth(), null);
    if (r.code != 200) throw new IOException(errorOf(r));
    return new JSONObject(r.text()).optBoolean("isFavorite", false);
  }

  void setFavorite(String id, boolean fav) throws IOException, JSONException {
    byte[] body = new JSONObject().put("isFavorite", fav).toString().getBytes("UTF-8");
    Http.Resp r = Http.request("PUT", store.get(Store.IMMICH_URL) + "/api/assets/" + Http.enc(id), auth(), body);
    if (r.code != 200) throw new IOException(editError(r));
  }

  /** Moves the photo to Immich's trash (force=false, so it can be restored there). */
  void trash(String id) throws IOException, JSONException {
    byte[] body = new JSONObject().put("ids", new JSONArray().put(id)).put("force", false).toString().getBytes("UTF-8");
    Http.Resp r = Http.request("DELETE", store.get(Store.IMMICH_URL) + "/api/assets", auth(), body);
    if (r.code != 200 && r.code != 204) throw new IOException(editError(r));
    synchronized (this) { ids.remove(id); queue.remove(id); cache.remove(id); }
    DiskCache.remove(id);
  }

  /**
   * The large version of one photo for zooming in (not cached on the card). Immich's "fullsize" rendition first;
   * if the server has none, the original file.
   */
  Http.Resp fullsize(String id) throws IOException {
    Map<String, String> h = auth();
    h.put("Accept", "image/*");
    String base = store.get(Store.IMMICH_URL) + "/api/assets/" + Http.enc(id);
    Http.Resp r = Http.request("GET", base + "/thumbnail?size=fullsize", h, null);
    if (r.code != 200) r = Http.request("GET", base + "/original", h, null);
    if (r.code != 200) throw new IOException("HTTP " + r.code);
    return r;
  }

  /** Downloads a picture into the disk cache ahead of time (no-op when it is already there). */
  void warm(String id) {
    try { if (DiskCache.getPhoto(id) == null) thumbnail(id); } catch (Throwable ignored) { }
  }

  Http.Resp thumbnail(String id) throws IOException {
    synchronized (this) { Http.Resp c = cache.get(id); if (c != null) return c; }
    Http.Resp d = DiskCache.getPhoto(id);
    if (d != null) { synchronized (this) { cache.put(id, d); while (cache.size() > 6) cache.remove(cache.keySet().iterator().next()); } return d; }
    Map<String, String> h = auth();
    h.put("Accept", "image/*");
    Http.Resp r = Http.request("GET", store.get(Store.IMMICH_URL) + "/api/assets/" + Http.enc(id) + "/thumbnail?size=preview", h, null);
    if (r.code != 200) throw new IOException("HTTP " + r.code);
    DiskCache.putPhoto(id, r);
    synchronized (this) {
      cache.put(id, r);
      while (cache.size() > 6) cache.remove(cache.keySet().iterator().next());
    }
    return r;
  }
}
