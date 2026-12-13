package com.example.lofi.engine;

/**
 * Film efekt motoru — saf CPU, piksel başına işlem.
 *
 * Kurulum (constructor): 256 elemanlı ton LUT'u, sıcaklık/tint, doygunluk,
 * gren, halation ve bloom için düşük çözünürlüklü bulanık haritalar bir kez üretilir.
 * Ayrıca pahalı işlemler önceden tabloya alınır: kanal LUT'ları, vignette
 * çarpanı, gren lattice satırları ve bilinear örnekleme koordinatları.
 * processRow(): her satırı işler; iç döngüde pow/sqrt/hash yerine tablo okuması yapar.
 * Varsayılan 3B LUT yolunda, gren eklemeden önce hafif luma/kroma coring uygulanır.
 */
public final class FilmEngine {

    /** Vignette eğrisinin örnek sayısı (0..1 arası, doğrusal interpolasyon). */
    private static final int VIG_STEPS = 1024;

    /** Hafif denoise: yalnızca bu eşiğin altındaki luma detayı kısılır (0..1). */
    private static final float DENOISE_EDGE_THRESHOLD = 0.05f;
    /** Hafif denoise: küçük luma detayının ne kadarı kısılır (0.5 = %50). */
    private static final float DENOISE_STRENGTH = 0.5f;
    /** Hafif kroma denoise: 3 komşulu yatay ortalamanın uygulama oranı. */
    private static final float CHROMA_DENOISE_STRENGTH = 0.35f;
    /** Kroma denoise: bu eşiğin üstündeki renk farkları (kenarlar) korunur. */
    private static final float CHROMA_DENOISE_EDGE = 0.08f;
    /** Film greni genlik ölçeği (eski 0.30 → 0.15). */
    private static final float GRAIN_AMP_SCALE = 0.15f;
    /** Grenin gölge ağırlığı: eski 1.1*dark*sqrt(dark) yerine 0.5*dark*dark. */
    private static final float GRAIN_SHADOW_WEIGHT = 0.5f;
    private static final float GRAIN_BASE_WEIGHT = 0.45f;
    private static final float GRAIN_HIGHLIGHT_WEIGHT = 0.15f;
    /** Kroma greni ölçeği (eski değerin %60'ı). */
    private static final float CHROMA_GRAIN_SCALE = 0.6f;
    /** Keskinleştirme ölçeği: HAL JPEG zaten keskin, gürültüyü büyütmeyelim. */
    private static final float SHARP_SCALE = 0.5f;
    /** Fade / blackLift / shadowTone şiddet ölçeği (~%35 azaltma). */
    private static final float FADE_SCALE = 0.65f;
    private static final float BLACK_LIFT_SCALE = 0.65f;
    private static final float SHADOW_TONE_SCALE = 0.65f;

