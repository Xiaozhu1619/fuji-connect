package com.fujisuper.transfer.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fujisuper.transfer.R;

/** Small UI toolkit: Material 3 shapes with Apple-like whitespace, light/dark tokens, framework views only. */
public final class Ui {
    private Ui() {}

    public static int PAPER = Color.parseColor("#F6F5F2");
    public static int PAPER_DIM = Color.parseColor("#ECEBE6");
    public static int INK = Color.parseColor("#1A1B1D");
    public static int MUTED = Color.parseColor("#65686E");
    public static int FAINT = Color.parseColor("#9B9DA3");
    public static int LINE = Color.parseColor("#E4E2DC");
    public static int CARD = Color.parseColor("#FFFFFF");
    public static int TILE = Color.parseColor("#E7E5DF");
    public static int ACCENT = Color.parseColor("#229A55");
    public static int RED = Color.parseColor("#D63A2C");
    public static int BTN_BG = Color.parseColor("#1A1B1D");
    public static int BTN_FG = Color.WHITE;
    public static int RING_TRACK = Color.parseColor("#E3E1DB");
    public static int DANGER = Color.parseColor("#B3261E");
    public static final int LIVE_BG = Color.parseColor("#050505");

    public static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    public static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    public static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    public static final Typeface BLACK = Typeface.create("sans-serif-black", Typeface.NORMAL);

    public static boolean isNight(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Refresh semantic palette from values/ and values-night/ resources (pure UI colors). */
    public static void syncPalette(Context c) {
        PAPER = c.getColor(R.color.paper);
        PAPER_DIM = c.getColor(R.color.paper_dim);
        CARD = c.getColor(R.color.card);
        INK = c.getColor(R.color.ink);
        MUTED = c.getColor(R.color.ink2);
        FAINT = c.getColor(R.color.ink3);
        LINE = c.getColor(R.color.line);
        TILE = c.getColor(R.color.tile);
        RED = c.getColor(R.color.accent_red);
        ACCENT = c.getColor(R.color.success);
        BTN_BG = c.getColor(R.color.primary_btn_bg);
        BTN_FG = c.getColor(R.color.primary_btn_fg);
        RING_TRACK = c.getColor(R.color.ring_track);
        DANGER = isNight(c) ? Color.parseColor("#FF8A7A") : Color.parseColor("#B3261E");
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static TextView text(Context c, CharSequence s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView tracking(TextView t, float em) {
        t.setLetterSpacing(em);
        return t;
    }

    public static TextView overline(Context c, String s, int color) {
        TextView t = text(c, s, 10.5f, color, MEDIUM);
        t.setLetterSpacing(0.2f);
        t.setAllCaps(false);
        return t;
    }

    public static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable bgStroke(int color, int strokeColor, float strokeDp, float radiusDp, Context c) {
        GradientDrawable g = bg(color, radiusDp, c);
        g.setStroke(dp(c, strokeDp), strokeColor);
        return g;
    }

    public static Drawable ripple(Drawable content, int rippleColor) {
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, null);
    }

    public static View line(Context c, int color) {
        View v = new View(c);
        v.setBackgroundColor(color);
        return v;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpMargins(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static void margins(View v, int l, int t, int r, int b) {
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (raw instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) raw).setMargins(l, t, r, b);
        } else if (raw instanceof ViewGroup.MarginLayoutParams) {
            ((ViewGroup.MarginLayoutParams) raw).setMargins(l, t, r, b);
        }
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static View space(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, hDp)));
        return v;
    }

    public static TextView textButton(Context c, String label, float sp, int color, Typeface tf) {
        TextView t = text(c, label, sp, color, tf);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        t.setBackground(ripple(bg(Color.TRANSPARENT, 20, c), 0x1F888888));
        return t;
    }

    /** Circular tinted icon button (44dp touch target). */
    public static ImageView iconButton(Context c, int drawableRes, int tintColor, boolean onSurface) {
        ImageView iv = new ImageView(c);
        iv.setImageResource(drawableRes);
        iv.setColorFilter(tintColor);
        int pad = dp(c, 10);
        iv.setPadding(pad, pad, pad, pad);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int bgColor = onSurface ? PAPER_DIM : Color.TRANSPARENT;
        iv.setBackground(ripple(bg(bgColor, 100, c), 0x24888888));
        return iv;
    }

    public static Bitmap decode(byte[] jpeg, int maxSide) {
        if (jpeg == null || jpeg.length == 0) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int sample = 1;
            int big = Math.max(bounds.outWidth, bounds.outHeight);
            while (maxSide > 0 && big / (sample * 2) >= maxSide) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, opts);
        } catch (OutOfMemoryError | RuntimeException e) {
            return null;
        }
    }
}
