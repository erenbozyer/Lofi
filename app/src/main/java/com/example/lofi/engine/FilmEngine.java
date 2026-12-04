package com.example.lofi.engine;

/**
 * Film efekt motoru — saf CPU, piksel başına işlem.
 *
 * Kurulum (constructor): 256 elemanlı ton LUT'u, sıcaklık/tint, doygunluk,
 * gren, halation ve bloom için düşük çözünürlüklü bulanık haritalar bir kez üretilir.
 * processRow(): her satırı sırayla işler; sadece tablo lookup + bilinear yapar.
 */
public final class FilmEngine {

    private static final float[] S2L = new float[257];
    static {
        for (int i = 0; i <= 256; i++) {
            float c = i / 255f;
            S2L[i] = c <= 0.04045f ? c / 12.92f : (float) Math.pow((c + 0.055) / 1.055, 2.4);
        }
    }

    private static float srgbToLin(float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        float x = v * 255f;
        int i = (int) x;
        return S2L[i] + (S2L[i + 1] - S2L[i]) * (x - i);
    }

    private static float linToSrgb(float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        return v <= 0.0031308f ? v * 12.92f : (float) (Math.pow(v, 1 / 2.4) * 1.055 - 0.055);
    }

    private static float luma(float r, float g, float b) {
        return r * 0.2126f + g * 0.7152f + b * 0.0722f;
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }
    private static int clampI(int v, int max) { return v < 0 ? 0 : (v >= max ? max - 1 : v); }