    private static final float[] S2L = new float[257];
    private static final float[] BYTE2F = new float[256];
    static {
        for (int i = 0; i <= 256; i++) {
            float c = i / 255f;
            S2L[i] = c <= 0.04045f ? c / 12.92f : (float) Math.pow((c + 0.055) / 1.055, 2.4);
        }
        for (int i = 0; i < 256; i++) BYTE2F[i] = i / 255f;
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

    /** Önceden hesaplanmış bilinear örnekleme (koordinatlar zaten kırpılmıştır). */
    private static float bilinearAt(float[] m, int stride,
                                    int x0, int x1, float fx,
                                    int y0, int y1, float fy) {
        int r0 = y0 * stride, r1 = y1 * stride;
        float a = m[r0 + x0], b = m[r0 + x1];
        float c = m[r1 + x0], d = m[r1 + x1];
        return (b - a) * fx + a + (c - a) * fy + (a - b - c + d) * fx * fy;
    }

    /**
     * Bir gren/noise katmanı: hücre boyutu, tohum ve x ekseni lattice
     * koordinatları kurulumda hesaplanır.
     */
    private static final class NoiseLayer {
        final float cell;
        final int seed;
        final int[] x0;
        final float[] sx;
        /** Gerekli lattice sütun sayısı (x0+1 indeksini de kapsar). */
        final int cells;

        NoiseLayer(float cell, int seed, int width) {
            this.cell = cell;
            this.seed = seed;
            int last = (int) Math.floor((width - 1) / cell);
            if (last < 0) last = 0;
            this.cells = last + 2;
            this.x0 = new int[width];
            this.sx = new float[width];
            for (int x = 0; x < width; x++) {
                float fx = x / cell;
                int i = (int) Math.floor(fx);
                x0[x] = i;
                float t = fx - i;
                sx[x] = t * t * (3f - 2f * t);
            }
        }
    }

    /** İş parçacığı başına geçici satır tamponları (paralel bantlar için). */
    private static final class Scratch {
        final float[] grain;
        final float[] chromaR, chromaG, chromaB;
        final float[] latA, latB;
        final float[] lutOut = new float[3];

        Scratch(int width, int lattice, boolean chroma) {
            grain = new float[width];
            if (chroma) {
                chromaR = new float[width];
                chromaG = new float[width];
                chromaB = new float[width];
            } else {
                chromaR = chromaG = chromaB = null;
            }
            latA = new float[lattice];
            latB = new float[lattice];
        }
    }

    // --- kurulumdan üretilen alanlar ---
    private final FilmStock film;
    private final int width, height;
    private final int seed;
    private final float amount;
    private final float[] lut = new float[256];
    private final float[] lutR = new float[256];
    private final float[] lutG = new float[256];
    private final float[] lutB = new float[256];
    // WB katlanmış tablolar: byte2f*[i] = BYTE2F[wb[i]], s2l*[i] = S2L[wb[i]].
    // Kimlik kazançta statik BYTE2F/S2L tablolarına alias verilir.
    private final float[] byte2fR, byte2fG, byte2fB;
    private final float[] s2lR, s2lG, s2lB;
    private final float[] shadow, hiTint, colorSep;
    private final boolean hasHueMix;
    private float tempR, tempB, tintG, tintRB, satMul, vib;
    private float fadeMul, fadeAdd, sharpAmt, grainAmp, grainCell, grainChroma;
    private float halAmt, bloomAmt, vigAmt;

    private final int mw, mh;
    private final float[] midLuma;
    private final int gw, gh;
    private final float[] halMap, bloomR, bloomG, bloomB;

    // Satır başına sabit kalan örnekleme koordinatları
    private final int[] midX0, midX1, mapX0, mapX1;
    private final float[] midFx, mapFx;

    // Vignette: x katkısı ve eğri tablosu
    private final float[] vigX, vigCurve;

    // Gren katmanları ve iş parçacığı başına tampon
    private final NoiseLayer grainLo, grainHi;
    private final NoiseLayer chromaLo, chromaMid, chromaHi;
    private final boolean grainActive, chromaActive;
    private final int latticeSize;
    private final ThreadLocal<Scratch> scratch;

    // Ucuz atlama bayrakları (etkisiz aşamaları piksel döngüsünden çıkarır)
    private final boolean satActive, sepActive, fadeActive, shadowActive, hiTintActive;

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
        this(stock, seedLong, w, h, thumb, tw, th, null);
    }

