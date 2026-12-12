package com.example.lofi;

import android.content.Context;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.DngCreator;
import android.media.Image;
import android.os.Build;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * RAW {@link Image} + çekim sonucunu geçici bir DNG dosyasına yazar (Aşama 4).
 *
 * <p>Yalnızca API 24+ üzerinde çalışır ({@link DngCreator} API 24'te eklenmiştir);
 * alt sürümlerde ve her türlü hata durumunda {@code null} döner, istisna fırlatmaz.
 * DNG meta verisi (sensör bilgisi, renk, pozlama) {@link DngCreator}'ın
 * {@link CameraCharacteristics} + {@link CaptureResult} girdilerinden gelir;
 * ayrıca EXIF kopyası yapılmaz.</p>
 *
 * <p>Görüntü burada kapatılmaz: sahiplik çağırandadır, çağıran yazma bitince
 * (veya vazgeçince) {@code image.close()} yapmak zorundadır.</p>
 */
final class RawSaver {

    private static final String TAG = "LofiRaw";

    private RawSaver() { }

    /**
     * @return yazılmış geçici DNG dosyası (çağıran galeriye yayınlayıp siler)
     *         veya başarısızlıkta {@code null}
     */
    static File writeDng(Context ctx, CameraCharacteristics characteristics,
                         CaptureResult captureResult, Image image) {
        if (Build.VERSION.SDK_INT < 24 || ctx == null || characteristics == null
                || captureResult == null || image == null) {
            return null;
        }

        File dir = new File(ctx.getFilesDir(), "raws");
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            Log.w(TAG, "RAW dizini oluşturulamadı");
            return null;
        }
        File target = new File(dir, "raw_" + System.currentTimeMillis()
                + "_" + System.nanoTime() + ".dng");
        try {
            // android.hardware.camera2.DngCreator (API 24+): yazma writeImage ile.
            try (DngCreator creator = new DngCreator(characteristics, captureResult);
                 OutputStream out = new BufferedOutputStream(
                         new FileOutputStream(target), 64 * 1024)) {
                creator.writeImage(out, image);
            }
        } catch (Exception e) {
            Log.w(TAG, "DNG yazılamadı, RAW atlanıyor", e);
            deleteQuietly(target);
            return null;
        }
        if (!target.isFile() || target.length() <= 0L) {
            deleteQuietly(target);
            return null;
        }
        return target;
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) { }
    }
}
