package com.example.lofi;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Bir JPEG dosyasını cihaz galerisine yayınlar.
 *
 * <p>API 29+ (Android 10) için MediaStore + RELATIVE_PATH kullanır.
 * Daha eski sürümlerde dosyayı herkese açık Pictures/Lofi klasörüne
 * kopyalayıp MediaScannerConnection.scanFile ile taratır.</p>
 *
 * <p>Hata durumunda asla istisna fırlatmaz; {@code null} döner.</p>
 */
public final class GalleryPublisher {

    private static final String TAG = "LofiGallery";
    private static final String ALBUM = "Lofi";
    private static final String MIME = "image/jpeg";
    private static final String RAW_MIME = "image/x-adobe-dng";
    private static final long SCAN_TIMEOUT_SECONDS = 10L;

    private GalleryPublisher() { }

    /**
     * JPEG dosyasını galeriye ekler.
     *
     * @return oluşturulan içerik Uri'si, başarısızlıkta {@code null}
     */
    public static Uri publish(Context ctx, File jpegFile, String displayName) {
        if (ctx == null || jpegFile == null || !jpegFile.isFile() || jpegFile.length() <= 0L)
            return null;

        final Context app = ctx.getApplicationContext();
        final String name = safeName(displayName);

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                return publishViaMediaStore(app, jpegFile, name, MIME);
            }
            return publishViaScanner(app, jpegFile, name, MIME);
        } catch (Exception e) {
            Log.e(TAG, "publish failed: " + name, e);
            return null;
        }
    }

    /**
     * Deneysel RAW (DNG) dosyasını galeriye ekler (Aşama 4).
     *
     * <p>JPEG yoluyla aynı koleksiyon (API 29+ MediaStore + IS_PENDING,
     * altı MediaScanner) kullanılır; fark yalnızca MIME tipi ve .dng adıdır.</p>
     *
     * @return oluşturulan içerik Uri'si, başarısızlıkta {@code null}
     */
    public static Uri publishRaw(Context ctx, File dngFile, String displayName) {
        if (ctx == null || dngFile == null || !dngFile.isFile() || dngFile.length() <= 0L)
            return null;

        final Context app = ctx.getApplicationContext();
        final String name = safeRawName(displayName);

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                return publishViaMediaStore(app, dngFile, name, RAW_MIME);
            }
            return publishViaScanner(app, dngFile, name, RAW_MIME);
        } catch (Exception e) {
            Log.e(TAG, "publishRaw failed: " + name, e);
            return null;
        }
    }

    /** Android 10+ : MediaStore'a doğrudan yazar. */
    private static Uri publishViaMediaStore(Context ctx, File src, String name,
                                            String mimeType) {
        ContentResolver resolver = ctx.getContentResolver();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;

        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, mimeType);
        values.put(MediaStore.Images.Media.RELATIVE_PATH,
                Environment.DIRECTORY_PICTURES + "/" + ALBUM);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        Uri uri = null;
        try {
            uri = resolver.insert(collection, values);
            if (uri == null) return null;

            OutputStream out = resolver.openOutputStream(uri);
            if (out == null) {
                resolver.delete(uri, null, null);
                return null;
            }
            try {
                copy(src, out);
            } finally {
                try { out.close(); } catch (Exception ignored) { }
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            return uri;
        } catch (Exception e) {
            Log.e(TAG, "MediaStore publish failed", e);
            if (uri != null) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) { }
            }
            return null;
        }
    }

    /** Android 9 ve altı : herkese açık klasöre kopyala + tara. */
    private static Uri publishViaScanner(Context ctx, File src, String name,
                                         String mimeType) {
        File dir = new File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
                ALBUM);
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) {
            Log.e(TAG, "cannot create gallery dir: " + dir);
            return null;
        }

        File dest = new File(dir, name);
        if (dest.exists()) {
            dest = new File(dir, System.currentTimeMillis() + "_" + name);
        }

        try {
            FileOutputStream out = new FileOutputStream(dest);
            try {
                copy(src, out);
            } finally {
                try { out.close(); } catch (Exception ignored) { }
            }
        } catch (Exception e) {
            Log.e(TAG, "legacy copy failed", e);
            return null;
        }

        final Uri[] scanned = new Uri[1];
        final CountDownLatch latch = new CountDownLatch(1);
        try {
            MediaScannerConnection.scanFile(ctx,
                    new String[]{dest.getAbsolutePath()},
                    new String[]{mimeType},
                    (path, uri) -> {
                        scanned[0] = uri;
                        latch.countDown();
                    });
        } catch (Exception e) {
            Log.e(TAG, "scanFile failed", e);
            return null;
        }

        try {
            latch.await(SCAN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // Tarama geri çağrısı gelmezse bile dosya galeri klasöründe duruyor.
        return scanned[0] != null ? scanned[0] : Uri.fromFile(dest);
    }

    private static void copy(File src, OutputStream out) throws Exception {
        InputStream in = new FileInputStream(src);
        try {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    /** Görünen adı dosya sistemi için güvenli hale getirir ve .jpg ekler. */
    private static String safeName(String displayName) {
        String base = (displayName == null || displayName.trim().isEmpty())
                ? "LOFI_" + System.currentTimeMillis()
                : displayName.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (!base.toLowerCase(Locale.US).endsWith(".jpg")) base = base + ".jpg";
        return base;
    }

    /** RAW görünen adı dosya sistemi için güvenli hale getirir ve .dng ekler. */
    private static String safeRawName(String displayName) {
        String base = (displayName == null || displayName.trim().isEmpty())
                ? "RAW_" + System.currentTimeMillis()
                : displayName.trim();
        base = base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        if (!base.toLowerCase(Locale.US).endsWith(".dng")) base = base + ".dng";
        return base;
    }
}