    /**
     * WB kazançlarını ton LUT'larına ve {@code BYTE2F}/{@code S2L} tablolarına
     * katlayarak kurar; ayrı bir WB geçişi gerekmez. {@code wbGains} null,
     * eksik veya kimlik (1,1,1) ise davranış 7 parametreli kurucuyla aynıdır.
     * Bu overload'da {@code thumb} ve {@code processRow} girdisi WB uygulanmamış
     * (ham) piksellerdir; sıra aynen korunur: önce WB, sonra ton
     * ({@code lutRwb[i] = lutR[wb[i]]}).
     *
     * @param wbGains {@link WhiteBalance#gains} çıktısı (R,G,B), null olabilir
     */
    public FilmEngine(FilmStock stock, long seedLong, int w, int h, int[] thumb, int tw, int th,
                      float[] wbGains) {
        // WB tablosu WhiteBalance.lut ile üretilir: (int)(c*g+0.5f) + clamp,
        // eski bant/thumb geçişiyle birebir aynı yuvarlama.
        final int[] wb = (wbGains != null && wbGains.length >= 3 && !WhiteBalance.isIdentity(wbGains))
                ? WhiteBalance.lut(wbGains) : null;
        if (wb == null) {
            byte2fR = BYTE2F; byte2fG = BYTE2F; byte2fB = BYTE2F;
            s2lR = S2L; s2lG = S2L; s2lB = S2L;
        } else {
            byte2fR = new float[256];
            byte2fG = new float[256];
            byte2fB = new float[256];
            s2lR = new float[256];
            s2lG = new float[256];
            s2lB = new float[256];
            for (int i = 0; i < 256; i++) {
                int wr = wb[i], wg = wb[256 + i], wbb = wb[512 + i];
                byte2fR[i] = BYTE2F[wr];
                byte2fG[i] = BYTE2F[wg];
                byte2fB[i] = BYTE2F[wbb];
                s2lR[i] = S2L[wr];
                s2lG[i] = S2L[wg];
                s2lB[i] = S2L[wbb];
            }
        }
        this.film = stock;
        this.width = w;
        this.height = h;
        this.seed = (int) (seedLong ^ (seedLong >>> 32));
        this.amount = stock.strength / 100f;
        this.shadow = new float[3];
        for (int i = 0; i < 3; i++) {
            shadow[i] = (stock.shadowTone[i] / 255f) * 1.3f * SHADOW_TONE_SCALE;
        }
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

        tempR = stock.temp * 0.003f + 1f;
        tempB = 1f - stock.temp * 0.003f;
        tintG = 1f - stock.tint * 0.0025f;
        tintRB = stock.tint * 0.0008f + 1f;
        satMul = stock.sat / 100f + 1f;
        vib = stock.vib / 100f;
        fadeMul = 1f - 0.32f * FADE_SCALE * (stock.fade / 100f);
        fadeAdd = (stock.fade / 100f) * 0.17f * FADE_SCALE;
        sharpAmt = Math.max(-0.85f, Math.min(0.6f, (stock.sharp / 100f) * 2.5f)) * SHARP_SCALE;
        grainAmp = (stock.grain / 100f) * GRAIN_AMP_SCALE;
        grainCell = Math.max(0.6f, (stock.grainSize * Math.max(w, h)) / 1400f);
        grainChroma = stock.grainChroma * CHROMA_GRAIN_SCALE;
        halAmt = (stock.halation / 100f) * 1.4f;
        bloomAmt = (stock.bloom / 100f) * 1.1f;
        vigAmt = (stock.vignette / 100f) * 1.25f;

        hasHueMix = !stock.mono && !isIdentity(stock.hueMix);

        // Kanal başına LUT: sıcaklık/tint çarpımı kurulumda yapılır (piksel başına 4 çarpma eksilir).
        // WB varsa önce WB, sonra ton: lutRwb[i] = lutR[wb[i]] (aynı çarpma sırası).
        if (wb == null) {
            for (int i = 0; i < 256; i++) {
                lutR[i] = lut[i] * tempR * tintRB;
                lutG[i] = lut[i] * tintG;
                lutB[i] = lut[i] * tempB * tintRB;
            }
        } else {
            for (int i = 0; i < 256; i++) {
                lutR[i] = lut[wb[i]] * tempR * tintRB;
                lutG[i] = lut[wb[256 + i]] * tintG;
                lutB[i] = lut[wb[512 + i]] * tempB * tintRB;
            }
        }

        satActive = satMul != 1f || vib != 0f;
        sepActive = colorSep[0] != 1f || colorSep[1] != 1f || colorSep[2] != 1f;
        fadeActive = fadeMul != 1f || fadeAdd != 0f;
        shadowActive = shadow[0] != 0f || shadow[1] != 0f || shadow[2] != 0f;
        hiTintActive = hiTint[0] != 1f || hiTint[1] != 1f || hiTint[2] != 1f;

        // Keskinlik için bulanık luma haritası
        mw = Math.max(1, tw);
        mh = Math.max(1, th);
        midLuma = new float[mw * mh];
        for (int i = 0; i < mw * mh; i++) {
            int p = thumb[i];
            midLuma[i] = luma(byte2fR[(p >> 16) & 255], byte2fG[(p >> 8) & 255], byte2fB[p & 255]);
        }
        boxBlur(midLuma, mw, mh, Math.max(1, Math.round(Math.max(mw, mh) * 0.0025f)), 2);

        // Halation / bloom haritaları (yarım çözünürlük). Etkisiz etki üretilmez:
        // halMap yalnızca halation, bloom kanalları yalnızca bloom istenirse kurulur.
        gw = Math.max(1, tw / 2);
        gh = Math.max(1, th / 2);
        boolean needHal = halAmt != 0f;
        boolean needBloom = bloomAmt != 0f;
        halMap = needHal ? new float[gw * gh] : null;
        bloomR = needBloom ? new float[gw * gh] : null;
        bloomG = needBloom ? new float[gw * gh] : null;
        bloomB = needBloom ? new float[gw * gh] : null;
        if (needHal || needBloom) {
            for (int gy = 0; gy < gh; gy++) {
                for (int gx = 0; gx < gw; gx++) {
                    float r = 0, g = 0, b = 0;
                    for (int dy = 0; dy < 2; dy++) {
                        for (int dx = 0; dx < 2; dx++) {
                            int sx = Math.min(tw - 1, gx * 2 + dx);
                            int sy = Math.min(th - 1, gy * 2 + dy);
                            int p = thumb[sy * tw + sx];
                            r += s2lR[(p >> 16) & 255];
                            g += s2lG[(p >> 8) & 255];
                            b += s2lB[p & 255];
                        }
                    }
                    r /= 4f; g /= 4f; b /= 4f;
                    int idx = gy * gw + gx;
                    float yLin = linToSrgb(luma(r, g, b));
                    if (needHal) {
                        halMap[idx] = Noise.smoothstep(0.72f, 1f, yLin);
                    }
                    if (needBloom) {
                        float bloomGate = Noise.smoothstep(0.58f, 1f, yLin);
                        bloomR[idx] = linToSrgb(r) * bloomGate;
                        bloomG[idx] = linToSrgb(g) * bloomGate;
                        bloomB[idx] = linToSrgb(b) * bloomGate;
                    }
                }
            }
        }
        int maxSide = Math.max(gw, gh);
        if (needHal) {
            boxBlur(halMap, gw, gh, Math.max(1, Math.round(0.012f * maxSide)), 3);
        }
        if (needBloom) {
            int bloomRadius = Math.max(1, Math.round(0.035f * maxSide));
            boxBlur(bloomR, gw, gh, bloomRadius, 3);
            boxBlur(bloomG, gw, gh, bloomRadius, 3);
            boxBlur(bloomB, gw, gh, bloomRadius, 3);
        }

        // Bilinear koordinatları: x ekseni kurulumda, y ekseni satır başında hazırlanır.
        midX0 = new int[w];
        midX1 = new int[w];
        midFx = new float[w];
        for (int x = 0; x < w; x++) {
            float p = mw * ((x + 0.5f) / w) - 0.5f;
            if (p < 0f) p = 0f; else if (p > mw - 1) p = mw - 1;
            int i = (int) p;
            midX0[x] = i;
            midX1[x] = Math.min(i + 1, mw - 1);
            midFx[x] = p - i;
        }
        // Harita x koordinatları yalnızca halation veya bloom kullanılıyorsa üretilir.
        if (needHal || needBloom) {
            mapX0 = new int[w];
            mapX1 = new int[w];
            mapFx = new float[w];
            for (int x = 0; x < w; x++) {
                float p = gw * ((x + 0.5f) / w) - 0.5f;
                if (p < 0f) p = 0f; else if (p > gw - 1) p = gw - 1;
                int i = (int) p;
                mapX0[x] = i;
                mapX1[x] = Math.min(i + 1, gw - 1);
                mapFx[x] = p - i;
            }
        } else {
            mapX0 = null;
            mapX1 = null;
            mapFx = null;
        }

        // Vignette eğrisi: pow(d, 1.3) piksel başına hesaplanmaz.
        if (vigAmt > 0f) {
            vigX = new float[w];
            for (int x = 0; x < w; x++) {
                float v = ((x + 0.5f) / w - 0.5f) * 2f;
                vigX[x] = 0.5f * v * v;
            }
            vigCurve = new float[VIG_STEPS + 1];
            for (int i = 0; i <= VIG_STEPS; i++) {
                float d = (float) i / VIG_STEPS;
                vigCurve[i] = 1f - vigAmt * (float) Math.pow(d, 1.3);
            }
        } else {
            vigX = null;
            vigCurve = null;
        }

        // Gren katmanları: lattice satırları kurulumda koordinatlandırılır.
        if (grainAmp != 0f) {
            grainLo = new NoiseLayer(grainCell, seed, w);
            grainHi = new NoiseLayer(grainCell * 0.5f, seed + 1, w);
            if (grainChroma > 0f) {
                float cell2 = grainCell * 1.3f;
                chromaLo = new NoiseLayer(cell2, seed + 11, w);
                chromaMid = new NoiseLayer(cell2, seed + 12, w);
                chromaHi = new NoiseLayer(cell2, seed + 13, w);
            } else {
                chromaLo = chromaMid = chromaHi = null;
            }
        } else {
            grainLo = grainHi = chromaLo = chromaMid = chromaHi = null;
        }
        grainActive = grainLo != null;
        chromaActive = chromaLo != null;

        int lattice = grainActive ? Math.max(grainLo.cells, grainHi.cells) : 1;
        if (chromaActive) {
            lattice = Math.max(lattice, Math.max(chromaLo.cells,
                    Math.max(chromaMid.cells, chromaHi.cells)));
        }
        latticeSize = lattice;
        final boolean chromaOn = chromaActive;
        final int scratchLattice = latticeSize;
        scratch = new ThreadLocal<Scratch>() {
            @Override
            protected Scratch initialValue() {
                return new Scratch(w, scratchLattice, chromaOn);
            }
        };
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
        processRow(y, src, 0, dst, 0);
    }

