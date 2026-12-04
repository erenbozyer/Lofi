package com.example.lofi;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.example.lofi.engine.FilmStock;
import com.example.lofi.engine.FilmLibrary;
import com.example.lofi.engine.Lut3D;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** 515 film tarifini (451 XMP + 64 LUT) deneyebileceğiniz demo. */
public class MainActivity extends Activity {

    private static final int REQ_LUT = 1001;

    private ImageView image;
    private TextView info;
    private Bitmap source;
    private FilmLibrary library;
    private List<FilmLibrary.Entry> entries = new ArrayList<>();
    private FilmLibrary.Entry current;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        int pad = 24;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(21, 17, 14));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Lofi — Film Engine");
        title.setTextColor(Color.rgb(242, 230, 208));
        title.setTextSize(22f);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        info = new TextView(this);
        info.setTextColor(Color.rgb(232, 100, 42));
        info.setTextSize(15f);
        info.setGravity(Gravity.CENTER);
        root.addView(info);

        image = new ImageView(this);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        root.addView(image, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);

        Button pick = new Button(this);
        pick.setText("Film seç");
        pick.setOnClickListener(v -> showFilmPicker());
        buttons.addView(pick);

        Button load = new Button(this);
        load.setText(".cube yükle");
        load.setOnClickListener(v -> openFilePicker());
        buttons.addView(load);
        root.addView(buttons);

        setContentView(root);

        source = makeTestImage(480, 320);
        image.setImageBitmap(source);

        new Thread(() -> {
            try {
                FilmLibrary lib = FilmLibrary.load(getApplicationContext());
                runOnUiThread(() -> {
                    library = lib;
                    entries = lib.entries();
                    info.setText("Katalog: " + entries.size() + " film yüklendi");
                    FilmLibrary.Entry def = null;
                    for (FilmLibrary.Entry e : entries) {
                        if (e.name.contains("Portra 400")) { def = e; break; }
                    }
                    apply(def != null ? def : (entries.isEmpty() ? null : entries.get(0)));
                });
            } catch (Exception e) {
                runOnUiThread(() -> info.setText("Katalog hatası: " + e.getMessage()));
            }
        }, "catalog").start();
    }

    private void apply(FilmLibrary.Entry entry) {
        if (entry == null || busy) return;
        current = entry;
        busy = true;
        info.setText("Yıkanıyor: " + entry.name);

        final FilmLibrary.Entry e = entry;
        new Thread(() -> {
            try {
                Lut3D lut = e.isLut() ? Lut3D.parse(library.readLut(e)) : null;
                FilmStock stock = e.isLut() ? FilmStock.NEUTRAL : e.stock;
                long seed = e.name.hashCode() * 1000003L;
                runOnUiThread(() -> Developer.develop(this, source, stock, seed, lut,
                        new Developer.Listener() {
                            @Override public void onProgress(int done, int total) {
                                info.setText("Yıkanıyor: " + e.name + "  %" + (done * 100 / total));
                            }
                            @Override public void onResult(Bitmap result) {
                                busy = false;
                                image.setImageBitmap(result);
                                info.setText(e.name + "  ·  " + e.source);
                            }
                            @Override public void onError(Exception ex) {
                                busy = false;
                                info.setText("Hata: " + ex.getMessage());
                            }
                        }));
            } catch (Exception ex) {
                runOnUiThread(() -> { busy = false; info.setText("LUT hatası: " + ex.getMessage()); });
            }
        }, "lut-load").start();
    }

    private void showFilmPicker() {
        if (library == null || entries.isEmpty()) return;
        String[] names = new String[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            names[i] = entries.get(i).name + "  [" + entries.get(i).source + "]";
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Film seç (" + entries.size() + ")");
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        list.setOnItemClickListener((parent, view, pos, id) -> apply(entries.get(pos)));
        b.setView(list);
        b.setNegativeButton("Kapat", null);
        b.show();
    }

    private void openFilePicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQ_LUT);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_LUT || res != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            File dir = new File(getFilesDir(), "imported-luts");
            if (!dir.exists()) dir.mkdirs();
            File dest = new File(dir, System.currentTimeMillis() + ".cube");
            InputStream in = getContentResolver().openInputStream(uri);
            if (in == null) return;
            FileOutputStream out = new FileOutputStream(dest);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.close();

            FilmLibrary lib = FilmLibrary.load(getApplicationContext());
            library = lib;
            entries = lib.entries();
            Toast.makeText(this, "LUT yüklendi: " + dest.getName(), Toast.LENGTH_SHORT).show();
            for (FilmLibrary.Entry e : entries) {
                if (dest.equals(e.lutFile)) { apply(e); break; }
            }
        } catch (Exception e) {
            Toast.makeText(this, "Yükleme hatası: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    /** Kamera olmadan efekti görmek için sentetik test görüntüsü. */
    private static Bitmap makeTestImage(int w, int h) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float t = y / (float) h;
                int r = (int) (40 + 180 * t);
                int g = (int) (70 + 120 * (1f - t));
                int b = (int) (120 + 100 * t);

                int bar = x / 80;
                if (y > h * 0.72f) {
                    int[] bars = {0xE8C9A0, 0x3C7A5A, 0xD05A3A, 0x2A2E4A, 0xF2E6D0, 0x6A4A2A};
                    int c = bars[Math.min(bar, bars.length - 1)];
                    r = (r + ((c >> 16) & 255)) / 2;
                    g = (g + ((c >> 8) & 255)) / 2;
                    b = (b + (c & 255)) / 2;
                }
                px[y * w + x] = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(px, 0, w, 0, 0, w, h);

        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFF2C0);
        c.drawCircle(w * 0.78f, h * 0.24f, 34f, p);
        p.setColor(0xAAFFD080);
        c.drawCircle(w * 0.78f, h * 0.24f, 58f, p);
        return bmp;
    }
}
