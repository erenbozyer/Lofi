package com.example.lofi.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;

import org.junit.Test;

/** {@link WhiteBalance} kazanç tahmini sınır testleri. */
public class WhiteBalanceTest {

    private static final float MIN_GAIN = 0.75f;
    private static final float MAX_GAIN = 1.15f;

    private static int argb(int r, int g, int b) {
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int[] filled(int size, int argb) {
        int[] px = new int[size];
        Arrays.fill(px, argb);
        return px;
    }

    @Test
    public void neutralGrayYieldsGainsNearOne() {
        int[] px = filled(100, argb(128, 128, 128));

        float[] gains = WhiteBalance.gains(px, px.length);

        assertEquals(1f, gains[0], 0.02f);
        assertEquals(1f, gains[1], 0.02f);
        assertEquals(1f, gains[2], 0.02f);
    }

    @Test
    public void gainsStayWithinConfiguredBounds() {
        // Kırmızı baskın sahne: yeşil/mavi kazancı üst sınıra dayanır.
        int[] px = filled(100, argb(240, 40, 40));

        float[] gains = WhiteBalance.gains(px, px.length);

        for (float g : gains) {
            assertTrue("kazanç alt sınırın altında: " + g, g >= MIN_GAIN - 1e-4f);
            assertTrue("kazanç üst sınırı aşıyor: " + g, g <= MAX_GAIN + 1e-4f);
        }
        assertEquals(MAX_GAIN, gains[1], 1e-4f);
        assertEquals(MAX_GAIN, gains[2], 1e-4f);
    }

    @Test
    public void emptyInputReturnsIdentityGains() {
        float[] gains = WhiteBalance.gains(new int[0], 0);

        assertArrayEquals(new float[]{1f, 1f, 1f}, gains, 0f);
    }
}