    /** Aynı satırı bir int[] tamponun verilen ofsetinden yerinde işler. */
    public void processRow(int y, int[] pixels, int offset) {
        processRow(y, pixels, offset, pixels, offset);
    }

    private void processRow(int y, int[] src, int srcOff, int[] dst, int dstOff) {
        final boolean mono = film.mono;
        final boolean doGrain = grainActive;
        final boolean doChroma = chromaActive;
        final boolean hasHue = hasHueMix;
        final boolean doSat = satActive;
        final boolean doSep = sepActive;
        final boolean doFade = fadeActive;
        final boolean doShadow = shadowActive;
        final boolean doHiTint = hiTintActive;
        final boolean doSharp = sharpAmt != 0f;
        final boolean doHal = halAmt > 0f;
        final boolean doBloom = bloomAmt > 0f;
        final boolean doVig = vigCurve != null;

        final float[] lutR = this.lutR, lutG = this.lutG, lutB = this.lutB;
        final float[] b2fR = byte2fR, b2fG = byte2fG, b2fB = byte2fB;
        final float[] mid = midLuma, halM = halMap;
        final float[] bR = bloomR, bG = bloomG, bB = bloomB;
        final float fadeM = fadeMul, fadeA = fadeAdd;
        final float sharp = sharpAmt, hal = halAmt, bloom = bloomAmt;
        final float grainA = grainAmp, chromaAmt = grainChroma;
        final float s0 = shadow[0], s1 = shadow[1], s2 = shadow[2];
        final float t0 = hiTint[0], t1 = hiTint[1], t2 = hiTint[2];
        final float cs0 = colorSep[0], cs1 = colorSep[1], cs2 = colorSep[2];
        final float sMul = satMul, vibAmt = vib;
        final float[][] h = hasHue ? film.hueMix : null;
        final int mwL = mw, mhL = mh, gwL = gw, ghL = gh;
        final int[] mx0 = midX0, mx1 = midX1, px0 = mapX0, px1 = mapX1;
        final float[] mfx = midFx, pfx = mapFx;
        final float[] vx = vigX, vc = vigCurve;
        final int widthL = width;

        final Lut3D l3 = lut3d;
        final boolean doLut = l3 != null;
        // Hafif luma/kroma denoise yalnızca varsayılan 3B LUT yolunda uygulanır.
        final boolean doDenoise = doLut && !mono && DENOISE_STRENGTH > 0f;

        float ny = (y + 0.5f) / height;

        float midYf = mhL * ny - 0.5f;
        if (midYf < 0f) midYf = 0f; else if (midYf > mhL - 1) midYf = mhL - 1;
        int mY0 = (int) midYf;
        int mY1 = Math.min(mY0 + 1, mhL - 1);
        float mFy = midYf - mY0;

        float lowYf = ghL * ny - 0.5f;
        if (lowYf < 0f) lowYf = 0f; else if (lowYf > ghL - 1) lowYf = ghL - 1;
        int lY0 = (int) lowYf;
        int lY1 = Math.min(lY0 + 1, ghL - 1);
        float lFy = lowYf - lY0;

        float sy = (ny - 0.5f) * 2f;
        float vigY = 0.5f * sy * sy;

        Scratch s = scratch.get();
        if (doGrain) prepareGrainRow(y, s);
        float[] lutOut = doLut ? s.lutOut : null;
        float prevCr = 0f, prevCb = 0f; // kroma coring için sol komşu

        for (int x = 0; x < widthL; x++) {
            int p = src[srcOff + x];
            int ri = (p >> 16) & 255;
            int gi = (p >> 8) & 255;
            int bi = p & 255;
            float r0 = b2fR[ri];
            float g0 = b2fG[gi];
            float b0 = b2fB[bi];

            float r, g, b;
            if (mono) {
                float v = lutAt(0.42f * r0 + 0.46f * g0 + 0.12f * b0);
                r = g = b = v;
            } else {
                r = lutR[ri];
                g = lutG[gi];
                b = lutB[bi];

                if (doSat || doSep) {
                    // Orijinaldeki tek luma değeri hem doygunluk hem renk ayrımı
                    // için kullanılır; ayrı ayrı hesaplanmaz.
                    float yv = luma(r, g, b);
                    if (doSat) {
                        float spread = Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b));
                        float sat = sMul * (vibAmt * (1f - Math.min(1f, spread * 1.5f)) + 1f);
                        if (sat < 0f) sat = 0f;
                        r = (r - yv) * sat + yv;
                        g = (g - yv) * sat + yv;
                        b = (b - yv) * sat + yv;
                    }
                    if (doSep) {
                        float sep = (1f - yv * 0.75f * yv) * 0.7f;
                        r = r * ((cs0 - 1f) * sep + 1f);
                        g = g * ((cs1 - 1f) * sep + 1f);
                        b = b * ((cs2 - 1f) * sep + 1f);
                    }
                }

                if (hasHue) {
                    float nr = h[0][0] * r + h[0][1] * g + h[0][2] * b;
                    float ng = h[1][0] * r + h[1][1] * g + h[1][2] * b;
                    float nb = h[2][0] * r + h[2][1] * g + h[2][2] * b;
                    r = nr; g = ng; b = nb;
                }
            }

