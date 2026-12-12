package com.example.lofi;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link BurstMerger} saf çoklu kare birleştirme testleri.
 *
 * <p>Sözleşme: {@code mergeRow} her kanal için karelerin medyanını alır,
 * {@code rowCount=1} ise doğrudan kopyalar ve alpha'yı korur; sonuç
 * deterministiktir. Kaynak dosya bu test yazılırken henüz mevcut
 * olmadığı için imzalar görev sözleşmesinden alınmıştır.
 */
public class BurstMergerTest {

    private static int argb(int alpha, int r, int g, int b) {
        return (alpha << 24) | (r << 16) | (g << 8) | b;
    }

    private static int argb(int r, int g, int b) {
        return argb(0xFF, r, g, b);
    }

    private static int red(int pixel) {
        return (pixel >>> 16) & 0xFF;
    }

    private static int green(int pixel) {
        return (pixel >>> 8) & 0xFF;
    }

    private static int blue(int pixel) {
        return pixel & 0xFF;
    }

    private static int alpha(int pixel) {
        return (pixel >>> 24) & 0xFF;
    }

    // ------------------------------------------------------------------
    // mergeRow: rowCount = 1 ve özdeş kareler
    // ------------------------------------------------------------------

    @Test
    public void rowCount1CopiesEveryPixelIncludingAlpha() {
        int[] frame = {
                argb(0x80, 0x11, 0x22, 0x33),
                argb(0x00, 0xFF, 0x00, 0x7F),
                argb(0xFF, 0x00, 0xAB, 0x00),
        };
        // rowCount=1 iken ikinci kare yok sayılmalıdır.
        int[] ignored = {argb(1, 2, 3), argb(4, 5, 6), argb(7, 8, 9)};
        int[] expected = frame.clone();
        int[] out = {1, 2, 3};

        BurstMerger.mergeRow(new int[][]{frame, ignored}, 1, 3, out);

        assertArrayEquals(expected, out);
    }

    @Test
    public void rowCount3IdenticalFramesKeepPixels() {
        int[] frame = {argb(255, 10, 20, 30), argb(0, 0, 0), argb(128, 200, 100, 50)};
        int[] out = new int[3];

        BurstMerger.mergeRow(
                new int[][]{frame, frame.clone(), frame.clone()}, 3, 3, out);

        assertArrayEquals(frame, out);
    }

    @Test
    public void rowCount3KeepsSharedNonOpaqueAlpha() {
        int pixel = argb(0x7F, 40, 50, 60);
        int[] out = new int[1];

        BurstMerger.mergeRow(new int[][]{{pixel}, {pixel}, {pixel}}, 3, 1, out);

        assertEquals(pixel, out[0]);
        assertEquals(0x7F, alpha(out[0]));
    }

    // ------------------------------------------------------------------
    // mergeRow: rowCount = 3 medyan davranışı
    // ------------------------------------------------------------------

    @Test
    public void rowCount3RejectsSinglePixelOutlierPerChannel() {
        // 0. piksel: üçüncü karede R=250 aykırı; G/B üç karede aynı.
        // 1. piksel: ikinci karede G=200 aykırı; R/B üç karede aynı.
        int[] first = {argb(100, 50, 60), argb(10, 20, 30)};
        int[] second = {argb(100, 50, 60), argb(10, 200, 30)};
        int[] third = {argb(250, 50, 60), argb(10, 20, 30)};
        int[] out = new int[2];

        BurstMerger.mergeRow(new int[][]{first, second, third}, 3, 2, out);

        assertEquals(argb(100, 50, 60), out[0]);
        assertEquals(100, red(out[0]));
        assertEquals(50, green(out[0]));
        assertEquals(60, blue(out[0]));
        assertEquals(argb(10, 20, 30), out[1]);
    }

    @Test
    public void rowCount3MedianOfThreeDistinctValuesPerChannel() {
        int[] first = {argb(30, 10, 20)};
        int[] second = {argb(10, 20, 30)};
        int[] third = {argb(20, 30, 10)};
        int[] out = new int[1];

        BurstMerger.mergeRow(new int[][]{first, second, third}, 3, 1, out);

        assertEquals(20, red(out[0]));
        assertEquals(20, green(out[0]));
        assertEquals(20, blue(out[0]));
        assertEquals(0xFF, alpha(out[0]));
    }

