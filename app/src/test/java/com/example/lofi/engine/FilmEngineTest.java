package com.example.lofi.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.util.Arrays;

import org.junit.Test;

/**
 * {@link FilmEngine#processRow} çok küçük nötr görüntüde opak ve
 * deterministik ARGB üretmeli. Android Bitmap gerektirmez.
 */
public class FilmEngineTest {

    private static final int WIDTH = 4;
    private static final int HEIGHT = 4;
    private static final int NEUTRAL_GRAY = 0xFF808080;
    private static final long SEED = 0xCAFEBABEL;

    @Test
    public void processRowProducesOpaqueDeterministicPixels() {
        int[] first = develop();
        int[] second = develop();

        assertArrayEquals(first, second);
        for (int pixel : first) {
            assertEquals(0xFF, (pixel >>> 24));
        }
    }

    /** FilmEngine.NEUTRAL ile 4x4 görüntüyü satır satır işler. */
    private static int[] develop() {
        int[] image = new int[WIDTH * HEIGHT];
        Arrays.fill(image, NEUTRAL_GRAY);
        int[] thumb = new int[4];
        Arrays.fill(thumb, NEUTRAL_GRAY);

        FilmEngine engine = new FilmEngine(FilmStock.NEUTRAL, SEED, WIDTH, HEIGHT, thumb, 2, 2);
        int[] src = new int[WIDTH];
        int[] dst = new int[WIDTH];
        for (int y = 0; y < HEIGHT; y++) {
            System.arraycopy(image, y * WIDTH, src, 0, WIDTH);
            engine.processRow(y, src, dst);
            System.arraycopy(dst, 0, image, y * WIDTH, WIDTH);
        }
        return image;
    }
}