            // İsteğe bağlı 3B LUT (renk dönüşümü)
            if (doLut) {
                l3.sample(r, g, b, lutOut);
                r = lutOut[0];
                g = lutOut[1];
                b = lutOut[2];
            }

            // Fade
            if (doFade) {
                r = r * fadeM + fadeA;
                g = g * fadeM + fadeA;
                b = b * fadeM + fadeA;
            }

            // Gölge ve vurgu renk tonları
            float l = clamp01(luma(r, g, b));
            if (!mono) {
                if (doShadow) {
                    float sw = (1f - l) * (1f - l);
                    r += s0 * sw; g += s1 * sw; b += s2 * sw;
                }
                if (doHiTint) {
                    float hw = l * l;
                    r *= (t0 - 1f) * hw + 1f;
                    g *= (t1 - 1f) * hw + 1f;
                    b *= (t2 - 1f) * hw + 1f;
                }
            }

            // Keskinleştirme (orijinal luma - bulanık luma), hafif denoise ile ortak hesap.
            float detail = 0f;
            float srcY = 0f;
            if (doSharp || doDenoise) {
                float blurred = bilinearAt(mid, mwL, mx0[x], mx1[x], mfx[x], mY0, mY1, mFy);
                srcY = luma(r0, g0, b0);
                detail = srcY - blurred;
                if (doSharp) {
                    float sh = detail * sharp;
                    r += sh; g += sh; b += sh;
                }
            }

