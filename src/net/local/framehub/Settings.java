package net.local.framehub;

import android.app.Activity;
import android.app.TimePickerDialog;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.TimePicker;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Settings: a sidebar with the areas (Photos, Calendar, Display, Night, Orientation, Storage, System) and the chosen
 * area's settings on the right, in grouped cards. Switches and sliders save the moment they change; the photo
 * selection has an Apply button (and applies by itself when you leave the page).
 */
final class Settings extends FrameLayout {
  interface Closer { void close(JSONObject status); }

  private static final String[][] PAGES = {
      { "photos", "Photos" }, { "calendar", "Calendar" }, { "display", "Display" }, { "night", "Night" },
      { "orientation", "Orientation" }, { "storage", "Storage" }, { "system", "System" } };

  private static final int[] LOOK_STEPS = { 1, 2, 3, 5, 7, 14 };
  private static final int[] SLIDE_STEPS = { 5, 10, 15, 20, 30, 45, 60, 120, 300, 600, 900, 1800 };

  private final Activity act;
  private final Bridge bridge;
  private final Closer closer;
  private final Dashboard dash;
  private final Handler ui = new Handler(Looper.getMainLooper());

  private JSONObject status = new JSONObject();
  private int token;                       // changes with every page: late answers for an old page are ignored
  private String page = "photos";
  private boolean accountOpen;             // Photos: the connect form is showing although already connected
  private Runnable pending;                // work to do when the page is left (Photos: apply the selection)

  private LinearLayout sidebar, body;
  private TextView title, msg;
  private ProgressBar spin;
  private final List<TextView> navItems = new ArrayList<TextView>();
  private final Runnable clearMsg = new Runnable() { public void run() { say("", ""); } };

  Settings(Activity act, Bridge bridge, Dashboard dash, Closer closer) {
    super(act);
    this.act = act; this.bridge = bridge; this.dash = dash; this.closer = closer;
    setBackgroundColor(Ui.BG);
    setClickable(true);
    build();
  }

  void show(JSONObject st, String view) {
    if (st != null) status = st;
    open(view);
  }

  // =================== frame: sidebar and content ===================

