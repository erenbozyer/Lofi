package com.example.lofi.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.Test;

/** {@link Lut3D} .cube ayrıştırma ve trilinear örnekleme testleri. */
public class Lut3DTest {

    /** 2x2x2 kimlik LUT'u; değerler R en hızlı olacak şekilde yazılır. */
    private static byte[] identityCube() {
        StringBuilder sb = new StringBuilder();
        sb.append("TITLE \"identity\"\n");
        sb.append("DOMAIN_MIN 0.0 0.0 0.0\n");
        sb.append("DOMAIN_MAX 1.0 1.0 1.0\n");
        sb.append("LUT_3D_SIZE 2\n");
        for (int b = 0; b < 2; b++) {
            for (int g = 0; g < 2; g++) {
                for (int r = 0; r < 2; r++) {
                    sb.append(r).append(' ').append(g).append(' ').append(b).append('\n');
                }
            }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void parseReadsSizeAndSkipsHeaderLines() throws IOException {
        Lut3D lut = Lut3D.parse(identityCube());
        assertEquals(2, lut.size());
    }

    @Test
    public void sampleInterpolatesIdentityCube() throws IOException {
        Lut3D lut = Lut3D.parse(identityCube());
        float[] out = new float[3];

        lut.sample(0.25f, 0.5f, 0.75f, out);

        assertEquals(0.25f, out[0], 1e-4f);
        assertEquals(0.5f, out[1], 1e-4f);
        assertEquals(0.75f, out[2], 1e-4f);
    }

    @Test
    public void sampleClampsOutOfRangeInput() throws IOException {
        Lut3D lut = Lut3D.parse(identityCube());
        float[] out = new float[3];

        lut.sample(-0.5f, 0.5f, 1.5f, out);

        assertEquals(0f, out[0], 1e-4f);
        assertEquals(0.5f, out[1], 1e-4f);
        assertEquals(1f, out[2], 1e-4f);
    }

    @Test
    public void parseRejectsMissingData() {
        byte[] bytes = "LUT_3D_SIZE 2\n0 0 0\n".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Lut3D.parse(bytes));
    }

    @Test
    public void parseRejectsInvalidSize() {
        byte[] bytes = "LUT_3D_SIZE 1\n0 0 0\n".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> Lut3D.parse(bytes));
    }
}
