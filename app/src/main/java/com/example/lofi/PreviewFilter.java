package com.example.lofi;

import com.example.lofi.engine.FilmLibrary;
import com.example.lofi.engine.FilmStock;
import com.example.lofi.engine.Lut3D;
import com.example.lofi.engine.WhiteBalance;

/**
 * Vizör önizlemesine seçili filmin görünümünü uygular.
 *
 * <p>Not: Canlı overlay kaldırıldığı için bu sınıf şu an hiçbir yerden
 * çağrılmaz (ölü kod olarak durur). Çekim hattı bu sınıfı kullanmaz;
 * efekt {@code FilmEngine}/{@code Developer} üzerinden uygulanır.</p>
 *
 * <p>Tek sorumluluk: düşük çözünürlüklü, NV21'den indirgenmiş bir kareye
 * otomatik beyaz denge, ton LUT'u, sıcaklık/tint, doygunluk/vibrance, renk
 * ayrımı, hue, 3B LUT, fade, gölge/vurgu tonu ve vignette aşamalarını
 * uygulamak. Sıra {@link com.example.lofi.engine.FilmEngine} ile aynıdır
 * (WB → ton → efekt); gerçek zamanlı kaldığı için gren, halation, bloom
 * ve denoise atlanır. Örnek çözünürlükte (≤1080) hafif bir luma unsharp
 * uygulanır; tam çözünürlükte ek geçiş yoktur.</p>
 *
 * <p>Tüm ağır işler {@link #prepare(FilmLibrary.Entry, FilmLibrary)} ve
 * {@link #apply(byte[], int, int, int[])} içinde yapılır; bu metotlar
 * önizleme iş parçacığından çağrılır, UI iş parçacığına dokunmaz.</p>
 */
final class PreviewFilter {

    /** Vignette eğrisinin örnek sayısı (doğrusal interpolasyon). */
    private static final int VIG_STEPS = 256;

    /** FilmEngine ile aynı ölçekler: fade/blackLift/gölge tonu yumuşatması. */
    private static final float FADE_SCALE = 0.65f;
    private static final float BLACK_LIFT_SCALE = 0.65f;
    private static final float SHADOW_TONE_SCALE = 0.65f;

    /** Kare kare WB kazanç titremesini önleyen karışım (önceki %70, yeni %30). */
    private static final float WB_SMOOTH_PREV = 0.7f;
    private static final float WB_SMOOTH_NEW = 0.3f;

    /** Hafif unsharp gücü: detay farkının yüzde kaçı geri eklenir. */
    private static final int UNSHARP_PERCENT = 35;
    /** Halo/gürültüyü sınırlayan en büyük luma detayı (0..255 ölçeğinde). */
    private static final int UNSHARP_MAX_DETAIL = 48;

    // --- NV21 -> RGB tabloları (sınıf yüklenirken bir kez) ---
    /** Sınırlı aralık luma: (Y-16)/219. */
    private static final float[] Y2F = new float[256];
    private static final float[] R_V = new float[256];
    private static final float[] B_U = new float[256];
    /** G kanalı: 0.344*Cb + 0.714*Cr, U ve V ile indekslenir. */
    private static final float[] G_UV = new float[256 * 256];
    private static final float[] SRGB_TO_LIN = new float[257];
    /** 0..255 kanal değerini 0..1 aralığına taşıyan tablo (WB sonrası okuma). */
    private static final float[] BYTE2F = new float[256];

    static {
        for (int i = 0; i < 256; i++) {
            float y = (i - 16) / 219f;
            Y2F[i] = y < 0f ? 0f : (y > 1f ? 1f : y);
            R_V[i] = 1.402f * (i - 128) / 224f;
            B_U[i] = 1.772f * (i - 128) / 224f;
        }
        for (int u = 0; u < 256; u++) {
            float cb = (u - 128) / 224f;
            for (int v = 0; v < 256; v++) {
                float cr = (v - 128) / 224f;
                G_UV[(u << 8) | v] = 0.344136f * cb + 0.714136f * cr;
            }
        }
        for (int i = 0; i <= 256; i++) {
            float c = i / 255f;
            SRGB_TO_LIN[i] = c <= 0.04045f
                    ? c / 12.92f
                    : (float) Math.pow((c + 0.055) / 1.055, 2.4);
        }
        for (int i = 0; i < 256; i++) {
            BYTE2F[i] = i / 255f;
        }
    }