  private void build() {
    LinearLayout root = new LinearLayout(act);
    root.setOrientation(LinearLayout.HORIZONTAL);
    addView(root, new LayoutParams(Ui.MATCH, Ui.MATCH));

    boolean wide = act.getResources().getDisplayMetrics().widthPixels >= Ui.dp(1000);
    sidebar = new LinearLayout(act);
    sidebar.setOrientation(LinearLayout.VERTICAL);
    sidebar.setBackgroundColor(0xFF15171C);
    sidebar.setPadding(0, Ui.dp(18), 0, Ui.dp(12));
    root.addView(sidebar, new LinearLayout.LayoutParams(Ui.dp(wide ? 250 : 190), Ui.MATCH));

    TextView brand = Ui.bold(act, "Frame Hub", 20, Ui.TEXT);
    brand.setPadding(Ui.dp(24), Ui.dp(4), Ui.dp(24), Ui.dp(2));
    sidebar.addView(brand);
    TextView sub = Ui.text(act, "Settings", 14, Ui.DIM);
    sub.setPadding(Ui.dp(24), 0, Ui.dp(24), Ui.dp(18));
    sidebar.addView(sub);
    for (final String[] p : PAGES) {
      TextView t = Ui.text(act, p[1], 18, Ui.DIM);
      t.setGravity(Gravity.CENTER_VERTICAL);
      t.setPadding(Ui.dp(24), 0, Ui.dp(12), 0);
      t.setClickable(true);
      t.setTag(p[0]);
      t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { open(p[0]); } });
      sidebar.addView(t, new LinearLayout.LayoutParams(Ui.MATCH, Ui.dp(54)));
      navItems.add(t);
    }

    LinearLayout right = new LinearLayout(act);
    right.setOrientation(LinearLayout.VERTICAL);
    root.addView(right, new LinearLayout.LayoutParams(0, Ui.MATCH, 1f));

    LinearLayout top = new LinearLayout(act);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setPadding(Ui.dp(32), Ui.dp(14), Ui.dp(24), Ui.dp(10));
    title = Ui.text(act, "", 28, Ui.TEXT);
    top.addView(title, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
    LinearLayout statusBox = new LinearLayout(act);
    statusBox.setGravity(Gravity.CENTER_VERTICAL | Gravity.RIGHT);
    spin = new ProgressBar(act); spin.setIndeterminate(true); spin.setVisibility(GONE);
    statusBox.addView(spin, Ui.lpMargin(Ui.dp(22), Ui.dp(22), 0, 0, 10, 0));
    msg = Ui.text(act, "", 15, Ui.DIM);
    msg.setSingleLine(true); msg.setEllipsize(android.text.TextUtils.TruncateAt.END);
    statusBox.addView(msg, new LinearLayout.LayoutParams(Ui.WRAP, Ui.WRAP));
    LinearLayout.LayoutParams sp = Ui.lpMargin(0, Ui.WRAP, 20, 0, 16, 0);
    sp.weight = 1f;
    top.addView(statusBox, sp);
    Button done = Ui.button(act, "Done", true);
    done.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { close(); } });
    top.addView(done);
    right.addView(top);

    ScrollView sv = new ScrollView(act);
    body = new LinearLayout(act);
    body.setOrientation(LinearLayout.VERTICAL);
    body.setPadding(Ui.dp(32), Ui.dp(4), Ui.dp(32), Ui.dp(28));
    sv.addView(body, new ViewGroup.LayoutParams(Ui.MATCH, Ui.WRAP));
    right.addView(sv, new LinearLayout.LayoutParams(Ui.MATCH, 0, 1f));
  }

  private void close() {
    flush();
    token++;
    closer.close(status);
  }

  /** Runs what is waiting for the page to be left (Photos: apply the selection). */
  private void flush() {
    Runnable p = pending; pending = null;
    if (p != null) p.run();
  }

  void open(String view) {
    flush();
    if (view.equals("menu") || view.equals("immich") || view.equals("album")) view = "photos";
    else if (view.equals("ms") || view.equals("cals")) view = "calendar";
    else if (view.equals("cache")) view = "storage";
    else if (view.equals("orient")) view = "orientation";
    else if (view.equals("power")) view = "system";
    boolean known = false;
    for (String[] p : PAGES) if (p[0].equals(view)) { known = true; title.setText(p[1]); }
    if (!known) { view = "photos"; title.setText("Photos"); }
    token++;
    page = view;
    for (TextView t : navItems) {
      boolean sel = t.getTag().equals(view);
      t.setTextColor(sel ? Ui.TEXT : Ui.DIM);
      t.setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
      t.setBackground(sel ? Ui.rect(0xFF22262F, 0, 0) : null);
    }
    body.removeAllViews();
    say("", "");
    if (view.equals("photos")) pagePhotos();
    else if (view.equals("calendar")) pageCalendar();
    else if (view.equals("display")) pageDisplay();
    else if (view.equals("night")) pageNight();
    else if (view.equals("orientation")) pageOrientation();
    else if (view.equals("storage")) pageStorage();
    else pageSystem();
  }

  // =================== helpers ===================

  private String s(String k) { return status.optString(k, ""); }
  private boolean b(String k) { return status.optBoolean(k, false); }
  private int i(String k, int def) { return status.optInt(k, def); }
  private void put(String k, Object v) { try { status.put(k, v); } catch (JSONException ignored) { } }
  private static JSONObject o(Object... kv) {
    JSONObject j = new JSONObject();
    try { for (int n = 0; n + 1 < kv.length; n += 2) j.put((String) kv[n], kv[n + 1]); } catch (JSONException ignored) { }
    return j;
  }

  private static int nearest(int[] steps, int v) {
    int best = 0;
    for (int n = 0; n < steps.length; n++) if (Math.abs(steps[n] - v) < Math.abs(steps[best] - v)) best = n;
    return best;
  }

  private static String dayText(int d) { return d == 1 ? "today only" : d + " days"; }
  private static String secText(int sec) { return sec < 60 ? sec + " s" : (sec / 60) + " min"; }
  private static String gb(int mb) { return mb >= 1024 ? (Math.round(mb / 102.4) / 10.0) + " GB" : mb + " MB"; }

  /** A backend answer is only used if the page that asked for it is still showing. */
  private abstract class Call implements Bridge.Cb {
    final int mine = token;
    public final void done(JSONObject r) { if (mine == token) got(r); }
    abstract void got(JSONObject r);
  }

  private void call(String name, JSONObject args, Call cb) { bridge.call(name, args, cb); }
  private void call(String name, JSONObject args) { bridge.call(name, args, null); }

  /** Status line in the header: errors and spinners stay, other messages fade after a few seconds. */
  private void say(String text, String cls) {
    ui.removeCallbacks(clearMsg);
    msg.setText(text == null ? "" : text);
    msg.setTextColor("err".equals(cls) ? Ui.ERR : "ok".equals(cls) ? Ui.OK : Ui.DIM);
    spin.setVisibility("spin".equals(cls) ? VISIBLE : GONE);
    if (!"err".equals(cls) && !"spin".equals(cls) && text != null && !text.isEmpty()) ui.postDelayed(clearMsg, 4000);
  }

  private void setEnabledAll(View v, boolean on) {
    if (v instanceof Button) v.setEnabled(on);
    if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int n = 0; n < g.getChildCount(); n++) setEnabledAll(g.getChildAt(n), on); }
  }

  private void busy(boolean on, String text) {
    setEnabledAll(body, !on);
    if (on) say(text == null ? "Working..." : text, "spin");
    else if (spin.getVisibility() == VISIBLE) say("", "");
  }

  private void busy(boolean on) { busy(on, null); }

  // ---- building blocks (all add to `body` unless given a card)

  private TextView heading(String t) {
    TextView v = Ui.bold(act, t.toUpperCase(java.util.Locale.getDefault()), 13, Ui.DIM);
    v.setLetterSpacing(0.1f);
    body.addView(v, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 4, 22, 0, 8));
    return v;
  }

  private TextView note(String t) {
    TextView v = Ui.text(act, t, 15, Ui.DIM);
    v.setLineSpacing(0, 1.15f);
    body.addView(v, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 4, 6, 4, 14));
    return v;
  }

  /** A rounded card that holds rows. */
  private LinearLayout card() {
    LinearLayout g = new LinearLayout(act);
    g.setOrientation(LinearLayout.VERTICAL);
    g.setBackground(Ui.rect(Ui.CARD, 14, 0));
    body.addView(g, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
    return g;
  }

  private void divider(LinearLayout g) {
    if (g.getChildCount() == 0) return;
    View line = new View(act); line.setBackgroundColor(0xFF2B2F38);
    g.addView(line, Ui.lpMargin(Ui.MATCH, Math.max(1, Ui.dp(1)), 18, 0, 0, 0));
  }

  /** A row: title (and optional description) on the left, room for a control on the right. */
  private final class RowView extends LinearLayout {
    final TextView titleV, descV;
    RowView(LinearLayout g, String t, String d) {
      super(act);
      divider(g);
      setGravity(Gravity.CENTER_VERTICAL);
      setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(14));
      LinearLayout left = new LinearLayout(act);
      left.setOrientation(VERTICAL);
      titleV = Ui.text(act, t, 17, Ui.TEXT);
      left.addView(titleV);
      descV = Ui.text(act, d == null ? "" : d, 14, Ui.DIM);
      descV.setLineSpacing(0, 1.1f);
      if (d == null || d.isEmpty()) descV.setVisibility(GONE);
      left.addView(descV);
      addView(left, new LinearLayout.LayoutParams(0, Ui.WRAP, 1f));
      g.addView(this, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
    }
    void lead(View v, int sizeDp) { addView(v, 0, Ui.lpMargin(Ui.dp(sizeDp), Ui.dp(sizeDp), 0, 0, 14, 0)); }
    void right(View v) { addView(v, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 16, 0, 0, 0)); }
    void hideTitle() { titleV.setVisibility(GONE); }
    void tap(final Runnable r) { setClickable(true); setBackground(Ui.pressable(0x00000000, 0, 0)); setOnClickListener(new View.OnClickListener() { public void onClick(View v) { r.run(); } }); }
  }

  private interface BoolListener { void on(boolean v); }

  private RowView switchRow(LinearLayout g, String t, String d, boolean on, final BoolListener l) {
    RowView r = new RowView(g, t, d);
    final Ui.Toggle tg = new Ui.Toggle(act, on);
    r.right(tg);
    r.tap(new Runnable() { public void run() { tg.set(!tg.isOn()); l.on(tg.isOn()); } });
    return r;
  }

  private TextView valueRow(LinearLayout g, String t, String d, String value, Runnable tap) {
    RowView r = new RowView(g, t, d);
    TextView v = Ui.text(act, value, 17, Ui.ACCENT);
    r.right(v);
    TextView chev = Ui.text(act, "›", 24, Ui.DIM);
    chev.setPadding(Ui.dp(10), 0, 0, 0);
    r.addView(chev);
    r.tap(tap);
    return v;
  }

  private Button buttonRow(LinearLayout g, String t, String d, String label, boolean primary, View.OnClickListener l) {
    RowView r = new RowView(g, t, d);
    Button bt = Ui.button(act, label, primary);
    bt.setOnClickListener(l);
    r.right(bt);
    return bt;
  }

  private void segmentRow(LinearLayout g, String t, String d, String[] opts, int sel, Ui.IntListener l) {
    RowView r = new RowView(g, t, d);
    r.right(Ui.segmented(act, opts, sel, l));
  }

  private abstract class SeekAdapter implements SeekBar.OnSeekBarChangeListener {
    public void onStartTrackingTouch(SeekBar sb) { }
    public void onStopTrackingTouch(SeekBar sb) { stopped(sb.getProgress()); }
    public void onProgressChanged(SeekBar sb, int p, boolean user) { if (user) moved(p); }
    void moved(int p) { }
    void stopped(int p) { }
  }

  private interface Fmt { String f(int p); }

  /** Title with the current value on the right, and a slider under it. */
  private void sliderRow(LinearLayout g, String t, int max, int value, final Fmt fmt, final SeekAdapter cb) {
    divider(g);
    LinearLayout box = new LinearLayout(act);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(8));
    LinearLayout line = new LinearLayout(act);
    line.addView(Ui.text(act, t, 17, Ui.TEXT), new LinearLayout.LayoutParams(0, Ui.WRAP, 1f));
    final TextView val = Ui.text(act, fmt.f(value), 17, Ui.ACCENT);
    line.addView(val);
    box.addView(line);
    SeekBar sb = new SeekBar(act);
    sb.setMax(max); sb.setProgress(value);
    Ui.styleSeek(sb);
    sb.setPadding(Ui.dp(4), 0, Ui.dp(4), 0);
    sb.setOnSeekBarChangeListener(new SeekAdapter() {
      void moved(int p) { val.setText(fmt.f(p)); cb.moved(p); }
      void stopped(int p) { val.setText(fmt.f(p)); cb.stopped(p); }
    });
    box.addView(sb, Ui.lpMargin(Ui.MATCH, Ui.dp(40), 0, 6, 0, 0));
    g.addView(box, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
  }

  private EditText fieldRow(LinearLayout g, String label, String value, int inputType) {
    divider(g);
    LinearLayout box = new LinearLayout(act);
    box.setOrientation(LinearLayout.VERTICAL);
    box.setPadding(Ui.dp(18), Ui.dp(12), Ui.dp(18), Ui.dp(14));
    box.addView(Ui.text(act, label, 14, Ui.DIM), Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 0, 0, 6));
    EditText e = new EditText(act);
    e.setSingleLine(true);
    e.setText(value == null ? "" : value);
    e.setTextSize(19);
    e.setTextColor(Ui.TEXT);
    e.setInputType(inputType);
    e.setBackground(Ui.rect(Ui.FIELD, 8, Ui.LINE));
    e.setPadding(Ui.dp(14), Ui.dp(11), Ui.dp(14), Ui.dp(11));
    box.addView(e, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
    g.addView(box, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
    return e;
  }

  private void emptyNote(LinearLayout g, String text) {
    divider(g);
    TextView t = Ui.text(act, text, 16, Ui.DIM);
    t.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(16));
    g.addView(t);
  }

  /** The tick at the right of a choice row. */
  private TextView tick(boolean on) {
    TextView t = Ui.bold(act, on ? "✓" : "", 22, Ui.ACCENT);
    t.setMinWidth(Ui.dp(24)); t.setGravity(Gravity.CENTER);
    return t;
  }

  // =================== PHOTOS ===================

  private void pagePhotos() {
    final boolean connected = b("immich");
    if (!connected || accountOpen) accountForm(connected);
    else {
      LinearLayout g = card();
      RowView r = new RowView(g, "Immich", s("immichUrl"));
      Button change = Ui.button(act, "Change account", false);
      change.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { accountOpen = true; open("photos"); } });
      r.right(change);
    }
    if (!connected || accountOpen) return;

    final boolean[] opt = { b("matchOrientation"), false, b("onlyFav") };
    final int[] media = { i("mediaMode", b("includeVideos") ? 1 : 0) };           // 0 photos, 1 both, 2 videos
    final List<String> selected = new ArrayList<String>();
    for (String t : s("sources").split(",")) if (!t.isEmpty()) selected.add(t);
    final Button[] apply = new Button[1];
    final Runnable[] doApply = new Runnable[1];
    final Runnable markDirty = new Runnable() { public void run() {
      pending = doApply[0];
      apply[0].setEnabled(true); apply[0].setText("Apply changes");
    } };

    heading("Filters");
    LinearLayout filters = card();
    switchRow(filters, "Match screen orientation", "Only photos whose shape fits the screen", opt[0], new BoolListener() { public void on(boolean v) { opt[0] = v; markDirty.run(); } });
    final int[] modeOf = { 0, 2, 1 };                                               // segment -> mode: Photos, Videos, Both
    segmentRow(filters, "Show", null, new String[] { "Photos", "Videos", "Both" }, media[0] == 0 ? 0 : media[0] == 2 ? 1 : 2, new Ui.IntListener() { public void on(int idx) {
      media[0] = modeOf[idx]; markDirty.run();
    } });
    switchRow(filters, "Only favorites", null, opt[2], new BoolListener() { public void on(boolean v) { opt[2] = v; markDirty.run(); } });

    heading("Sources");
    final TextView count = note("");
    final Runnable paintCount = new Runnable() { public void run() {
      count.setText(selected.size() > 0 ? selected.size() + " selected. Everything you pick is combined." : "Nothing picked: your whole library is shown.");
    } };
    LinearLayout src = card();
    final String[] tabCalls = { "albums", "people", "moments" };
    final LinearLayout list = new LinearLayout(act); list.setOrientation(LinearLayout.VERTICAL);
    final int[] cur = { 0 };
    RowView tabRow = new RowView(src, "Choose from", null);
    tabRow.right(Ui.segmented(act, new String[] { "Albums", "People", "Moments" }, 0, new Ui.IntListener() { public void on(int idx) {
      cur[0] = idx; loadTab(idx, tabCalls[idx], list, selected, markDirty, paintCount, cur);
    } }));
    src.addView(list, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));

    LinearLayout bottom = new LinearLayout(act);
    Button clear = Ui.button(act, "Use whole library", false);
    clear.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      selected.clear(); paintCount.run(); markDirty.run(); loadTab(cur[0], tabCalls[cur[0]], list, selected, markDirty, paintCount, cur);
    } });
    bottom.addView(clear, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 0, 0, 12, 0));
    apply[0] = Ui.button(act, "Up to date", true);
    apply[0].setEnabled(false);
    bottom.addView(apply[0]);
    body.addView(bottom, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 0, 16, 0, 0));

    doApply[0] = new Runnable() { public void run() {
      pending = null;
      JSONArray ids = new JSONArray(); for (String t : selected) ids.put(t);
      final String joined = android.text.TextUtils.join(",", selected);
      final int mine = token;
      bridge.call("setSources", o("ids", ids, "onlyFav", opt[2], "mediaMode", media[0], "matchOrientation", opt[0]), new Bridge.Cb() { public void done(JSONObject r) {
        if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
        put("sources", joined); put("onlyFav", opt[2]); put("mediaMode", media[0]); put("includeVideos", media[0] != 0); put("matchOrientation", opt[0]);
        dash.sourcesChanged();
        if (mine == token) { apply[0].setEnabled(false); apply[0].setText("Up to date"); }
        say("Photo selection applied", "ok");
      } });
    } };
    apply[0].setOnClickListener(new View.OnClickListener() { public void onClick(View v) { doApply[0].run(); } });
    paintCount.run();
    loadTab(0, "albums", list, selected, markDirty, paintCount, cur);
  }

  private void loadTab(final int which, String callName, final LinearLayout list, final List<String> selected,
      final Runnable markDirty, final Runnable paintCount, final int[] cur) {
    list.removeAllViews();
    say("Loading...", "spin");
    call(callName, null, new Call() { void got(JSONObject r) {
      if (cur[0] != which) return;                               // another tab was opened meanwhile
      say("", "");
      if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
      list.removeAllViews();
      try {
        if (which == 0) {
          JSONArray a = r.getJSONArray("albums");
          if (a.length() == 0) emptyNote(list, "No albums found.");
          for (int k = 0; k < a.length(); k++) choiceRow(list, selected, markDirty, paintCount, "album:" + a.getJSONObject(k).getString("id"),
              a.getJSONObject(k).optString("name"), a.getJSONObject(k).optInt("count") + " items", null);
        } else if (which == 1) {
          JSONArray a = r.getJSONArray("people");
          if (a.length() == 0) emptyNote(list, "No named people yet. Name people in Immich first.");
          for (int k = 0; k < a.length(); k++) choiceRow(list, selected, markDirty, paintCount, "person:" + a.getJSONObject(k).getString("id"),
              a.getJSONObject(k).optString("name"), null, a.getJSONObject(k).getString("id"));
        } else {
          JSONArray a = r.getJSONArray("moments");
          if (a.length() == 0) emptyNote(list, "No moments right now. Immich only has them around matching dates, for example 'on this day'.");
          else choiceRow(list, selected, markDirty, paintCount, "memory:all", "All moments", null, null);
          for (int k = 0; k < a.length(); k++) choiceRow(list, selected, markDirty, paintCount, "memory:" + a.getJSONObject(k).getString("id"),
              a.getJSONObject(k).optString("title"), a.getJSONObject(k).optInt("count") + " photos", null);
        }
      } catch (JSONException e) { say(String.valueOf(e.getMessage()), "err"); }
    } });
  }

  private void choiceRow(LinearLayout list, final List<String> selected, final Runnable markDirty, final Runnable paintCount,
      final String tok, String label, String small, String personId) {
    RowView r = new RowView(list, label, small);
    if (personId != null) {
      final ImageView face = new ImageView(act);
      face.setScaleType(ImageView.ScaleType.CENTER_CROP);
      face.setBackgroundColor(0xFF2B2F38);
      face.setOutlineProvider(new ViewOutlineProvider() { public void getOutline(View v, Outline out) { out.setOval(0, 0, v.getWidth(), v.getHeight()); } });
      face.setClipToOutline(true);
      r.lead(face, 40);
      final int mine = token; final String pid = personId;
      bridge.pool().execute(new Runnable() { public void run() {
        try {
          Http.Resp img = bridge.immich.personThumbnail(pid);
          final Bitmap bmp = BitmapFactory.decodeByteArray(img.body, 0, img.body.length);
          ui.post(new Runnable() { public void run() { if (mine == token && bmp != null) face.setImageBitmap(bmp); } });
        } catch (Exception ignored) { }
      } });
    }
    final TextView t = tick(selected.contains(tok));
    r.right(t);
    r.tap(new Runnable() { public void run() {
      if (selected.contains(tok)) selected.remove(tok); else selected.add(tok);
      t.setText(selected.contains(tok) ? "✓" : "");
      paintCount.run(); markDirty.run();
    } });
  }

  /** Server, login and (optionally) an API key. */
  private void accountForm(final boolean connected) {
    if (!connected) note("Sign in once. The frame creates its own read-only API key and forgets your password.");
    LinearLayout g = card();
    final EditText url = fieldRow(g, "Server address", s("immichUrl").isEmpty() ? "https://" : s("immichUrl"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    final LinearLayout pw = new LinearLayout(act); pw.setOrientation(LinearLayout.VERTICAL);
    g.addView(pw);
    final EditText email = fieldRow(pw, "Email", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
    final EditText pass = fieldRow(pw, "Password", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    final boolean[] edit = { true };
    final LinearLayout editBox = new LinearLayout(act); editBox.setOrientation(LinearLayout.VERTICAL);
    g.addView(editBox);
    switchRow(editBox, "Allow favorites and deleting", "Deleted photos go to the Immich trash", true, new BoolListener() { public void on(boolean v) { edit[0] = v; } });
    final LinearLayout kk = new LinearLayout(act); kk.setOrientation(LinearLayout.VERTICAL); kk.setVisibility(GONE);
    g.addView(kk);
    final EditText key = fieldRow(kk, "API key (needs asset.read, asset.view, album.read; add asset.update and asset.delete to edit)", "", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);

    final boolean[] useKey = { false };
    LinearLayout bar = new LinearLayout(act);
    final Button alt = Ui.button(act, "Use an API key instead", false);
    alt.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      useKey[0] = !useKey[0];
      Ui.gone(pw, useKey[0]); Ui.gone(editBox, useKey[0]); Ui.gone(kk, !useKey[0]);
      alt.setText(useKey[0] ? "Use email and password" : "Use an API key instead");
    } });
    Button go = Ui.button(act, "Connect", true);
    go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      busy(true, "Connecting to Immich...");
      JSONObject args = o("url", url.getText().toString().trim());
      try {
        if (useKey[0]) args.put("key", key.getText().toString().trim());
        else args.put("email", email.getText().toString().trim()).put("password", pass.getText().toString()).put("edit", edit[0]);
      } catch (JSONException ignored) { }
      final String shown = url.getText().toString().trim();
      call(useKey[0] ? "immichKey" : "immichLogin", args, new Call() { void got(JSONObject r) {
        busy(false);
        if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
        pass.setText("");
        put("immich", true); put("immichUrl", shown); accountOpen = false; open("photos");
        say("Connected to Immich", "ok");
      } });
    } });
    bar.addView(alt, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 18, 10, 12, 16));
    bar.addView(go, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 0, 10, 0, 16));
    if (connected) {
      Button cancel = Ui.button(act, "Cancel", false);
      cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { accountOpen = false; open("photos"); } });
      bar.addView(cancel, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 12, 10, 0, 16));
    }
    g.addView(bar);
  }

  // =================== CALENDAR ===================

  private void pageCalendar() {
    heading("Microsoft account");
    LinearLayout g = card();
    RowView st = new RowView(g, "Status", null);
    st.right(Ui.bold(act, b("microsoft") ? "Connected" : "Not connected", 17, b("microsoft") ? Ui.OK : Ui.DIM));
    final EditText cid = fieldRow(g, "Application (client) ID from your Microsoft Entra app registration", s("clientId"), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    final LinearLayout codebox = new LinearLayout(act); codebox.setOrientation(LinearLayout.VERTICAL);
    g.addView(codebox);
    LinearLayout bar = new LinearLayout(act);
    Button go = Ui.button(act, b("microsoft") ? "Sign in again" : "Sign in", true);
    go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      busy(true, "Contacting Microsoft...");
      final String id = cid.getText().toString().trim();
      call("msStart", o("clientId", id), new Call() { void got(JSONObject r) {
        busy(false);
        if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
        put("clientId", id);
        codebox.removeAllViews();
        TextView hint = Ui.text(act, "On your phone, open this page and enter the code:", 15, Ui.DIM); hint.setGravity(Gravity.CENTER);
        TextView u = Ui.text(act, r.optString("url"), 22, Ui.ACCENT); u.setGravity(Gravity.CENTER);
        TextView c = Ui.bold(act, r.optString("userCode"), 54, Ui.TEXT); c.setGravity(Gravity.CENTER); c.setTypeface(Typeface.MONOSPACE, Typeface.BOLD); c.setLetterSpacing(0.12f);
        codebox.addView(hint, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 12, 0, 4));
        codebox.addView(u, new LinearLayout.LayoutParams(Ui.MATCH, Ui.WRAP));
        codebox.addView(c, Ui.lpMargin(Ui.MATCH, Ui.WRAP, 0, 8, 0, 8));
        say("Waiting for you to finish on your phone...", "spin");
        pollMs();
      } });
    } });
    bar.addView(go, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 18, 10, 12, 16));
    if (b("microsoft")) {
      Button off = Ui.button(act, "Disconnect", false);
      off.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
        busy(true, "Disconnecting...");
        call("msForget", null, new Call() { void got(JSONObject r) { busy(false); put("microsoft", false); put("calendarIds", ""); open("calendar"); } });
      } });
      bar.addView(off, Ui.lpMargin(Ui.WRAP, Ui.WRAP, 0, 10, 0, 16));
    }
    g.addView(bar);

    heading("On the picture screen");
    LinearLayout pg = card();
    final String[] modes = { "auto", "always", "never" };
    int sel = java.util.Arrays.asList(modes).indexOf(s("panelMode").isEmpty() ? "auto" : s("panelMode"));
    segmentRow(pg, "Calendar panel", "When the panel with your events is shown", new String[] { "With events", "Always", "Never" }, Math.max(0, sel), new Ui.IntListener() { public void on(int idx) {
      put("panelMode", modes[idx]); call("setPanelMode", o("mode", modes[idx]));
    } });
    sliderRow(pg, "Show events from the next", LOOK_STEPS.length - 1, nearest(LOOK_STEPS, i("lookaheadDays", 7)), new Fmt() { public String f(int p) { return dayText(LOOK_STEPS[p]); } },
        new SeekAdapter() { void stopped(int p) { put("lookaheadDays", LOOK_STEPS[p]); call("setLookahead", o("days", LOOK_STEPS[p])); } });

    if (!b("microsoft")) return;
    heading("Calendars to show");
    final LinearLayout cg = card();
    say("Loading calendars...", "spin");
    final List<String> selected = new ArrayList<String>();
    for (String t : s("calendarIds").split(",")) if (!t.isEmpty()) selected.add(t);
    call("calendars", null, new Call() { void got(JSONObject r) {
      say("", "");
      if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
      final List<TextView> ticks = new ArrayList<TextView>(); final List<String> ids = new ArrayList<String>();
      final Runnable paint = new Runnable() { public void run() {
        for (int n = 0; n < ticks.size(); n++) {
          String id = ids.get(n);
          ticks.get(n).setText((id.isEmpty() ? selected.isEmpty() : selected.contains(id)) ? "✓" : "");
        }
      } };
      addCal(cg, "Default calendar only", null, "", selected, ticks, ids, paint);
      JSONArray a = r.optJSONArray("calendars");
      for (int n = 0; a != null && n < a.length(); n++) {
        JSONObject c = a.optJSONObject(n);
        addCal(cg, c.optString("name"), c.optBoolean("isDefault") ? "default" : c.optString("owner"), c.optString("id"), selected, ticks, ids, paint);
      }
      paint.run();
    } });
  }

  private void addCal(LinearLayout g, String name, String small, final String id, final List<String> selected,
      List<TextView> ticks, List<String> ids, final Runnable paint) {
    RowView r = new RowView(g, name, small);
    TextView t = tick(false);
    r.right(t);
    ticks.add(t); ids.add(id);
    r.tap(new Runnable() { public void run() {
      if (id.isEmpty()) selected.clear(); else if (selected.contains(id)) selected.remove(id); else selected.add(id);
      paint.run();
      JSONArray arr = new JSONArray(); for (String x : selected) arr.put(x);
      put("calendarIds", android.text.TextUtils.join(",", selected));
      call("setCalendars", o("ids", arr));
    } });
  }

  private void pollMs() {
    call("msStatus", null, new Call() { void got(JSONObject r) {
      String st = r.optString("state");
      if (st.equals("done")) {
        put("microsoft", true); say("Connected", "ok");
        final int mine = token;
        ui.postDelayed(new Runnable() { public void run() { if (mine == token) open("calendar"); } }, 1200);
        return;
      }
      if (st.equals("error")) { say(r.optString("error"), "err"); return; }
      final int mine = token;
      ui.postDelayed(new Runnable() { public void run() { if (mine == token) pollMs(); } }, 3000);
    } });
  }

  // =================== DISPLAY ===================

  private void pageDisplay() {
    heading("Slideshow");
    LinearLayout g = card();
    sliderRow(g, "Photo duration", SLIDE_STEPS.length - 1, nearest(SLIDE_STEPS, i("slideSeconds", 30)), new Fmt() { public String f(int p) { return secText(SLIDE_STEPS[p]); } },
        new SeekAdapter() { void stopped(int p) { put("slideSeconds", SLIDE_STEPS[p]); call("setSlide", o("seconds", SLIDE_STEPS[p])); } });
    sliderRow(g, "Preload photos", 19, i("prefetch", 10) - 1, new Fmt() { public String f(int p) { return (p + 1) + " ahead"; } },
        new SeekAdapter() { void stopped(int p) { put("prefetch", p + 1); call("setPrefetch", o("count", p + 1)); } });
    switchRow(g, "Play video sound", "Videos always play to their end", b("optSound"), new BoolListener() { public void on(boolean v) { put("optSound", v); call("setOption", o("name", "sound", "value", v)); } });
    sliderRow(g, "Volume", 100, i("volume", 50), new Fmt() { public String f(int p) { return p + "%"; } }, new SeekAdapter() {
      private long last;
      void moved(int p) { put("volume", p); long n = System.currentTimeMillis(); if (n - last > 80) { last = n; call("setVolume", o("value", p)); } }
      void stopped(int p) { put("volume", p); call("setVolume", o("value", p)); }
    });

    heading("Screen");
    LinearLayout sg = card();
    sliderRow(sg, "Brightness", 95, Math.max(0, i("brightness", 80) - 5), new Fmt() { public String f(int p) { return (p + 5) + "%"; } }, new SeekAdapter() {
      private long last;
      void moved(int p) { put("brightness", p + 5); long n = System.currentTimeMillis(); if (n - last > 80) { last = n; call("setBrightness", o("value", p + 5, "save", false)); } }
      void stopped(int p) { call("setBrightness", o("value", p + 5, "save", true)); }
    });
    switchRow(sg, "Always show the clock", "A small clock in the corner when the calendar panel is hidden", b("optClock"), new BoolListener() { public void on(boolean v) {
      put("optClock", v); call("setOption", o("name", "clock", "value", v));
    } });
  }

  // =================== NIGHT ===================

  private void pageNight() {
    note("Images show between the two times. Outside them the display is switched off. If you wake it at night, it shows the current picture without sliding or playing videos, and goes dark again after 3 minutes.");
    LinearLayout g = card();
    final String[] times = { s("nightOn").isEmpty() ? "07:00" : s("nightOn"), s("nightOff").isEmpty() ? "22:00" : s("nightOff") };
    final Runnable save = new Runnable() { public void run() {
      call("setNight", o("enabled", b("nightEnabled"), "on", times[0], "off", times[1]), new Call() { void got(JSONObject r) {
        if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
        put("nightOn", times[0]); put("nightOff", times[1]);
        say(b("nightEnabled") ? "Saved: images " + times[0] + " to " + times[1] + (r.optBoolean("dark") ? " (dark right now)" : "") : "Saved. The schedule is off.", "ok");
      } });
    } };
    switchRow(g, "Go dark at night", null, b("nightEnabled"), new BoolListener() { public void on(boolean v) { put("nightEnabled", v); save.run(); } });
    timeRow(g, "Show images from", times, 0, save);
    timeRow(g, "Go dark at", times, 1, save);
  }

  private void timeRow(LinearLayout g, String t, final String[] times, final int idx, final Runnable save) {
    final TextView[] tv = new TextView[1];
    tv[0] = valueRow(g, t, null, times[idx], new Runnable() { public void run() {
      int h = 7, m = 0;
      try { h = Integer.parseInt(times[idx].substring(0, 2)); m = Integer.parseInt(times[idx].substring(3, 5)); } catch (Exception ignored) { }
      new TimePickerDialog(act, new TimePickerDialog.OnTimeSetListener() { public void onTimeSet(TimePicker p, int hh, int mm) {
        times[idx] = String.format(java.util.Locale.US, "%02d:%02d", hh, mm);
        tv[0].setText(times[idx]);
        save.run();
      } }, h, m, true).show();
    } });
  }

  // =================== ORIENTATION ===================

  private void pageOrientation() {
    note("1. Put the frame the way you use it.  2. Press \"Rotate view\" until the picture is upright.  3. Press \"This is upright\" so the frame learns it. After that the view follows the frame when you turn it, including portrait.");
    LinearLayout g = card();
    final int mine = token;
    final RowView st = new RowView(g, "Sensor", "Reading...");
    buttonRow(g, "Fix the view", "Turn it until the picture is upright", "Rotate view", false, new View.OnClickListener() { public void onClick(View v) {
      call("orientRotate", null, new Call() { void got(JSONObject r) { if (!r.optBoolean("ok")) say(r.optString("error"), "err"); } });
    } });
    buttonRow(g, "Remember it", "The view then follows the frame", "This is upright", true, new View.OnClickListener() { public void onClick(View v) {
      call("orientCalibrate", null, new Call() { void got(JSONObject r) {
        if (!r.optBoolean("ok")) { say(r.optString("error"), "err"); return; }
        say(r.optBoolean("calibrated") ? "Saved: the view now follows the frame." : "No clear direction: stand the frame up the way you use it and try again.", r.optBoolean("calibrated") ? "ok" : "err");
      } });
    } });
    final Button revBtn = buttonRow(g, "Turn direction", "Reverse it if the picture turns the wrong way", "...", false, new View.OnClickListener() { public void onClick(View v) {
      call("orientReverse", null, new Call() { void got(JSONObject r) { if (!r.optBoolean("ok")) say(r.optString("error"), "err"); else say("Direction switched. Turn the frame to check.", "ok"); } });
    } });
    buttonRow(g, "Back to default", "Landscape, either way up (Android's own sensor)", "Use default", false, new View.OnClickListener() { public void onClick(View v) {
      call("orientDefault", null, new Call() { void got(JSONObject r) { if (!r.optBoolean("ok")) say(r.optString("error"), "err"); else say("Back to the default.", "ok"); } });
    } });
    final Runnable[] refresh = new Runnable[1];
    refresh[0] = new Runnable() { public void run() {
      if (mine != token) return;
      call("orientStatus", null, new Call() { void got(JSONObject r) {
        if (r.optBoolean("ok")) {
          String m = r.optString("mode");
          String modeText = m.equals("system") ? "Default (landscape)" : m.equals("fixed") ? "Fixed rotation" : m.equals("auto") ? "Following the sensor" : m;
          st.titleV.setText("Mode: " + modeText);
          st.descV.setVisibility(VISIBLE);
          st.descV.setText("x/y/z " + r.optDouble("x") + " / " + r.optDouble("y") + " / " + r.optDouble("z")
              + (r.optInt("sensorIndex") < 0 ? " (lying flat or no reading)" : "") + " · display rotation " + (r.optInt("rotation") * 90) + "°");
          revBtn.setText(r.optBoolean("reverse") ? "Reversed" : "Normal");
        }
        ui.postDelayed(refresh[0], 1000);
      } });
    } };
    refresh[0].run();
  }

  // =================== STORAGE ===================

  private void pageStorage() {
    final int[] LIM = { 1, 4, 16, 64, 128 };
    say("Reading the card...", "spin");
    call("status", null, new Call() { void got(JSONObject r) {
      say("", "");
      if (r.optBoolean("ok", true)) status = r;
      boolean ready = b("cacheReady");
      note(ready ? "Photos and videos you have seen are kept on the memory card, so they load instantly and still show when Immich is not reachable."
          : "No usable memory card found. The card must be formatted for the frame (label \"framecache\"); the frame then mounts it by itself at start-up.");
      if (!ready) return;
      LinearLayout g = card();
      new RowView(g, gb(i("cacheUsedMb", 0)) + " used", i("cacheFiles", 0) + " files on the card");
      int best = 0;
      for (int n = 0; n < LIM.length; n++) if (Math.abs(LIM[n] * 1024 - i("cacheLimitMb", 0)) < Math.abs(LIM[best] * 1024 - i("cacheLimitMb", 0))) best = n;
      sliderRow(g, "Keep at most", LIM.length - 1, best, new Fmt() { public String f(int p) { return gb(LIM[p] * 1024); } }, new SeekAdapter() {
        void stopped(int p) {
          int mb = LIM[p] * 1024; put("cacheLimitMb", mb);
          busy(true, "Removing the oldest files...");
          call("setCacheLimit", o("mb", mb), new Call() { void got(JSONObject r2) { busy(false); if (!r2.optBoolean("ok")) say(r2.optString("error"), "err"); else open("storage"); } });
        }
      });
      buttonRow(g, "Clear the cache", "The oldest files are removed first when the limit is reached. Clearing downloads everything again when needed.", "Clear", false, new View.OnClickListener() { public void onClick(View v) {
        busy(true, "Clearing the cache...");
        call("clearCache", null, new Call() { void got(JSONObject r3) { busy(false); open("storage"); } });
      } });
    } });
  }

  // =================== SYSTEM ===================

  private void pageSystem() {
    heading("Drawing");
    LinearLayout g = card();
    String drawing = b("hwActive") ? "Now drawing with the GPU." : "Now drawing in software.";
    boolean tripped = !s("hwTrip").isEmpty();
    if (tripped) {
      try { drawing += " Switched off automatically after a freeze on " + new java.text.SimpleDateFormat("d. MMM HH:mm", java.util.Locale.getDefault()).format(new java.util.Date(Long.parseLong(s("hwTrip")))) + "."; }
      catch (NumberFormatException ignored) { }
    }
    RowView hw = switchRow(g, "Hardware drawing (GPU)", drawing + " Changing this restarts the app.", b("hwRender"), new BoolListener() { public void on(boolean v) {
      busy(true, "Restarting the app...");
      call("setHw", o("value", v));
    } });
    if (tripped) hw.descV.setTextColor(Ui.ERR);

    heading("Software");
    LinearLayout ug = card();
    final Button[] upBtn = new Button[1];
    final String[] urls = { null, null };
    upBtn[0] = buttonRow(ug, "Frame Hub " + Updater.currentName(act), "Looks for a newer version on GitHub Releases.", "Check for update", false, new View.OnClickListener() { public void onClick(View v) {
      if (urls[0] != null) {
        busy(true, "Installing the update. The app restarts by itself...");
        call("updateInstall", o("apkUrl", urls[0], "shaUrl", urls[1]), new Call() { void got(JSONObject r) { busy(false); say(r.optString("error"), "err"); } });
        return;
      }
      upBtn[0].setEnabled(false); upBtn[0].setText("Checking...");
      call("updateCheck", null, new Call() { void got(JSONObject r) {
        upBtn[0].setEnabled(true);
        if (!r.optBoolean("ok")) { upBtn[0].setText("Check for update"); say(r.optString("error"), "err"); return; }
        if (r.optBoolean("newer")) {
          urls[0] = r.optString("apkUrl"); urls[1] = r.optString("shaUrl");
          upBtn[0].setText("Install " + r.optString("latest"));
        } else { upBtn[0].setText("Up to date"); }
      } });
    } });

    switchRow(ug, "Update automatically", "Off by default. When on, checks GitHub once a night between 01:00 and 03:00 and installs a newer version by itself.", b("autoUpdate"), new BoolListener() { public void on(boolean v) {
      call("setAutoUpdate", o("value", v));
    } });

    heading("Power");
    LinearLayout pg = card();
    final String[] armed = { null };
    final Button[] btn = new Button[2];
    final String[] labels = { "Restart", "Shut down" };
    final String[] kinds = { "reboot", "shutdown" };
    final Runnable disarm = new Runnable() { public void run() {
      armed[0] = null;
      for (int n = 0; n < 2; n++) { if (btn[n] == null) continue; btn[n].setText(labels[n]); btn[n].setBackground(Ui.pressable(Ui.LINE, 8, 0)); btn[n].setTextColor(Ui.TEXT); }
    } };
    String[] descs = { "Closes everything cleanly, then starts again.", "The frame stays off until you press its power button or reconnect power." };
    for (int n = 0; n < 2; n++) {
      final int idx = n;
      btn[n] = buttonRow(pg, labels[n], descs[n], labels[n], false, new View.OnClickListener() { public void onClick(View v) {
        if (!kinds[idx].equals(armed[0])) {
          disarm.run(); armed[0] = kinds[idx];
          btn[idx].setText("Tap again"); btn[idx].setBackground(Ui.pressable(0xFFC0392B, 8, 0)); btn[idx].setTextColor(0xFFFFFFFF);
          ui.removeCallbacks(disarm); ui.postDelayed(disarm, 5000);
          return;
        }
        busy(true, idx == 0 ? "Restarting..." : "Shutting down...");
        call("power", o("kind", kinds[idx]), new Call() { void got(JSONObject r) { if (!r.optBoolean("ok")) { busy(false); armed[0] = null; say(r.optString("error"), "err"); } } });
      } });
    }
  }
}
