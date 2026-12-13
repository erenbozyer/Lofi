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

    /** Kaynak EXIF'in çekim başına bir kez okunmuş anlık görüntüsü. */
    public static final class ExifSnapshot {
        // COPY_TAGS ile aynı sırada; null = alanda değer yok.
        private final String[] values;

        private ExifSnapshot(String[] values) {
            this.values = values;
        }
    }

    /**
     * Kaynak kamera JPEG'indeki EXIF alanlarını tek kez okur.
     *
     * <p>Çekim başına bir kez çağrılır; dönen anlık görüntü ORIG ve LOFI
     * hedeflerinin ikisine de {@link #apply} ile uygulanır, kaynak ikinci
     * kez ayrıştırılmaz. Hata durumunda boş anlık görüntü döner (istisna
     * fırlatılmaz).</p>
     *
     * @param sourceJpeg orijinal kamera JPEG baytları (null/boş olabilir)
     * @param tempDir    API 21–23 kaynağının geçici dosyası için dizin
     *                   (var olan bir hedef dizini; null olabilir)
     */
    public static ExifSnapshot read(byte[] sourceJpeg, File tempDir) {
        String[] values = new String[COPY_TAGS.length];
        if (sourceJpeg == null || sourceJpeg.length == 0) {
            return new ExifSnapshot(values);
        }

        File sourceTemp = null;
        try {
            ExifInterface source;
            if (Build.VERSION.SDK_INT >= 24) {
                // Akış kurucusu: geçici dosya gerekmez, yalnızca başlık okunur.
                source = new ExifInterface(new ByteArrayInputStream(sourceJpeg));
            } else {
                // API 21–23: yalnızca yol kurucusu var. Kaynağı verilen
                // dizine yaz, oku; finally bloğunda sil.
                File dir = tempDir != null ? tempDir : new File(".");
                sourceTemp = File.createTempFile("lofi_exif_src_", ".jpg", dir);
                try (OutputStream os = new FileOutputStream(sourceTemp)) {
                    os.write(sourceJpeg);
                }
                source = new ExifInterface(sourceTemp.getAbsolutePath());
            }
            for (int i = 0; i < COPY_TAGS.length; i++) {
                values[i] = clean(source.getAttribute(COPY_TAGS[i]));
            }
        } catch (Throwable t) {
            Log.w(TAG, "EXIF read skipped", t);
        } finally {
            deleteQuietly(sourceTemp);
        }
        return new ExifSnapshot(values);
    }

    /**
     * Daha önce {@link #read} ile alınmış kaynak EXIF anlık görüntüsünü
     * var olan hedef JPEG dosyasının üzerine yazar.
     *
     * @param snapshot {@link #read} çıktısı (null olabilir)
     * @param targetJpeg üzerine EXIF yazılacak mevcut JPEG dosyası
     * @return en az bir alan yazılıp dosya kaydedildiyse {@code true}
     */
    public static boolean apply(ExifSnapshot snapshot, File targetJpeg) {
        if (snapshot == null || targetJpeg == null || !targetJpeg.isFile()
                || targetJpeg.length() <= 0L) {
            return false;
        }

        try {
            ExifInterface target = new ExifInterface(targetJpeg.getAbsolutePath());
            boolean copied = false;
            for (int i = 0; i < COPY_TAGS.length; i++) {
                String value = snapshot.values[i];
                if (value == null) continue;
                try {
                    target.setAttribute(COPY_TAGS[i], value);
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
        }
    }

    /**
     * Kaynak kamera JPEG'indeki EXIF alanlarını var olan hedef JPEG dosyasının
     * üzerine yazar. Çekim başına tek okuma için {@link #read} + {@link #apply}
     * kullanılmalıdır; bu metot tek hedeflik uyumluluk kısayoludur.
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
        File dir = targetJpeg.getAbsoluteFile().getParentFile();
        return apply(read(sourceJpeg, dir), targetJpeg);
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