    // --- hazırlanan film ---
    private FilmLibrary.Entry preparedEntry;
    private boolean ready;
    private Lut3D lut3d;

    private final float[] lut = new float[256];
    private final float[] lutR = new float[256];
    private final float[] lutG = new float[256];
    private final float[] lutB = new float[256];
    private final float[] shadow = new float[3];
    private final float[] hiTint = new float[]{1f, 1f, 1f};
    private float[] colorSep = new float[]{1f, 1f, 1f};
    private float[][] hueMix = null;
    private final float[] lutOut = new float[3];

    private boolean mono;
    private boolean hasSat;
    private boolean hasSep;
    private boolean hasHue;
    private boolean hasFade;
    private boolean hasShadow;
    private boolean hasHiTint;
    private boolean hasVignette;

    private float amount = 1f;
    private float satMul = 1f;
    private float vibAmt = 0f;
    private float fadeMul = 1f;
    private float fadeAdd = 0f;
    private float vigAmt = 0f;

    // --- vignette (kare boyutuna göre, iş parçacığında bir kez) ---
    private float[] vigX;
    private float[] vigY;
    private float[] vigCurve;
    private int vigW = -1;
    private int vigH = -1;

    /** Yumuşatılmış WB kazançları; ilk karede doğrudan ölçülen değerle tohumlanır. */
    private final float[] wbGains = new float[]{1f, 1f, 1f};
    private boolean wbPrimed;

    /** Unsharp için luma karalama tamponu; yalnızca önizleme iş parçacığından dokunulur. */
    private int[] lumaScratch;

    /**
     * Seçili kaydı önizleme için hazırlar. LUT kayıtlarında .cube bir kez
     * okunup ayrıştırılır; XMP türevi kayıtlarda stok parametreleri kullanılır.
     *
     * @return görünüm uygulanabilir durumdaysa true
     */
    boolean prepare(FilmLibrary.Entry entry, FilmLibrary lib) {
        if (entry == null) {
            reset();
            return false;
        }
        if (ready && entry == preparedEntry) return true;

        FilmStock stock;
        Lut3D parsed = null;
        if (entry.isLut()) {
            if (lib == null) {
                reset();
                return false;
            }
            try {
                parsed = FilmLibrary.getParsedLut(entry);
                if (parsed == null) {
                    reset();
                    return false;
                }
            } catch (Exception e) {
                reset();
                return false;
            }
            stock = FilmStock.NEUTRAL;
        } else {
            stock = entry.stock != null ? entry.stock : FilmStock.NEUTRAL;
        }

        try {
            configure(stock, parsed);
            preparedEntry = entry;
            ready = true;
            return true;
        } catch (RuntimeException e) {
            reset();
            return false;
        }
    }

    /** Önizlemeyi kapatır; bir sonraki {@link #prepare} çağrısına kadar boş kalır. */
    void reset() {
        ready = false;
        preparedEntry = null;
        lut3d = null;
        vigX = null;
        vigY = null;
        vigCurve = null;
        vigW = -1;
        vigH = -1;
        resetWhiteBalance();
    }

    /** WB yumuşatma geçmişini sıfırlar; yeni film/prepare ilk karede yeniden tohumlanır. */
    private void resetWhiteBalance() {
        wbGains[0] = 1f;
        wbGains[1] = 1f;
        wbGains[2] = 1f;
        wbPrimed = false;
    }

