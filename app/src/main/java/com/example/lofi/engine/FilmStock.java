package com.example.lofi.engine;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Bir film stokunun efekt parametreleri.
 * Değerler, referans uygulamanin FilmEngine/FilmStock siniflarinin
 * statik dekompilasyonundan gelen mantikla kurgulanmistir.
 */
public final class FilmStock {

    public enum Rolloff { SOFT, WARM, NEUTRAL, AIRY, BRIGHT, GLOW, PASTEL }
    public enum Curve { SOFT, CREAMY, CLEAN, CRISP, PUNCHY, HARD, MUTED, NOIR, FLAT }

    public final String id;
    public final String name;
    public final String description;
    public final int iso;
    public final boolean mono;

    public final float strength;
    public final float exposureEv;
    public final float contrast;
    public final float blackLift;
    public final float fade;
    public final float sat;
    public final float vib;
    public final float sharp;
    public final float grain;
    public final float grainSize;
    public final float grainChroma;
    public final float halation;
    public final float bloom;
    public final float vignette;
    public final float temp;
    public final float tint;

    public final int[] shadowTone;
    public final float[] colorSep;
    public final float[][] hueMix;
    public final Rolloff rolloff;
    public final Curve curve;

    public FilmStock(String id, String name, String description, int iso, boolean mono,
                     float strength, float exposureEv, float contrast, float blackLift,
                     float fade, float sat, float vib, float sharp, float grain,
                     float grainSize, float grainChroma, float halation, float bloom,
                     float vignette, float temp, float tint, int[] shadowTone,
                     float[] colorSep, float[][] hueMix, Rolloff rolloff, Curve curve) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.iso = iso;
        this.mono = mono;
        this.strength = strength;
        this.exposureEv = exposureEv;
        this.contrast = contrast;
        this.blackLift = blackLift;
        this.fade = fade;
        this.sat = sat;
        this.vib = vib;
        this.sharp = sharp;
        this.grain = grain;
        this.grainSize = grainSize;
        this.grainChroma = grainChroma;
        this.halation = halation;
        this.bloom = bloom;
        this.vignette = vignette;
        this.temp = temp;
        this.tint = tint;
        this.shadowTone = shadowTone.clone();
        this.colorSep = colorSep.clone();
        this.hueMix = new float[3][3];
        for (int i = 0; i < 3; i++) System.arraycopy(hueMix[i], 0, this.hueMix[i], 0, 3);
        this.rolloff = rolloff;
        this.curve = curve;
    }

    private static float[] sep(float r, float g, float b) { return new float[]{r, g, b}; }
    private static float[][] noHue() {
        return new float[][]{{1f, 0f, 0f}, {0f, 1f, 0f}, {0f, 0f, 1f}};
    }

    /**
     * Gerçek bir hue-rotasyon matrisi: her satırın toplamı 1'dir,
     * yani parlaklık korunur, sadece renk tonu döner.
     * (Önceki sürümde satır toplamı ~3 olduğu için görüntü beyaza kırpılıyordu.)
     */
    private static float[][] hue(float degrees) {
        double a = Math.toRadians(degrees);
        float c = (float) Math.cos(a);
        float s = (float) Math.sin(a);
        float t = (1f - c) / 3f;
        float k = s / (float) Math.sqrt(3.0);
        float diag = t + c;
        float minus = t - k;
        float plus = t + k;
        return new float[][]{
            {diag, minus, plus},
            {plus, diag, minus},
            {minus, plus, diag}
        };
    }
    private static int[] shadow(int r, int g, int b) { return new int[]{r, g, b}; }

    public static final FilmStock[] ALL = {
        new FilmStock("portrait400", "Portrait 400", "Warm · soft skin", 400, false,
            88, 0f, -4f, 4f, 12f, 6f, 14f, 6f, 16f, 1.2f, 0.15f,
            20f, 16f, 18f, 12f, 4f, shadow(32, 24, 26),
            sep(1.04f, 1f, 0.96f), noHue(), Rolloff.WARM, Curve.SOFT),

        new FilmStock("sunny200", "Sunny 200", "Golden · nostalgic", 200, false,
            92, 0.35f, 10f, 2f, 22f, 12f, 10f, 10f, 14f, 1.3f, 0.2f,
            28f, 22f, 24f, 22f, -4f, shadow(38, 28, 18),
            sep(1.05f, 1f, 0.93f), hue(8f), Rolloff.BRIGHT, Curve.CREAMY),

        new FilmStock("tungsten800", "Tungsten 800", "Cool night · red glow", 800, false,
            96, 0.2f, 16f, 8f, 8f, 4f, 8f, 14f, 36f, 1.6f, 0.35f,
            48f, 36f, 30f, -26f, 10f, shadow(20, 16, 30),
            sep(1.06f, 0.98f, 1.02f), hue(-12f), Rolloff.GLOW, Curve.PUNCHY),

        new FilmStock("mono400", "Mono 400", "Classic B&W · grain", 400, true,
            94, 0f, 18f, 6f, 6f, 0f, 0f, 20f, 40f, 1.5f, 0f,
            12f, 8f, 26f, 0f, 0f, shadow(10, 10, 10),
            sep(1f, 1f, 1f), noHue(), Rolloff.NEUTRAL, Curve.HARD),

        new FilmStock("vivid100", "Vivid 100", "Saturated · deep blue", 100, false,
            90, -0.2f, 20f, 0f, 4f, 28f, 20f, 16f, 10f, 1f, 0.1f,
            10f, 12f, 16f, -6f, -6f, shadow(12, 18, 30),
            sep(1.04f, 1f, 1.02f), hue(16f), Rolloff.AIRY, Curve.CRISP),

        new FilmStock("chrome64", "Chrome 64", "Rich reds · slide", 64, false,
            94, 0.1f, 26f, 0f, 2f, 18f, 12f, 24f, 12f, 1.1f, 0.2f,
            16f, 14f, 18f, 8f, -2f, shadow(16, 12, 14),
            sep(1.07f, 1f, 0.95f), hue(-8f), Rolloff.BRIGHT, Curve.PUNCHY),

        new FilmStock("street400", "Street 400", "Green shadows · grit", 400, false,
            96, -0.1f, 24f, 10f, 10f, 8f, 6f, 28f, 44f, 1.8f, 0.3f,
            18f, 10f, 32f, -4f, -8f, shadow(16, 30, 18),
            sep(0.98f, 1.04f, 0.98f), hue(10f), Rolloff.NEUTRAL, Curve.HARD),

        new FilmStock("pastel400", "Pastel 400", "Airy · mint & cyan", 400, false,
            86, 0.25f, -10f, 14f, 30f, -6f, 6f, -20f, 12f, 1.2f, 0.15f,
            16f, 20f, 14f, 4f, 8f, shadow(46, 48, 46),
            sep(0.98f, 1.02f, 1.04f), hue(-6f), Rolloff.PASTEL, Curve.MUTED)
    };

    /** Lite sürümünde açık olan dört stok. */
    public static final FilmStock[] LITE = {ALL[0], ALL[1], ALL[2], ALL[3]};

    /** Saf 3B LUT uygulamak için nötr taban (efekt katmanları kapalı). */
    public static final FilmStock NEUTRAL = new FilmStock(
            "neutral", "Neutral", "3B LUT tabanı", 400, false,
            100, 0, 0, 0, 0, 0, 0, 0, 0, 1.2f, 0, 0, 0, 0, 0, 0,
            shadow(0, 0, 0), sep(1f, 1f, 1f), noHue(), Rolloff.NEUTRAL, Curve.FLAT);

    public static FilmStock byId(String id) {
        for (FilmStock s : ALL) if (s.id.equals(id)) return s;
        return ALL[0];
    }

    /** XMP'den üretilmiş JSON katalog kaydından FilmStock oluşturur. */
    public static FilmStock fromJson(JSONObject o) {
        JSONArray sh = o.optJSONArray("shadowTone");
        int[] shadow = sh == null ? new int[]{20, 20, 20}
                : new int[]{sh.optInt(0, 20), sh.optInt(1, 20), sh.optInt(2, 20)};
        JSONArray cs = o.optJSONArray("colorSep");
        float[] sep = cs == null ? new float[]{1f, 1f, 1f}
                : new float[]{(float) cs.optDouble(0, 1), (float) cs.optDouble(1, 1), (float) cs.optDouble(2, 1)};
        float[][] hue = noHue();

        Rolloff rolloff = parseRolloff(o.optString("rolloff", "NEUTRAL"));
        Curve curve = parseCurve(o.optString("curve", "CREAMY"));

        return new FilmStock(
                o.optString("id", "preset"),
                o.optString("name", "Preset"),
                o.optString("description", ""),
                o.optInt("iso", 400),
                o.optBoolean("mono", false),
                (float) o.optDouble("strength", 100),
                (float) o.optDouble("exposureEv", 0),
                (float) o.optDouble("contrast", 0),
                (float) o.optDouble("blackLift", 0),
                (float) o.optDouble("fade", 0),
                (float) o.optDouble("sat", 0),
                (float) o.optDouble("vib", 0),
                (float) o.optDouble("sharp", 0),
                (float) o.optDouble("grain", 0),
                (float) o.optDouble("grainSize", 1.2),
                (float) o.optDouble("grainChroma", 0.1),
                (float) o.optDouble("halation", 10),
                (float) o.optDouble("bloom", 0),
                (float) o.optDouble("vignette", 12),
                (float) o.optDouble("temp", 0),
                (float) o.optDouble("tint", 0),
                shadow, sep, hue, rolloff, curve);
    }

    private static Rolloff parseRolloff(String s) {
        try { return Rolloff.valueOf(s); } catch (Exception e) { return Rolloff.NEUTRAL; }
    }

    private static Curve parseCurve(String s) {
        try { return Curve.valueOf(s); } catch (Exception e) { return Curve.CREAMY; }
    }
}