    private static int to8(float v) {
        int i = (int) (v * 255f + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static float sCurve(float x, float strength) {
        float p = strength + 1f;
        if (x < 0.5f) return (float) Math.pow(x * 2f, p) * 0.5f;
        return 1f - (float) Math.pow((1f - x) * 2f, p) * 0.5f;
    }

    private static float bilinear(float[] m, int w, int h, float x, float y) {
        x = Math.max(0f, Math.min(w - 1f, x));
        y = Math.max(0f, Math.min(h - 1f, y));
        int x0 = (int) x, y0 = (int) y;
        int x1 = Math.min(x0 + 1, w - 1), y1 = Math.min(y0 + 1, h - 1);
        float fx = x - x0, fy = y - y0;
        float a = m[y0 * w + x0], b = m[y0 * w + x1];
        float c = m[y1 * w + x0], d = m[y1 * w + x1];
        return (b - a) * fx + a + (c - a) * fy + (a - b - c + d) * fx * fy;
    }

    private static void blurLine(float[] src, int start, int stride, int length, int radius, float[] tmp) {
        int window = radius * 2 + 1;
        float sum = 0f;
        for (int k = -radius; k <= radius; k++) sum += src[clampI(k, length) * stride + start];
        for (int i = 0; i < length; i++) {
            tmp[i] = sum / window;
            sum += src[clampI(i + radius + 1, length) * stride + start]
                 - src[clampI(i - radius, length) * stride + start];
        }
        for (int i = 0; i < length; i++) src[i * stride + start] = tmp[i];
    }

    private static void boxBlur(float[] m, int w, int h, int radius, int passes) {
        float[] tmp = new float[Math.max(w, h)];
        for (int p = 0; p < passes; p++) {
            for (int y = 0; y < h; y++) blurLine(m, y * w, 1, w, radius, tmp);
            for (int x = 0; x < w; x++) blurLine(m, x, w, h, radius, tmp);
        }
    }

    // --- kurulumdan üretilen alanlar ---
    private final FilmStock film;
    private final int width, height;
    private final int seed;
    private final float amount;
    private final float[] lut = new float[256];
    private final float[] shadow, hiTint, colorSep;
    private final boolean hasHueMix;
    private float tempR, tempB, tintG, tintRB, satMul, vib;
    private float fadeMul, fadeAdd, sharpAmt, grainAmp, grainCell, grainChroma;
    private float halAmt, bloomAmt, vigAmt;

    private final int mw, mh;
    private final float[] midLuma;
    private final int gw, gh;
    private final float[] halMap, bloomR, bloomG, bloomB;

    /** İsteğe bağlı 3B LUT: renk aşamasından sonra, gren/halation'dan önce uygulanır. */
    private volatile Lut3D lut3d;

    public void setLut3D(Lut3D lut) { this.lut3d = lut; }
    public Lut3D getLut3D() { return lut3d; }

    /**
     * @param stock  film stok
     * @param seedLong kare tohumu (roll id + frame)
     * @param w,h    hedef görüntü boyutu
     * @param thumb  1/4 örnekli ARGB önizleme dizisi
     * @param tw,th  önizleme boyutu
     */
    public FilmEngine(FilmStock stock, long seedLong, int w, int h, int[] thumb, int tw, int th) {
        this.film = stock;
        this.width = w;
        this.height = h;
        this.seed = (int) (seedLong ^ (seedLong >>> 32));
        this.amount = stock.strength / 100f;
        this.shadow = new float[3];
        for (int i = 0; i < 3; i++) shadow[i] = (stock.shadowTone[i] / 255f) * 1.3f;
        this.colorSep = stock.colorSep.clone();

        // Rolloff: omuz başlangıcı, dikliği ve eğri kayması
        float shoulder, steep, curveOffset;
        switch (stock.rolloff) {
            case WARM:    hiTint = new float[]{1f, 0.975f, 0.975f}; shoulder = 0.55f; steep = 1.4f; curveOffset = 0f;   break;
            case NEUTRAL: hiTint = new float[]{1f, 0.97f, 0.9f};   shoulder = 0.6f;  steep = 1.6f; curveOffset = 0f;   break;
            case AIRY:    hiTint = new float[]{0.98f, 1f, 1.02f};  shoulder = 0.75f; steep = 2.2f; curveOffset = 0.1f; break;
            case BRIGHT:  hiTint = new float[]{1f, 1f, 1f};        shoulder = 0.88f; steep = 3f;   curveOffset = 0f;   break;
            case GLOW:    hiTint = new float[]{1f, 1f, 1f};        shoulder = 0.97f; steep = 4f;   curveOffset = 0f;   break;
            case PASTEL:  hiTint = new float[]{1f, 0.95f, 0.9f};   shoulder = 0.7f;  steep = 2f;   curveOffset = 0f;   break;
            default:      hiTint = new float[]{1f, 0.93f, 0.82f};  shoulder = 0.6f;  steep = 1.5f; curveOffset = 0f;   break;
        }

        // Curve: gamma, gölge tabanı, S-eğrisi kuvveti, tavan
        float gamma, floor, sStrength, ceiling;
        switch (stock.curve) {
            case SOFT:   gamma = 0.95f; floor = 0.02f; sStrength = -0.12f; ceiling = 0.98f; break;
            case CREAMY: gamma = 0.82f; floor = 0.04f; sStrength = -0.22f; ceiling = 1f;    break;
            case CLEAN:  gamma = 1.02f; floor = 0f;    sStrength = 0.14f;  ceiling = 1f;    break;
            case CRISP:  gamma = 1.05f; floor = 0f;    sStrength = 0.5f;   ceiling = 1f;    break;
            case PUNCHY: gamma = 1.12f; floor = 0f;    sStrength = 0.62f;  ceiling = 1f;    break;
            case HARD:   gamma = 1f;    floor = 0.05f; sStrength = -0.05f; ceiling = 0.9f;  break;
            case MUTED:  gamma = 0.97f; floor = 0f;    sStrength = 0.32f;  ceiling = 1f;    break;
            default:     gamma = 1f;    floor = 0f;    sStrength = 0f;     ceiling = 1f;    break;
        }

        // 256 elemanlı ton LUT'u
        float sStrengthFinal = Math.max(-0.6f, sStrength + (stock.contrast / 100f) * 0.8f);
        float black = (stock.blackLift / 255f) * 0.9f;
        float exposure = (float) Math.pow(2.0, stock.exposureEv + curveOffset);
        for (int i = 0; i < 256; i++) {
            float lin = srgbToLin(i / 255f) * exposure;
            if (lin > shoulder) {
                float range = 1f - shoulder;
                lin = shoulder + range * (float) ((1.0 - Math.exp(((lin - shoulder) / range) * -steep))
                        / (1.0 - Math.exp(-steep)));
            }
            float curved = sCurve((float) Math.pow(linToSrgb(Math.min(lin, 1f)), gamma), sStrengthFinal);
            lut[i] = black + ((floor + curved * (ceiling - floor)) * (1f - black));
        }

        tempR = stock.temp * 0.003f + 1f;
        tempB = 1f - stock.temp * 0.003f;
        tintG = 1f - stock.tint * 0.0025f;
        tintRB = stock.tint * 0.0008f + 1f;
        satMul = stock.sat / 100f + 1f;
        vib = stock.vib / 100f;
        fadeMul = 1f - 0.32f * (stock.fade / 100f);
        fadeAdd = (stock.fade / 100f) * 0.17f;
        sharpAmt = Math.max(-0.85f, Math.min(0.6f, (stock.sharp / 100f) * 2.5f));
        grainAmp = (stock.grain / 100f) * 0.3f;
        grainCell = Math.max(0.6f, (stock.grainSize * Math.max(w, h)) / 1400f);
        grainChroma = stock.grainChroma;
        halAmt = (stock.halation / 100f) * 1.4f;
        bloomAmt = (stock.bloom / 100f) * 1.1f;
        vigAmt = (stock.vignette / 100f) * 1.25f;

        hasHueMix = !stock.mono && !isIdentity(stock.hueMix);

        // Keskinlik için bulanık luma haritası
        mw = Math.max(1, tw);
        mh = Math.max(1, th);
        midLuma = new float[mw * mh];
        for (int i = 0; i < mw * mh; i++) {
            int p = thumb[i];
            midLuma[i] = luma(((p >> 16) & 255) / 255f, ((p >> 8) & 255) / 255f, (p & 255) / 255f);
        }
        boxBlur(midLuma, mw, mh, Math.max(1, Math.round(Math.max(mw, mh) * 0.0025f)), 2);

        // Halation / bloom haritaları (yarım çözünürlük)
        gw = Math.max(1, tw / 2);
        gh = Math.max(1, th / 2);
        halMap = new float[gw * gh];
        bloomR = new float[gw * gh];
        bloomG = new float[gw * gh];
        bloomB = new float[gw * gh];
        for (int gy = 0; gy < gh; gy++) {
            for (int gx = 0; gx < gw; gx++) {
                float r = 0, g = 0, b = 0;
                for (int dy = 0; dy < 2; dy++) {
                    for (int dx = 0; dx < 2; dx++) {
                        int sx = Math.min(tw - 1, gx * 2 + dx);
                        int sy = Math.min(th - 1, gy * 2 + dy);
                        int p = thumb[sy * tw + sx];
                        r += S2L[(p >> 16) & 255];
                        g += S2L[(p >> 8) & 255];
                        b += S2L[p & 255];
                    }
                }
                r /= 4f; g /= 4f; b /= 4f;
                int idx = gy * gw + gx;
                float yLin = linToSrgb(luma(r, g, b));
                halMap[idx] = Noise.smoothstep(0.72f, 1f, yLin);
                float bloomGate = Noise.smoothstep(0.58f, 1f, yLin);
                bloomR[idx] = linToSrgb(r) * bloomGate;
                bloomG[idx] = linToSrgb(g) * bloomGate;
                bloomB[idx] = linToSrgb(b) * bloomGate;
            }
        }
        int maxSide = Math.max(gw, gh);
        boxBlur(halMap, gw, gh, Math.max(1, Math.round(0.012f * maxSide)), 3);
        int bloomRadius = Math.max(1, Math.round(0.035f * maxSide));
        boxBlur(bloomR, gw, gh, bloomRadius, 3);
        boxBlur(bloomG, gw, gh, bloomRadius, 3);
        boxBlur(bloomB, gw, gh, bloomRadius, 3);
    }

    private static boolean isIdentity(float[][] m) {
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++)
                if (Math.abs(m[i][j] - (i == j ? 1f : 0f)) > 1e-6f) return false;
        return true;
    }

    private float lutAt(float x) {
        float p = clamp01(x) * 255f;
        int i = (int) p;
        if (i >= 255) return lut[255];
        return lut[i] + (lut[i + 1] - lut[i]) * (p - i);
    }

    /** Bir satırı işler: src ve dst aynı dizi olabilir. */
    public void processRow(int y, int[] src, int[] dst) {
        float fy = y + 0.5f;
        float ny = fy / height;
        float midY = mh * ny - 0.5f;
        float lowY = gh * ny - 0.5f;
        float sy = (ny - 0.5f) * 2f;
        float[] lutOut = lut3d == null ? null : new float[3];

        for (int x = 0; x < width; x++) {
            int p = src[x];
            float r0 = ((p >> 16) & 255) / 255f;
            float g0 = ((p >> 8) & 255) / 255f;
            float b0 = (p & 255) / 255f;
            float nx = (x + 0.5f) / width;

            float r, g, b;
            if (film.mono) {
                float v = lutAt(0.42f * r0 + 0.46f * g0 + 0.12f * b0);
                r = g = b = v;
            } else {
                r = lut[(p >> 16) & 255] * tempR * tintRB;
                g = lut[(p >> 8) & 255] * tintG;
                b = lut[p & 255] * tempB * tintRB;

                float yv = luma(r, g, b);
                float spread = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                float sat = satMul * (vib * (1f - Math.min(1f, spread * 1.5f)) + 1f);
                if (sat < 0f) sat = 0f;
                r = (r - yv) * sat + yv;
                g = (g - yv) * sat + yv;
                b = (b - yv) * sat + yv;

                float sep = (1f - yv * 0.75f * yv) * 0.7f;
                r = r * ((colorSep[0] - 1f) * sep + 1f);
                g = g * ((colorSep[1] - 1f) * sep + 1f);
                b = b * ((colorSep[2] - 1f) * sep + 1f);

                if (hasHueMix) {
                    float[][] h = film.hueMix;
                    float nr = h[0][0] * r + h[0][1] * g + h[0][2] * b;
                    float ng = h[1][0] * r + h[1][1] * g + h[1][2] * b;
                    float nb = h[2][0] * r + h[2][1] * g + h[2][2] * b;
                    r = nr; g = ng; b = nb;
                }
            }

            // İsteğe bağlı 3B LUT (renk dönüşümü)
            if (lut3d != null) {
                lut3d.sample(clamp01(r), clamp01(g), clamp01(b), lutOut);
                r = lutOut[0];
                g = lutOut[1];
                b = lutOut[2];
            }

            // Fade
            r = r * fadeMul + fadeAdd;
            g = g * fadeMul + fadeAdd;
            b = b * fadeMul + fadeAdd;

            // Gölge ve vurgu renk tonları
            float l = clamp01(luma(r, g, b));
            if (!film.mono) {
                float sw = (1f - l) * (1f - l);
                r += shadow[0] * sw; g += shadow[1] * sw; b += shadow[2] * sw;
                float hw = l * l;
                r *= (hiTint[0] - 1f) * hw + 1f;
                g *= (hiTint[1] - 1f) * hw + 1f;
                b *= (hiTint[2] - 1f) * hw + 1f;
            }

            // Keskinleştirme (orijinal luma - bulanık luma)
            if (sharpAmt != 0f) {
                float sh = (luma(r0, g0, b0) - bilinear(midLuma, mw, mh, mw * nx - 0.5f, midY)) * sharpAmt;
                r += sh; g += sh; b += sh;
            }

            // Film greni: gölgelerde daha yoğun, iki ölçek + opsiyonel kroma
            float n = Noise.value(x, y, grainCell, seed) * 0.75f
                    + Noise.value(x, y, grainCell * 0.5f, seed + 1) * 0.45f;
            float dark = 1f - l;
            float amp = grainAmp * (1.1f * dark * (float) Math.sqrt(dark) + 0.45f + l * 0.15f);
            float grain = n * amp;
            r += grain; g += grain; b += grain;
            if (grainChroma > 0f) {
                float cell2 = grainCell * 1.3f;
                float ca = grainChroma * amp;
                r += Noise.value(x, y, cell2, seed + 11) * ca;
                g += Noise.value(x, y, cell2, seed + 12) * ca * 0.6f;
                b += Noise.value(x, y, cell2, seed + 13) * ca;
            }

            // Halation
            float gx = gw * nx - 0.5f;
            if (halAmt > 0f) {
                float h = bilinear(halMap, gw, gh, gx, lowY) * halAmt;
                if (film.mono) {
                    float m = h * 0.5f;
                    r += m; g += m; b += m;
                } else {
                    r += h;
                    g += 0.32f * h;
                    b += 0.1f * h;
                }
            }

            // Bloom (ekran birleştirme)
            if (bloomAmt > 0f) {
                float br = bilinear(bloomR, gw, gh, gx, lowY) * bloomAmt;
                float bg = bilinear(bloomG, gw, gh, gx, lowY) * bloomAmt;
                float bb = bilinear(bloomB, gw, gh, gx, lowY) * bloomAmt;
                r = 1f - (1f - clamp01(r)) * (1f - br);
                g = 1f - (1f - clamp01(g)) * (1f - bg);
                b = 1f - (1f - clamp01(b)) * (1f - bb);
            }

            // Vignette
            if (vigAmt > 0f) {
                float d = (sx2(nx) + sy * sy) * 0.5f;
                float v = 1f - vigAmt * (float) Math.pow(d, 1.3);
                r *= v; g *= v; b *= v;
            }

            // Orijinal ile karıştır
            dst[x] = 0xFF000000
                    | (to8(r0 + (r - r0) * amount) << 16)
                    | (to8(g0 + (g - g0) * amount) << 8)
                    | to8(b0 + (b - b0) * amount);
        }
    }

    private static float sx2(float nx) {
        float v = (nx - 0.5f) * 2f;
        return v * v;
    }
}
