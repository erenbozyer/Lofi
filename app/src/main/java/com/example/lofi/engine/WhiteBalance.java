package com.example.lofi.engine;

/** Küçük önizlemeden R/G/B kazançlarını tahmin edip uygular. */
public final class WhiteBalance {

    private static final float MIN_GAIN = 0.75f;
    private static final float MAX_GAIN = 1.15f;
    private static final float STRENGTH = 0.5f;
    private static final float FALLBACK_STRENGTH = 0.36f;

    /** Koyu sahnede ikinci WB kazancını 1'e yaklaştıran sahne parlaklığı aralığı. */
    private static final float DARK_SCENE_LUMA_LOW = 45f;
    private static final float DARK_SCENE_LUMA_HIGH = 105f;
    /** Koyu sahnede kazanç gücünün inebileceği alt sınır (1 = tam güç). */
    private static final float DARK_SCENE_GAIN_FLOOR = 0.45f;

    private WhiteBalance() {}

    private static float gain(double ratio, float strength) {
        return (float) Math.max(MIN_GAIN, Math.min(MAX_GAIN, ((ratio - 1.0) * strength) + 1.0));
    }

    /** Sahne ortalaması koyulaştıkça kazanç gücünü 1'e (etkisiz) yaklaştırır. */
    private static float sceneDamp(float meanLuma) {
        if (meanLuma >= DARK_SCENE_LUMA_HIGH) return 1f;
        if (meanLuma <= DARK_SCENE_LUMA_LOW) return DARK_SCENE_GAIN_FLOOR;
        float t = (meanLuma - DARK_SCENE_LUMA_LOW) / (DARK_SCENE_LUMA_HIGH - DARK_SCENE_LUMA_LOW);
        return DARK_SCENE_GAIN_FLOOR + (1f - DARK_SCENE_GAIN_FLOOR) * t;
    }

    /**
     * Önizleme piksellerinden (ARGB_8888) kazançları hesaplar.
     * Çok koyu, çok parlak ve çok renkli pikseller hariç tutulur;
     * nötr gri piksellerden yeterince varsa ağırlık onlara verilir.
     */
    public static float[] gains(int[] px, int count) {
        double sr = 0, sg = 0, sb = 0;          // tüm geçerli pikseller
        double nr = 0, ng = 0, nb = 0;          // nötr pikseller
        double sluma = 0;                       // geçerli piksellerin luma toplamı
        int valid = 0, neutral = 0;

        for (int i = 0; i < count; i++) {
            int p = px[i];
            int r = (p >> 16) & 255;
            int g = (p >> 8) & 255;
            int b = p & 255;

            int luma = (r * 77 + g * 150 + b * 29) >> 8;
            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            if (luma < 35 || max > 245) continue;

            sr += r; sg += g; sb += b;
            sluma += luma;
            valid++;

            if (max - min < max * 0.3f) {
                nr += r; ng += g; nb += b;
                neutral++;
            }
        }

        final float damp = sceneDamp(valid > 0 ? (float) (sluma / valid) : 128f);
        if (neutral >= count / 20 && neutral > 0) {
            double avg = (nr + ng + nb) / 3.0;
            float strength = STRENGTH * damp;
            return new float[]{gain(avg / nr, strength), gain(avg / ng, strength), gain(avg / nb, strength)};
        }
        if (valid <= 0) return new float[]{1f, 1f, 1f};

        double avg = (sr + sg + sb) / 3.0;
        float strength = FALLBACK_STRENGTH * damp;
        return new float[]{gain(avg / sr, strength), gain(avg / sg, strength), gain(avg / sb, strength)};
    }

    /** Kazançlar etkisiz (1,1,1) ise true. */
    public static boolean isIdentity(float[] g) {
        return g[0] == 1f && g[1] == 1f && g[2] == 1f;
    }

    /**
     * 0..255 kanal değerlerini kazanca eşleyen 768 elemanlı tablo üretir.
     * Aynı yuvarlama kuralı {@link #apply} ile birebir aynıdır.
     */
    public static int[] lut(float[] g) {
        int[] t = new int[768];
        for (int c = 0; c < 256; c++) {
            t[c] = channel((int) (c * g[0] + 0.5f));
            t[256 + c] = channel((int) (c * g[1] + 0.5f));
            t[512 + c] = channel((int) (c * g[2] + 0.5f));
        }
        return t;
    }

    /** Kazanç tablosunu bir int[] ARGB satırına uygular. */
    public static void applyLut(int[] px, int offset, int count, int[] lut) {
        for (int i = offset; i < offset + count; i++) {
            int p = px[i];
            px[i] = (p & 0xFF000000)
                    | (lut[(p >> 16) & 255] << 16)
                    | (lut[256 + ((p >> 8) & 255)] << 8)
                    | lut[512 + (p & 255)];
        }
    }

    private static int channel(int v) {
        return v > 255 ? 255 : (v < 0 ? 0 : v);
    }

    /** Kazançları bir int[] ARGB satırına uygular. */
    public static void apply(int[] px, int offset, int count, float[] g) {
        if (g[0] == 1f && g[1] == 1f && g[2] == 1f) return;
        for (int i = offset; i < offset + count; i++) {
            int p = px[i];
            int r = Math.min(255, (int) (((p >> 16) & 255) * g[0] + 0.5f));
            int gr = Math.min(255, (int) (((p >> 8) & 255) * g[1] + 0.5f));
            int b = Math.min(255, (int) ((p & 255) * g[2] + 0.5f));
            px[i] = (p & 0xFF000000) | (r << 16) | (gr << 8) | b;
        }
    }
}
