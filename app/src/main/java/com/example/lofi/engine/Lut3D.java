package com.example.lofi.engine;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Standart .cube 3B LUT okuyucu + trilinear örnekleme. */
public final class Lut3D {

    private final int size;
    private final float[] data;
    private final float domainMin, domainMax;

    private Lut3D(int size, float[] data, float domainMin, float domainMax) {
        this.size = size;
        this.data = data;
        this.domainMin = domainMin;
        this.domainMax = domainMax;
    }

    public int size() { return size; }

    /** .cube dosya içeriğini ayrıştırır. */
    public static Lut3D parse(byte[] bytes) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        int size = 0;
        float dmin = 0f, dmax = 1f;
        List<Float> values = new ArrayList<>();
        String line;
        while ((line = reader.readLine()) != null) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            String[] p = s.split("\\s+");
            switch (p[0]) {
                case "TITLE":
                case "LUT_1D_SIZE":
                    continue;
                case "LUT_3D_SIZE":
                    size = Integer.parseInt(p[1]);
                    continue;
                case "DOMAIN_MIN":
                    dmin = Float.parseFloat(p[1]);
                    continue;
                case "DOMAIN_MAX":
                    dmax = Float.parseFloat(p[1]);
                    continue;
                default:
                    if (p.length >= 3) {
                        values.add(Float.parseFloat(p[0]));
                        values.add(Float.parseFloat(p[1]));
                        values.add(Float.parseFloat(p[2]));
                    }
            }
        }
        reader.close();
        if (size < 2 || size > 129) throw new IOException("Geçersiz LUT_3D_SIZE: " + size);
        int expected = size * size * size * 3;
        if (values.size() != expected)
            throw new IOException("LUT verisi eksik: " + values.size() + " / " + expected);

        float[] data = new float[expected];
        for (int i = 0; i < expected; i++) data[i] = values.get(i);
        return new Lut3D(size, data, dmin, dmax);
    }

    /** r,g,b (0..1) -> out[0..2]. out dizisi çağıran tarafından sağlanır. */
    public void sample(float r, float g, float b, float[] out) {
        float span = domainMax - domainMin;
        float x = Math.max(0f, Math.min(size - 1f, ((r - domainMin) / span) * (size - 1)));
        float y = Math.max(0f, Math.min(size - 1f, ((g - domainMin) / span) * (size - 1)));
        float z = Math.max(0f, Math.min(size - 1f, ((b - domainMin) / span) * (size - 1)));

        int x0 = (int) x, y0 = (int) y, z0 = (int) z;
        int x1 = Math.min(x0 + 1, size - 1);
        int y1 = Math.min(y0 + 1, size - 1);
        int z1 = Math.min(z0 + 1, size - 1);
        float fx = x - x0, fy = y - y0, fz = z - z0;

        out[0] = out[1] = out[2] = 0f;
        for (int dz = 0; dz < 2; dz++) {
            int zz = dz == 0 ? z0 : z1;
            float wz = dz == 0 ? 1f - fz : fz;
            for (int dy = 0; dy < 2; dy++) {
                int yy = dy == 0 ? y0 : y1;
                float wy = dy == 0 ? 1f - fy : fy;
                for (int dx = 0; dx < 2; dx++) {
                    int xx = dx == 0 ? x0 : x1;
                    float wx = dx == 0 ? 1f - fx : fx;
                    int idx = ((zz * size + yy) * size + xx) * 3;
                    float w = wx * wy * wz;
                    out[0] += data[idx] * w;
                    out[1] += data[idx + 1] * w;
                    out[2] += data[idx + 2] * w;
                }
            }
        }
    }
}
