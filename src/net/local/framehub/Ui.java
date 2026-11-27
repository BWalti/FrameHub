package net.local.framehub;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Colours and small view factories shared by the dashboard and the settings screens. */
final class Ui {
  private Ui() { }

  static final int BG = 0xFF101114, CARD = 0xFF1F222A, FIELD = 0xFF14161B, LINE = 0xFF343944, TEXT = 0xFFF1F2F4,
      DIM = 0xFF9AA0AA, ACCENT = 0xFF6EA8FE, ERR = 0xFFE58A8A, OK = 0xFF7FD49A, GLASS = 0xB3101218, GLASS_HI = 0xD1101218;

  static float density = 1f;

  static void init(Context c) { density = c.getResources().getDisplayMetrics().density; }

  static int dp(float v) { return Math.round(v * density); }

  static GradientDrawable rect(int fill, float radiusDp, int strokeColor) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(fill);
    g.setCornerRadius(dp(radiusDp));
    if (strokeColor != 0) g.setStroke(Math.max(1, dp(1)), strokeColor);
    return g;
  }

  /** Background that darkens a little while pressed (no ripple: this runs in software rendering). */
  static Drawable pressable(int fill, float radiusDp, int stroke) {
    StateListDrawable s = new StateListDrawable();
    s.addState(new int[] { android.R.attr.state_pressed }, rect(blend(fill, 0x33FFFFFF), radiusDp, stroke));
    s.addState(new int[] {}, rect(fill, radiusDp, stroke));
    return s;
  }

  static int blend(int base, int over) {
    float a = (over >>> 24) / 255f;
    int r = Math.round(Color.red(base) * (1 - a) + Color.red(over) * a);
    int g = Math.round(Color.green(base) * (1 - a) + Color.green(over) * a);
    int b = Math.round(Color.blue(base) * (1 - a) + Color.blue(over) * a);
    return Color.argb(Color.alpha(base) == 0 ? 0 : Math.max(Color.alpha(base), 40), r, g, b);
  }

  static TextView text(Context c, CharSequence t, float sp, int color) {
    TextView v = new TextView(c);
    v.setText(t);
    v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
    v.setTextColor(color);
    return v;
  }

  static TextView light(Context c, CharSequence t, float sp, int color) {
    TextView v = text(c, t, sp, color);
    v.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
    return v;
  }

  static TextView bold(Context c, CharSequence t, float sp, int color) {
    TextView v = text(c, t, sp, color);
    v.setTypeface(Typeface.DEFAULT_BOLD);
    return v;
  }

  /** Pill button for the settings screens: accent (primary) or grey (alt). */
  static Button button(Context c, String label, boolean primary) {
    Button b = new Button(c);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
    b.setTextColor(primary ? 0xFF0B1220 : TEXT);
    b.setTypeface(primary ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    b.setBackground(pressable(primary ? ACCENT : LINE, 8, 0));
    b.setPadding(dp(22), dp(10), dp(22), dp(10));
    b.setMinWidth(dp(120));
    b.setMinHeight(dp(50));
    b.setMinimumHeight(dp(50));
    b.setStateListAnimator(null);
    return b;
  }

  static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

  static LinearLayout.LayoutParams lpMargin(int w, int h, int l, int t, int r, int b) {
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
    p.setMargins(dp(l), dp(t), dp(r), dp(b));
    return p;
  }

  static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

  static void gone(View v, boolean g) { v.setVisibility(g ? View.GONE : View.VISIBLE); }

  // =================== drawn widgets ===================

  /** Heart (outline or filled) and speaker (on, or crossed out when muted), drawn from paths so no font is needed. */
  static final class Icon extends View {
    static final int HEART = 0, SPEAKER = 1, TRASH = 2;
    private final int kind;
    private boolean on;                      // heart: filled; speaker: sound on
    private int color = 0xFFECEEF2;
    private float fraction = 0.52f;             // how much of the view the 24-unit glyph takes
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    Icon(Context c, int kind) { super(c); this.kind = kind; }

    void setOn(boolean v) { if (on != v) { on = v; invalidate(); } }
    void setColor(int c) { color = c; invalidate(); }
    void setFraction(float f) { fraction = f; invalidate(); }

    @Override protected void onDraw(Canvas c) {
      float s = Math.min(getWidth(), getHeight()) * fraction / 24f;     // the glyph is 24 units wide: it takes about half of the circle, the rest is margin (the whole circle still taps)
      c.save();
      c.translate(getWidth() / 2f - 12 * s, getHeight() / 2f - 12 * s);
      c.scale(s, s);
      path.reset();
      if (kind == TRASH) {
        p.setColor(color); p.setStyle(Paint.Style.FILL);
        path.moveTo(6, 19); path.rCubicTo(0, 1.1f, .9f, 2, 2, 2); path.rLineTo(8, 0); path.rCubicTo(1.1f, 0, 2, -.9f, 2, -2);
        path.lineTo(18, 7); path.lineTo(6, 7); path.close();
        path.moveTo(19, 4); path.rLineTo(-3.5f, 0); path.rLineTo(-1, -1); path.rLineTo(-5, 0); path.rLineTo(-1, 1);
        path.lineTo(5, 4); path.lineTo(5, 6); path.lineTo(19, 6); path.close();
        c.drawPath(path, p);
      } else if (kind == HEART) {
        path.moveTo(12, 21.35f); path.rLineTo(-1.45f, -1.32f);
        path.cubicTo(5.4f, 15.36f, 2, 12.28f, 2, 8.5f); path.cubicTo(2, 5.42f, 4.42f, 3, 7.5f, 3);
        path.rCubicTo(1.74f, 0, 3.41f, .81f, 4.5f, 2.09f); path.cubicTo(13.09f, 3.81f, 14.76f, 3, 16.5f, 3);
        path.cubicTo(19.58f, 3, 22, 5.42f, 22, 8.5f); path.rCubicTo(0, 3.78f, -3.4f, 6.86f, -8.55f, 11.54f);
        path.lineTo(12, 21.35f); path.close();
        p.setColor(on ? 0xFFFF5C7A : color);
        p.setStyle(on ? Paint.Style.FILL : Paint.Style.STROKE);
        p.setStrokeWidth(1.9f); p.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(path, p);
      } else {
        p.setColor(color); p.setStyle(Paint.Style.FILL);
        path.moveTo(3, 9); path.rLineTo(0, 6); path.rLineTo(4, 0); path.rLineTo(5, 5); path.rLineTo(0, -16); path.rLineTo(-5, 5); path.close();
        c.drawPath(path, p);
        if (on) {
          path.reset();
          path.moveTo(16.5f, 12); path.rCubicTo(0, -1.77f, -1.02f, -3.29f, -2.5f, -4.03f); path.rLineTo(0, 8.05f); path.rCubicTo(1.48f, -.73f, 2.5f, -2.25f, 2.5f, -4.02f); path.close();
          path.moveTo(14, 3.23f); path.rLineTo(0, 2.06f); path.rCubicTo(2.89f, .86f, 5, 3.54f, 5, 6.71f); path.rCubicTo(0, 3.17f, -2.11f, 5.85f, -5, 6.71f);
          path.rLineTo(0, 2.06f); path.rCubicTo(4.01f, -.91f, 7, -4.49f, 7, -8.77f); path.rCubicTo(0, -4.28f, -2.99f, -7.86f, -7, -8.77f); path.close();
          c.drawPath(path, p);
        } else {
          p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2f); p.setStrokeCap(Paint.Cap.ROUND);
          c.drawLine(15.5f, 9.5f, 21, 15, p); c.drawLine(21, 9.5f, 15.5f, 15, p);
        }
      }
      c.restore();
    }
  }

  /** On/off switch: a pill with a knob. The caller flips it in its click listener (or via toggle()). */
  static final class Toggle extends View {
    private boolean on;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    Toggle(Context c, boolean on) { super(c); this.on = on; }
    boolean isOn() { return on; }
    void set(boolean v) { on = v; invalidate(); }
    @Override protected void onMeasure(int w, int h) { setMeasuredDimension(dp(52), dp(30)); }
    @Override protected void onDraw(Canvas c) {
      float w = getWidth(), h = getHeight();
      p.setColor(on ? ACCENT : 0xFF454B58);
      c.drawRoundRect(0, 0, w, h, h / 2, h / 2, p);
      p.setColor(on ? 0xFF0B1220 : 0xFFD7DAE0);
      float r = h / 2 - dp(4);
      c.drawCircle(on ? w - h / 2 : h / 2, h / 2, r, p);
    }
  }

  /** Accent-coloured filled part, dim unfilled part and accent knob. */
  static void styleSeek(android.widget.SeekBar sb) {
    android.graphics.drawable.Drawable d = sb.getProgressDrawable();
    if (d instanceof android.graphics.drawable.LayerDrawable) {
      android.graphics.drawable.LayerDrawable ld = (android.graphics.drawable.LayerDrawable) d;
      Drawable bg = ld.findDrawableByLayerId(android.R.id.background);
      Drawable pr = ld.findDrawableByLayerId(android.R.id.progress);
      Drawable se = ld.findDrawableByLayerId(android.R.id.secondaryProgress);
      if (bg != null) bg.setColorFilter(0xFF454B58, android.graphics.PorterDuff.Mode.SRC_IN);
      if (pr != null) pr.setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
      if (se != null) se.setColorFilter(0x00000000, android.graphics.PorterDuff.Mode.SRC_IN);
    }
    sb.getThumb().setColorFilter(ACCENT, android.graphics.PorterDuff.Mode.SRC_IN);
  }

  interface IntListener { void on(int index); }

  /** A row of choices where exactly one is selected. */
  static LinearLayout segmented(Context c, String[] options, int selected, final IntListener l) {
    final LinearLayout row = new LinearLayout(c);
    row.setBackground(rect(FIELD, 10, 0));
    row.setPadding(dp(3), dp(3), dp(3), dp(3));
    final TextView[] items = new TextView[options.length];
    for (int n = 0; n < options.length; n++) {
      final int idx = n;
      TextView t = text(c, options[n], 15, DIM);
      t.setGravity(Gravity.CENTER);
      t.setPadding(dp(14), dp(8), dp(14), dp(8));
      t.setClickable(true);
      t.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { paintSeg(items, idx); l.on(idx); } });
      items[n] = t;
      row.addView(t, new LinearLayout.LayoutParams(WRAP, WRAP, 1f));
    }
    paintSeg(items, selected);
    return row;
  }

  static void paintSeg(TextView[] items, int sel) {
    for (int n = 0; n < items.length; n++) {
      items[n].setBackground(n == sel ? rect(ACCENT, 8, 0) : null);
      items[n].setTextColor(n == sel ? 0xFF0B1220 : DIM);
      items[n].setTypeface(n == sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
    }
  }
}