            // Hafif luma coring: küçük detayı yarıya indir, büyük kenarlara dokunma.
            if (doDenoise && detail > -DENOISE_EDGE_THRESHOLD
                    && detail < DENOISE_EDGE_THRESHOLD) {
                float sh = detail * DENOISE_STRENGTH;
                r -= sh; g -= sh; b -= sh;
            }

            // Hafif kroma coring: yatay 3 komşu ortalaması; güçlü renk kenarları korunur.
            if (doDenoise) {
                int xr = x < widthL - 1 ? x + 1 : x;
                int pR = src[srcOff + xr];
                float yR = luma(b2fR[(pR >> 16) & 255], b2fG[(pR >> 8) & 255], b2fB[pR & 255]);
                float crC = r0 - srcY, cbC = b0 - srcY;
                float crR = b2fR[(pR >> 16) & 255] - yR;
                float cbR = b2fB[pR & 255] - yR;
                if (x == 0) { prevCr = crC; prevCb = cbC; }
                float crSm = 0.25f * prevCr + 0.5f * crC + 0.25f * crR;
                float cbSm = 0.25f * prevCb + 0.5f * cbC + 0.25f * cbR;
                float crDelta = crSm - crC;
                float cbDelta = cbSm - cbC;
                if (crDelta > -CHROMA_DENOISE_EDGE && crDelta < CHROMA_DENOISE_EDGE
                        && cbDelta > -CHROMA_DENOISE_EDGE && cbDelta < CHROMA_DENOISE_EDGE) {
                    // Rec.709 kromadan RGB'ye geri; luma korunur.
                    float dCr = crDelta * CHROMA_DENOISE_STRENGTH;
                    float dCb = cbDelta * CHROMA_DENOISE_STRENGTH;
                    r += 1.5748f * dCr;
                    b += 1.8556f * dCb;
                    g -= 0.4681f * dCr + 0.1873f * dCb;
                }
                prevCr = crC; prevCb = cbC;
            }

