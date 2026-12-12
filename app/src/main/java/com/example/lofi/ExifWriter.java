package com.example.lofi;

import android.media.ExifInterface;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * Yeniden kodlanan bir JPEG'e, orijinal kamera JPEG'indeki EXIF alanlarını kopyalar.
 *
 * <p>{@code Bitmap.compress(...)} yalnızca piksel verisini yazar; tarih/saat,
 * GPS, yön ve kamera bilgisi kaybolur. {@code ShotProcessor} ORIG (denoise
 * sonrası) ve LOFI (efekt sonrası) karelerini bu yüzden yeniden kodlar.
 * Bu sınıf, geçici hedef dosyası galeriye yayınlanmadan önce kaynak
 * baytlarındaki bilinen EXIF alanlarını hedefe geri yazar.</p>
 *
 * <p>Yeni bağımlılık yoktur: çerçevenin {@link ExifInterface}'i (API 21+)
 * kullanılır. API 24+ üzerinde kaynak akıştan okunur; API 21–23'te akış
 * kurucusu bulunmadığından kaynak, hedefle aynı dizine geçici dosyaya
 * yazılıp yoldan okunur ve iş bitince silinir.</p>
 *
 * <p>Yön notu: {@code BitmapFactory.decodeByteArray} EXIF dönüşünü piksele
 * uygulamaz; yeniden kodlanan piksel, kaynağın saklanan pikseliyle aynıdır.
 * Bu nedenle {@code Orientation} etiketi de hedefe taşınmalıdır; aksi hâlde
 * görüntü izleyici tarafından yanlış yönde gösterilir.</p>
 *
 * <p>Küçük resim (thumbnail) ve üretici notu (MakerNote) gibi alanlar
 * bilinçli olarak kopyalanmaz. Eksik veya bozuk alanlar atlanır; bu sınıf
 * istisna fırlatmaz — EXIF yazılamasa bile fotoğraf kaydına devam edilir.</p>
 */
public final class ExifWriter {

    private static final String TAG = "LofiExif";

    /** Kaynaktan hedefe taşınan EXIF alanları. */
    private static final String[] COPY_TAGS = {
            // Tarih / saat
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME,
            ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
            ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            // Cihaz
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            // Yön
            ExifInterface.TAG_ORIENTATION,
            // Pozlama / optik
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_APERTURE_VALUE,
            ExifInterface.TAG_SHUTTER_SPEED_VALUE,
            ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_EXPOSURE_PROGRAM,
            ExifInterface.TAG_EXPOSURE_MODE,
            ExifInterface.TAG_METERING_MODE,
            ExifInterface.TAG_LIGHT_SOURCE,
            ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
            // GPS
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_SPEED,
            ExifInterface.TAG_GPS_SPEED_REF,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_DATESTAMP,
    };

    private ExifWriter() { }

    /**
     * Kaynak kamera JPEG'indeki EXIF alanlarını var olan hedef JPEG dosyasının
     * üzerine yazar.
     *
     * <p>Kaynak baytlar decode/denoise ile değişmez; okuma burada, hedef dosya
     * yazıldıktan sonra yapılır ve aynı baytlar ORIG ve LOFI için yeniden
     * kullanılır. Kopyalanacak alan yoksa veya herhangi bir hata oluşursa
     * sessizce vazgeçilir.</p>
     *
     * @param sourceJpeg orijinal kamera JPEG baytları (null/boş olabilir)
     * @param targetJpeg üzerine EXIF yazılacak mevcut JPEG dosyası
     * @return en az bir alan yazılıp dosya kaydedildiyse {@code true}
     */
    public static boolean copyFrom(byte[] sourceJpeg, File targetJpeg) {
        if (sourceJpeg == null || sourceJpeg.length == 0
                || targetJpeg == null || !targetJpeg.isFile()
                || targetJpeg.length() <= 0L) {
            return false;
        }

        File sourceTemp = null;
        try {
            ExifInterface source;
            if (Build.VERSION.SDK_INT >= 24) {
                // Akış kurucusu: geçici dosya gerekmez, yalnızca başlık okunur.
                source = new ExifInterface(new ByteArrayInputStream(sourceJpeg));
            } else {
                // API 21–23: yalnızca yol kurucusu var. Kaynağı hedefle aynı
                // dizine yaz, oku; finally bloğunda sil.
                File dir = targetJpeg.getAbsoluteFile().getParentFile();
                sourceTemp = File.createTempFile("lofi_exif_src_", ".jpg", dir);
                try (OutputStream os = new FileOutputStream(sourceTemp)) {
                    os.write(sourceJpeg);
                }
                source = new ExifInterface(sourceTemp.getAbsolutePath());
            }

            ExifInterface target = new ExifInterface(targetJpeg.getAbsolutePath());
            boolean copied = false;
            for (String tag : COPY_TAGS) {
                String value = clean(source.getAttribute(tag));
                if (value == null) continue;
                try {
                    target.setAttribute(tag, value);
                    copied = true;
                } catch (Throwable ignored) {
                    // Bozuk tek alan diğerlerini engellemesin.
                }
            }
            if (!copied) return false;

            target.saveAttributes();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "EXIF copy skipped", t);
            return false;
        } finally {
            deleteQuietly(sourceTemp);
        }
    }

    /** HAL'in doldurabileceği sondaki boşluk/NUL işaretlerini temizler. */
    private static String clean(String value) {
        if (value == null) return null;
        String trimmed = value.replace("\0", "").trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) { }
    }
}
