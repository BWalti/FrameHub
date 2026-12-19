package net.local.framehub;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The picture screen: photos and videos with swipe, the clock and calendar panel, and the tap-to-show controls.
 * Plain Android views (no WebView, no GPU), a direct port of the former web page.
 */
final class Dashboard extends FrameLayout {
  interface Host { void openSettings(); }

  private static final int ANIM_MS = 260, MAXH = 40, HUD_MS = 7000;
  private static final long VIDEO_CAP_MS = 900000;

  private final Activity act;
  private final Bridge bridge;
  private final Host host;
  private final Handler ui = new Handler(Looper.getMainLooper());

  private JSONObject status = new JSONObject();

  // ---- views
  /** One queued picture: its id and the finished, screen-sized frame (backdrop and photo already composed). */
  private static final class Slot { String id = ""; Bitmap frame, src, back; }
  private Slot sp = new Slot(), sc = new Slot(), sn = new Slot();
  private float shift;                       // how far the current picture is dragged (px); neighbours sit one width away
  private android.animation.ValueAnimator anim;

  /** Draws the three frames with plain blits (no scaling, no filtering): cheap enough for software rendering. */
  private final class Pager extends View {
    Pager(Activity a) { super(a); }
    @Override protected void onDraw(Canvas c) {
      int w = getWidth();
      draw1(c, sc, shift);
      if (shift < 0) draw1(c, sn, w + shift);
      else if (shift > 0) draw1(c, sp, -w + shift);
    }
    private void draw1(Canvas c, Slot sl, float x) {
      if (sl.frame != null && !sl.frame.isRecycled()) c.drawBitmap(sl.frame, x, 0, null);
    }
  }
  private final Pager pager;

  // ---- zoom: pinch, drag, double-tap. The slideshow stands still while zoomed; 60 s without input resets it.
  private static final float MAX_ZOOM = 6f;
  private static final long ZOOM_IDLE_MS = 60000;
  private final ZoomLayer zoomLayer;
  private final ScaleGestureDetector scaler;
  private boolean zoomOn, scaling, panning, tapOk, hiRequested;
  private float zoom = 1f, panX, panY, plx, ply, lastTapX, lastTapY;
  private long lastTapAt;
  private Bitmap zoomBmp, hiBmp;                 // what the zoom layer draws: the photo we already have, then the large version
  private String zoomId = "";
  private final Runnable zoomIdle = new Runnable() { public void run() { resetZoom(true); } };
  private final Runnable tapHud = new Runnable() { public void run() { hud(bar.getVisibility() != VISIBLE); } };

  /** The photo at its zoom and pan, over a dark blurred backdrop. */
  private final class ZoomLayer extends View {
    private final Paint filt = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix m = new Matrix();
    private final Rect all = new Rect();
    ZoomLayer(Activity a) { super(a); }
    @Override protected void onDraw(Canvas c) {
      Bitmap bmp = zoomBmp;
      if (bmp == null || bmp.isRecycled()) return;
      int vw = getWidth(), vh = getHeight();
      if (sc.back != null && !sc.back.isRecycled()) { all.set(0, 0, vw, vh); c.drawBitmap(sc.back, null, all, filt); c.drawColor(0x80000000); }
      else c.drawColor(Color.BLACK);
      float s = fit(bmp) * zoom;
      m.setScale(s, s);
      m.postTranslate((vw - bmp.getWidth() * s) / 2f + panX, (vh - bmp.getHeight() * s) / 2f + panY);
      c.drawBitmap(bmp, m, filt);
    }
  }
  private final VideoView video;
  private final TextView noPhoto, toast, info, hudTime, hudStatus, pillTime, sideTime, sideDate;
  private final LinearLayout side, hud, bar, pill, agendaBox;
  private final TextView bDel;
  private final LinearLayout delBox;
  private final Ui.Icon delIcon;
  private final FrameLayout heartBtn, spkBtn;           // bottom-left heart, bottom-right speaker
  private final Ui.Icon heartIcon, spkIcon;
  private final LinearLayout volPop;                    // volume slider that appears on a long press of the speaker
  private final SeekBar volBar;
  private final TextView volLabel;
  private MediaPlayer vp;                               // the clip that is playing, so the volume can change live
  private final Runnable volHide = new Runnable() { public void run() { volPop.setVisibility(GONE); } };
  private FrameLayout detail;

  // ---- photo queue
  private static final class Item { final String id; final boolean video; Item(String id, boolean v) { this.id = id; video = v; } }
  private final List<Item> hist = new ArrayList<Item>();
  private int pos = -1;
  private Item current;
  private boolean animating, fetching, dragging, favState, delArmed, hasEvents, running, agendaOpen;
  private Boolean viewerLandscape;
  private final Map<String, JSONObject> infoCache = new HashMap<String, JSONObject>();
  private final Map<String, Boolean> skipped = new HashMap<String, Boolean>();

  // ---- calendar
  private String tz;
  private JSONObject agendaData;
  private final List<Object[]> agendaList = new ArrayList<Object[]>();   // {JSONObject event, String cls, String day}

  // ---- touch
  private float tx, ty, lx, ly; private long tAt; private boolean tracking;

  // ---- timers
  private final Runnable autoStep = new Runnable() { public void run() { if (zoomOn || frozen()) return; if (bar.getVisibility() == VISIBLE) schedule(); else step(1, null); } };
  private final Runnable hudHide = new Runnable() { public void run() { hud(false); } };
  private final Runnable tickRun = new Runnable() { public void run() { tick(); if (running) ui.postDelayed(this, 5000); } };
  private final Runnable agendaRun = new Runnable() { public void run() { loadAgenda(); if (running) ui.postDelayed(this, 5 * 60000); } };
  private final Runnable paintRun = new Runnable() { public void run() { paintAgenda(); if (running) ui.postDelayed(this, 30000); } };
  private final Runnable toastHide = new Runnable() { public void run() { toast.setVisibility(GONE); } };
  private final Runnable delDisarm = new Runnable() { public void run() { disarm(); } };
  private final Runnable detailClose = new Runnable() { public void run() { closeDetail(); } };
  private final Runnable turnRun = new Runnable() { public void run() { resetViewer(); initViewer(); } };

  Dashboard(Activity act, Bridge bridge, Host host) {
    super(act);
    this.act = act; this.bridge = bridge; this.host = host;
    setBackgroundColor(Color.BLACK);

    pager = new Pager(act);
    addView(pager, new LayoutParams(Ui.MATCH, Ui.MATCH));

    video = new VideoView(act);
    video.setVisibility(INVISIBLE);
    addView(video, new LayoutParams(Ui.MATCH, Ui.MATCH, Gravity.CENTER));    // it sizes itself to the clip's shape: keep it centred

    zoomLayer = new ZoomLayer(act);
    zoomLayer.setVisibility(GONE);
    addView(zoomLayer, new LayoutParams(Ui.MATCH, Ui.MATCH));
    scaler = new ScaleGestureDetector(act, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
      private float lfx, lfy;
      @Override public boolean onScaleBegin(ScaleGestureDetector d) {
        if (!zoomOn && !beginZoom()) return false;
        scaling = true; lfx = d.getFocusX(); lfy = d.getFocusY();
        return true;
      }
      @Override public boolean onScale(ScaleGestureDetector d) {
        float nz = Math.max(1f, Math.min(MAX_ZOOM, zoom * d.getScaleFactor()));
        float cx = getWidth() / 2f, cy = getHeight() / 2f, fx = d.getFocusX(), fy = d.getFocusY(), k = nz / zoom;
        panX = (fx - cx) - ((fx - cx) - panX) * k + (fx - lfx);       // the point between the fingers stays put
        panY = (fy - cy) - ((fy - cy) - panY) * k + (fy - lfy);
        lfx = fx; lfy = fy; zoom = nz;
        clampPan(); zoomLayer.invalidate();
        return true;
      }
      @Override public void onScaleEnd(ScaleGestureDetector d) {
        scaling = false;
        if (zoom < 1.05f) resetZoom(true); else requestHires();
      }
    });
    scaler.setQuickScaleEnabled(false);                               // double-tap is ours

