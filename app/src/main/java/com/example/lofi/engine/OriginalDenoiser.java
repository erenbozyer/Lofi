package com.example.lofi.engine;

import android.content.Context;
import android.graphics.Bitmap;

/**
 * Hafif tek kare denoise — ORIG çıktısı için.
 *
 * <p>Stock kameranın çoklu kare temizliğine yaklaşmak için JPEG'in kendi
 * kodlama gürültüsünü ve sensör greninin küçük bileşenini kısar. Film
 * karakterini bozmamak adına yalnızca eşik altındaki detay azaltılır:
 * güçlü kenarlar, dokular ve gren yapısı korunur.</p>
 *
 * <p>Yöntem {@link FilmEngine} içindeki coring yaklaşımının aynısıdır:
 * 1/4 ölçekli luma haritası bulanıklaştırılır, {@code detail = luma - blur}
 * küçükse bir kısmı geri alınır. Kroma için yatay 3 komşu ortalaması
 * uygulanır; güçlü renk kenarları atlanır. İşlem 64 satırlık bantlarla
 * yapılır; tam çözünürlüklü ek geçiş veya büyük geçici dizi yoktur.</p>
 *
 * <p>Güç katsayıları kare boyutuna göre uyarlanır: ≤ 5 MP tam kalite,
 * 5–8 MP kroma yarıya iner, > 8 MP kroma kapanır ve luma %35'e düşer.
 * Kenar eşikleri değişmez; büyük detay her kademede korunur.</p>
 */
public final class OriginalDenoiser {

    /** Bu eşiğin altındaki luma detayı kısılır (0..1); her boyutta aynıdır. */
    private static final float LUMA_EDGE_THRESHOLD = 0.045f;
    /** Bu eşiğin üstündeki renk farkları (kenarlar) korunur. */
    private static final float CHROMA_EDGE = 0.08f;

    /** ≤ 5 MP: tam kalite (luma %45, kroma %30). */
    private static final float LUMA_STRENGTH_FULL = 0.45f;
    private static final float CHROMA_STRENGTH_FULL = 0.30f;
    /** 5–8 MP: luma tam, kroma yarıya iner (%15). */
    private static final float CHROMA_STRENGTH_REDUCED = 0.15f;
    /** > 8 MP: süre için luma %35'e iner, kroma tamamen kapanır. */
    private static final float LUMA_STRENGTH_LARGE = 0.35f;

    /** Kalite kademesi sınırları (megapiksel). */
    private static final float MP_FULL_MAX = 5f;
    private static final float MP_REDUCED_MAX = 8f;

    /** Bellek sınırı için bant yüksekliği. */
    private static final int BAND_ROWS = 64;

    private static final float[] BYTE2F = new float[256];

    static {
        for (int i = 0; i < 256; i++) BYTE2F[i] = i / 255f;
    }

    private OriginalDenoiser() { }

    private static float luma(float r, float g, float b) {
        return r * 0.2126f + g * 0.7152f + b * 0.0722f;
    }

    private static int clampI(int v, int max) {
        return v < 0 ? 0 : (v >= max ? max - 1 : v);
    }

