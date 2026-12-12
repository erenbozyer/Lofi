package com.example.lofi;

/**
 * Burst kare birleştirme (Aşama 3a): aynı sahnenin ardışık karelerini
 * kanal başına medyan ile tek kareye indirger.
 *
 * <p>Saf Java: yalnızca {@code int[]} ARGB satırları kullanır, Android tipi
 * kullanmaz; JVM birim testleriyle doğrulanabilir. Deterministiktir.</p>
 */
public final class BurstMerger {

    /** Medyan birleştirmede kullanılabilecek en fazla kare sayısı. */
    static final int MAX_FRAMES = 3;
    /** En az kare sayısı (tek kare yolu). */
    static final int MIN_FRAMES = 1;

    private BurstMerger() { }

    /**
     * Bir satırı (veya düz bant tamponunu) kareler arasında birleştirir.
     *
     * <p>Birincil sözleşme tek satırdır: {@code frameRows[i]}, mevcut bant
     * için i. karenin ARGB {@code int[]} satırıdır (uzunluğu {@code width}).
     * {@code rowCount}, geçerli kare satırı sayısıdır ve {@code frameRows}
     * içindeki ilk {@code rowCount} yuva kullanılır. {@code rowCount == 1}
     * ise ilk kare aynen kopyalanır. İki karede medyan, kanal başına
     * iki değerin ortalamasıdır; üç karede kanal başına medyandır.
     * Alpha ilk geçerli kareden korunur.</p>
     *
     * <p>Geriye dönük esneklik: {@code rowCount > 3} ve
     * {@code out.length == rowCount * width} ise girişler düz bant tamponları
     * (her biri {@code out.length} uzunluğunda) sayılır ve tüm yuvalar
     * üzerinden aynı medyan uygulanır.</p>
     *
     * <p>Null/bozuk girdiler istisna fırlatmadan yoksayılır; hiç geçerli
     * kare yoksa {@code out} değiştirilmez.</p>
     *
     * @param frameRows kare satırları (slot başına bir kare)
     * @param rowCount  geçerli kare satırı sayısı
     * @param width     satır genişliği (piksel)
     * @param out       sonuç tamponu
     */
    public static void mergeRow(int[][] frameRows, int rowCount, int width, int[] out) {
        if (frameRows == null || frameRows.length == 0 || out == null
                || width <= 0 || out.length == 0) {
            return;
        }

        // Düz bant esnekliği: rowCount kare sayısı olamayacak kadar büyükse
        // ve çıktı tam bant boyundaysa her kare bir bant tamponudur.
        boolean band = false;
        if (out.length > width && rowCount > MAX_FRAMES
                && (long) rowCount * width == out.length) {
            for (int[] frameRow : frameRows) {
                if (frameRow != null && frameRow.length >= out.length) {
                    band = true;
                    break;
                }
            }
        }

        final int pixels = band ? out.length : Math.min(width, out.length);
        final int frameLimit;
        if (band) {
            frameLimit = frameRows.length;
        } else {
            if (rowCount <= 0) return;
            frameLimit = Math.min(rowCount, frameRows.length);
        }
        if (frameLimit <= 0) return;

        for (int i = 0; i < pixels; i++) {
            int v0 = 0;
            int v1 = 0;
            int v2 = 0;
            int n = 0;
            int alpha = 0xFF000000;
            for (int f = 0; f < frameLimit && n < 3; f++) {
                int[] row = frameRows[f];
                if (row == null || i >= row.length) continue;
                int p = row[i];
                if (n == 0) {
                    v0 = p;
                    alpha = p & 0xFF000000;
                } else if (n == 1) {
                    v1 = p;
                } else {
                    v2 = p;
                }
                n++;
            }
            if (n == 0) continue;
            if (n == 1) {
                out[i] = v0;
            } else if (n == 2) {
                int r = (((v0 >> 16) & 0xFF) + ((v1 >> 16) & 0xFF)) / 2;
                int g = (((v0 >> 8) & 0xFF) + ((v1 >> 8) & 0xFF)) / 2;
                int b = ((v0 & 0xFF) + (v1 & 0xFF)) / 2;
                out[i] = alpha | (r << 16) | (g << 8) | b;
            } else {
                int r = median3((v0 >> 16) & 0xFF, (v1 >> 16) & 0xFF, (v2 >> 16) & 0xFF);
                int g = median3((v0 >> 8) & 0xFF, (v1 >> 8) & 0xFF, (v2 >> 8) & 0xFF);
                int b = median3(v0 & 0xFF, v1 & 0xFF, v2 & 0xFF);
                out[i] = alpha | (r << 16) | (g << 8) | b;
            }
        }
    }

    /** Üç değerin medyanı; dizi ayırmadan min/max ile hesaplanır. */
    private static int median3(int a, int b, int c) {
        int lo = Math.min(a, Math.min(b, c));
        int hi = Math.max(a, Math.max(b, c));
        return a + b + c - lo - hi;
    }

    /**
     * İstenen kare sayısını donanım seviyesine göre güvenli aralığa çeker.
     *
     * <p>Tam donanım seviyesinde (FULL) aralık 1..3'tür. Diğer seviyelerde
     * (LIMITED/LEGACY/bilinmiyor) çoklu kare garanti edilemediğinden güvenli
     * aralık tek kareye iner. Aralık dışı istekler uçlara kenetlenir.</p>
     *
     * @param requested         istenen kare sayısı
     * @param hardwareLevelFull donanım seviyesi FULL ise true
     * @return 1..3 aralığında güvenli kare sayısı
     */
    public static int chooseFrameCount(int requested, boolean hardwareLevelFull) {
        if (!hardwareLevelFull) return MIN_FRAMES;
        if (requested < MIN_FRAMES) return MIN_FRAMES;
        if (requested > MAX_FRAMES) return MAX_FRAMES;
        return requested;
    }
}
