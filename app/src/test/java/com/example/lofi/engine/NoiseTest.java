package com.example.lofi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

/** {@link Noise} determinizm ve smoothstep testleri. */
public class NoiseTest {

    @Test
    public void valueIsRepeatableForSameCoordinatesAndSeed() {
        float first = Noise.value(12.5f, 7.25f, 4f, 42);
        float second = Noise.value(12.5f, 7.25f, 4f, 42);

        assertEquals(first, second, 0f);
    }

    @Test
    public void differentSeedProducesDifferentValue() {
        float first = Noise.value(12.5f, 7.25f, 4f, 1);
        float second = Noise.value(12.5f, 7.25f, 4f, 2);

        assertNotEquals(first, second, 0f);
    }

    @Test
    public void smoothstepHitsEdgeValuesAndClampsOutside() {
        assertEquals(0f, Noise.smoothstep(0f, 1f, 0f), 0f);
        assertEquals(1f, Noise.smoothstep(0f, 1f, 1f), 0f);
        assertEquals(0.5f, Noise.smoothstep(0f, 1f, 0.5f), 1e-6f);
        assertEquals(0f, Noise.smoothstep(0f, 1f, -3f), 0f);
        assertEquals(1f, Noise.smoothstep(0f, 1f, 3f), 0f);
    }
}