    noPhoto = Ui.text(act, "", 22, Ui.DIM);
    noPhoto.setGravity(Gravity.CENTER);
    noPhoto.setPadding(Ui.dp(40), 0, Ui.dp(40), 0);
    noPhoto.setVisibility(GONE);
    addView(noPhoto, new LayoutParams(Ui.MATCH, Ui.WRAP, Gravity.CENTER));

    // glass panel: clock, date and the agenda
    side = new LinearLayout(act) {
      @Override protected void onMeasure(int w, int h) {
        int cap = Dashboard.this.getHeight() - Ui.dp(36);
        if (cap > 0) h = MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(h), cap), MeasureSpec.AT_MOST);
        super.onMeasure(w, h);
      }
    };
    side.setOrientation(LinearLayout.VERTICAL);
    side.setBackground(Ui.rect(Ui.GLASS, 20, 0x24FFFFFF));
    side.setPadding(Ui.dp(20), Ui.dp(22), Ui.dp(20), Ui.dp(10));
    LinearLayout head = new LinearLayout(act);
    head.setGravity(Gravity.CENTER_VERTICAL);
    sideTime = Ui.light(act, "--:--", 44, Ui.TEXT);
    sideDate = Ui.text(act, "", 15, 0xBFFFFFFF);
    sideDate.setPadding(Ui.dp(14), 0, 0, 0);
    head.addView(sideTime); head.addView(sideDate);
    head.setTag("head");
    head.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { agendaOpen = !agendaOpen; layout(); } });   // tap the clock: fold the entries in or out
    side.addView(head);
    agendaBox = new LinearLayout(act);
    agendaBox.setOrientation(LinearLayout.VERTICAL);
    side.addView(agendaBox, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 12, 0, 0));
    side.setVisibility(GONE);
    LayoutParams slp = new LayoutParams(Ui.dp(340), Ui.WRAP, Gravity.TOP | Gravity.RIGHT);
    slp.setMargins(0, Ui.dp(18), Ui.dp(18), 0);
    addView(side, slp);

    // always-on clock (only when the panel is not showing)
    pill = new LinearLayout(act);
    pill.setBackground(Ui.rect(Ui.GLASS, 30, 0x24FFFFFF));
    pill.setPadding(Ui.dp(20), Ui.dp(4), Ui.dp(20), Ui.dp(6));
    pillTime = Ui.light(act, "--:--", 28, Ui.TEXT);
    pill.addView(pillTime);
    pill.setVisibility(GONE);
    LayoutParams plp = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.LEFT);
    plp.setMargins(Ui.dp(16), Ui.dp(16), 0, 0);
    addView(pill, plp);

    // details of the current photo (shown with the buttons)
    info = Ui.text(act, "", 15, 0xCCFFFFFF);
    info.setGravity(Gravity.CENTER);
    info.setBackground(Ui.rect(0xD1101218, 20, 0x24FFFFFF));
    info.setPadding(Ui.dp(20), Ui.dp(10), Ui.dp(20), Ui.dp(10));
    info.setVisibility(GONE);
    LayoutParams ilp = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    ilp.setMargins(Ui.dp(260), Ui.dp(16), Ui.dp(260), 0);
    addView(info, ilp);

    // tap HUD: clock and error status
    hud = new LinearLayout(act);
    hud.setGravity(Gravity.CENTER_VERTICAL);
    hud.setBackground(Ui.rect(0xCC101218, 30, 0x24FFFFFF));
    hud.setPadding(Ui.dp(20), Ui.dp(4), Ui.dp(8), Ui.dp(4));
    hudTime = Ui.light(act, "--:--", 26, Ui.TEXT);
    hudTime.setPadding(0, 0, Ui.dp(14), 0);
    hudStatus = Ui.text(act, "", 13, Ui.ERR);
    hudStatus.setMaxWidth(Ui.dp(360)); hudStatus.setSingleLine(true); hudStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
    hudStatus.setVisibility(GONE);
    hud.addView(hudTime); hud.addView(hudStatus);
    hud.setVisibility(GONE);
    LayoutParams hlp = new LayoutParams(Ui.WRAP, Ui.dp(56), Gravity.TOP | Gravity.LEFT);
    hlp.setMargins(Ui.dp(16), Ui.dp(16), 0, 0);
    addView(hud, hlp);

    // buttons
    bar = new LinearLayout(act);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackground(Ui.rect(0xD1101218, 34, 0x24FFFFFF));
    bar.setPadding(Ui.dp(6), Ui.dp(6), Ui.dp(6), Ui.dp(6));
    View.OnClickListener prev = new View.OnClickListener() { public void onClick(View v) { keepHud(); step(-1, null); } };
    View.OnClickListener next = new View.OnClickListener() { public void onClick(View v) { keepHud(); step(1, null); } };
    bar.addView(barButton("‹ Back", prev, null), barLp(84));
    delIcon = new Ui.Icon(act, Ui.Icon.TRASH);
    delIcon.setFraction(0.95f);
    delIcon.setColor(DEL_RED);
    bDel = Ui.text(act, "Delete", 17, DEL_RED);
    bDel.setPadding(Ui.dp(4), 0, 0, 0);
    delBox = new LinearLayout(act);
    delBox.setGravity(Gravity.CENTER);
    delBox.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
    delBox.setBackground(Ui.pressable(0x00000000, 28, 0));
    delBox.setClickable(true);
    delBox.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onDelete(); } });
    delBox.addView(delIcon, new LinearLayout.LayoutParams(Ui.dp(26), Ui.dp(26)));
    delBox.addView(bDel, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
    bar.addView(delBox, barLp(84));
    bar.addView(barButton("Next ›", next, null), barLp(84));
    TextView gear = barButton("⚙", new View.OnClickListener() { public void onClick(View v) { openSettings(); } }, null);
    gear.setTextSize(26);
    bar.addView(gear, barLp(48));
    bar.setVisibility(GONE);
    LayoutParams blp = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    blp.setMargins(0, 0, 0, Ui.dp(22));
    addView(bar, blp);

    // heart: bottom-left, always there; filled when this picture is a favorite
    heartIcon = new Ui.Icon(act, Ui.Icon.HEART);
    heartBtn = roundButton(heartIcon);
    heartBtn.setVisibility(GONE);
    heartBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { onFav(); } });
    LayoutParams hbl = new LayoutParams(Ui.dp(60), Ui.dp(60), Gravity.BOTTOM | Gravity.LEFT);
    hbl.setMargins(Ui.dp(20), 0, 0, Ui.dp(20));
    addView(heartBtn, hbl);

    // speaker: bottom-right while a video is showing. Tap mutes or unmutes, hold shows the volume slider.
    spkIcon = new Ui.Icon(act, Ui.Icon.SPEAKER);
    spkBtn = roundButton(spkIcon);
    spkBtn.setVisibility(GONE);
    spkBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { toggleSound(); } });
    spkBtn.setOnLongClickListener(new View.OnLongClickListener() { public boolean onLongClick(View v) { showVolume(); return true; } });
    LayoutParams sbl = new LayoutParams(Ui.dp(60), Ui.dp(60), Gravity.BOTTOM | Gravity.RIGHT);
    sbl.setMargins(0, 0, Ui.dp(20), Ui.dp(20));
    addView(spkBtn, sbl);

    volPop = new LinearLayout(act);
    volPop.setGravity(Gravity.CENTER_VERTICAL);
    volPop.setBackground(Ui.rect(0xE6101218, 30, 0x24FFFFFF));
    volPop.setPadding(Ui.dp(22), Ui.dp(8), Ui.dp(22), Ui.dp(8));
    volBar = new SeekBar(act);
    volBar.setMax(100);
    Ui.styleSeek(volBar);
    volLabel = Ui.text(act, "50%", 17, Ui.TEXT);
    volLabel.setGravity(Gravity.RIGHT);
    volPop.addView(volBar, new LinearLayout.LayoutParams(Ui.dp(240), Ui.dp(44)));
    volPop.addView(volLabel, new LinearLayout.LayoutParams(Ui.dp(52), Ui.WRAP));
    volPop.setVisibility(GONE);
    volBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
      private long last;
      public void onStartTrackingTouch(SeekBar sb) { ui.removeCallbacks(volHide); }
      public void onStopTrackingTouch(SeekBar sb) { setVolume(sb.getProgress(), true); ui.postDelayed(volHide, 3000); }
      public void onProgressChanged(SeekBar sb, int p, boolean user) {
        if (!user) return;
        volLabel.setText(p + "%");
        long n = System.currentTimeMillis();
        if (n - last > 80) { last = n; setVolume(p, false); }
      }
    });
    LayoutParams vpl = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.RIGHT);
    vpl.setMargins(0, 0, Ui.dp(20), Ui.dp(92));
    addView(volPop, vpl);

    toast = Ui.text(act, "", 16, Ui.TEXT);
    toast.setGravity(Gravity.CENTER);
    toast.setBackground(Ui.rect(0xC7101218, 20, 0));
    toast.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
    toast.setVisibility(GONE);
    LayoutParams tlp = new LayoutParams(Ui.WRAP, Ui.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
    tlp.setMargins(Ui.dp(100), 0, Ui.dp(100), Ui.dp(100));
    addView(toast, tlp);
  }

  /** A round glass button holding one icon. */
  private FrameLayout roundButton(View icon) {
    FrameLayout f = new FrameLayout(act);
    f.setBackground(Ui.pressable(0xA6101218, 30, 0x30FFFFFF));
    f.setClickable(true);
    f.addView(icon, new LayoutParams(Ui.MATCH, Ui.MATCH));
    return f;
  }

  private LinearLayout.LayoutParams barLp(int minDp) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.WRAP, Ui.dp(56));
    p.setMargins(Ui.dp(3), 0, Ui.dp(3), 0);
    return p;
  }

  private TextView barButton(String label, View.OnClickListener l, Object unused) {
    TextView t = Ui.text(act, label, 17, 0xFFECEEF2);
    t.setGravity(Gravity.CENTER);
    t.setMinWidth(Ui.dp(label.length() == 1 ? 48 : 84));
    t.setPadding(Ui.dp(14), 0, Ui.dp(14), 0);
    t.setBackground(Ui.pressable(0x00000000, 28, 0));
    t.setClickable(true);
    t.setOnClickListener(l);
    return t;
  }

  // =================== life cycle ===================

  /** Called when the screen is shown (start-up, or back from settings). */
  void start(JSONObject st) {
    if (st != null) status = st;
    running = true;
    wasFrozen = frozen();
    layout();
    ui.removeCallbacks(tickRun); ui.removeCallbacks(agendaRun); ui.removeCallbacks(paintRun);
    tick();
    ui.post(agendaRun);
    ui.postDelayed(tickRun, 5000);
    ui.postDelayed(paintRun, 30000);
    initViewer();
  }

  void pause() {
    running = false;
    ui.removeCallbacks(tickRun); ui.removeCallbacks(agendaRun); ui.removeCallbacks(paintRun);
    ui.removeCallbacks(autoStep); ui.removeCallbacks(hudHide); ui.removeCallbacks(turnRun);
    resetZoom(false);
    stopVideo();
    hud(false);
    if (detail != null) closeDetailQuiet();
  }

  void stopForGood() { pause(); }

  private String s(String k) { return status.optString(k, ""); }
  private boolean b(String k) { return status.optBoolean(k, false); }
  private int slideMs() { return Math.max(3, status.optInt("slideSeconds", 30)) * 1000; }

  void setStatus(JSONObject st) { status = st; }

  /** The static panels are cached as layers: in the GPU's memory when drawing in hardware, in a bitmap otherwise. */
  @Override protected void onAttachedToWindow() {
    super.onAttachedToWindow();
    int type = isHardwareAccelerated() ? LAYER_TYPE_HARDWARE : LAYER_TYPE_SOFTWARE;
    side.setLayerType(type, null); pill.setLayerType(type, null); hud.setLayerType(type, null); bar.setLayerType(type, null);
  }

  // =================== clock and agenda ===================

  private String fmt(String pattern, long ms) {
    SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.getDefault());
    try { if (tz != null) f.setTimeZone(TimeZone.getTimeZone(tz)); } catch (Exception ignored) { }
    return f.format(new Date(ms));
  }

  /** Night hours: the slideshow and videos stand still, even when someone wakes the frame. */
  private boolean frozen() { return bridge.nightNow(); }
  private boolean wasFrozen;

  /** Called every few seconds: acts when the night schedule starts or ends while the frame is awake. */
  private void checkNight() {
    boolean f = frozen();
    if (f == wasFrozen) return;
    wasFrozen = f;
    if (f) { ui.removeCallbacks(autoStep); stopVideo(); }
    else if (running) { schedule(); startCurrent(); }
  }

  private void tick() {
    checkNight();
    long now = System.currentTimeMillis();
    String t = fmt("HH:mm", now);
    if (!t.contentEquals(sideTime.getText())) {
      sideTime.setText(t); hudTime.setText(t); pillTime.setText(t);
    }
    String d = fmt("EEEE", now) + "\n" + fmt("d. MMMM", now);
    if (!d.contentEquals(sideDate.getText())) sideDate.setText(d);
  }

  private void layout() {
    String mode = s("panelMode"); if (mode.isEmpty()) mode = "auto";
    boolean panelOn = mode.equals("always") || (!mode.equals("never") && hasEvents);
    boolean clock = b("optClock");
    Ui.gone(side, !panelOn);
    ((View) sideTime.getParent()).setVisibility(clock ? VISIBLE : GONE);
    ((LinearLayout.LayoutParams) agendaBox.getLayoutParams()).topMargin = clock ? Ui.dp(12) : 0;
    Ui.gone(agendaBox, clock && !agendaOpen);                  // minimized: only the clock, until it is tapped
    Ui.gone(pill, !(clock && !panelOn && bar.getVisibility() != VISIBLE));
  }

  private void loadAgenda() {
    try {
      bridge.call("events", new JSONObject().put("days", status.optInt("lookaheadDays", 7)), new Bridge.Cb() {
        public void done(JSONObject r) { renderAgenda(r); }
      });
    } catch (JSONException ignored) { }
  }

  private void renderAgenda(JSONObject r) {
    String z = r.optString("tz", ""); if (!z.isEmpty()) tz = z;
    if (r.optBoolean("notConnected", false)) {
      agendaData = null; hasEvents = false; layout(); hudStatus.setText(""); hudStatus.setVisibility(GONE);
      agendaBox.removeAllViews();
      return;
    }
    if (!r.optBoolean("ok", true)) {
      agendaData = null; hasEvents = false; layout();
      hudStatus.setText("Calendar: " + r.optString("error", "")); hudStatus.setVisibility(VISIBLE);
      agendaBox.removeAllViews();
      return;
    }
    agendaData = r; hudStatus.setText(""); hudStatus.setVisibility(GONE);
    paintAgenda();
  }

  private static long dayNum(String iso) {   // days since 1970 for yyyy-MM-dd
    try {
      GregorianCalendar c = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
      c.clear();
      c.set(Integer.parseInt(iso.substring(0, 4)), Integer.parseInt(iso.substring(5, 7)) - 1, Integer.parseInt(iso.substring(8, 10)));
      return c.getTimeInMillis() / 86400000L;
    } catch (Exception e) { return 0; }
  }

  private static String dayLabel(String iso, String todayIso) {
    long diff = dayNum(iso) - dayNum(todayIso);
    if (diff == 0) return "Today";
    if (diff == 1) return "Tomorrow";
    SimpleDateFormat f = new SimpleDateFormat("EEEE, d. MMM", Locale.getDefault());
    f.setTimeZone(TimeZone.getTimeZone("UTC"));
    return f.format(new Date(dayNum(iso) * 86400000L + 43200000L));
  }

  private void paintAgenda() {
    JSONObject r = agendaData; if (r == null) return;
    String nowIso = r.optString("now", ""); String iso = nowIso.length() >= 10 ? nowIso.substring(0, 10) : "";
    long now = System.currentTimeMillis();
    int shown = 0; final int MAX = 9;
    agendaList.clear();
    agendaBox.removeAllViews();
    JSONArray days = r.optJSONArray("days");
    for (int di = 0; days != null && di < days.length(); di++) {
      if (shown >= MAX) break;
      JSONObject day = days.optJSONObject(di);
      String date = day.optString("date", "");
      long dd = iso.isEmpty() ? 0 : dayNum(date) - dayNum(iso);
      if (dd < 0) continue;
      JSONArray evs = day.optJSONArray("events");
      LinearLayout dayBox = null;
      for (int ei = 0; evs != null && ei < evs.length() && shown < MAX; ei++) {
        JSONObject e = evs.optJSONObject(ei);
        long sMs = e.optLong("startMs", 0), eMs = e.optLong("endMs", 0);
        String cls = "", t;
        if (eMs != 0 && eMs <= now) continue;
        if (e.optBoolean("allDay", false)) { t = "all day"; cls = dd == 0 ? "adtoday" : dd == 1 ? "tomorrow" : ""; }
        else if (e.optBoolean("ongoingFromEarlier", false) || (sMs != 0 && sMs <= now)) { t = e.optBoolean("ongoingFromEarlier", false) ? "..." : e.optString("start", ""); cls = "now"; }
        else if (sMs != 0 && sMs - now <= 15 * 60000L) { t = "in " + Math.max(1, (sMs - now + 59999) / 60000) + "m"; cls = "soon"; }
        else { t = e.optString("start", ""); cls = dd == 0 ? "today" : dd == 1 ? "tomorrow" : ""; }
        shown++;
        if (dayBox == null) {
          dayBox = new LinearLayout(act); dayBox.setOrientation(LinearLayout.VERTICAL);
          TextView h = Ui.bold(act, dayLabel(date, iso).toUpperCase(Locale.getDefault()), 13, 0xFFA9CDFF);
          h.setLetterSpacing(0.08f);
          dayBox.addView(h, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 0, 0, 6));
        }
        agendaList.add(new Object[] { e, cls, date });
        dayBox.addView(eventRow(e, t, cls, agendaList.size() - 1));
      }
      if (dayBox != null) agendaBox.addView(dayBox, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 0, 0, 14));
    }
    if (shown == 0) {
      TextView n = Ui.text(act, "Nothing planned.", 16, 0xBFFFFFFF);
      agendaBox.addView(n);
    }
    hasEvents = shown > 0;
    layout();
  }

  private View eventRow(JSONObject e, String t, String cls, final int index) {
    LinearLayout row = new LinearLayout(act);
    int bar = cls.equals("today") ? 0xFF6EA8FE : cls.equals("tomorrow") ? 0xFFC39BFF : cls.equals("adtoday") ? 0xFF4FD1C5
        : cls.equals("now") ? 0xFF7FD49A : cls.equals("soon") ? 0xFFFFB454 : 0;
    int fill = cls.equals("now") ? 0x297FD49A : cls.equals("soon") ? 0x3DFFB454 : 0;
    row.setBackground(Ui.pressable(fill, 3, 0));
    row.setPadding(Ui.dp(8), Ui.dp(2), Ui.dp(4), Ui.dp(2));
    row.setClickable(true);
    row.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { openDetail(index); } });
    View stripe = new View(act); stripe.setBackgroundColor(bar);
    row.addView(stripe, new LinearLayout.LayoutParams(Ui.dp(4), Ui.MATCH));
    TextView tt = Ui.text(act, t, 16, cls.equals("now") ? Ui.OK : cls.equals("soon") ? 0xFFFFC680 : 0xB3FFFFFF);
    if (cls.equals("now")) tt.setTypeface(Typeface.DEFAULT_BOLD);
    LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(Ui.dp(64), Ui.WRAP);
    tp.setMargins(Ui.dp(8), 0, 0, 0);
    row.addView(tt, tp);
    LinearLayout col = new LinearLayout(act); col.setOrientation(LinearLayout.VERTICAL);
    TextView name = Ui.text(act, e.optString("title", ""), 16, Ui.TEXT);
    if (cls.equals("soon")) name.setTypeface(Typeface.DEFAULT_BOLD);
    name.setMaxLines(2); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
    col.addView(name);
    String loc = e.optString("location", "");
    if (!loc.isEmpty()) {
      TextView l = Ui.text(act, loc, 13, 0xA6FFFFFF); l.setSingleLine(true); l.setEllipsize(android.text.TextUtils.TruncateAt.END);
      col.addView(l);
    }
    row.addView(col, new LinearLayout.LayoutParams(0, Ui.WRAP, 1f));
    LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP);
    rp.setMargins(0, Ui.dp(5), 0, Ui.dp(5));
    row.setLayoutParams(rp);
    return row;
  }

  // =================== event details ===================

  private TextView drow(LinearLayout body, String k, String v, boolean notes) {
    if (v == null || v.isEmpty()) return null;
    TextView kk = Ui.text(act, k.toUpperCase(Locale.getDefault()), 13, Ui.DIM); kk.setLetterSpacing(0.08f);
    body.addView(kk, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 16, 0, 0));
    TextView vv = Ui.text(act, v, notes ? 18 : 20, notes ? 0xFFD6D9DF : Ui.TEXT);
    body.addView(vv, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 3, 0, 0));
    return vv;
  }

  private void openDetail(int index) {
    if (index < 0 || index >= agendaList.size()) return;
    JSONObject e = (JSONObject) agendaList.get(index)[0];
    String cls = (String) agendaList.get(index)[1], day = (String) agendaList.get(index)[2];
    ui.removeCallbacks(autoStep);
    closeDetailQuiet();
    detail = new FrameLayout(act);
    detail.setBackgroundColor(0xF7101218);
    detail.setClickable(true);
    detail.setOnTouchListener(new View.OnTouchListener() {
      public boolean onTouch(View v, MotionEvent ev) { idleDetail(); return false; }
    });
    LinearLayout col = new LinearLayout(act); col.setOrientation(LinearLayout.VERTICAL);
    LinearLayout hdr = new LinearLayout(act); hdr.setGravity(Gravity.CENTER_VERTICAL);
    hdr.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(28), Ui.dp(6));
    TextView back = Ui.text(act, "←", 34, Ui.TEXT); back.setGravity(Gravity.CENTER);
    back.setBackground(Ui.pressable(0x00000000, 28, 0)); back.setClickable(true);
    back.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { closeDetail(); } });
    hdr.addView(back, new LinearLayout.LayoutParams(Ui.dp(56), Ui.dp(56)));
    TextView title = Ui.text(act, e.optString("title", ""), 30, Ui.TEXT); title.setPadding(Ui.dp(10), 0, 0, 0);
    hdr.addView(title, new LinearLayout.LayoutParams(0, Ui.WRAP, 1f));
    col.addView(hdr);
    ScrollView sv = new ScrollView(act);
    LinearLayout body = new LinearLayout(act); body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(Ui.dp(88), Ui.dp(10), Ui.dp(40), Ui.dp(16));
    sv.addView(body);
    col.addView(sv, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1f));

    String when; String badge = "";
    long sMs = e.optLong("startMs", 0), eMs = e.optLong("endMs", 0);
    if (e.optBoolean("allDay", false)) {
      String a = e.optString("startDate", day), z = e.optString("endDate", a);
      SimpleDateFormat f = new SimpleDateFormat("EEEE, d. MMMM", Locale.getDefault()); f.setTimeZone(TimeZone.getTimeZone("UTC"));
      when = "All day, " + f.format(new Date(dayNum(a) * 86400000L + 43200000L));
      if (!a.equals(z)) when += " to " + f.format(new Date(dayNum(z) * 86400000L + 43200000L));
    } else if (sMs != 0) {
      String d1 = fmt("EEEE, d. MMMM", sMs), d2 = fmt("EEEE, d. MMMM", eMs);
      when = d1 + "\n" + fmt("HH:mm", sMs) + " - " + (d1.equals(d2) ? "" : d2 + ", ") + fmt("HH:mm", eMs);
      if (cls.equals("now")) badge = "happening now";
      else if (cls.equals("soon")) badge = "starts in " + Math.max(1, (sMs - System.currentTimeMillis() + 59999) / 60000) + " min";
    } else when = e.optString("start", "");
    TextView w = Ui.light(act, when, 26, Ui.TEXT);
    body.addView(w, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 4, 0, 6));
    if (!badge.isEmpty()) {
      TextView bd = Ui.bold(act, badge, 15, Ui.BG);
      bd.setBackground(Ui.rect(cls.equals("now") ? Ui.OK : 0xFFFFB454, 14, 0));
      bd.setPadding(Ui.dp(12), Ui.dp(3), Ui.dp(12), Ui.dp(3));
      body.addView(bd, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 0, 2, 0, 10));
    }
    String who = "";
    JSONArray att = e.optJSONArray("attendees");
    if (att != null && att.length() > 0) {
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < att.length(); i++) { if (i > 0) sb.append(", "); sb.append(att.optString(i)); }
      who = sb.toString();
      int more = e.optInt("attendeeCount", 0) - att.length();
      if (more > 0) who += " and " + more + " more";
    }
    drow(body, "Location", e.optString("location", ""), false);
    drow(body, "Organizer", e.optString("organizer", ""), false);
    drow(body, "Guests", who, false);
    drow(body, "Online meeting", e.optString("meetingUrl", ""), false);
    drow(body, "Notes", e.optString("body", ""), true);

    LinearLayout foot = new LinearLayout(act); foot.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
    foot.setPadding(Ui.dp(40), Ui.dp(12), Ui.dp(40), Ui.dp(20));
    android.widget.Button ok = Ui.button(act, "OK", true);
    ok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { closeDetail(); } });
    foot.addView(ok);
    col.addView(foot);
    detail.addView(col, new LayoutParams(Ui.MATCH, Ui.MATCH));
    addView(detail, new LayoutParams(Ui.MATCH, Ui.MATCH));
    idleDetail();
  }

  private void idleDetail() { ui.removeCallbacks(detailClose); ui.postDelayed(detailClose, 90000); }   // never stay up by accident

  private void closeDetailQuiet() {
    ui.removeCallbacks(detailClose);
    if (detail != null) { removeView(detail); detail = null; }
  }

  private void closeDetail() { closeDetailQuiet(); schedule(); }

  // =================== photo viewer ===================

  private boolean isLandscape() { return getWidth() >= getHeight(); }
  private int W() { return getWidth() > 0 ? getWidth() : 1280; }

  private void rest() { if (anim != null) anim.cancel(); shift = 0; pager.invalidate(); }

  @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
    super.onSizeChanged(w, h, ow, oh);
    if (ow == 0 || oh == 0) return;
    // the screen turned: the finished frames have the wrong size, so build the queue again
    if (running) { ui.removeCallbacks(turnRun); ui.postDelayed(turnRun, 500); }
  }

  private void setSlot(Slot sl, Bitmap frame, Bitmap src, Bitmap back) {
    if (sl.src != null && sl.src == zoomBmp) resetZoom(false);
    Bitmap of = sl.frame, os = sl.src, ob = sl.back;
    sl.frame = frame; sl.src = src; sl.back = back;
    if (of != null && of != frame) of.recycle();
    if (os != null && os != src) os.recycle();
    if (ob != null && ob != back) ob.recycle();
    pager.invalidate();
  }

  private void fillSlot(final Slot sl, Item item) {
    final String id = item == null ? "" : item.id;
    if (sl.id.equals(id)) return;
    sl.id = id;
    if (item == null) { setSlot(sl, null, null, null); return; }
    final int vw = getWidth() > 0 ? getWidth() : 1280, vh = getHeight() > 0 ? getHeight() : 800;
    bridge.pool().execute(new Runnable() { public void run() {
      Bitmap frame = null, src = null, tiny = null;
      try {
        Http.Resp r = bridge.immich.thumbnail(id);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(r.body, 0, r.body.length, o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= vw && o.outHeight / (sample * 2) >= vh) sample *= 2;
        o = new BitmapFactory.Options(); o.inSampleSize = sample;
        src = BitmapFactory.decodeByteArray(r.body, 0, r.body.length, o);
        if (src != null) { Bitmap[] parts = compose(src, vw, vh); frame = parts[0]; tiny = parts[1]; }     // the photo itself is kept for zooming
      } catch (Throwable t) { frame = null; }
      final Bitmap fin = frame, fs = src, ft = tiny;
      ui.post(new Runnable() { public void run() {
        if (!sl.id.equals(id) || fin == null) {
          if (fin != null) fin.recycle(); if (fs != null) fs.recycle(); if (ft != null) ft.recycle();
          if (fin == null && sl.id.equals(id)) sl.id = "";
          return;
        }
        setSlot(sl, fin, fs, ft);
      } });
    } });
  }

  /** One finished screen-sized picture: a dark blurred copy as backdrop, the photo fitted on top. Returns {frame, tiny backdrop}. */
  private static Bitmap[] compose(Bitmap src, int vw, int vh) {
    Bitmap out = Bitmap.createBitmap(vw, vh, Bitmap.Config.ARGB_8888);
    Canvas c = new Canvas(out);
    Paint filt = new Paint(Paint.FILTER_BITMAP_FLAG);
    // backdrop: shrink to a tiny cover-fitted copy, then scale it up (looks blurred)
    int tw = 32, th = 20;
    Bitmap tiny = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888);
    Canvas tc = new Canvas(tiny);
    float k = Math.max(tw / (float) src.getWidth(), th / (float) src.getHeight());
    float dw = src.getWidth() * k, dh = src.getHeight() * k;
    tc.drawBitmap(src, null, new Rect(Math.round((tw - dw) / 2), Math.round((th - dh) / 2), Math.round((tw + dw) / 2), Math.round((th + dh) / 2)), filt);
    c.drawBitmap(tiny, null, new Rect(0, 0, vw, vh), filt);
    c.drawColor(0x80000000);
    // the photo, fully visible (contain)
    float f = Math.min(vw / (float) src.getWidth(), vh / (float) src.getHeight());
    int pw = Math.round(src.getWidth() * f), ph = Math.round(src.getHeight() * f);
    c.drawBitmap(src, null, new Rect((vw - pw) / 2, (vh - ph) / 2, (vw + pw) / 2, (vh + ph) / 2), filt);
    return new Bitmap[] { out, tiny };
  }

  // =================== zoom ===================

  private float fit(Bitmap b) { return Math.min(getWidth() / (float) b.getWidth(), getHeight() / (float) b.getHeight()); }

  private void clampPan() {
    Bitmap b = zoomBmp; if (b == null) return;
    float s = fit(b) * zoom;
    float mx = Math.max(0, (b.getWidth() * s - getWidth()) / 2f), my = Math.max(0, (b.getHeight() * s - getHeight()) / 2f);
    panX = Math.max(-mx, Math.min(mx, panX)); panY = Math.max(-my, Math.min(my, panY));
  }

  /** Switches to the zoom layer for the current photo (photos only). */
  private boolean beginZoom() {
    if (current == null || current.video || animating || sc.src == null || sc.src.isRecycled() || volPop.getVisibility() == VISIBLE) return false;
    zoomOn = true; zoom = 1f; panX = panY = 0; zoomBmp = sc.src; zoomId = current.id; hiRequested = false;
    zoomLayer.setVisibility(VISIBLE); zoomLayer.invalidate();
    ui.removeCallbacks(autoStep);                                     // the slideshow waits while you look closely
    bumpIdle();
    return true;
  }

  private void zoomTo(float z, float fx, float fy) {
    if (!zoomOn && !beginZoom()) return;
    zoom = z;
    panX = (fx - getWidth() / 2f) * (1 - z); panY = (fy - getHeight() / 2f) * (1 - z);
    clampPan(); zoomLayer.invalidate();
    bumpIdle(); requestHires();
  }

  /** Back to the fitted picture; with resume, the slideshow carries on. */
  private void resetZoom(boolean resume) {
    ui.removeCallbacks(zoomIdle); ui.removeCallbacks(tapHud);
    if (zoomOn) {
      zoomOn = false; scaling = false; panning = false;
      zoom = 1f; panX = panY = 0; zoomBmp = null; zoomId = ""; hiRequested = false;
      Bitmap hi = hiBmp; hiBmp = null;
      zoomLayer.setVisibility(GONE);
      if (hi != null) hi.recycle();
    }
    if (resume) schedule();
  }

  /** Every touch while zoomed starts the minute again. */
  private void bumpIdle() {
    ui.removeCallbacks(zoomIdle);
    if (zoomOn) ui.postDelayed(zoomIdle, ZOOM_IDLE_MS);
  }

  @Override public boolean dispatchTouchEvent(MotionEvent ev) {
    if (zoomOn) bumpIdle();
    return super.dispatchTouchEvent(ev);
  }

  /** The sharp version: fetched when zooming in, shown instead of the medium one as soon as it is decoded. */
  private void requestHires() {
    if (hiRequested || current == null) return;
    hiRequested = true;
    final String id = current.id;
    bridge.pool().execute(new Runnable() { public void run() {
      Bitmap hi = null;
      try {
        Http.Resp r = bridge.immich.fullsize(id);
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(r.body, 0, r.body.length, o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > 3200) sample *= 2;       // 3200 px at 2 bytes per pixel: about 14 MB
        o = new BitmapFactory.Options(); o.inSampleSize = sample; o.inPreferredConfig = Bitmap.Config.RGB_565;
        hi = BitmapFactory.decodeByteArray(r.body, 0, r.body.length, o);
      } catch (Throwable t) { hi = null; }          // no luck (or too big): the medium picture stays
      final Bitmap fin = hi;
      ui.post(new Runnable() { public void run() {
        if (fin == null) return;
        if (!zoomOn || !id.equals(zoomId)) { fin.recycle(); return; }
        Bitmap old = hiBmp; hiBmp = fin; zoomBmp = fin;
        zoomLayer.invalidate();
        if (old != null && old != fin) old.recycle();
      } });
    } });
  }

  /** A tap: show or hide the buttons; a quick second tap on a photo zooms in or back out. */
  private void onTap(float x, float y) {
    boolean canZoom = zoomOn || (current != null && !current.video && sc.src != null);
    if (!canZoom) { hud(bar.getVisibility() != VISIBLE); return; }
    long now = SystemClock.uptimeMillis();
    if (now - lastTapAt < 320 && Math.hypot(x - lastTapX, y - lastTapY) < Ui.dp(50)) {
      lastTapAt = 0; ui.removeCallbacks(tapHud);
      if (zoomOn) resetZoom(true); else zoomTo(2.5f, x, y);
      return;
    }
    lastTapAt = now; lastTapX = x; lastTapY = y;
    ui.removeCallbacks(tapHud); ui.postDelayed(tapHud, 320);          // wait to see whether a second tap follows
  }

  private void toast(String t) {
    toast.setText(t); toast.setVisibility(VISIBLE);
    ui.removeCallbacks(toastHide); ui.postDelayed(toastHide, 3500);
  }

  // ---- video
  private void stopVideo() {
    vp = null;
    try { video.stopPlayback(); } catch (Exception ignored) { }
    video.setOnCompletionListener(null); video.setOnErrorListener(null); video.setOnPreparedListener(null); video.setOnInfoListener(null);
    ui.removeCallbacks(showVideo); ui.removeCallbacks(watchdog); watchItem = null;
    video.setAlpha(0f);
    video.setVisibility(INVISIBLE);
  }

  /**
   * The video surface only exists while the view is visible, so it is kept visible but fully transparent while the
   * clip loads (the poster shows through) and made opaque when the first frame is there.
   */
  private final Runnable showVideo = new Runnable() { public void run() { video.setAlpha(1f); } };

  private void startVideo(final Item item) {
    stopVideo();
    if (!running || frozen()) return;                        // paused, or night: the poster stays and nothing plays
    String base = s("videoBase");
    if (base.isEmpty()) return;                              // no video server: keep the poster
    video.setAlpha(0f); video.setVisibility(VISIBLE);
    video.setOnPreparedListener(new MediaPlayer.OnPreparedListener() { public void onPrepared(MediaPlayer mp) {
      vp = mp; applyVolumeToClip();
      ui.removeCallbacks(showVideo); ui.postDelayed(showVideo, 1500);    // in case this player never reports the first frame
      int vw = mp.getVideoWidth(), vh = mp.getVideoHeight();
      if (current == item && (vw > 1920 || vh > 1920 || vw * vh > 2100000)) { skipHeavy(item); }
    } });
    video.setOnInfoListener(new MediaPlayer.OnInfoListener() { public boolean onInfo(MediaPlayer mp, int what, int extra) {
      if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && current == item) { ui.removeCallbacks(showVideo); showVideo.run(); }   // the poster stays until frames arrive
      return false;
    } });
    video.setOnCompletionListener(new MediaPlayer.OnCompletionListener() { public void onCompletion(MediaPlayer mp) {
      if (current != item) return;
      if (bar.getVisibility() == VISIBLE) { video.seekTo(0); video.start(); } else step(1, null);
    } });
    video.setOnErrorListener(new MediaPlayer.OnErrorListener() { public boolean onError(MediaPlayer mp, int what, int extra) {
      ui.removeCallbacks(showVideo); video.setAlpha(0f); video.setVisibility(INVISIBLE);
      if (current == item) {
        if (extra == -1010 || extra == -1007) skipHeavy(item);    // a format this frame cannot decode
        else { ui.removeCallbacks(autoStep); ui.postDelayed(autoStep, slideMs()); }
      }
      return true;
    } });
    video.setVideoURI(Uri.parse(base + item.id));
    video.start();
    watchStart(item, 0);
  }

  /**
   * Self-healing for a clip that sits there as a still picture. A tap cures it because showing the controls forces
   * a relayout and redraw of the window, which wakes the video surface up. So: if the clip is not playing a moment
   * after start, do the same nudge ourselves; if that does not help, restart the player once; then give up and move on.
   */
  private void watchStart(final Item item, final int attempt) {
    ui.removeCallbacks(watchdog);
    watchItem = item; watchAttempt = attempt;
    ui.postDelayed(watchdog, attempt == 0 ? 2500 : 4000);
  }

  private Item watchItem; private int watchAttempt;
  private final Runnable watchdog = new Runnable() { public void run() {
    Item item = watchItem;
    if (item == null || current != item || !running || frozen()) return;
    boolean playing = false, prepared = vp != null;
    try { playing = video.isPlaying() && video.getCurrentPosition() > 0; } catch (IllegalStateException ignored) { }
    if (playing) { video.setAlpha(1f); return; }          // fine (reveal it in case the first-frame signal was missed)
    String base = s("videoBase");
    if (watchAttempt == 0) {                               // 1st: nudge the surface the way a tap does
      video.setAlpha(1f);
      video.requestLayout(); video.invalidate(); invalidate();
      if (prepared) { try { video.start(); } catch (IllegalStateException ignored) { } }
      watchStart(item, 1);
    } else if (watchAttempt == 1 && !base.isEmpty()) {     // 2nd: restart the player once
      video.stopPlayback();
      video.setAlpha(0f); video.setVisibility(VISIBLE);
      video.setVideoURI(Uri.parse(base + item.id));
      video.start();
      video.requestLayout();
      watchStart(item, 2);
    } else {                                               // still nothing: do not leave a frozen picture on screen
      ui.removeCallbacks(autoStep); ui.postDelayed(autoStep, 1000);
    }
  } };

  private void skipHeavy(Item item) {                       // too big or too slow for this frame: remember it and move on
    if (item == null || skipped.containsKey(item.id)) return;
    skipped.put(item.id, true);
    try { bridge.call("markHeavy", new JSONObject().put("id", item.id), null); } catch (JSONException ignored) { }
    step(1, item.id);
  }

  private void paintSpk() {
    spkIcon.setOn(b("optSound"));
    Ui.gone(spkBtn, !(current != null && current.video));
    if (spkBtn.getVisibility() != VISIBLE) volPop.setVisibility(GONE);
  }

  private void applyVolumeToClip() {
    if (vp == null) return;
    float v = b("optSound") ? 1f : 0f;
    try { vp.setVolume(v, v); } catch (IllegalStateException ignored) { }
  }

  private void toggleSound() { setSound(!b("optSound"), true); }

  private void setSound(final boolean want, final boolean say) {
    try {
      bridge.call("setOption", new JSONObject().put("name", "sound").put("value", want), new Bridge.Cb() { public void done(JSONObject r) {
        if (!r.optBoolean("ok")) { toast(r.optString("error")); return; }
        try { status.put("optSound", want); } catch (JSONException ignored) { }
        paintSpk(); applyVolumeToClip();
        if (say) toast(want ? "Sound on" : "Sound off");
      } });
    } catch (JSONException ignored) { }
  }

  private void showVolume() {
    int p = status.optInt("volume", 50);
    volBar.setProgress(p); volLabel.setText(p + "%");
    volPop.setVisibility(VISIBLE);
    ui.removeCallbacks(volHide); ui.postDelayed(volHide, 3500);
  }

  /** Moves the system music volume; raising it above zero also switches the sound on. */
  private void setVolume(int p, boolean finalValue) {
    try { status.put("volume", p); } catch (JSONException ignored) { }
    try { bridge.call("setVolume", new JSONObject().put("value", p), null); } catch (JSONException ignored) { }
    if (p > 0 && !b("optSound")) setSound(true, false);
    ui.removeCallbacks(volHide); if (!finalValue) ui.postDelayed(volHide, 3500);
  }

  // ---- info and favorites
  private void prefetchInfo() {
    if (current == null) return;
    final String id = current.id;
    if (infoCache.containsKey(id)) return;
    try {
      bridge.call("info", new JSONObject().put("id", id), new Bridge.Cb() { public void done(JSONObject r) {
        if (!r.optBoolean("ok")) return;
        if (infoCache.size() > 30) infoCache.remove(infoCache.keySet().iterator().next());
        infoCache.put(id, r);
        if (current != null && current.id.equals(id)) { favState = r.optBoolean("favorite"); showFav(); if (bar.getVisibility() == VISIBLE) showInfo(r); }
      } });
    } catch (JSONException ignored) { }
  }

  private void showFav() { heartIcon.setOn(favState); }

  private String infoText(JSONObject r) {
    StringBuilder h = new StringBuilder();
    String fn = r.optString("fileName", "");
    if (!fn.isEmpty()) h.append(fn).append('\n');
    JSONArray al = r.optJSONArray("albums");
    if (al != null && al.length() > 0) h.append("Albums: ").append(join(al)).append('\n');
    JSONArray pe = r.optJSONArray("people");
    if (pe != null && pe.length() > 0) h.append("People: ").append(join(pe)).append('\n');
    String ta = r.optString("takenAt", "");
    if (ta.length() >= 10) {
      long d = dayNum(ta);
      SimpleDateFormat f = new SimpleDateFormat("d. MMMM yyyy", Locale.getDefault()); f.setTimeZone(TimeZone.getTimeZone("UTC"));
      h.append(f.format(new Date(d * 86400000L + 43200000L))).append(r.optBoolean("video") ? " · video" : "").append('\n');
    }
    return h.toString().trim();
  }

  private static String join(JSONArray a) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < a.length(); i++) { if (i > 0) sb.append(", "); sb.append(a.optString(i)); }
    return sb.toString();
  }

  private void showInfo(JSONObject r) {
    favState = r.optBoolean("favorite"); showFav();
    String t = infoText(r);
    info.setText(t);
    Ui.gone(info, !(bar.getVisibility() == VISIBLE && !t.isEmpty()));
  }

  private void refreshFav() {
    if (current == null) return;
    JSONObject c = infoCache.get(current.id);
    if (c != null) showInfo(c); else prefetchInfo();
  }

  private static final int DEL_RED = 0xFFFF6B6B;

  private void disarm() {
    delArmed = false; ui.removeCallbacks(delDisarm);
    bDel.setText("Delete"); bDel.setTextColor(DEL_RED); delIcon.setColor(DEL_RED);
    delBox.setBackground(Ui.pressable(0x00000000, 28, 0));
  }

  private void onFav() {
    if (current == null) return; keepHud();
    final boolean want = !favState; final String id = current.id;
    try {
      bridge.call("favorite", new JSONObject().put("id", id).put("value", want), new Bridge.Cb() { public void done(JSONObject r) {
        if (!r.optBoolean("ok")) { toast(r.optString("error")); return; }
        favState = want;
        JSONObject c = infoCache.get(id); if (c != null) try { c.put("favorite", want); } catch (JSONException ignored) { }
        showFav(); toast(want ? "Marked as favorite" : "Removed from favorites");
      } });
    } catch (JSONException ignored) { }
  }

  private void onDelete() {
    if (current == null) return; keepHud();
    if (!delArmed) {
      delArmed = true; bDel.setText("Tap again to delete"); bDel.setTextColor(Color.WHITE); delIcon.setColor(Color.WHITE);
      delBox.setBackground(Ui.pressable(0xFFC0392B, 28, 0));
      ui.removeCallbacks(delDisarm); ui.postDelayed(delDisarm, 4000); return;
    }
    final String id = current.id; disarm();
    try {
      bridge.call("trash", new JSONObject().put("id", id), new Bridge.Cb() { public void done(JSONObject r) {
        if (!r.optBoolean("ok")) { toast(r.optString("error")); return; }
        toast("Moved to the Immich trash"); step(1, id);
      } });
    } catch (JSONException ignored) { }
  }

  // ---- queue
  private void startCurrent() {
    JSONObject known = current == null ? null : infoCache.get(current.id);
    favState = known != null && known.optBoolean("favorite"); showFav();
    Ui.gone(heartBtn, current == null);
    prefetchInfo(); paintSpk();
    if (current != null && current.video) startVideo(current); else stopVideo();
  }

  private void resetViewer() {                              // the photo source changed: forget what was queued up
    stopVideo();
    resetZoom(false);
    hist.clear(); pos = -1; current = null; ui.removeCallbacks(autoStep);
    fillSlot(sp, null); fillSlot(sc, null); fillSlot(sn, null);
  }

  /** Called by the settings screens after the photo source changed. */
  void sourcesChanged() { resetViewer(); }

  private Item at(int i) { return i >= 0 && i < hist.size() ? hist.get(i) : null; }
  private void fillAll() { fillSlot(sp, at(pos - 1)); fillSlot(sc, at(pos)); fillSlot(sn, at(pos + 1)); }

  private interface Ok { void run(boolean ok); }

  private void fetchNext(final Ok cb) {
    if (fetching) { ui.postDelayed(new Runnable() { public void run() { fetchNext(cb); } }, 250); return; }
    fetching = true;
    try {
      bridge.call("nextPhoto", new JSONObject().put("landscape", isLandscape()), new Bridge.Cb() { public void done(JSONObject r) {
        fetching = false;
        if (!r.optBoolean("ok")) { noPhoto.setText("Photos: " + r.optString("error")); Ui.gone(noPhoto, hist.size() != 0); cb.run(false); return; }
        if (r.isNull("id")) {
          noPhoto.setText(status.optInt("mediaMode", 0) == 2 ? "No videos found. Choose different sources, or set Show to Photos or Both in settings."
              : b("onlyFav") ? "No favorites found. Mark photos with the heart, or turn off Only favorites in settings."
              : b("matchOrientation") ? "No photos with the right shape for this screen. Turn off Match screen orientation in settings." : "No photos found.");
          Ui.gone(noPhoto, hist.size() != 0); cb.run(false); return;
        }
        Ui.gone(noPhoto, true);
        hist.add(new Item(r.optString("id"), r.optBoolean("video")));
        if (hist.size() > MAXH && pos > 0) { hist.remove(0); pos--; }
        cb.run(true);
      } });
    } catch (JSONException e) { fetching = false; cb.run(false); }
  }

  /** Keeps the next few pictures known and downloaded, so swiping through them never waits for the network. */
  private void topUp() {
    int want = Math.max(1, Math.min(20, status.optInt("prefetch", 10)));
    final int ahead = hist.size() - 1 - pos;
    if (current == null || ahead >= want || fetching) {
      if (current != null && ahead < want) ui.postDelayed(new Runnable() { public void run() { topUp(); } }, 300);
      return;
    }
    fetchNext(new Ok() { public void run(boolean ok) {
      if (!ok) return;
      final String id = hist.get(hist.size() - 1).id;
      if (!hist.get(hist.size() - 1).video) bridge.pool().execute(new Runnable() { public void run() { bridge.immich.warm(id); } });
      topUp();
    } });
  }

  private void ensureNext(final Ok cb) {                    // make sure the picture after this one is known (and loading)
    if (at(pos + 1) != null) { fillSlot(sn, at(pos + 1)); topUp(); if (cb != null) cb.run(true); return; }
    fetchNext(new Ok() { public void run(boolean ok) { if (ok) { fillSlot(sn, at(pos + 1)); topUp(); } if (cb != null) cb.run(ok); } });
  }

  private void schedule() {
    ui.removeCallbacks(autoStep);
    if (!running || zoomOn || frozen()) return;
    // a video plays to its end whatever the photo time is; this timer is only the safety net for broken ones
    ui.postDelayed(autoStep, current != null && current.video ? VIDEO_CAP_MS : slideMs());
  }

  private void initViewer() {
    if (current != null && b("matchOrientation") && viewerLandscape != null && viewerLandscape != isLandscape()) resetViewer();
    if (current != null) { rest(); fillAll(); schedule(); startCurrent(); return; }
    fetchNext(new Ok() { public void run(boolean ok) {
      if (!ok) { schedule(); return; }
      pos = 0; current = hist.get(0); viewerLandscape = isLandscape(); rest(); fillAll(); ensureNext(null); schedule(); startCurrent();
    } });
  }

  /** The neighbour has arrived: re-label the slots. */
  private void finish(int dir, String dropId) {
    resetZoom(false);
    Slot p = sp, c = sc, n = sn;
    if (dir > 0) { sp = c; sc = n; sn = p; } else { sn = c; sc = p; sp = n; }
    pos += dir;
    if (dropId != null) {                                   // a deleted photo leaves the history
      for (int i = hist.size() - 1; i >= 0; i--) if (hist.get(i).id.equals(dropId)) { hist.remove(i); if (i < pos) pos--; }
    }
    current = at(pos);
    shift = 0; pager.invalidate(); fillAll();
    animating = false;
    if (bar.getVisibility() == VISIBLE) refreshFav();
    ensureNext(null); schedule(); startCurrent();
  }

  private void animateShift(float to, final Runnable end) {
    if (anim != null) anim.cancel();
    anim = android.animation.ValueAnimator.ofFloat(shift, to);
    anim.setDuration(ANIM_MS);
    anim.setInterpolator(new android.view.animation.DecelerateInterpolator());
    anim.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
      public void onAnimationUpdate(android.animation.ValueAnimator a) { shift = (Float) a.getAnimatedValue(); pager.invalidate(); }
    });
    anim.addListener(new android.animation.AnimatorListenerAdapter() {
      private boolean cancelled;
      @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
      @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled) end.run(); }
    });
    anim.start();
  }

  private void commit(final int dir, final String dropId) {
    animating = true; ui.removeCallbacks(autoStep); stopVideo();
    animateShift(-dir * (float) W(), new Runnable() { public void run() { finish(dir, dropId); } });
  }

  private void springBack() {
    animating = true;
    animateShift(0, new Runnable() { public void run() { animating = false; rest(); schedule(); startCurrent(); } });
  }

  private void step(final int dir, final String dropId) {
    if (animating) return;
    if (zoomOn) resetZoom(false);                            // Back or Next while zoomed: fit first, then move
    if (dir < 0) {
      if (pos > 0) commit(-1, dropId); else { toast("This is the first photo of this session"); schedule(); }
      return;
    }
    if (at(pos + 1) != null) { commit(1, dropId); return; }
    ensureNext(new Ok() { public void run(boolean ok) { if (ok) commit(1, dropId); else schedule(); } });
  }

  // =================== controls and touch ===================

  private void hud(boolean on) {
    Ui.gone(hud, !on); Ui.gone(bar, !on);
    layout();
    if (!on) info.setVisibility(GONE);
    ui.removeCallbacks(hudHide); disarm();
    if (on) { ui.postDelayed(hudHide, HUD_MS); refreshFav(); }
  }

  private void keepHud() { ui.removeCallbacks(hudHide); ui.postDelayed(hudHide, HUD_MS); }

  private void openSettings() {
    pause();
    host.openSettings();
  }

  private float resist(float dx) {                           // pulling towards a photo that does not exist: rubber band
    if (dx < 0 && at(pos + 1) == null) return dx * 0.25f;
    if (dx > 0 && at(pos - 1) == null) return dx * 0.25f;
    return dx;
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    int a = e.getActionMasked();
    if (a == MotionEvent.ACTION_DOWN && volPop.getVisibility() == VISIBLE) { volPop.setVisibility(GONE); return true; }
    scaler.onTouchEvent(e);                                          // pinch (photos only: it declines otherwise)
    if (scaling || e.getPointerCount() > 1) {
      if (dragging) { dragging = false; springBack(); }              // a second finger cancels a swipe and any tap
      tracking = false; panning = false; tapOk = false;
      if (a == MotionEvent.ACTION_POINTER_UP && e.getPointerCount() == 2 && zoomOn) {      // one finger stays: carry on as a pan
        int keep = e.getActionIndex() == 0 ? 1 : 0;
        plx = e.getX(keep); ply = e.getY(keep); panning = true;
      }
      return true;
    }
    return zoomOn ? panTouch(e) : swipeTouch(e);
  }

  /** While zoomed, one finger drags the picture around. */
  private boolean panTouch(MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        panning = true; tapOk = true; plx = tx = e.getX(); ply = ty = e.getY(); tAt = System.currentTimeMillis();
        return true;
      case MotionEvent.ACTION_MOVE:
        if (!panning) return true;
        panX += e.getX() - plx; panY += e.getY() - ply; plx = e.getX(); ply = e.getY();
        if (Math.hypot(plx - tx, ply - ty) > Ui.dp(20)) tapOk = false;
        clampPan(); zoomLayer.invalidate();
        return true;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL: {
        boolean was = panning; panning = false;
        if (e.getActionMasked() == MotionEvent.ACTION_UP && was && tapOk && System.currentTimeMillis() - tAt < 600) onTap(e.getX(), e.getY());
        return true;
      }
    }
    return true;
  }

  /** Not zoomed: swipe to the neighbours, tap for the buttons. */
  private boolean swipeTouch(MotionEvent e) {
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        if (animating) { tracking = false; return true; }
        tracking = true; dragging = false; tx = lx = e.getX(); ty = ly = e.getY(); tAt = System.currentTimeMillis();
        return true;
      case MotionEvent.ACTION_MOVE: {
        if (!tracking) return true;
        lx = e.getX(); ly = e.getY();
        float dx = lx - tx, dy = ly - ty;
        if (!dragging && Math.abs(dx) > Ui.dp(10) && Math.abs(dx) > 1.2f * Math.abs(dy)) {
          dragging = true; ui.removeCallbacks(autoStep); stopVideo(); ensureNext(null);
        }
        if (dragging) {
          shift = resist(dx); pager.invalidate();
        }
        return true;
      }
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL: {
        if (!tracking) return true;
        tracking = false;
        float x = e.getX(), y = e.getY();
        float dx = x - tx, dy = y - ty; long ms = System.currentTimeMillis() - tAt;
        float ax = Math.abs(dx), ay = Math.abs(dy);
        if (dragging) {
          dragging = false;
          int dir = dx < 0 ? 1 : -1, w = W();
          boolean far = ax > w * 0.18f || (ax >= Ui.dp(30) && ms < 300);      // pulled far enough, or a quick flick
          if (far && at(pos + dir) != null) commit(dir, null); else springBack();
          return true;
        }
        if (e.getActionMasked() == MotionEvent.ACTION_UP && ax < Ui.dp(20) && ay < Ui.dp(20) && ms < 600) onTap(x, y);
        return true;
      }
    }
    return true;
  }
}