    private void configure(FilmStock stock, Lut3D parsedLut) {
        // Rolloff: omuz başlangıcı, dikliği ve eğri kayması (FilmEngine ile aynı).
        float shoulder, steep, curveOffset;
        switch (stock.rolloff) {
            case WARM:    hiTint[0] = 1f; hiTint[1] = 0.975f; hiTint[2] = 0.975f; shoulder = 0.55f; steep = 1.4f; curveOffset = 0f; break;
            case NEUTRAL: hiTint[0] = 1f; hiTint[1] = 0.97f;  hiTint[2] = 0.9f;   shoulder = 0.6f;  steep = 1.6f; curveOffset = 0f; break;
            case AIRY:    hiTint[0] = 0.98f; hiTint[1] = 1f;  hiTint[2] = 1.02f;  shoulder = 0.75f; steep = 2.2f; curveOffset = 0.1f; break;
            case BRIGHT:  hiTint[0] = 1f; hiTint[1] = 1f;     hiTint[2] = 1f;     shoulder = 0.88f; steep = 3f;   curveOffset = 0f; break;
            case GLOW:    hiTint[0] = 1f; hiTint[1] = 1f;     hiTint[2] = 1f;     shoulder = 0.97f; steep = 4f;   curveOffset = 0f; break;
            case PASTEL:  hiTint[0] = 1f; hiTint[1] = 0.95f;  hiTint[2] = 0.9f;   shoulder = 0.7f;  steep = 2f;   curveOffset = 0f; break;
            default:      hiTint[0] = 1f; hiTint[1] = 0.93f;  hiTint[2] = 0.82f; shoulder = 0.6f;  steep = 1.5f; curveOffset = 0f; break;
        }

        // Curve: gamma, gölge tabanı, S-eğrisi kuvveti, tavan.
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

        // 256 kademeli ton LUT'u (FilmEngine'in kurulumuyla birebir).
        float sStrengthFinal = Math.max(-0.6f, sStrength + (stock.contrast / 100f) * 0.8f);
        float black = (stock.blackLift / 255f) * 0.9f * BLACK_LIFT_SCALE;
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

        // Sıcaklık/tint kanal çarpanları; FilmEngine gibi LUT'a gömülür.
        float tempR = stock.temp * 0.003f + 1f;
        float tempB = 1f - stock.temp * 0.003f;
        float tintG = 1f - stock.tint * 0.0025f;
        float tintRB = stock.tint * 0.0008f + 1f;
        for (int i = 0; i < 256; i++) {
            lutR[i] = lut[i] * tempR * tintRB;
            lutG[i] = lut[i] * tintG;
            lutB[i] = lut[i] * tempB * tintRB;
        }

        mono = stock.mono;
        amount = stock.strength / 100f;
        satMul = stock.sat / 100f + 1f;
        vibAmt = stock.vib / 100f;
        fadeMul = 1f - 0.32f * FADE_SCALE * (stock.fade / 100f);
        fadeAdd = (stock.fade / 100f) * 0.17f * FADE_SCALE;
        vigAmt = (stock.vignette / 100f) * 1.25f;

        for (int i = 0; i < 3; i++) {
            shadow[i] = (stock.shadowTone[i] / 255f) * 1.3f * SHADOW_TONE_SCALE;
        }
        colorSep = stock.colorSep.clone();
        hueMix = stock.mono || isIdentity(stock.hueMix) ? null : stock.hueMix;

        hasSat = satMul != 1f || vibAmt != 0f;
        hasSep = colorSep[0] != 1f || colorSep[1] != 1f || colorSep[2] != 1f;
        hasHue = hueMix != null;
        hasFade = fadeMul != 1f || fadeAdd != 0f;
        hasShadow = shadow[0] != 0f || shadow[1] != 0f || shadow[2] != 0f;
        hasHiTint = hiTint[0] != 1f || hiTint[1] != 1f || hiTint[2] != 1f;
        hasVignette = vigAmt > 0f;

        lut3d = parsedLut;

        // Boyut değişebilir; vignette tabloları ilk karede yeniden kurulur.
        vigX = null;
        vigY = null;
        vigCurve = null;
        vigW = -1;
        vigH = -1;

        // Film/LUT değişti: WB yumuşatması sıfırdan başlasın.
        resetWhiteBalance();
    }

