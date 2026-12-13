package com.example.lofi.engine;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Standart .cube 3B LUT okuyucu + trilinear örnekleme. */
public final class Lut3D {

    private final int size;
    private final float[] data;
    private final float domainMin, domainMax;
    /** (size-1)/span; sample() içinde bölme yerine çarpma kullanılır. */
    private final float scale;

    private Lut3D(int size, float[] data, float domainMin, float domainMax) {
        this.size = size;
        this.data = data;
        this.domainMin = domainMin;
        this.domainMax = domainMax;
        this.scale = (size - 1) / (domainMax - domainMin);
    }

    public int size() { return size; }

    private static boolean isSpace(char c) {
        // Eski regex split("\\s+") tanımı: [ \t\n\x0B\f\r]
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    private static int skipSpace(String s, int from) {
        int i = from;
        while (i < s.length() && isSpace(s.charAt(i))) i++;
        return i;
    }

    /** from konumundan sonraki ilk belirteci döner; yoksa eski p[1] erişimi gibi hata verir. */
    private static String tokenAt(String s, int from) {
        int start = skipSpace(s, from);
        if (start >= s.length()) throw new ArrayIndexOutOfBoundsException(1);
        int end = start;
        while (end < s.length() && !isSpace(s.charAt(end))) end++;
        return s.substring(start, end);
    }

    // Binary LUT biçimi v1 (20 bayt başlık, big-endian):
    // 0-3: "LF3D" imza, 4: sürüm (=1), 5: kodlama (=1: uint8, değer = bayt/255),
    // 6-7: size (uint16), 8-11: domainMin (float32), 12-15: domainMax (float32),
    // 16-19: veri sayısı (uint32, size^3*3). Ardından kodlanmış veri gelir.
    private static final int BIN_HEADER_BYTES = 20;
    private static final int BIN_VERSION = 1;
    private static final int BIN_ENCODING_U8 = 1;

    private static boolean isBinary(byte[] bytes) {
        return bytes != null && bytes.length >= 4
                && bytes[0] == 'L' && bytes[1] == 'F' && bytes[2] == '3' && bytes[3] == 'D';
    }

    /** .cube metin içeriğini ya da LF3D binary içeriğini ayrıştırır. */
    public static Lut3D parse(byte[] bytes) throws IOException {
        if (isBinary(bytes)) return parseBinary(bytes);
        return parseText(bytes);
    }

    private static Lut3D parseBinary(byte[] bytes) throws IOException {
        if (bytes.length < BIN_HEADER_BYTES)
            throw new IOException("LUT binary başlığı eksik: " + bytes.length + " / " + BIN_HEADER_BYTES);
        int version = bytes[4] & 0xFF;
        if (version != BIN_VERSION)
            throw new IOException("Desteklenmeyen LUT binary sürümü: " + version);
        int encoding = bytes[5] & 0xFF;
        if (encoding != BIN_ENCODING_U8)
            throw new IOException("Desteklenmeyen LUT binary kodlaması: " + encoding);
        int size = ((bytes[6] & 0xFF) << 8) | (bytes[7] & 0xFF);
        if (size < 2 || size > 129) throw new IOException("Geçersiz LUT_3D_SIZE: " + size);
        float dmin = Float.intBitsToFloat(((bytes[8] & 0xFF) << 24) | ((bytes[9] & 0xFF) << 16)
                | ((bytes[10] & 0xFF) << 8) | (bytes[11] & 0xFF));
        float dmax = Float.intBitsToFloat(((bytes[12] & 0xFF) << 24) | ((bytes[13] & 0xFF) << 16)
                | ((bytes[14] & 0xFF) << 8) | (bytes[15] & 0xFF));
        long count = ((bytes[16] & 0xFFL) << 24) | ((bytes[17] & 0xFFL) << 16)
                | ((bytes[18] & 0xFFL) << 8) | (bytes[19] & 0xFFL);
        int expected = size * size * size * 3;
        if (count != expected)
            throw new IOException("LUT binary veri sayısı hatalı: " + count + " / " + expected);
        int payload = bytes.length - BIN_HEADER_BYTES;
        if (payload != expected)
            throw new IOException("LUT binary boyutu hatalı: " + payload + " / " + expected);
        float[] data = new float[expected];
        for (int i = 0; i < expected; i++) {
            data[i] = (bytes[BIN_HEADER_BYTES + i] & 0xFF) / 255f;
        }
        return new Lut3D(size, data, dmin, dmax);
    }

    private static Lut3D parseText(byte[] bytes) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        int size = 0;
        float dmin = 0f, dmax = 1f;
        float[] values = new float[8192];
        int count = 0;
        String line;
        while ((line = reader.readLine()) != null) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int len = s.length();
            int firstEnd = 0;
            while (firstEnd < len && !isSpace(s.charAt(firstEnd))) firstEnd++;
            String first = s.substring(0, firstEnd);
            switch (first) {
                case "TITLE":
                case "LUT_1D_SIZE":
                    continue;
                case "LUT_3D_SIZE":
                    size = Integer.parseInt(tokenAt(s, firstEnd));
                    continue;
                case "DOMAIN_MIN":
                    dmin = Float.parseFloat(tokenAt(s, firstEnd));
                    continue;
                case "DOMAIN_MAX":
                    dmax = Float.parseFloat(tokenAt(s, firstEnd));
                    continue;
                default: {
                    int p1 = skipSpace(s, firstEnd);
                    if (p1 >= len) continue;
                    int p1End = p1;
                    while (p1End < len && !isSpace(s.charAt(p1End))) p1End++;
                    int p2 = skipSpace(s, p1End);
                    if (p2 >= len) continue;
                    int p2End = p2;
                    while (p2End < len && !isSpace(s.charAt(p2End))) p2End++;
                    float v0 = Float.parseFloat(first);
                    float v1 = Float.parseFloat(s.substring(p1, p1End));
                    float v2 = Float.parseFloat(s.substring(p2, p2End));
                    if (count + 3 > values.length) {
                        values = Arrays.copyOf(values, Math.max(values.length * 2, count + 3));
                    }
                    values[count++] = v0;
                    values[count++] = v1;
                    values[count++] = v2;
                }
            }
        }
        reader.close();
        if (size < 2 || size > 129) throw new IOException("Geçersiz LUT_3D_SIZE: " + size);
        int expected = size * size * size * 3;
        if (count != expected)
            throw new IOException("LUT verisi eksik: " + count + " / " + expected);