    @Test
    public void rowCount3MedianIsDeterministicAndFrameOrderIndependent() {
        int[] a = {argb(10, 200, 30), argb(90, 80, 70)};
        int[] b = {argb(250, 20, 30), argb(10, 80, 250)};
        int[] c = {argb(10, 20, 200), argb(90, 5, 70)};
        int[] firstOut = new int[2];
        int[] secondOut = new int[2];
        int[] permutedOut = new int[2];

        BurstMerger.mergeRow(new int[][]{a, b, c}, 3, 2, firstOut);
        BurstMerger.mergeRow(new int[][]{a, b, c}, 3, 2, secondOut);
        BurstMerger.mergeRow(new int[][]{c, a, b}, 3, 2, permutedOut);

        assertArrayEquals(firstOut, secondOut);
        assertArrayEquals(firstOut, permutedOut);
        // Beklenen medyanlar: (10,20,30), (90,80,70).
        assertArrayEquals(new int[]{argb(10, 20, 30), argb(90, 80, 70)}, firstOut);
    }

    // ------------------------------------------------------------------
    // mergeRow: rowCount = 2 (çift sayı)
    // ------------------------------------------------------------------

    @Test
    public void rowCount2ValueStaysBetweenFramesAndIsDeterministic() {
        // Kaynak dosyası henüz yok: çift sayıda medyanın alt/üst medyan mı
        // yoksa ortalama mı olacağı sözleşmede tanımlı değil. Bu yüzden
        // kesin değer uydurulmaz; kanal değerinin iki kare arasında
        // kalması ve determinizm doğrulanır.
        int[] first = {argb(0xFF, 10, 40, 0)};
        int[] second = {argb(0xFF, 30, 80, 255)};
        int[] out = new int[1];
        int[] repeated = new int[1];

        BurstMerger.mergeRow(new int[][]{first, second}, 2, 1, out);
        BurstMerger.mergeRow(new int[][]{first, second}, 2, 1, repeated);

        assertArrayEquals(out, repeated);
        assertEquals(0xFF, alpha(out[0]));
        assertTrue(red(out[0]) >= 10 && red(out[0]) <= 30);
        assertTrue(green(out[0]) >= 40 && green(out[0]) <= 80);
        assertTrue(blue(out[0]) >= 0 && blue(out[0]) <= 255);
    }

    // ------------------------------------------------------------------
    // mergeRow: boş / sıfır genişlik güvenliği
    // ------------------------------------------------------------------

    @Test
    public void zeroWidthLeavesOutUntouched() {
        int[] frame = new int[0];
        int[] out = {0x11223344, 0x55667788};
        int[] expected = out.clone();

        BurstMerger.mergeRow(new int[][]{frame, frame, frame}, 3, 0, out);

        assertArrayEquals(expected, out);
    }

    @Test
    public void emptyFrameRowsLeavesOutUntouched() {
        int[] out = {0x11223344, 0x55667788, 0x99AABBCC};
        int[] expected = out.clone();

        BurstMerger.mergeRow(new int[0][], 0, 3, out);

        assertArrayEquals(expected, out);
    }

    // ------------------------------------------------------------------
    // chooseFrameCount
    // ------------------------------------------------------------------

    @Test
    public void chooseFrameCountFullClampsRequestedToAtLeast1AndAtMost3() {
        assertEquals(1, BurstMerger.chooseFrameCount(Integer.MIN_VALUE, true));
        assertEquals(1, BurstMerger.chooseFrameCount(-100, true));
        assertEquals(1, BurstMerger.chooseFrameCount(-1, true));
        assertEquals(1, BurstMerger.chooseFrameCount(0, true));
        assertEquals(1, BurstMerger.chooseFrameCount(1, true));
        assertEquals(2, BurstMerger.chooseFrameCount(2, true));
        assertEquals(3, BurstMerger.chooseFrameCount(3, true));
        assertEquals(3, BurstMerger.chooseFrameCount(4, true));
        assertEquals(3, BurstMerger.chooseFrameCount(100, true));
        assertEquals(3, BurstMerger.chooseFrameCount(Integer.MAX_VALUE, true));
    }

    @Test
    public void chooseFrameCountNotFullAlwaysChoosesSingleFrame() {
        assertEquals(1, BurstMerger.chooseFrameCount(-1, false));
        assertEquals(1, BurstMerger.chooseFrameCount(0, false));
        assertEquals(1, BurstMerger.chooseFrameCount(1, false));
        assertEquals(1, BurstMerger.chooseFrameCount(2, false));
        assertEquals(1, BurstMerger.chooseFrameCount(3, false));
        assertEquals(1, BurstMerger.chooseFrameCount(10, false));
    }
}