    private static int to8(float v) {
        int i = (int) (v * 255f + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static void blurLine(float[] src, int start, int stride, int length,
                                 int radius, float[] tmp) {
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

    /** Önceden hesaplanmış bilinear örnekleme. */
    private static float bilinearAt(float[] m, int stride,
                                    int x0, int x1, float fx,
                                    int y0, int y1, float fy) {
        int r0 = y0 * stride, r1 = y1 * stride;
        float a = m[r0 + x0], b = m[r0 + x1];
        float c = m[r1 + x0], d = m[r1 + x1];
        return (b - a) * fx + a + (c - a) * fy + (a - b - c + d) * fx * fy;
    }

    /**
     * Bitmap'i yerinde temizler ve aynı örneği döndürür. Bitmap değiştirilemezse
     * mutasyonlu bir kopya üretilip o döndürülür; bu durumda çağıran girdiyi
     * ayrıca serbest bırakmalıdır.
     *
     * @param ctx    uygulama bağlamı (ileride güç yönetimi için ayrılmıştır)
     * @param bitmap çözülmüş ARGB bitmap
     * @return temizlenmiş bitmap veya girdi null ise null
     */
    public static Bitmap denoise(Context ctx, Bitmap bitmap) {
        if (bitmap == null) return null;

        Bitmap target = bitmap;
        if (!target.isMutable()) {
            target = bitmap.copy(Bitmap.Config.ARGB_8888, true);
            if (target == null) return bitmap;
        }

        final int w = target.getWidth();
        final int h = target.getHeight();
        if (w <= 0 || h <= 0) return target;

        // Kalite/süre dengesi kare boyutuna göre seçilir: küçük karelerde tam
        // kalite, büyük karelerde kroma kapanır ve luma hafif düşer. Kenar
        // eşiği her kademede aynıdır; güçlü detay yine korunur.
        final float megapixels = (w * (long) h) / 1_000_000f;
        final float lumaStrength;
        final float chromaStrength;
        if (megapixels <= MP_FULL_MAX) {
            lumaStrength = LUMA_STRENGTH_FULL;
            chromaStrength = CHROMA_STRENGTH_FULL;
        } else if (megapixels <= MP_REDUCED_MAX) {
            lumaStrength = LUMA_STRENGTH_FULL;
            chromaStrength = CHROMA_STRENGTH_REDUCED;
        } else {
            lumaStrength = LUMA_STRENGTH_LARGE;
            chromaStrength = 0f;
        }
        final boolean useChroma = chromaStrength > 0f;

        // 1/4 ölçekli luma haritası + bulanık referans (tek sefer).
        final int tw = Math.max(1, w / 4);
        final int th = Math.max(1, h / 4);
        Bitmap small = Bitmap.createScaledBitmap(target, tw, th, true);
        int[] thumb = new int[tw * th];
        small.getPixels(thumb, 0, tw, 0, 0, tw, th);
        if (small != target) small.recycle();

        float[] midLuma = new float[tw * th];
        for (int i = 0; i < midLuma.length; i++) {
            int p = thumb[i];
            midLuma[i] = luma(BYTE2F[(p >> 16) & 255],
                    BYTE2F[(p >> 8) & 255], BYTE2F[p & 255]);
        }
        boxBlur(midLuma, tw, th, Math.max(1, Math.round(Math.max(tw, th) * 0.0025f)), 2);

        // x ekseni bilinear koordinatları bir kez hazırlanır.
        int[] mx0 = new int[w];
        int[] mx1 = new int[w];
        float[] mfx = new float[w];
        for (int x = 0; x < w; x++) {
            float p = tw * ((x + 0.5f) / w) - 0.5f;
            if (p < 0f) p = 0f; else if (p > tw - 1) p = tw - 1;
            int i = (int) p;
            mx0[x] = i;
            mx1[x] = Math.min(i + 1, tw - 1);
            mfx[x] = p - i;
        }

        // Satır bantları: bant dizisi döngü dışında bir kez ayrılır; son
        // bantta rows gerçek satır sayısıyla sınırlanır.
        final int[] band = new int[w * BAND_ROWS];
        for (int yStart = 0; yStart < h; yStart += BAND_ROWS) {
            int rows = Math.min(BAND_ROWS, h - yStart);
            target.getPixels(band, 0, w, 0, yStart, w, rows);

            for (int r = 0; r < rows; r++) {
                int y = yStart + r;
                float midYf = th * ((y + 0.5f) / h) - 0.5f;
                if (midYf < 0f) midYf = 0f; else if (midYf > th - 1) midYf = th - 1;
                int mY0 = (int) midYf;
                int mY1 = Math.min(mY0 + 1, th - 1);
                float mFy = midYf - mY0;

                int rowOff = r * w;
                float prevCr = 0f, prevCb = 0f;

                for (int x = 0; x < w; x++) {
                    int p = band[rowOff + x];
                    float r0 = BYTE2F[(p >> 16) & 255];
                    float g0 = BYTE2F[(p >> 8) & 255];
                    float b0 = BYTE2F[p & 255];

                    // Luma coring: küçük detayı kıs, kenarları koru.
                    float srcY = luma(r0, g0, b0);
                    float blurred = bilinearAt(midLuma, tw, mx0[x], mx1[x], mfx[x],
                            mY0, mY1, mFy);
                    float detail = srcY - blurred;

                    float nr = r0, ng = g0, nb = b0;
                    if (detail > -LUMA_EDGE_THRESHOLD && detail < LUMA_EDGE_THRESHOLD) {
                        float sub = detail * lumaStrength;
                        nr -= sub;
                        ng -= sub;
                        nb -= sub;
                    }

                    // Kroma coring: yatay 3 komşu ortalaması; renk kenarları korunur.
                    // Büyük karelerde tamamen atlanır (en pahalı adım).
                    if (useChroma) {
                        int xr = x < w - 1 ? x + 1 : x;
                        int pR = band[rowOff + xr];
                        float yR = luma(BYTE2F[(pR >> 16) & 255],
                                BYTE2F[(pR >> 8) & 255], BYTE2F[pR & 255]);
                        float crC = r0 - srcY, cbC = b0 - srcY;
                        float crR = BYTE2F[(pR >> 16) & 255] - yR;
                        float cbR = BYTE2F[pR & 255] - yR;
                        if (x == 0) {
                            prevCr = crC;
                            prevCb = cbC;
                        }
                        float crSm = 0.25f * prevCr + 0.5f * crC + 0.25f * crR;
                        float cbSm = 0.25f * prevCb + 0.5f * cbC + 0.25f * cbR;
                        float crDelta = crSm - crC;
                        float cbDelta = cbSm - cbC;
                        if (crDelta > -CHROMA_EDGE && crDelta < CHROMA_EDGE
                                && cbDelta > -CHROMA_EDGE && cbDelta < CHROMA_EDGE) {
                            float dCr = crDelta * chromaStrength;
                            float dCb = cbDelta * chromaStrength;
                            nr += 1.5748f * dCr;
                            nb += 1.8556f * dCb;
                            ng -= 0.4681f * dCr + 0.1873f * dCb;
                        }
                        prevCr = crC;
                        prevCb = cbC;
                    }

                    band[rowOff + x] = 0xFF000000
                            | (to8(nr) << 16)
                            | (to8(ng) << 8)
                            | to8(nb);
                }
            }

            target.setPixels(band, 0, w, 0, yStart, w, rows);
        }

        return target;
    }
}
