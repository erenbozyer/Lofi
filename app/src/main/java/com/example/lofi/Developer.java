package com.example.lofi;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import com.example.lofi.engine.FilmEngine;
import com.example.lofi.engine.FilmStock;
import com.example.lofi.engine.Lut3D;
import com.example.lofi.engine.WhiteBalance;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Arkaplan efekt hattı.
 * WakeLock'lu "lab" thread'i, CPU sayısına göre (en fazla 8) parçalı
 * ExecutorService havuzu, 64 satırlık bantlar, CountDownLatch.
 *
 * <p>Bantlar bitmap'ten bir kez okunur, dizi içinde yerinde işlenir ve
 * tekrar bitmap'e yazılır; satır başına kopyalama yapılmaz. Kaynak mutable
 * ise bantlar kaynağa geri yazılır (ikinci büyük ARGB ayrılmaz); immutable
 * kaynakta ayrı çıkış bitmap'i kullanılır.</p>
 */
public final class Developer {

    private static final String TAG = "LofiDeveloper";
    private static final int BAND = 64;
    private static final int PARTS = Math.max(2, Math.min(8,
            Runtime.getRuntime().availableProcessors()));

    public interface Listener {
        void onProgress(int doneRows, int totalRows);
        void onResult(Bitmap result);
        void onError(Exception e);
    }

    /** Arkaplanda başlatır; geri çağrılar ana iş parçacığında gelir. */
    public static void develop(Context context, Bitmap src, FilmStock stock, long seed, Listener listener) {
        develop(context, src, stock, seed, null, listener);
    }

    /** 3B LUT ile birlikte uygular. */
    public static void develop(Context context, Bitmap src, FilmStock stock, long seed,
                               Lut3D lut, Listener listener) {
        final Context app = context.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                Bitmap result = process(app, src, stock, seed, lut,
                        (done, total) -> ui.post(() -> listener.onProgress(done, total)));
                ui.post(() -> listener.onResult(result));
            } catch (Exception e) {
                Log.e(TAG, "develop failed", e);
                ui.post(() -> listener.onError(e));
            }
        }, "lab").start();
    }

    /** Senkron sürüm (lab kuyruğundan çağrılır). */
    public static Bitmap developSync(Context ctx, Bitmap src, FilmStock stock, long seed, Lut3D lut)
            throws InterruptedException {
        return process(ctx.getApplicationContext(), src, stock, seed, lut, (done, total) -> { });
    }

    private static Bitmap process(Context ctx, Bitmap src, FilmStock stock, long seed, Lut3D lut,
                                  Progress progress) throws InterruptedException {
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock lock = pm == null ? null : pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Lofi:lab");
        if (lock != null) lock.acquire(2 * 60 * 60 * 1000L);

        ExecutorService pool = Executors.newFixedThreadPool(PARTS);
        try {
            int w = src.getWidth();
            int h = src.getHeight();

            // 1/4 örnekli önizleme -> beyaz denge + yardımcı haritalar
            int tw = Math.max(1, w / 4);
            int th = Math.max(1, h / 4);
            Bitmap small = Bitmap.createScaledBitmap(src, tw, th, true);
            int[] thumb = new int[tw * th];
            small.getPixels(thumb, 0, tw, 0, 0, tw, th);
            small.recycle();

            float[] gains = WhiteBalance.gains(thumb, thumb.length);
            WhiteBalance.apply(thumb, 0, thumb.length, gains);

            FilmEngine engine = new FilmEngine(stock, seed, w, h, thumb, tw, th);
            if (lut != null) engine.setLut3D(lut);
            // Mutable kaynakta bantlar kaynağa geri yazılır; ikinci büyük
            // ARGB ayrılmaz. Immutable kaynakta ayrı çıkış bitmap'i fallback'i.
            Bitmap out = src.isMutable() ? src
                    : Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

            // Kazançlar 256'lık kanal tablosuna çevrilir: piksel başına float
            // çarpma yerine üç tamsayı lookup yapılır.
            final int[] wbLut = WhiteBalance.lut(gains);
            final boolean wbIdentity = WhiteBalance.isIdentity(gains);

            // 64 satırlık bantlar, PARTS parçaya bölünüp paralel işlenir.
            // Bant dizisi döngü dışında bir kez ayrılır; son bantta rows
            // parametresi gerçek satır sayısıyla sınırlanır.
            final int[] band = new int[w * BAND];
            for (int y = 0; y < h; y += BAND) {
                int rows = Math.min(BAND, h - y);
                src.getPixels(band, 0, w, 0, y, w, rows);
                if (!wbIdentity) WhiteBalance.applyLut(band, 0, w * rows, wbLut);

                final int yStart = y;
                CountDownLatch latch = new CountDownLatch(PARTS);
                for (int p = 0; p < PARTS; p++) {
                    final int from = rows * p / PARTS;
                    final int to = rows * (p + 1) / PARTS;
                    final int[] bandRef = band;
                    pool.execute(() -> {
                        try {
                            for (int r = from; r < to; r++) {
                                engine.processRow(yStart + r, bandRef, r * w);
                            }
                        } finally {
                            // Bir görev hata/Error ile düşse bile ana thread kilitli kalmasın.
                            latch.countDown();
                        }
                    });
                }
                latch.await();
                out.setPixels(band, 0, w, 0, y, w, rows);
                progress.onProgress(y + rows, h);
            }
            return out;
        } finally {
            pool.shutdown();
            if (lock != null) lock.release();
        }
    }

    private interface Progress { void onProgress(int done, int total); }
}