    /**
     * Bir kareyi işler.
     *
     * <p>Aşamalar: NV21 → ARGB → otomatik beyaz denge (yumuşatılmış kazançlar)
     * → ton/renk zinciri. Sıra {@code Developer}/{@code FilmEngine} ile aynıdır;
     * WB uygulanmış piksel hem filtre girdisi hem {@code strength} karışımının
     * referansıdır.</p>
     *
     * @param samples Y, V ve U düzlemleri art arda: uzunluk 3*w*h
     * @param w,h     örnek boyutu
     * @param out     w*h ARGB çıkışı
     */
    void apply(byte[] samples, int w, int h, int[] out) {
        if (!ready || samples == null || out == null || w <= 0 || h <= 0) return;
        final int plane = w * h;
        if (samples.length < plane * 3 || out.length < plane) return;

        ensureVignette(w, h);

        // 1) NV21 -> ARGB: beyaz denge ve ton zincirinin tabanı.
        decode(samples, w, h, plane, out);

        // 2) Otomatik beyaz denge: kare kare titremeyi %70/30 karışımla yumuşat.
        applyWhiteBalance(out, plane);

        // 3) Ton/renk zinciri (FilmEngine sırasıyla).
        shade(w, h, out);

        // 4) Hafif luma unsharp: indirgenmiş örneğin yumuşaklığını azaltır.
        sharpen(w, h, plane, out);
    }

    /** NV21 düzlemlerini sınırlı aralık Rec.601 ile ARGB'ye çevirir. */
    private void decode(byte[] samples, int w, int h, int plane, int[] out) {
        for (int y = 0; y < h; y++) {
            final int base = y * w;
            for (int x = 0; x < w; x++) {
                final int i = base + x;
                final int yb = samples[i] & 255;
                final int vb = samples[plane + i] & 255;
                final int ub = samples[plane * 2 + i] & 255;

                final float r0 = clamp01(Y2F[yb] + R_V[vb]);
                final float g0 = clamp01(Y2F[yb] - G_UV[(ub << 8) | vb]);
                final float b0 = clamp01(Y2F[yb] + B_U[ub]);

                out[i] = 0xFF000000
                        | (to8(r0) << 16)
                        | (to8(g0) << 8)
                        | to8(b0);
            }
        }
    }

    /**
     * Kareye ait WB kazançlarını hesaplar; ilk karede doğrudan uygular,
     * sonraki karelerde önceki kazançlarla %70/30 karıştırıp uygular.
     */
    private void applyWhiteBalance(int[] px, int plane) {
        final float[] next = WhiteBalance.gains(px, plane);
        if (wbPrimed) {
            for (int c = 0; c < 3; c++) {
                wbGains[c] = wbGains[c] * WB_SMOOTH_PREV + next[c] * WB_SMOOTH_NEW;
            }
        } else {
            wbGains[0] = next[0];
            wbGains[1] = next[1];
            wbGains[2] = next[2];
            wbPrimed = true;
        }
        WhiteBalance.apply(px, 0, plane, wbGains);
    }

