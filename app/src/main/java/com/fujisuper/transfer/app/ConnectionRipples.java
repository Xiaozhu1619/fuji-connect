package com.fujisuper.transfer.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

/** Radial light centred on the link glyph. Shares its clock, visibility and colour transitions. */
final class ConnectionRipples {
    private static final int WAVES = 3;
    private final Paint[] ripple = new Paint[4];
    private final Paint[] light = new Paint[4];
    private final float[] previous = {1f, 0f, 0f, 0f};

    ConnectionRipples(boolean night) {
        // Sample two Gaussian profiles once: a soft crest and a wider, fainter fringe.
        // Scaling the same gradient makes the wave softer as it expands, with no offscreen blur.
        float[] stops = new float[34];
        int[] alpha = new int[stops.length];
        for (int i = 1; i < stops.length; i++) {
            float r = 1f - (stops.length - 1 - i) * .0075f;
            stops[i] = r;
            float d = r - .88f;
            alpha[i] = Math.round((night ? 1.16f : 1f)
                    * (25f * gaussian(d / .011f) + 13f * gaussian(d / .045f)));
        }
        alpha[alpha.length - 1] = 0;
        for (int i = 0; i < ripple.length; i++) {
            int rgb = LinkIconMorphView.tint(i, night) & 0x00FFFFFF;
            int[] colors = new int[stops.length];
            for (int j = 0; j < colors.length; j++) colors[j] = rgb | (alpha[j] << 24);
            ripple[i] = gradient(colors, stops);
            light[i] = gradient(new int[]{rgb | 0x19000000, rgb | 0x0F000000, rgb | 0x04000000, rgb},
                    new float[]{0, .32f, .66f, 1});
        }
    }

    private static float gaussian(float x) {
        return (float) Math.exp(-.5f * x * x);
    }

    private static Paint gradient(int[] colors, float[] stops) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        p.setShader(new RadialGradient(0, 0, 1, colors, stops, Shader.TileMode.CLAMP));
        return p;
    }

    // Keep the composite colour when a new stage arrives while the last one is still fading.
    void snapshot(int stage, float mix) {
        for (int i = 0; i < previous.length; i++) previous[i] *= 1f - mix;
        previous[stage] += mix;
    }

    void draw(Canvas canvas, float radius, float phase, int stage, float mix) {
        for (int i = 0; i < ripple.length; i++) {
            float weight = previous[i] * (1f - mix) + (i == stage ? mix : 0f);
            if (weight <= 0f) continue;
            drawLayer(canvas, light[i], radius, weight);
            for (int j = 0; j < WAVES; j++) {
                float p = (phase + .08f + (float) j / WAVES) % 1f;
                float travel = p + .12f * p * (1f - p);
                float extent = radius * (.27f + .73f * travel);
                float opacity = smooth(p / .19f) * smooth((1f - p) / .65f);
                drawLayer(canvas, ripple[i], extent, weight * opacity);
            }
        }
    }

    private static float smooth(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3f - 2f * t);
    }

    private static void drawLayer(Canvas c, Paint paint, float radius, float strength) {
        paint.setAlpha(Math.round(255 * strength));
        c.save();
        c.scale(radius, radius);
        c.drawCircle(0, 0, 1f, paint);
        c.restore();
    }
}