            // Film greni: gölgelerde daha yoğun, iki ölçek + opsiyonel kroma
            if (doGrain) {
                float n = s.grain[x];
                float dark = 1f - l;
                float amp = grainA * (GRAIN_SHADOW_WEIGHT * dark * dark
                        + GRAIN_BASE_WEIGHT + l * GRAIN_HIGHLIGHT_WEIGHT);
                float grain = n * amp;
                r += grain; g += grain; b += grain;
                if (doChroma) {
                    float ca = chromaAmt * amp;
                    r += s.chromaR[x] * ca;
                    g += s.chromaG[x] * ca;
                    b += s.chromaB[x] * ca;
                }
            }

            // Halation
            if (doHal) {
                float hv = bilinearAt(halM, gwL, px0[x], px1[x], pfx[x], lY0, lY1, lFy) * hal;
                if (mono) {
                    float m = hv * 0.5f;
                    r += m; g += m; b += m;
                } else {
                    r += hv;
                    g += 0.32f * hv;
                    b += 0.1f * hv;
                }
            }

            // Bloom (ekran birleştirme)
            if (doBloom) {
                float br = bilinearAt(bR, gwL, px0[x], px1[x], pfx[x], lY0, lY1, lFy) * bloom;
                float bg = bilinearAt(bG, gwL, px0[x], px1[x], pfx[x], lY0, lY1, lFy) * bloom;
                float bb = bilinearAt(bB, gwL, px0[x], px1[x], pfx[x], lY0, lY1, lFy) * bloom;
                r = 1f - (1f - clamp01(r)) * (1f - br);
                g = 1f - (1f - clamp01(g)) * (1f - bg);
                b = 1f - (1f - clamp01(b)) * (1f - bb);
            }

