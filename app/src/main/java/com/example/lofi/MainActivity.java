package com.example.lofi;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.example.lofi.engine.FilmStock;

/** Film motorunun test görüntüsü üzerinde çalıştığını gösteren demo. */
public class MainActivity extends Activity {

    private ImageView image;
    private TextView info;
    private Bitmap source;
    private int filmIndex = 0;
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

        Button next = new Button(this);
        next.setText("Sonraki film");
        next.setOnClickListener(v -> applyNext());
        root.addView(next, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);

        source = makeTestImage(480, 320);
        image.setImageBitmap(source);
        applyNext();
    }

    private void applyNext() {
        if (busy) return;
        FilmStock stock = FilmStock.LITE[filmIndex % FilmStock.LITE.length];
        filmIndex++;
        busy = true;
        info.setText("Yıkanıyor: " + stock.name + " …");

        long seed = "LofiDemo".hashCode() * 1000003L;
        Developer.develop(this, source, stock, seed, new Developer.Listener() {
            @Override
            public void onProgress(int done, int total) {
                info.setText("Yıkanıyor: " + stock.name + "  %" + (done * 100 / total));
            }

            @Override
            public void onResult(Bitmap result) {
                busy = false;
                image.setImageBitmap(result);
                info.setText(stock.name + " · " + stock.description);
            }

            @Override
            public void onError(Exception e) {
                busy = false;
                info.setText("Hata: " + e.getMessage());
            }
        });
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

                // renk şeritleri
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

        // halation / bloom için parlak ışık kaynağı
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0xFFFFF2C0);
        c.drawCircle(w * 0.78f, h * 0.24f, 34f, p);
        p.setColor(0xAAFFD080);
        c.drawCircle(w * 0.78f, h * 0.24f, 58f, p);
        return bmp;
    }
}
