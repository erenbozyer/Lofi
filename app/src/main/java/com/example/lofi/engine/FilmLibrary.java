package com.example.lofi.engine;

import android.content.Context;
import android.content.res.AssetManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Varlık klasöründeki 451 XMP preset'i ve 64 .cube LUT'u listeler. */
public final class FilmLibrary {

    public static final class Entry {
        public final String name;
        public final String category;
        public final String source;
        public final FilmStock stock;
        public final String lutAsset;
        public final File lutFile;

        Entry(String name, String category, String source, FilmStock stock, String lutAsset, File lutFile) {
            this.name = name;
            this.category = category;
            this.source = source;
            this.stock = stock;
            this.lutAsset = lutAsset;
            this.lutFile = lutFile;
        }

        public boolean isLut() { return lutAsset != null || lutFile != null; }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final AssetManager assets;

    private FilmLibrary(AssetManager assets) { this.assets = assets; }

    public static FilmLibrary load(Context context) throws Exception {
        FilmLibrary lib = new FilmLibrary(context.getAssets());

        // 451 XMP -> JSON (MIT: peva3/EmulsionPresets)
        String presetJson = readAsset(lib.assets, "presets/film_presets.json");
        JSONObject presets = new JSONObject(presetJson);
        JSONArray arr = presets.optJSONArray("presets");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                lib.entries.add(new Entry(
                        o.optString("name", "Preset"),
                        o.optString("category", "Film"),
                        "XMP",
                        FilmStock.fromJson(o), null, null));
            }
        }

        // 64 .cube LUT (MIT: lut.openanthropic.com)
        String lutJson = readAsset(lib.assets, "luts/luts.json");
        JSONObject luts = new JSONObject(lutJson);
        JSONArray la = luts.optJSONArray("luts");
        if (la != null) {
            for (int i = 0; i < la.length(); i++) {
                JSONObject o = la.getJSONObject(i);
                lib.entries.add(new Entry(
                        o.optString("name", "LUT"),
                        "3D LUT", "cube",
                        FilmStock.NEUTRAL,
                        "luts/" + o.optString("file"), null));
            }
        }

        // Kullanıcının içe aktardığı .cube dosyaları
        File imported = new File(context.getFilesDir(), "imported-luts");
        File[] files = imported.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.getName().toLowerCase().endsWith(".cube"))
                    lib.entries.add(new Entry(f.getName(), "İçe aktarılan", "user", FilmStock.NEUTRAL, null, f));
            }
        }
        return lib;
    }

    public List<Entry> entries() { return Collections.unmodifiableList(entries); }

    public byte[] readLut(Entry entry) throws IOException {
        if (entry.lutFile != null) {
            FileInputStream in = new FileInputStream(entry.lutFile);
            try { return readAll(in); } finally { in.close(); }
        }
        if (entry.lutAsset != null) return readAssetBytes(assets, entry.lutAsset);
        throw new IOException("Bu kayıt LUT değil");
    }

    /** roll.json içinde saklanan yoldan LUT okur (asset veya mutlak dosya). */
    public byte[] readLutByPath(String path) throws IOException {
        if (path == null) throw new IOException("LUT yolu yok");
        if (path.startsWith("luts/")) return readAssetBytes(assets, path);
        File f = new File(path);
        if (!f.isFile()) throw new IOException("LUT bulunamadı: " + path);
        FileInputStream in = new FileInputStream(f);
        try { return readAll(in); } finally { in.close(); }
    }

    /** Tarif adına göre kayıt bulur. */
    public Entry findByName(String name) {
        if (name == null) return null;
        for (Entry e : entries) if (name.equals(e.name)) return e;
        return null;
    }

    private static String readAsset(AssetManager am, String path) throws IOException {
        return new String(readAssetBytes(am, path), "UTF-8");
    }

    private static byte[] readAssetBytes(AssetManager am, String path) throws IOException {
        InputStream in = am.open(path);
        try { return readAll(in); } finally { in.close(); }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
