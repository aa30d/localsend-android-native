package com.localsend.nativeclient;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.DateFormat;
import java.util.Calendar;
import java.util.Date;

/**
 * Small code-only view toolkit. Every colour comes from {@link Palette}, so the UI looks the
 * same (LocalSend / dynamic colours, light / dark) from Android 4.0 to 15 without AndroidX.
 */
public final class Ui {

    public static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    public static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private Ui() { }

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static Palette pal(Context c) {
        return Palette.get(c);
    }

    // ------------------------------------------------------------------ layout

    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    /** Margins in dp; {@code l} / {@code r} are start / end (mirrored for right-to-left). */
    public static LinearLayout.LayoutParams lpm(Context c, int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        marginStart(p, dp(c, l));
        marginEnd(p, dp(c, r));
        return p;
    }

    /** Start margin in px (left in LTR, right in RTL). */
    @TargetApi(17)
    public static void marginStart(ViewGroup.MarginLayoutParams p, int px) {
        p.leftMargin = px;
        if (Build.VERSION.SDK_INT >= 17) p.setMarginStart(px);
    }

    /** End margin in px (right in LTR, left in RTL). */
    @TargetApi(17)
    public static void marginEnd(ViewGroup.MarginLayoutParams p, int px) {
        p.rightMargin = px;
        if (Build.VERSION.SDK_INT >= 17) p.setMarginEnd(px);
    }