        return new Lut3D(size, Arrays.copyOf(values, count), dmin, dmax);
    }

    /** r,g,b (0..1) -> out[0..2]. out dizisi çağıran tarafından sağlanır. */
    public void sample(float r, float g, float b, float[] out) {
        final float[] data = this.data;
        final int sz = size;
        final float dmin = domainMin;
        final float sc = scale;
        float x = Math.max(0f, Math.min(sz - 1f, (r - dmin) * sc));
        float y = Math.max(0f, Math.min(sz - 1f, (g - dmin) * sc));
        float z = Math.max(0f, Math.min(sz - 1f, (b - dmin) * sc));

        int x0 = (int) x, y0 = (int) y, z0 = (int) z;
        int x1 = Math.min(x0 + 1, sz - 1);
        int y1 = Math.min(y0 + 1, sz - 1);
        int z1 = Math.min(z0 + 1, sz - 1);
        float fx = x - x0, fy = y - y0, fz = z - z0;
        float wx0 = 1f - fx, wx1 = fx;
        float wy0 = 1f - fy, wy1 = fy;
        float wz0 = 1f - fz, wz1 = fz;

        out[0] = out[1] = out[2] = 0f;

        // Toplama sırası eski döngülerle aynı: dz (z0,z1), dy (y0,y1), dx (x0,x1).
        int idx;
        float w;

        idx = (((z0 * sz + y0) * sz) + x0) * 3;
        w = wx0 * wy0 * wz0;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z0 * sz + y0) * sz) + x1) * 3;
        w = wx1 * wy0 * wz0;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z0 * sz + y1) * sz) + x0) * 3;
        w = wx0 * wy1 * wz0;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z0 * sz + y1) * sz) + x1) * 3;
        w = wx1 * wy1 * wz0;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z1 * sz + y0) * sz) + x0) * 3;
        w = wx0 * wy0 * wz1;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z1 * sz + y0) * sz) + x1) * 3;
        w = wx1 * wy0 * wz1;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z1 * sz + y1) * sz) + x0) * 3;
        w = wx0 * wy1 * wz1;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;

        idx = (((z1 * sz + y1) * sz) + x1) * 3;
        w = wx1 * wy1 * wz1;
        out[0] += data[idx] * w;
        out[1] += data[idx + 1] * w;
        out[2] += data[idx + 2] * w;
    }
}
