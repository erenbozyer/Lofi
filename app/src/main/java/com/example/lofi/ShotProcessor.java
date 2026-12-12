package com.example.lofi;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.example.lofi.engine.FilmLibrary;
import com.example.lofi.engine.FilmStock;
import com.example.lofi.engine.Lut3D;
import com.example.lofi.engine.OriginalDenoiser;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Tek bir deklanşör karesini işler: orijinal (hafif temizlenmiş) JPEG'i ve
 * seçili film/LUT uygulanmış efektli JPEG'i galeriye kaydeder.
 *
 * <p>Rulo / laboratuvar beklemesi yoktur. Her çekim anında iki görüntü üretir.</p>
 */
public final class ShotProcessor {

    private static final String TAG = "LofiShot";

    /** Efektli JPEG kalitesi: sensör gürültüsünü yeniden sıkıştırmayla artırma. */
    private static final int EFFECT_JPEG_QUALITY = 95;

    /** ≤ 8 MP ORIG kalitesi: küçük karelerde tam temiz görüntü. */
    private static final int ORIG_QUALITY_SMALL = 95;

    /** > 8 MP ORIG kalitesi: büyük karelerde kayıt süresini kısaltır. */
    private static final int ORIG_QUALITY_LARGE = 92;

    /** ORIG kalite kademesi için piksel sınırı (8 MP). */
    private static final long MP_THRESHOLD = 8L * 1000000L;

    /** Kuyruk kaydı türleri. */
    private static final String KIND_ORIG = "ORIG";
    private static final String KIND_LOFI = "LOFI";

    /**
     * Son çözülen LUT. Aynı film arka arkaya çekildiğinde .cube dosyası
     * her karede yeniden okunup ayrıştırılmaz.
     */
    private static final Object LUT_LOCK = new Object();
    private static String cachedLutKey;
    private static Lut3D cachedLut;

    public interface Listener {
        void onSaved(boolean ok, String message);
    }

    private ShotProcessor() { }

    /**
     * Kareyi arka planda işler. {@link Listener} ana (UI) iş parçacığında çağrılır.
     *
     * @param ctx      uygulama bağlamı
     * @param jpeg     kamera JPEG baytları
     * @param recipe   seçili film/LUT kaydı
     * @param lib      film kataloğu (LUT okumak için)
     * @param seed     bu çekime özel tohum
     * @param listener sonuç geri çağrısı (null olabilir)
     */
    public static void process(Context ctx, byte[] jpeg, FilmLibrary.Entry recipe,
                               FilmLibrary lib, long seed, Listener listener) {
        if (ctx == null) {
            notify(listener, false, "Uygulama bağlamı yok");
            return;
        }

        final Context app = ctx.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());

        // Önceki oturumda yayınlanamayan kareler varsa tek arka plan thread'inde dene.
        PublishQueue.scheduleReplay(app);

