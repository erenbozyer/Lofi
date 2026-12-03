package com.example.lofi.engine;

/** Deterministik value noise — aynı tohum her zaman aynı greni üretir. */
public final class Noise {

    private Noise() {}

    public static float hash(int x, int y, int seed) {
        int h = (x * 374761393) + (y * 668265263) + (seed * 1274126177);
        h = (h ^ (h >>> 13)) * 1103515245;
        return ((h ^ (h >>> 16)) & 16777215) / 8388607.0f - 1.0f;
    }

    public static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - edge0) / (edge1 - edge0)));
        return t * t * (3f - 2f * t);
    }

    /** 2B value noise, bilinear + smoothstep enterpolasyon. */
    public static float value(float px, float py, float cell, int seed) {
        float fx = px / cell;
        float fy = py / cell;
        int x0 = (int) Math.floor(fx);
        int y0 = (int) Math.floor(fy);
        float tx = fx - x0;
        float ty = fy - y0;
        float sx = tx * tx * (3f - 2f * tx);
        float sy = ty * ty * (3f - 2f * ty);

        float h00 = hash(x0, y0, seed);
        float h10 = hash(x0 + 1, y0, seed);
        float h01 = hash(x0, y0 + 1, seed);
        float h11 = hash(x0 + 1, y0 + 1, seed);

        return (h10 - h00) * sx + h00
             + (h01 - h00) * sy
             + ((h00 - h10 - h01 + h11) * sx * sy);
    }

    /** 1B Catmull-Rom tablosu (referanstaki table1d/sample1d çifti). */
    public static float[] table1d(java.util.Random random, int size) {
        float[] t = new float[size + 3];
        for (int i = 0; i < t.length; i++) t[i] = random.nextFloat() * 2f - 1f;
        return t;
    }

    public static float sample1d(float[] t, float x) {
        float p = Math.max(0f, Math.min(1f, x)) * (t.length - 3);
        int i = (int) p;
        float f = p - i;
        float a = t[i], b = t[i + 1], c = t[i + 2], d = t[Math.min(i + 3, t.length - 1)];
        return ((b * 2f) + ((-a + c) * f)
                + (((a * 2f) - (5f * b) + (4f * c) - d) * f * f)
                + (((-a + (b * 3f) - (c * 3f) + d) * f * f * f))) * 0.5f;
    }
}
