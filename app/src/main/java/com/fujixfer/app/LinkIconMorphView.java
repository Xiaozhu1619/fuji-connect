package com.fujixfer.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** The glyph stays sharp while soft waves expand behind it. Only camera events advance the stages. */
public final class LinkIconMorphView extends View {
    private static final long WAVE_PERIOD_MS = 11200L;
    private final ConnectionRipples ripples;
    private final float glyphUnit;
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path bluetooth = new Path();
    private final Path hills = new Path();
    private final ValueAnimator waves = ValueAnimator.ofFloat(0f, 1f);
    private final ValueAnimator morph = ValueAnimator.ofFloat(0f, 1f);
    private float phase, change = 1f;
    private int stage, fromColor, color;
    // Snapshot the layers mid-morph when successive network callbacks arrive within a few frames.
    private final float[] startAlpha = {1, 0, 0, 0};
    private final float[] startScale = {1, .48f, .48f, .48f};
    private final float[] startBloom = {1, 0, 0, 0};

    private static boolean isNight(Context context) {
        return (context.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    public static int tint(int stage, boolean night) {
        switch (stage) {
            case 1: return night ? 0xFF84BFFF : 0xFF226CCB;
            case 2: return night ? 0xFF57D5CE : 0xFF007F80;
            case 3: return night ? 0xFF5CDDA2 : 0xFF087C54;
            default: return night ? 0xFFA1AEFF : 0xFF445CD3;
        }
    }

    public LinkIconMorphView(Context context) {
        super(context);
        boolean night = isNight(context);
        color = fromColor = tint(0, night);
        ripples = new ConnectionRipples(night);
        float density = getResources().getDisplayMetrics().density;
        glyphUnit = density * (getResources().getConfiguration().screenHeightDp < 690 ? 154f / 204f : 1f);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeJoin(Paint.Join.ROUND);
        line.setStrokeCap(Paint.Cap.ROUND);
        bluetooth.moveTo(-13, -14);
        bluetooth.lineTo(15, 13);
        bluetooth.lineTo(0, 27);
        bluetooth.lineTo(0, -27);
        bluetooth.lineTo(15, -13);
        bluetooth.lineTo(-13, 14);
        hills.moveTo(-23, 11);
        hills.lineTo(-9, -3);
        hills.lineTo(2, 8);
        hills.lineTo(9, 1);
        hills.lineTo(23, 14);
        waves.setDuration(WAVE_PERIOD_MS);
        waves.setRepeatCount(ValueAnimator.INFINITE);
        waves.setInterpolator(new LinearInterpolator());
        waves.addUpdateListener(a -> { phase = a.getAnimatedFraction(); invalidate(); });
        morph.setDuration(560);
        morph.setInterpolator(new LinearInterpolator());
        morph.addUpdateListener(a -> { change = a.getAnimatedFraction(); invalidate(); });
    }

    public void setStage(int next) {
        if (next == stage) return;
        morph.cancel();
        fromColor = blendedColor();
        ripples.snapshot(stage, smooth(change));
        for (int i = 0; i < 4; i++) {
            startAlpha[i] = alphaOf(i);
            startScale[i] = scaleOf(i);
            startBloom[i] = bloomOf(i);
        }
        stage = next;
        color = tint(stage, isNight(getContext()));
        if (isShown() && isLaidOut() && ValueAnimator.areAnimatorsEnabled()) {
            change = 0f;
            morph.start();
        } else {
            change = 1f;
            invalidate();
        }
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && ValueAnimator.areAnimatorsEnabled()) {
            if (!waves.isStarted()) waves.start();
        } else {
            waves.cancel();
            morph.cancel();
            change = 1f;
        }
    }

    @Override protected void onDetachedFromWindow() {
        waves.cancel();
        morph.cancel();
        super.onDetachedFromWindow();
    }

    private int blendedColor() {
        float t = smooth(change);
        return Color.rgb(mix(Color.red(fromColor), Color.red(color), t),
                mix(Color.green(fromColor), Color.green(color), t),
                mix(Color.blue(fromColor), Color.blue(color), t));
    }

    private static int mix(int a, int b, float t) {
        return Math.round(a + (b - a) * t);
    }

    @Override protected void onDraw(Canvas c) {
        float radius = Math.min(getWidth(), getHeight()) * .5f;
        if (radius <= 0f) return;
        c.save();
        c.translate(getWidth() / 2f, getHeight() / 2f);
        ripples.draw(c, radius, phase, stage, smooth(change));
        float unit = Math.min(glyphUnit, radius / 102f);
        c.scale(unit, unit);
        int ink = blendedColor();
        line.setColor(ink);
        fill.setColor(ink);

        if (change >= 1f) glyph(c, stage, 1f, 1f, 1f);
        else for (int i = 0; i < 4; i++) glyph(c, i, alphaOf(i), scaleOf(i), bloomOf(i));
        c.restore();
    }

    private float alphaOf(int i) {
        if (i != stage) return startAlpha[i] * (1f - smooth(change / .58f));
        return startAlpha[i] + (1 - startAlpha[i]) * smooth((change - .12f) / .54f);
    }

    private float scaleOf(int i) {
        float start = startScale[i];
        if (i != stage) return start + (.48f - start) * smooth(change / .58f);
        return start + (1 - start) * smooth((change - .08f) / .72f)
                + .045f * (float) Math.sin(Math.PI * smooth((change - .5f) * 2));
    }

    private float bloomOf(int i) {
        return i == stage ? startBloom[i] + (1 - startBloom[i]) * change : startBloom[i];
    }

    private void glyph(Canvas c, int kind, float alpha, float scale, float bloom) {
        if (alpha <= 0) return;
        c.save();
        c.scale(scale, scale, 0, 14);
        int a = Math.round(alpha * 255);
        line.setAlpha(a);
        fill.setAlpha(a);
        line.setStrokeWidth(5f);
        switch (kind) {
            case 0:
                c.drawPath(bluetooth, line);
                break;
            case 1:
                c.drawCircle(0, 0, 5.6f, fill);
                line.setStrokeWidth(4.8f);
                for (int i = 0; i < 2; i++) {
                    float r = 15 + i * 12;
                    // Seven 1.6 s signal pulses in one wave cycle, as in the original hotspot glyph.
                    float signal = (float) Math.cos(14 * Math.PI * phase - i * 1.35);
                    line.setAlpha(Math.round(a * (.75f + .25f * signal)));
                    c.drawArc(-r, -r, r, r, -49, 98, false, line);
                    c.drawArc(-r, -r, r, r, 131, 98, false, line);
                }
                break;
            case 2:
                c.drawCircle(0, 17.5f, 5.4f, fill);
                line.setStrokeWidth(6.2f);
                for (int i = 0; i < 3; i++) {
                    float p = smooth((bloom - .18f - i * .12f) / .54f);
                    float r = (13 + 12 * i) * (.45f + .55f * p);
                    line.setAlpha(Math.round(a * p));
                    c.drawArc(-r, 17.5f - r, r, 17.5f + r, -136, 92, false, line);
                }
                break;
            default:
                line.setStrokeWidth(4.2f);
                c.drawRoundRect(-24, -19, 24, 21, 7, 7, line);
                c.drawPath(hills, line);
                c.drawCircle(9, -8, 3.6f, fill);
                line.setStrokeWidth(3.6f);
                line.setAlpha(Math.round(a * smooth((bloom - .45f) / .55f)));
                c.drawLine(-15, -26, 15, -26, line);
        }
        c.restore();
    }

    private static float smooth(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3 - 2 * t);
    }
}

