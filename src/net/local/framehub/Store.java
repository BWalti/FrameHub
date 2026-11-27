package net.local.framehub;

import android.content.Context;
import android.content.SharedPreferences;

/** App-private settings. Nothing here is encrypted: Android 6 has no strong keystore guarantee. */
final class Store {
  private final SharedPreferences p;

  Store(Context c) {
    p = c.getSharedPreferences("framehub", Context.MODE_PRIVATE);
  }

  String get(String k) { return p.getString(k, ""); }
  void put(String k, String v) { p.edit().putString(k, v).apply(); }
  void remove(String... keys) {
    SharedPreferences.Editor e = p.edit();
    for (String k : keys) e.remove(k);
    e.apply();
  }

  static final String HW_RENDER = "hw_render";         // "0" = software drawing only; anything else = hardware (GPU) drawing
  static final String HW_TRIP = "hw_trip";             // set when the watchdog had to switch hardware drawing off: when and why
  static final String IMMICH_URL = "immich_url";
  static final String IMMICH_KEY = "immich_key";
  static final String ALBUM_ID = "album_id";           // old format: album ids, still read
  static final String SLIDE_SECONDS = "slide_seconds";      // how long each photo stays (videos play to their end)
  static final String MATCH_ORIENT = "match_orient";        // "1" = only photos whose shape fits the screen
  static final String INCLUDE_VIDEOS = "include_videos";   // "0" = photos only, "1" = photos and videos, "2" = videos only
  static final String ONLY_FAV = "only_fav";            // "1" = restrict the chosen sources to favorites
  static final String SOURCES = "sources";              // comma-separated: album:<id>, person:<id>, memory:<id|all>
  static final String MS_CLIENT = "ms_client_id";
  static final String MS_REFRESH = "ms_refresh";
  static final String MS_CALENDARS = "ms_calendars";   // comma-separated Graph calendar ids; empty = default calendar
}