        new Thread(() -> {
            boolean ok;
            String message;
            try {
                message = run(app, jpeg, recipe, lib, seed);
                ok = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                Log.e(TAG, "shot interrupted", e);
                ok = false;
                message = "İşlem kesildi";
            } catch (Throwable t) {
                Log.e(TAG, "shot failed", t);
                ok = false;
                message = t.getMessage() != null ? t.getMessage() : "Kare kaydedilemedi";
            }

            final boolean finalOk = ok;
            final String finalMessage = message;
            ui.post(() -> {
                if (listener != null) listener.onSaved(finalOk, finalMessage);
            });
        }, "shot-processor").start();
    }

    private static void notify(Listener listener, boolean ok, String message) {
        if (listener == null) return;
        new Handler(Looper.getMainLooper()).post(() -> listener.onSaved(ok, message));
    }

    /** @return başarı mesajı; hata durumunda istisna fırlatır. */
    private static String run(Context ctx, byte[] jpeg, FilmLibrary.Entry recipe,
                              FilmLibrary lib, long seed) throws Exception {
        if (jpeg == null || jpeg.length == 0) {
            throw new IllegalArgumentException("Boş görüntü verisi");
        }
        if (recipe == null) {
            throw new IllegalArgumentException("Film seçilmedi");
        }

        // Her çekimde farklı tohum; çağıran 0 verirse zaman tabanlı üret.
        final long effectiveSeed = seed != 0L ? seed : System.currentTimeMillis() * 1000003L;
        final long now = System.currentTimeMillis();
        final String suffix = Long.toHexString(effectiveSeed);

        // 1) JPEG'i TEK kez çöz. Aynı bitmap hem ORIG hem LOFI için kullanılır.
        Bitmap decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        Bitmap bitmap = decoded;

        File originals = ensureDir(new File(ctx.getFilesDir(), "originals"));
        File origFile = new File(originals, "orig_" + now + "_" + suffix + ".jpg");
        Bitmap developed = null;
        File effectFile = null;

        // Yayını başarısız olan geçici dosya kuyruğa alınır ve silinmez.
        boolean keepOrig = false;
        boolean keepEffect = false;

        try {
            // 2) Hafif tek kare denoise: stock kameraya yaklaş, film karakterini koru.
            //    Başarısız olursa orijinal bitmap ile devam edilir.
            if (decoded != null) {
                try {
                    Bitmap cleaned = OriginalDenoiser.denoise(ctx, decoded);
                    if (cleaned != null) {
                        if (cleaned != decoded) decoded.recycle();
                        bitmap = cleaned;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "original denoise skipped", t);
                }
            }

            // 3) ORİJİNAL: temizlenmiş kareyi yüksek kaliteyle yaz ve galeriye yayınla.
            //    Bitmap çözülemezse eski davranış korunur: ham baytlar kopyalanır
            //    (ham kopya kaynağın EXIF'ini zaten taşır).
            if (bitmap != null) {
                writeBitmapJpeg(origFile, bitmap, origJpegQuality(bitmap));
                // Yeniden kodlama EXIF'i düşürür; yayınlanmadan önce kaynak
                // baytlardan geri kopyala. Başarısızsa sessizce devam edilir.
                ExifWriter.copyFrom(jpeg, origFile);
            } else {
                writeBytes(origFile, jpeg);
            }
            Uri origUri = GalleryPublisher.publish(ctx, origFile,
                    "ORIG_" + now + "_" + suffix + ".jpg");
            if (origUri == null) {
                // Görüntü kaybolmasın: geçici dosyayı kuyruğa bırak, sonra yeniden dene.
                keepOrig = true;
                if (!PublishQueue.enqueue(ctx, origFile,
                        "ORIG_" + now + "_" + suffix + ".jpg", KIND_ORIG)) {
                    Log.w(TAG, "orig retained, queue write failed: " + origFile);
                }
                throw new IllegalStateException("Orijinal görüntü galeriye kaydedilemedi");
            }

            if (bitmap == null) {
                throw new IllegalStateException("JPEG çözülemedi");
            }

            // 4) Efekti çöz: LUT ise Lut3D + NEUTRAL, değilse kaydın stoğu.
            FilmStock stock;
            Lut3D lut = null;
            if (recipe.isLut()) {
                if (lib == null) throw new IllegalStateException("Film kataloğu yok");
                lut = obtainLut(lib, recipe);
                stock = FilmStock.NEUTRAL;
            } else {
                stock = recipe.stock != null ? recipe.stock : FilmStock.NEUTRAL;
            }

            // 5) Efekti aynı (temizlenmiş) bitmap üzerinden uygula.
            developed = Developer.developSync(ctx, bitmap, stock, effectiveSeed, lut);
            if (developed == null) {
                throw new IllegalStateException("Efekt uygulanamadı");
            }

            // 6) Geçici JPEG'e sıkıştır ve galeriye yayınla.
            File effects = ensureDir(new File(ctx.getFilesDir(), "effects"));
            effectFile = new File(effects, "lofi_" + now + "_" + suffix + ".jpg");
            try (OutputStream os = new BufferedOutputStream(
                    new FileOutputStream(effectFile), 64 * 1024)) {
                if (!developed.compress(Bitmap.CompressFormat.JPEG, EFFECT_JPEG_QUALITY, os)) {
                    throw new IllegalStateException("JPEG sıkıştırılamadı");
                }
            }

            // Efektli kare de aynı kaynak EXIF'ini taşısın (yayın öncesi, sessiz).
            ExifWriter.copyFrom(jpeg, effectFile);

            Uri effUri = GalleryPublisher.publish(ctx, effectFile,
                    "LOFI_" + now + "_" + suffix + ".jpg");
            if (effUri == null) {
                // Efektli kare de kaybolmasın: kuyruğa bırak, sonra yeniden dene.
                keepEffect = true;
                if (!PublishQueue.enqueue(ctx, effectFile,
                        "LOFI_" + now + "_" + suffix + ".jpg", KIND_LOFI)) {
                    Log.w(TAG, "lofi retained, queue write failed: " + effectFile);
                }
                throw new IllegalStateException("Efektli görüntü galeriye kaydedilemedi");
            }
        } finally {
            if (developed != null) developed.recycle();
            if (bitmap != null) bitmap.recycle();
            if (!keepOrig) deleteQuietly(origFile);
            if (!keepEffect && effectFile != null) deleteQuietly(effectFile);
        }

        return "Orijinal + efekt galeriye kaydedildi";
    }

    /**
     * LUT'u tek sefer çözer ve son seçilen film için bellekte tutar.
     * Aynı filmle art arda çekimde dosya okuma/ayrıştırma tekrarlanmaz.
     */
    private static Lut3D obtainLut(FilmLibrary lib, FilmLibrary.Entry recipe) throws Exception {
        String key = recipe.lutFile != null
                ? recipe.lutFile.getAbsolutePath()
                : recipe.lutAsset;
        if (key != null) {
            synchronized (LUT_LOCK) {
                if (cachedLut != null && key.equals(cachedLutKey)) return cachedLut;
            }
        }

        Lut3D parsed = Lut3D.parse(lib.readLut(recipe));
        if (key != null) {
            synchronized (LUT_LOCK) {
                cachedLutKey = key;
                cachedLut = parsed;
            }
        }
        return parsed;
    }

    private static File ensureDir(File dir) throws Exception {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            throw new IllegalStateException("Klasör oluşturulamadı: " + dir);
        }
        return dir;
    }

    private static void writeBytes(File file, byte[] data) throws Exception {
        try (OutputStream os = new FileOutputStream(file)) {
            os.write(data);
        }
    }

    /**
     * ORIG JPEG kalitesini kare boyutuna göre seçer: ≤ 8 MP → 95,
     * daha büyük karelerde → 92. LOFI kalitesi sabit 95 kalır.
     */
    private static int origJpegQuality(Bitmap bitmap) {
        long pixels = (long) bitmap.getWidth() * bitmap.getHeight();
        return pixels <= MP_THRESHOLD ? ORIG_QUALITY_SMALL : ORIG_QUALITY_LARGE;
    }

    private static void writeBitmapJpeg(File file, Bitmap bitmap, int quality) throws Exception {
        try (OutputStream os = new BufferedOutputStream(
                new FileOutputStream(file), 64 * 1024)) {
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, os)) {
                throw new IllegalStateException("JPEG sıkıştırılamadı");
            }
        }
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) { }
    }
}