            // Vignette: önceden hesaplanmış eğri tablosu
            if (doVig) {
                float d = vx[x] + vigY;
                if (d > 1f) d = 1f;
                float pos = d * VIG_STEPS;
                int vi = (int) pos;
                if (vi >= VIG_STEPS) vi = VIG_STEPS - 1;
                float v = vc[vi] + (vc[vi + 1] - vc[vi]) * (pos - vi);
                r *= v; g *= v; b *= v;
            }

            // Orijinal ile karıştır
            dst[dstOff + x] = 0xFF000000
                    | (to8(r0 + (r - r0) * amount) << 16)
                    | (to8(g0 + (g - g0) * amount) << 8)
                    | to8(b0 + (b - b0) * amount);
        }
    }

    /**
     * Gren satırını tek geçişte hazırlar: lattice hash'leri satır başına
     * bir kez hesaplanır, piksel başına yalnızca interpolasyon kalır.
     */
    private void prepareGrainRow(int y, Scratch s) {
        fillNoise(grainLo, y, 0.75f, s.grain, s, true);
        fillNoise(grainHi, y, 0.45f, s.grain, s, false);
        if (chromaActive) {
            fillNoise(chromaLo, y, 1f, s.chromaR, s, true);
            fillNoise(chromaMid, y, 0.6f, s.chromaG, s, true);
            fillNoise(chromaHi, y, 1f, s.chromaB, s, true);
        }
    }

    private void fillNoise(NoiseLayer layer, int y, float weight,
                           float[] dest, Scratch s, boolean overwrite) {
        final int len = layer.cells;
        final float cell = layer.cell;
        final int y0 = (int) (y / cell);
        final float ty = (float) y / cell - y0;
        final float sy = ty * ty * (3f - 2f * ty);

        final float[] a = s.latA, b = s.latB;
        final int seedL = layer.seed;
        for (int c = 0; c < len; c++) a[c] = Noise.hash(c, y0, seedL);
        for (int c = 0; c < len; c++) b[c] = Noise.hash(c, y0 + 1, seedL);

        final int[] x0 = layer.x0;
        final float[] sxA = layer.sx;
        if (overwrite) {
            for (int x = 0; x < width; x++) {
                int i = x0[x];
                float sx = sxA[x];
                float h00 = a[i], h10 = a[i + 1];
                float h01 = b[i], h11 = b[i + 1];
                float v = (h10 - h00) * sx + h00 + (h01 - h00) * sy
                        + (h00 - h10 - h01 + h11) * sx * sy;
                dest[x] = v * weight;
            }
        } else {
            for (int x = 0; x < width; x++) {
                int i = x0[x];
                float sx = sxA[x];
                float h00 = a[i], h10 = a[i + 1];
                float h01 = b[i], h11 = b[i + 1];
                float v = (h10 - h00) * sx + h00 + (h01 - h00) * sy
                        + (h00 - h10 - h01 + h11) * sx * sy;
                dest[x] += v * weight;
            }
        }
    }
}
