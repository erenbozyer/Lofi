package com.example.lofi.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * {@link FilmStock#fromJson} katalog kaydı okuma testleri.
 *
 * <p>JVM birim testlerinde `org.json` Android stub'ı olduğu için bu sınıf
 * androidTest altında çalışır; gerçek org.json uygulamasını kullanır.</p>
 */
@RunWith(AndroidJUnit4.class)
public class FilmStockTest {

    @Test
    public void fromJsonReadsProvidedFields() throws Exception {
        JSONObject json = new JSONObject();
        json.put("id", "kodak_portra_400");
        json.put("name", "Kodak Portra 400");
        json.put("description", "Warm skin tones");
        json.put("iso", 400);
        json.put("mono", false);
        json.put("strength", 88.5);
        json.put("contrast", -4);
        json.put("grainSize", 1.4);
        json.put("rolloff", "WARM");
        json.put("curve", "SOFT");
        json.put("shadowTone", new JSONArray().put(32).put(24).put(26));
        json.put("colorSep", new JSONArray().put(1.04).put(1.0).put(0.96));

        FilmStock stock = FilmStock.fromJson(json);

        assertEquals("kodak_portra_400", stock.id);
        assertEquals("Kodak Portra 400", stock.name);
        assertEquals("Warm skin tones", stock.description);
        assertEquals(400, stock.iso);
        assertFalse(stock.mono);
        assertEquals(88.5f, stock.strength, 1e-4f);
        assertEquals(-4f, stock.contrast, 1e-4f);
        assertEquals(1.4f, stock.grainSize, 1e-4f);
        assertEquals(FilmStock.Rolloff.WARM, stock.rolloff);
        assertEquals(FilmStock.Curve.SOFT, stock.curve);
        assertArrayEquals(new int[]{32, 24, 26}, stock.shadowTone);
        assertArrayEquals(new float[]{1.04f, 1f, 0.96f}, stock.colorSep, 1e-4f);
    }

    @Test
    public void fromJsonUsesSafeDefaultsWhenFieldsMissing() throws Exception {
        JSONObject json = new JSONObject();
        json.put("rolloff", "NOT_A_ROLLOFF");
        json.put("curve", "NOT_A_CURVE");

        FilmStock stock = FilmStock.fromJson(json);

        assertEquals("preset", stock.id);
        assertEquals("Preset", stock.name);
        assertEquals("", stock.description);
        assertEquals(400, stock.iso);
        assertFalse(stock.mono);
        assertEquals(100f, stock.strength, 0f);
        assertEquals(0f, stock.exposureEv, 0f);
        assertEquals(0f, stock.contrast, 0f);
        assertEquals(1.2f, stock.grainSize, 1e-4f);
        assertEquals(0.1f, stock.grainChroma, 1e-4f);
        assertEquals(10f, stock.halation, 1e-4f);
        assertEquals(12f, stock.vignette, 1e-4f);
        assertEquals(FilmStock.Rolloff.NEUTRAL, stock.rolloff);
        assertEquals(FilmStock.Curve.CREAMY, stock.curve);
        assertArrayEquals(new int[]{20, 20, 20}, stock.shadowTone);
        assertArrayEquals(new float[]{1f, 1f, 1f}, stock.colorSep, 0f);
    }

    @Test
    public void byIdFallsBackToFirstStockForUnknownId() {
        assertSame(FilmStock.ALL[0], FilmStock.byId("bilinmeyen-stok"));
        assertSame(FilmStock.ALL[0], FilmStock.byId("portrait400"));
    }
}
