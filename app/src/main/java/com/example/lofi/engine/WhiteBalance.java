package com.example.lofi.engine;

/** Küçük önizlemeden R/G/B kazançlarını tahmin edip uygular. */
public final class WhiteBalance {

    private static final float MIN_GAIN = 0.75f;
    private static final float MAX_GAIN = 1.35f;
    private static final float STRENGTH = 0.8f;

    private WhiteBalance() {}

    private static float gain(double ratio, float strength) {
        return (float) Math.max(MIN_GAIN, Math.min(MAX_GAIN, ((ratio - 1.0) * strength) + 1.0));
    }

    /**
     * Önizleme piksellerinden (ARGB_8888) kazançları hesaplar.
     * Çok koyu, çok parlak ve çok renkli pikseller hariç tutulur;
     * nötr gri piksellerden yeterince varsa ağırlık onlara verilir.
     */
    public static float[] gains(int[] px, int count) {
        double sr = 0, sg = 0, sb = 0;          // tüm geçerli pikseller
        double nr = 0, ng = 0, nb = 0;          // nötr pikseller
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
            valid++;

            if (max - min < max * 0.3f) {
                nr += r; ng += g; nb += b;
                neutral++;
            }
        }

        if (neutral >= count / 20 && neutral > 0) {
            double avg = (nr + ng + nb) / 3.0;
            return new float[]{gain(avg / nr, STRENGTH), gain(avg / ng, STRENGTH), gain(avg / nb, STRENGTH)};
        }
        if (valid <= 0) return new float[]{1f, 1f, 1f};

        double avg = (sr + sg + sb) / 3.0;
        return new float[]{gain(avg / sr, 0.36f), gain(avg / sg, 0.36f), gain(avg / sb, 0.36f)};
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