    /** Padding in dp; {@code l} / {@code r} are start / end (mirrored for right-to-left). */
    @TargetApi(17)
    public static void pad(View v, int l, int t, int r, int b) {
        Context c = v.getContext();
        if (Build.VERSION.SDK_INT >= 17) {
            v.setPaddingRelative(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        } else {
            v.setPadding(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        }
    }

    /** True if the view is laid out right-to-left (Android 4.2+ with an RTL language). */
    @TargetApi(17)
    public static boolean isRtl(View v) {
        return Build.VERSION.SDK_INT >= 17 && v.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
    }

    /** Keeps technical text (paths, addresses, fingerprints) left-to-right inside RTL screens. */
    @TargetApi(17)
    public static TextView ltr(TextView t) {
        if (Build.VERSION.SDK_INT >= 17) t.setTextDirection(View.TEXT_DIRECTION_LTR);
        return t;
    }

    public static View space(Context c, int dpH) {
        View v = new View(c);
        v.setLayoutParams(lp(1, dp(c, dpH)));
        return v;
    }

    public static View flex(Context c) {
        View v = new View(c);
        v.setLayoutParams(lp(0, 1, 1f));
        return v;
    }

    public static ScrollView scroll(Context c, View child) {
        ScrollView sv = new ScrollView(c);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(child, new FrameLayout.LayoutParams(MATCH, WRAP));
        return sv;
    }

    // ------------------------------------------------------------------ drawables

    public static GradientDrawable rounded(Context c, int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable outlined(Context c, int fill, int stroke, float radiusDp) {
        GradientDrawable g = rounded(c, fill, radiusDp);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    public static GradientDrawable oval(int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        return g;
    }

    /** Background with touch feedback: a ripple on 5.0+, a darker/lighter shade before. */
    public static void clickable(View v, int bg, float radiusDp, View.OnClickListener l) {
        Context c = v.getContext();
        Palette p = pal(c);
        Drawable content = bg == Color.TRANSPARENT ? null : (radiusDp < 0 ? oval(bg) : rounded(c, bg, radiusDp));
        int pressed = p.dark ? 0x33FFFFFF : 0x22000000;
        if (Build.VERSION.SDK_INT >= 21) {
            v.setBackground(ripple(c, content, pressed, radiusDp));
        } else {
            StateListDrawable s = new StateListDrawable();
            int base = bg == Color.TRANSPARENT ? p.bg : bg;
            int pc = Palette.blend(base, p.dark ? Color.WHITE : Color.BLACK, 0.12f);
            s.addState(new int[]{android.R.attr.state_pressed}, radiusDp < 0 ? oval(pc) : rounded(c, pc, radiusDp));
            s.addState(new int[]{}, content != null ? content : new ColorDrawable(Color.TRANSPARENT));
            setBg(v, s);
        }
        if (l != null) v.setOnClickListener(l);
        v.setClickable(true);
        v.setFocusable(true);
    }

    @TargetApi(21)
    private static Drawable ripple(Context c, Drawable content, int pressed, float radiusDp) {
        Drawable mask = radiusDp < 0 ? oval(Color.WHITE) : rounded(c, Color.WHITE, Math.max(0, radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(pressed), content, mask);
    }

    @SuppressWarnings("deprecation")
    public static void setBg(View v, Drawable d) {
        if (Build.VERSION.SDK_INT >= 16) {
            v.setBackground(d);
        } else {
            v.setBackgroundDrawable(d);
        }
    }

    // ------------------------------------------------------------------ views

    public static TextView text(Context c, CharSequence s, float sp, int color) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        localeDirection(t);
        return t;
    }

    /** In RTL languages paragraphs follow the UI direction, so mixed text aligns to the start. */
    @TargetApi(17)
    static void localeDirection(TextView t) {
        if (Build.VERSION.SDK_INT >= 17 && L.rtl()) t.setTextDirection(View.TEXT_DIRECTION_LOCALE);
    }

    public static TextView bold(Context c, CharSequence s, float sp, int color) {
        TextView t = text(c, s, sp, color);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (Build.VERSION.SDK_INT < 16) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView title(Context c, CharSequence s) {
        return bold(c, s, 20, pal(c).onSurface);
    }

    public static TextView body(Context c, CharSequence s) {
        return text(c, s, 14, pal(c).onSurfaceVariant);
    }

    public static TextView oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    /** Arrows that point "forward" / "back" and must be mirrored in right-to-left layouts. */
    static boolean directional(int res) {
        return res == R.drawable.ic_back || res == R.drawable.ic_chevron_right || res == R.drawable.ic_send;
    }

    public static ImageView icon(Context c, int res, int color, int sizeDp) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(res);
        if (Build.VERSION.SDK_INT >= 17 && L.rtl() && directional(res)) iv.setScaleX(-1f);
        iv.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        return iv;
    }

    /** Icon centred in a filled circle. */
    public static FrameLayout circleIcon(Context c, int res, int bg, int fg, int sizeDp, int iconDp) {
        FrameLayout f = new FrameLayout(c);
        setBg(f, oval(bg));
        ImageView iv = icon(c, res, fg, iconDp);
        f.addView(iv, new FrameLayout.LayoutParams(dp(c, iconDp), dp(c, iconDp), Gravity.CENTER));
        f.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        return f;
    }

    /** Round icon button (transparent, ripple). */
    public static ImageView iconButton(Context c, int res, int color, View.OnClickListener l) {
        ImageView iv = icon(c, res, color, 48);
        int p = dp(c, 12);
        iv.setPadding(p, p, p, p);
        clickable(iv, Color.TRANSPARENT, -1, l);
        return iv;
    }

    private static final int[] AVATAR_COLORS = {
            0xFF2F9E8F, 0xFF3E8EDE, 0xFF9C5BD3, 0xFFD9534F, 0xFFD08B1F, 0xFF3DAA4B, 0xFF5C6BC0, 0xFFE91E63,
    };

    public static int avatarColor(String key) {
        int h = key == null ? 0 : key.hashCode();
        return AVATAR_COLORS[(h & 0x7FFFFFFF) % AVATAR_COLORS.length];
    }

    public static String initials(String name) {
        if (name == null || name.trim().isEmpty()) return "?";
        String[] parts = name.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isEmpty()) continue;
            sb.appendCodePoint(Character.toUpperCase(p.codePointAt(0)));
            if (sb.length() >= 2) break;
        }
        return sb.toString();
    }

    /** Coloured circle with the peer's initials. */
    public static TextView avatar(Context c, String name, String key, int sizeDp) {
        TextView t = bold(c, initials(name), sizeDp * 0.36f, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        setBg(t, oval(avatarColor(key != null ? key : name)));
        t.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        return t;
    }

    public static int deviceIcon(String deviceType) {
        if (deviceType == null) return R.drawable.ic_phone;
        switch (deviceType) {
            case "desktop": return R.drawable.ic_computer;
            case "web": return R.drawable.ic_web;
            case "headless": return R.drawable.ic_server;
            case "server": return R.drawable.ic_server;
            default: return R.drawable.ic_phone;
        }
    }

    public static final int BTN_FILLED = 0;
    public static final int BTN_TONAL = 1;
    public static final int BTN_TEXT = 2;
    public static final int BTN_OUTLINED = 3;

    public static TextView button(Context c, CharSequence label, int style, View.OnClickListener l) {
        Palette p = pal(c);
        int bg, fg;
        switch (style) {
            case BTN_FILLED: bg = p.primary; fg = p.onPrimary; break;
            case BTN_TONAL: bg = p.secondaryContainer; fg = p.onSecondaryContainer; break;
            default: bg = Color.TRANSPARENT; fg = p.primary; break;
        }
        TextView t = bold(c, label, 14, fg);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 40));
        pad(t, 20, 8, 20, 8);
        clickable(t, bg, 20, l);
        if (style == BTN_OUTLINED) {
            if (Build.VERSION.SDK_INT >= 21) {
                t.setBackground(rippleOutline(c, p));
            } else {
                setBg(t, outlined(c, Color.TRANSPARENT, p.outline, 20));
            }
        }
        return t;
    }

    @TargetApi(21)
    private static Drawable rippleOutline(Context c, Palette p) {
        return new RippleDrawable(ColorStateList.valueOf(p.dark ? 0x33FFFFFF : 0x22000000),
                outlined(c, Color.TRANSPARENT, p.outline, 20), rounded(c, Color.WHITE, 20));
    }

    public static void setEnabled(View v, boolean enabled) {
        v.setEnabled(enabled);
        v.setAlpha(enabled ? 1f : 0.38f);
    }

    /** Filled rounded text field (like the official app's inputs). */
    public static EditText field(Context c, CharSequence hint) {
        Palette p = pal(c);
        EditText e = new EditText(c);
        e.setHint(hint);
        e.setTextColor(p.onSurface);
        e.setHintTextColor(p.onSurfaceVariant);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        setBg(e, rounded(c, p.secondaryContainer, 14));
        pad(e, 16, 12, 16, 12);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setSingleLine(true);
        return e;
    }

    // ------------------------------------------------------------------ custom widgets

    /** Lightweight Material-like switch. */
    public static final class Toggle extends View {
        private boolean checked;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private Runnable onChange;

        public Toggle(Context c, boolean checked) {
            super(c);
            this.checked = checked;
            setClickable(true);
            setFocusable(true);
            setOnClickListener(new OnClickListener() {
                @Override
                public void onClick(View v) {
                    setChecked(!Toggle.this.checked);
                    if (onChange != null) onChange.run();
                }
            });
            setLayoutParams(lp(dp(c, 52), dp(c, 32)));
        }

        public boolean isChecked() {
            return checked;
        }

        public void setChecked(boolean v) {
            checked = v;
            invalidate();
        }

        public void setOnChange(Runnable r) {
            onChange = r;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Palette p = pal(getContext());
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            rect.set(0, 0, w, h);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(checked ? p.primary : p.surfaceContainerHigh);
            canvas.drawRoundRect(rect, r, r, paint);
            if (!checked) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(getContext(), 2));
                paint.setColor(p.outline);
                rect.inset(dp(getContext(), 1), dp(getContext(), 1));
                canvas.drawRoundRect(rect, r, r, paint);
                paint.setStyle(Paint.Style.FILL);
            }
            float knob = checked ? r - dp(getContext(), 4) : r - dp(getContext(), 8);
            boolean on = checked != isRtl(this); // knob sits at the end when checked
            float cx = on ? w - r : r;
            paint.setColor(checked ? p.onPrimary : p.outline);
            canvas.drawCircle(cx, h / 2f, knob, paint);
        }
    }

    /** Thin rounded progress bar (0..1000), or a moving segment when indeterminate. */
    public static final class Bar extends View {
        private int progress;
        private boolean indeterminate;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int color;
        private int track;

        public Bar(Context c) {
            super(c);
            Palette p = pal(c);
            color = p.primary;
            track = p.dark ? 0x33FFFFFF : 0x1F000000;
            setLayoutParams(lp(MATCH, dp(c, 6)));
        }

        public void setColors(int color, int track) {
            this.color = color;
            this.track = track;
            invalidate();
        }

        public void setProgress(int permille) {
            progress = Math.max(0, Math.min(1000, permille));
            indeterminate = false;
            invalidate();
        }

        public void setIndeterminate(boolean v) {
            indeterminate = v;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float r = h / 2f;
            paint.setColor(track);
            rect.set(0, 0, w, h);
            canvas.drawRoundRect(rect, r, r, paint);
            paint.setColor(color);
            if (indeterminate) {
                long t = android.os.SystemClock.uptimeMillis() % 1400;
                float pos = t / 1400f;
                float seg = w * 0.3f;
                float x = -seg + (w + seg) * pos;
                if (isRtl(this)) x = w - seg - x;
                rect.set(Math.max(0, x), 0, Math.min(w, x + seg), h);
                canvas.drawRoundRect(rect, r, r, paint);
                postInvalidateDelayed(16);
            } else if (progress > 0) {
                float len = Math.max(h, w * progress / 1000f);
                if (isRtl(this)) rect.set(w - len, 0, w, h);
                else rect.set(0, 0, len, h);
                canvas.drawRoundRect(rect, r, r, paint);
            }
        }
    }

    // ------------------------------------------------------------------ dialogs / sheets

    /** A themed dialog (bottom sheet on phones) with a title and content. */
    public static Dialog sheet(Activity a, CharSequence title, View content) {
        Palette p = pal(a);
        final Dialog d = new Dialog(a);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = vbox(a);
        pad(root, 0, 8, 0, 8);
        View handle = new View(a);
        setBg(handle, rounded(a, p.outlineVariant, 2));
        LinearLayout.LayoutParams hp = lp(dp(a, 32), dp(a, 4));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.bottomMargin = dp(a, 8);
        root.addView(handle, hp);
        if (title != null) {
            TextView t = title(a, title);
            pad(t, 24, 8, 24, 12);
            root.addView(t);
        }
        root.addView(content, lp(MATCH, WRAP));
        d.setContentView(root);
        L.applyDirection(root);
        Window w = d.getWindow();
        if (w != null) {
            boolean wide = a.getResources().getConfiguration().smallestScreenWidthDp >= 600;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(p.surfaceContainer);
            float r = dp(a, 28);
            bg.setCornerRadii(wide ? new float[]{r, r, r, r, r, r, r, r} : new float[]{r, r, r, r, 0, 0, 0, 0});
            w.setBackgroundDrawable(bg);
            w.setGravity(wide ? Gravity.CENTER : Gravity.BOTTOM);
            w.setLayout(wide ? dp(a, 560) : MATCH, WRAP);
            w.setWindowAnimations(android.R.style.Animation_InputMethod);
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            w.setDimAmount(0.4f);
        }
        return d;
    }

    /** Row of dialog buttons aligned to the end. */
    public static LinearLayout buttonRow(Context c, View... buttons) {
        LinearLayout row = hbox(c);
        row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        pad(row, 16, 8, 16, 8);
        for (View b : buttons) {
            LinearLayout.LayoutParams lp = lp(WRAP, WRAP);
            marginStart(lp, dp(c, 8));
            row.addView(b, lp);
        }
        return row;
    }

    public interface TextResult {
        void onText(String text);
    }

    /** Message dialog whose text can be selected and copied (errors). */
    public static void message(final Activity a, CharSequence title, final String msg) {
        if (a.isFinishing()) return;
        LinearLayout box = vbox(a);
        TextView t = text(a, msg, 14, pal(a).onSurfaceVariant);
        t.setTextIsSelectable(true);
        pad(t, 24, 0, 24, 8);
        ScrollView sv = new ScrollView(a);
        sv.addView(t);
        box.addView(sv, lp(MATCH, WRAP));
        final Dialog[] d = new Dialog[1];
        box.addView(buttonRow(a,
                button(a, L.s(R.string.copy), BTN_TEXT, v -> copy(a, msg)),
                button(a, L.s(R.string.close), BTN_TEXT, v -> d[0].dismiss())));
        d[0] = sheet(a, title, box);
        d[0].show();
    }

    public static void confirm(Activity a, CharSequence title, CharSequence msg, String ok, final Runnable onOk) {
        LinearLayout box = vbox(a);
        if (msg != null) {
            TextView t = body(a, msg);
            pad(t, 24, 0, 24, 8);
            box.addView(t);
        }
        final Dialog[] d = new Dialog[1];
        box.addView(buttonRow(a,
                button(a, L.s(R.string.cancel), BTN_TEXT, v -> d[0].dismiss()),
                button(a, ok, BTN_FILLED, v -> {
                    d[0].dismiss();
                    onOk.run();
                })));
        d[0] = sheet(a, title, box);
        d[0].show();
    }

    public interface FieldAction {
        void run(EditText field);
    }

    /** Text input dialog; {@code extraLabel} adds a third button acting on the field ("Random"). */
    public static void prompt(Activity a, CharSequence title, String initial, String hint, int inputType,
                              String extraLabel, final FieldAction extra, final TextResult ok) {
        LinearLayout box = vbox(a);
        final EditText e = field(a, hint);
        if (inputType != 0) e.setInputType(inputType);
        if (initial != null) {
            e.setText(initial);
            e.setSelection(e.getText().length());
        }
        box.addView(e, lpm(a, MATCH, WRAP, 24, 0, 24, 8));
        final Dialog[] d = new Dialog[1];
        LinearLayout row = buttonRow(a,
                button(a, L.s(R.string.cancel), BTN_TEXT, v -> d[0].dismiss()),
                button(a, L.s(R.string.ok), BTN_FILLED, v -> {
                    d[0].dismiss();
                    ok.onText(e.getText().toString());
                }));
        if (extraLabel != null && extra != null) {
            row.addView(button(a, extraLabel, BTN_TEXT, v -> extra.run(e)), 0);
            row.addView(flex(a), 1);
        }
        box.addView(row);
        d[0] = sheet(a, title, box);
        if (d[0].getWindow() != null) {
            d[0].getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        d[0].show();
        e.requestFocus();
    }

    public interface Choice {
        void onChoice(int index);
    }

    /** Single-choice list dialog. */
    public static void choose(Activity a, CharSequence title, String[] labels, int selected, final Choice cb) {
        Palette p = pal(a);
        LinearLayout box = vbox(a);
        final Dialog[] d = new Dialog[1];
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            LinearLayout row = hbox(a);
            pad(row, 24, 14, 24, 14);
            ImageView mark = icon(a, R.drawable.ic_check, p.primary, 22);
            mark.setVisibility(i == selected ? View.VISIBLE : View.INVISIBLE);
            TextView t = text(a, labels[i], 16, p.onSurface);
            row.addView(t, lp(0, WRAP, 1f));
            row.addView(mark);
            clickable(row, Color.TRANSPARENT, 0, v -> {
                d[0].dismiss();
                cb.onChoice(idx);
            });
            box.addView(row, lp(MATCH, WRAP));
        }
        box.addView(space(a, 8));
        d[0] = sheet(a, title, box);
        d[0].show();
    }

    // ------------------------------------------------------------------ misc

    public static void copy(Context c, String text) {
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("LocalSend", text));
            toast(c, L.s(R.string.copied));
        }
    }

    public static void toast(Context c, CharSequence s) {
        Toast.makeText(c, s, Toast.LENGTH_SHORT).show();
    }

    /** "14:05" today, "Mon" this week, else a short date. */
    public static String time(Context c, long t) {
        if (t <= 0) return "";
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(t);
        if (now.get(Calendar.YEAR) == then.get(Calendar.YEAR)
                && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)) {
            return android.text.format.DateFormat.getTimeFormat(c).format(new Date(t));
        }
        if (System.currentTimeMillis() - t < 6L * 24 * 3600 * 1000) {
            return new java.text.SimpleDateFormat("EEE", L.locale()).format(new Date(t));
        }
        return DateFormat.getDateInstance(DateFormat.SHORT, L.locale()).format(new Date(t));
    }

    public static String size(long bytes) {
        return bytes < 0 ? "" : RateMeter.formatBytes(bytes);
    }
}