    /**
     * Örnek çözünürlükte hafif luma unsharp uygular.
     *
     * <p>Detay; merkez luma ile artı komşulukların bulanık ortalaması
     * arasındaki farktır. Fark {@link #UNSHARP_MAX_DETAIL} ile kırpılır ve
     * aynı düzeltme üç kanala da eklenir; böylece güçlü kenarlarda halo ve
     * renk saçaklanması sınırlanır. Yalnızca örnek tamponunda çalışır,
     * tam çözünürlüğe dokunmaz.</p>
     */
    private void sharpen(int w, int h, int plane, int[] out) {
        if (w < 3 || h < 3) return;

        final int[] luma;
        try {
            if (lumaScratch == null || lumaScratch.length < plane) {
                lumaScratch = new int[plane];
            }
            luma = lumaScratch;
        } catch (RuntimeException e) {
            return;
        }

        for (int i = 0; i < plane; i++) {
            final int p = out[i];
            luma[i] = ((((p >> 16) & 255) * 77) + (((p >> 8) & 255) * 150)
                    + ((p & 255) * 29)) >> 8;
        }

        for (int y = 1; y < h - 1; y++) {
            final int base = y * w;
            final int up = base - w;
            final int down = base + w;
            for (int x = 1; x < w - 1; x++) {
                final int i = base + x;
                final int c = luma[i];
                final int blur = (c * 2 + luma[i - 1] + luma[i + 1]
                        + luma[up + x] + luma[down + x]) / 6;
                int detail = c - blur;
                if (detail > UNSHARP_MAX_DETAIL) {
                    detail = UNSHARP_MAX_DETAIL;
                } else if (detail < -UNSHARP_MAX_DETAIL) {
                    detail = -UNSHARP_MAX_DETAIL;
                }
                final int delta = detail * UNSHARP_PERCENT / 100;
                if (delta == 0) continue;

                final int p = out[i];
                final int r = clamp255(((p >> 16) & 255) + delta);
                final int g = clamp255(((p >> 8) & 255) + delta);
                final int b = clamp255((p & 255) + delta);
                out[i] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    /** Beyaz dengesi uygulanmış ARGB'ye ton, renk ve vignette zincirini uygular. */
    private void shade(int w, int h, int[] out) {
        final boolean monoL = mono;
        final boolean doSat = hasSat;
        final boolean doSep = hasSep;
        final boolean doHue = hasHue;
        final boolean doFade = hasFade;
        final boolean doShadow = hasShadow;
        final boolean doHiTint = hasHiTint;
        final Lut3D l3 = lut3d;
        final float[] lutRL = lutR, lutGL = lutG, lutBL = lutB;
        final float[] out3 = lutOut;
        final float[] cs = colorSep;
        final float[][] hue = hueMix;
        final float sMul = satMul, vib = vibAmt;
        final float fadeM = fadeMul, fadeA = fadeAdd;
        final float s0 = shadow[0], s1 = shadow[1], s2 = shadow[2];
        final float t0 = hiTint[0], t1 = hiTint[1], t2 = hiTint[2];
        final float mix = amount;
        final float[] vx = vigX, vyT = vigY, vc = vigCurve;
        final int vSteps = VIG_STEPS;
        final float[] b2f = BYTE2F;

        for (int y = 0; y < h; y++) {
            final int base = y * w;
            final float vigYv = vyT != null ? vyT[y] : 0f;
            for (int x = 0; x < w; x++) {
                final int i = base + x;
                final int p = out[i];
                final float r0 = b2f[(p >> 16) & 255];
                final float g0 = b2f[(p >> 8) & 255];
                final float b0 = b2f[p & 255];

                float fr, fg, fb;
                if (monoL) {
                    float v = lutAt(0.42f * r0 + 0.46f * g0 + 0.12f * b0);
                    fr = v;
                    fg = v;
                    fb = v;
                } else {
                    fr = lutRL[to255(r0)];
                    fg = lutGL[to255(g0)];
                    fb = lutBL[to255(b0)];

                    if (doSat || doSep) {
                        float l = luma(fr, fg, fb);
                        if (doSat) {
                            float spread = Math.max(fr, Math.max(fg, fb))
                                    - Math.min(fr, Math.min(fg, fb));
                            float sat = sMul * (vib * (1f - Math.min(1f, spread * 1.5f)) + 1f);
                            if (sat < 0f) sat = 0f;
                            fr = (fr - l) * sat + l;
                            fg = (fg - l) * sat + l;
                            fb = (fb - l) * sat + l;
                        }
                        if (doSep) {
                            float sep = (1f - l * 0.75f * l) * 0.7f;
                            fr *= (cs[0] - 1f) * sep + 1f;
                            fg *= (cs[1] - 1f) * sep + 1f;
                            fb *= (cs[2] - 1f) * sep + 1f;
                        }
                    }

                    if (doHue) {
                        float nr = hue[0][0] * fr + hue[0][1] * fg + hue[0][2] * fb;
                        float ng = hue[1][0] * fr + hue[1][1] * fg + hue[1][2] * fb;
                        float nb = hue[2][0] * fr + hue[2][1] * fg + hue[2][2] * fb;
                        fr = nr;
                        fg = ng;
                        fb = nb;
                    }
                }

                if (l3 != null) {
                    l3.sample(fr, fg, fb, out3);
                    fr = out3[0];
                    fg = out3[1];
                    fb = out3[2];
                }

                if (doFade) {
                    fr = fr * fadeM + fadeA;
                    fg = fg * fadeM + fadeA;
                    fb = fb * fadeM + fadeA;
                }

                if (!monoL && (doShadow || doHiTint)) {
                    float l = clamp01(luma(fr, fg, fb));
                    if (doShadow) {
                        float sw = (1f - l) * (1f - l);
                        fr += s0 * sw;
                        fg += s1 * sw;
                        fb += s2 * sw;
                    }
                    if (doHiTint) {
                        float hw = l * l;
                        fr *= (t0 - 1f) * hw + 1f;
                        fg *= (t1 - 1f) * hw + 1f;
                        fb *= (t2 - 1f) * hw + 1f;
                    }
                }

                if (vc != null) {
                    float d = vx[x] + vigYv;
                    if (d > 1f) d = 1f;
                    float pos = d * vSteps;
                    int vi = (int) pos;
                    if (vi >= vSteps) vi = vSteps - 1;
                    float v = vc[vi] + (vc[vi + 1] - vc[vi]) * (pos - vi);
                    fr *= v;
                    fg *= v;
                    fb *= v;
                }

                out[i] = 0xFF000000
                        | (to8(r0 + (fr - r0) * mix) << 16)
                        | (to8(g0 + (fg - g0) * mix) << 8)
                        | to8(b0 + (fb - b0) * mix);
            }
        }
    }

    private void ensureVignette(int w, int h) {
        if (!hasVignette) {
            vigX = null;
            vigY = null;
            vigCurve = null;
            vigW = w;
            vigH = h;
            return;
        }
        if (vigX != null && vigW == w && vigH == h) return;
        vigW = w;
        vigH = h;
        vigX = new float[w];
        for (int x = 0; x < w; x++) {
            float v = ((x + 0.5f) / w - 0.5f) * 2f;
            vigX[x] = 0.5f * v * v;
        }
        vigY = new float[h];
        for (int y = 0; y < h; y++) {
            float v = ((y + 0.5f) / h - 0.5f) * 2f;
            vigY[y] = 0.5f * v * v;
        }
        vigCurve = new float[VIG_STEPS + 1];
        for (int i = 0; i <= VIG_STEPS; i++) {
            float d = (float) i / VIG_STEPS;
            vigCurve[i] = 1f - vigAmt * (float) Math.pow(d, 1.3);
        }
    }

    private float lutAt(float x) {
        float p = clamp01(x) * 255f;
        int i = (int) p;
        if (i >= 255) return lut[255];
        return lut[i] + (lut[i + 1] - lut[i]) * (p - i);
    }

    private static boolean isIdentity(float[][] m) {
        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 3; j++) {
                if (Math.abs(m[i][j] - (i == j ? 1f : 0f)) > 1e-6f) return false;
            }
        }
        return true;
    }

    private static float srgbToLin(float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        float x = v * 255f;
        int i = (int) x;
        return SRGB_TO_LIN[i] + (SRGB_TO_LIN[i + 1] - SRGB_TO_LIN[i]) * (x - i);
    }

    private static float linToSrgb(float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        return v <= 0.0031308f ? v * 12.92f : (float) (Math.pow(v, 1 / 2.4) * 1.055 - 0.055);
    }

    private static float sCurve(float x, float strength) {
        float p = strength + 1f;
        if (x < 0.5f) return (float) Math.pow(x * 2f, p) * 0.5f;
        return 1f - (float) Math.pow((1f - x) * 2f, p) * 0.5f;
    }

    private static float luma(float r, float g, float b) {
        return r * 0.2126f + g * 0.7152f + b * 0.0722f;
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int to255(float v) {
        int i = (int) (v * 255f + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static int to8(float v) {
        return to255(v);
    }
}
