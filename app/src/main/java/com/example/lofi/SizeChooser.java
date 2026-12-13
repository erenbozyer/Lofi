package com.example.lofi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Saf boyut seçimi yardımcısı (Android bağımlılığı yok, JVM'de test edilir).
 *
 * <p>Seçim kuralları legacy {@link CameraControls} ve eski
 * {@code MainActivity} içindeki boyut seçimleriyle birebirdir: fotoğrafta
 * 12 MP sınırı ve oran toleransı 0.02, vizörde 1080p sınırı; bağ kırma
 * kuralları (daha çok piksel / daha küçük fark) kaynak satırlara göredir.
 * Yönlü overload'lar 90/270'de boyutları karşılaştırma için geçici olarak
 * takaslar ve hedefi tersine çevirir; tolerans uzun/kısa oranında ölçülür
 * (0.02/0.10 her yönde aynı anlamdadır) ve dönen boyut her zaman listedeki
 * orijinal hâlidir, takaslı hâli değildir. NV21 filtresi overlay'i için
 * {@link #orientedSampleSize} ve {@link #sourceSampleX} dönüşü ayrıca
 * burada saf (JVM'de test edilebilir) tutulur; bu dönüş HAL'a değil,
 * sensör yönlü NV21 tamponunu görüntülenen yöne çeviren tek overlay
 * dönüşüdür.</p>
 */
final class SizeChooser {

    /** 12 MP üstü fotoğraf boyutları bellek riski taşıdığı için tercih edilmez. */
    static final long MAX_PICTURE_PIXELS = 12000000L;
    private static final long MAX_PREVIEW_PIXELS = 1920L * 1080L;
    private static final double RATIO_TOLERANCE = 0.02;
    private static final double PREVIEW_RATIO_TOLERANCE = 0.10;

    private SizeChooser() {
    }

    /** Uzun kenar / kısa kenar; geçersiz boyutta 0. */
    static double aspectOf(int width, int height) {
        return CameraController.SizeWH.aspectOf(width, height);
    }

    /** 90/270 manuel yönünde görüntülenen boyutlar takas edilir. */
    static boolean isRotatedOrientation(int orientationDegrees) {
        return orientationDegrees == 90 || orientationDegrees == 270;
    }

    /**
     * Boyutu görüntülenen (vizör/JPEG'e giden) boyutlara çevirir:
     * 90/270'de genişlik/yükseklik takas edilir, diğerinde aynen döner.
     *
     * <p>Bu çeviri yalnızca karşılaştırma içindir; {@code setPictureSize} /
     * {@code setPreviewSize} çağrılarına her zaman desteklenen listedeki
     * boyutun kendisi (takas edilmemiş hâli) verilmelidir, HAL takaslı
     * boyutu reddeder.</p>
     */
    static CameraController.SizeWH displaySize(CameraController.SizeWH size,
                                               int orientationDegrees) {
        if (size == null) return null;
        return isRotatedOrientation(orientationDegrees)
                ? new CameraController.SizeWH(size.height, size.width) : size;
    }

    /**
     * NV21 örnek ızgarasının görüntülenen boyutu: önce {@code step} ile
     * indirgenir, sonra 90/270'de takas edilir. Yalnızca overlay örnek
     * tamponu boyutunu belirler; HAL'a boyut olarak verilmez.
     */
    static CameraController.SizeWH orientedSampleSize(int width, int height,
                                                      int step,
                                                      int orientationDegrees) {
        if (width <= 0 || height <= 0) return null;
        int s = step < 1 ? 1 : step;
        int sampleW = (width + s - 1) / s;
        int sampleH = (height + s - 1) / s;
        return displaySize(new CameraController.SizeWH(sampleW, sampleH),
                orientationDegrees);
    }

    /**
     * Görüntülenen örnek {@code (outX,outY)} hücresinin kaynak (sensör)
     * örnek {@code x} konumu. Dönüş, {@code setDisplayOrientation} /
     * EXIF 6 geleneğindeki saat yönü dönüşüdür: 90'da kaynak görüntünün
     * sol kenarı görüntülenen görüntünün üst kenarı olur. Geçersiz derece
     * 0 sayılır. {@link #sourceSampleY} ile birlikte kullanılır.
     */
    static int sourceSampleX(int outX, int outY, int srcSampleW, int srcSampleH,
                             int orientationDegrees) {
        switch (orientationDegrees) {
            case 90:
                return outY;
            case 180:
                return srcSampleW - 1 - outX;
            case 270:
                return srcSampleW - 1 - outY;
            default:
                return outX;
        }
    }

    /** {@link #sourceSampleX} karşılığı {@code y} konumu. */
    static int sourceSampleY(int outX, int outY, int srcSampleW, int srcSampleH,
                             int orientationDegrees) {
        switch (orientationDegrees) {
            case 90:
                return srcSampleH - 1 - outX;
            case 180:
                return srcSampleH - 1 - outY;
            case 270:
                return outX;
            default:
                return outY;
        }
    }

    /** Görüntülenen genişlik / yükseklik (işaretli); geçersiz boyutta 0. */
    private static double displayAspect(CameraController.SizeWH size,
                                        int orientationDegrees) {
        CameraController.SizeWH display = displaySize(size, orientationDegrees);
        if (display == null || display.width <= 0 || display.height <= 0) return 0;
        return (double) display.width / display.height;
    }

    /**
     * Uzun/kısa ({@code ratioValue}) oranın yönle tutarlı görüntü hedefi:
     * 90/270'de dik görüntü için tersi (0.75 gibi), 0/180'de olduğu gibi.
     * Vizör çerçevesi de aynı kuralı kullanır; boyut bu hedefe uymazsa
     * görüntü gerilir ya da çok küçük boyut seçilir.
     */
    private static double targetDisplayAspect(double ratioValue,
                                              int orientationDegrees) {
        return isRotatedOrientation(orientationDegrees)
                ? 1.0 / ratioValue : ratioValue;
    }

    /**
     * Yönle tutarlı oran eşleşmesi: karşılaştırma için boyut geçici olarak
     * görüntülenen boyutlara takas edilir (90/270'de genişlik/yükseklik yer
     * değiştirir); oran farkı uzun/kısa orantısıyla ölçülür — böylece
     * 0.02/0.10 toleransları 0/180 ve 90/270'de aynı anlama gelir. Yön
     * denetimi takaslı işaretli oranla yapılır: dik hedefte takaslı boyut
     * dik (ya da kare), yatay hedefte yatay (ya da kare) olmalıdır. Eşleşen
     * boyut yine listedeki orijinal hâliyle döner; takaslı hâli HAL'a
     * verilmez. Örneğin yalnızca yatay (w&gt;h) boyut listeleyen bir cihazda
     * 90/270'de boyutlar takasla dik hâle çevrilip dik hedefle karşılaştırılır
     * ve eşleşen yatay boyutun kendisi döner.
     */
    private static boolean matchesOrientedAspect(CameraController.SizeWH size,
                                                 double ratioValue,
                                                 double tolerance,
                                                 int orientationDegrees) {
        if (size == null || ratioValue <= 0) return false;
        double longShort = aspectOf(size.width, size.height);
        if (longShort <= 0) return false;
        double targetLongShort = ratioValue >= 1.0 ? ratioValue : 1.0 / ratioValue;
        if (Math.abs(longShort - targetLongShort) > tolerance) return false;
        double targetDisplay = targetDisplayAspect(ratioValue, orientationDegrees);
        double signedDisplay = displayAspect(size, orientationDegrees);
        if (signedDisplay <= 0) return false;
        if (targetDisplay < 1.0) return signedDisplay <= 1.0;
        if (targetDisplay > 1.0) return signedDisplay >= 1.0;
        return true;
    }

    static boolean matchesAspect(int width, int height, double ratioValue,
                                 double tolerance) {
        double aspect = aspectOf(width, height);
        return aspect > 0 && Math.abs(aspect - ratioValue) <= tolerance;
    }

    /**
     * Orana uyan fotoğraf boyutu. 12 MP altındaki en büyük boyut tercih edilir;
     * hiçbiri yoksa aynı orandaki en küçük boyut döner. Oran yoksa null.
     */
    static CameraController.SizeWH pictureSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue) {
        if (sizes == null || ratioValue <= 0) return null;

        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesAspect(size.width, size.height, ratioValue, RATIO_TOLERANCE)) {
                continue;
            }
            long pixels = size.pixels();
            if (pixels <= MAX_PICTURE_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;

        long smallest = Long.MAX_VALUE;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesAspect(size.width, size.height, ratioValue, RATIO_TOLERANCE)) {
                continue;
            }
            long pixels = size.pixels();
            if (pixels < smallest) {
                smallest = pixels;
                best = size;
            }
        }
        return best;
    }

    /**
     * Yönle tutarlı fotoğraf boyutu. Önce görüntülenen oranı hedefe uyan
     * (90/270'de karşılaştırmada takaslı) boyutlardan 12 MP altında en büyüğü
     * (yoksa en küçüğü) seçilir; tolerans uzun/kısa oranında ölçülür. Cihazda
     * böyle boyut yoksa uzun/kısa oran eşleşmesine düşülür. Dönen boyut
     * listedeki hâlidir, takaslı hâli değildir.
     */
    static CameraController.SizeWH pictureSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue,
            int orientationDegrees) {
        if (sizes == null || ratioValue <= 0) return null;

        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesOrientedAspect(size, ratioValue, RATIO_TOLERANCE,
                    orientationDegrees)) {
                continue;
            }
            long pixels = size.pixels();
            if (pixels <= MAX_PICTURE_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;

        long smallest = Long.MAX_VALUE;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesOrientedAspect(size, ratioValue, RATIO_TOLERANCE,
                    orientationDegrees)) {
                continue;
            }
            long pixels = size.pixels();
            if (pixels < smallest) {
                smallest = pixels;
                best = size;
            }
        }
        if (best != null) return best;

        return pictureSizeFor(sizes, ratioValue);
    }

    /** 12 MP altındaki en büyük fotoğraf boyutu; hiçbiri yoksa en büyük boyut. */
    static CameraController.SizeWH choosePictureSize(
            List<CameraController.SizeWH> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        CameraController.SizeWH best = null;
        long bestPixels = 0;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            if (pixels <= MAX_PICTURE_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            if (pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        return best;
    }

    /**
     * Fotoğraf boyutlarını yönle tutarlı tercih sırasına dizer (HAL ilk
     * kombinasyonu reddettiğinde denenecek adaylar için): önce görüntülenen
     * oranı hedefe uyan ve 12 MP altındaki boyutlar büyükten küçüğe, sonra
     * aynı orandaki 12 MP üstü boyutlar küçükten büyüğe, ardından uzun/kısa
     * oranla eşleşenler (aynı 12 MP kuralıyla) ve son olarak kalan boyutlar
     * (12 MP altı büyükten küçüğe, sonra 12 MP üstü büyükten küçüğe). Piksel
     * sayısı eşit boyutlarda liste sırası korunur. Dönen liste listedeki
     * orijinal boyutları içerir; takaslı kopya içermez.
     */
    static List<CameraController.SizeWH> rankedPictureSizes(
            List<CameraController.SizeWH> sizes, double ratioValue,
            int orientationDegrees) {
        List<CameraController.SizeWH> orientedWithin = new ArrayList<>();
        List<CameraController.SizeWH> orientedOver = new ArrayList<>();
        List<CameraController.SizeWH> aspectWithin = new ArrayList<>();
        List<CameraController.SizeWH> aspectOver = new ArrayList<>();
        List<CameraController.SizeWH> restWithin = new ArrayList<>();
        List<CameraController.SizeWH> restOver = new ArrayList<>();
        if (sizes != null) {
            for (CameraController.SizeWH size : sizes) {
                if (size == null) continue;
                long pixels = size.pixels();
                if (ratioValue > 0 && matchesOrientedAspect(size, ratioValue,
                        RATIO_TOLERANCE, orientationDegrees)) {
                    (pixels <= MAX_PICTURE_PIXELS ? orientedWithin : orientedOver)
                            .add(size);
                } else if (ratioValue > 0 && matchesAspect(size.width, size.height,
                        ratioValue, RATIO_TOLERANCE)) {
                    (pixels <= MAX_PICTURE_PIXELS ? aspectWithin : aspectOver)
                            .add(size);
                } else if (pixels <= MAX_PICTURE_PIXELS) {
                    restWithin.add(size);
                } else {
                    restOver.add(size);
                }
            }
        }
        sortByPixelsDesc(orientedWithin);
        sortByPixelsAsc(orientedOver);
        sortByPixelsDesc(aspectWithin);
        sortByPixelsAsc(aspectOver);
        sortByPixelsDesc(restWithin);
        sortByPixelsDesc(restOver);
        List<CameraController.SizeWH> ranked =
                new ArrayList<>(orientedWithin.size() + orientedOver.size()
                        + aspectWithin.size() + aspectOver.size()
                        + restWithin.size() + restOver.size());
        ranked.addAll(orientedWithin);
        ranked.addAll(orientedOver);
        ranked.addAll(aspectWithin);
        ranked.addAll(aspectOver);
        ranked.addAll(restWithin);
        ranked.addAll(restOver);
        return ranked;
    }

    private static void sortByPixelsDesc(List<CameraController.SizeWH> sizes) {
        Collections.sort(sizes, new Comparator<CameraController.SizeWH>() {
            @Override
            public int compare(CameraController.SizeWH a,
                               CameraController.SizeWH b) {
                return Long.compare(b.pixels(), a.pixels());
            }
        });
    }

    private static void sortByPixelsAsc(List<CameraController.SizeWH> sizes) {
        Collections.sort(sizes, new Comparator<CameraController.SizeWH>() {
            @Override
            public int compare(CameraController.SizeWH a,
                               CameraController.SizeWH b) {
                return Long.compare(a.pixels(), b.pixels());
            }
        });
    }

    /**
     * Orana en yakın vizör boyutu. 1080p üstü boyutlar tercih edilmez; önce
     * 0.02 tolerans, bulunamazsa 0.10 tolerans denenir.
     */
    static CameraController.SizeWH previewSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue) {
        if (sizes == null || ratioValue <= 0) return null;
        CameraController.SizeWH exact = bestPreviewSize(sizes, ratioValue, RATIO_TOLERANCE);
        if (exact != null) return exact;
        return bestPreviewSize(sizes, ratioValue, PREVIEW_RATIO_TOLERANCE);
    }

    /**
     * Yönle tutarlı vizör boyutu. Önce görüntülenen oranı hedefe uyan
     * (90/270'de karşılaştırmada takaslı) boyutlardan 1080p altında en büyüğü
     * seçilir (0.02, yoksa 0.10 tolerans; tolerans uzun/kısa oranında
     * ölçülür); cihazda böyle boyut yoksa uzun/kısa oran eşleşmesine
     * düşülür. Dönen boyut listedeki hâlidir, takaslı hâli değildir.
     */
    static CameraController.SizeWH previewSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue,
            int orientationDegrees) {
        if (sizes == null || ratioValue <= 0) return null;

        CameraController.SizeWH exact = bestPreviewSizeForDisplay(
                sizes, ratioValue, RATIO_TOLERANCE, orientationDegrees);
        if (exact != null) return exact;
        CameraController.SizeWH within = bestPreviewSizeForDisplay(
                sizes, ratioValue, PREVIEW_RATIO_TOLERANCE, orientationDegrees);
        if (within != null) return within;
        return previewSizeFor(sizes, ratioValue);
    }

    private static CameraController.SizeWH bestPreviewSizeForDisplay(
            List<CameraController.SizeWH> sizes, double ratioValue,
            double tolerance, int orientationDegrees) {
        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesOrientedAspect(size, ratioValue, tolerance,
                    orientationDegrees)) {
                continue;
            }
            long pixels = size.pixels();
            if (pixels <= MAX_PREVIEW_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        return best;
    }

    private static CameraController.SizeWH bestPreviewSize(
            List<CameraController.SizeWH> sizes, double ratioValue, double tolerance) {
        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesAspect(size.width, size.height, ratioValue, tolerance)) continue;
            long pixels = size.pixels();
            if (pixels <= MAX_PREVIEW_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        return best;
    }

    /**
     * Hedef orana en yakın vizör boyutu. 1080p üstü boyutlar atlanır; farklar
     * 0.001 içindeyse daha çok pikselli boyut seçilir. Hiçbir boyut 1080p
     * altında değilse listenin ilk öğesi yerine orana en yakın boyut döner
     * (küçük varsayılan boyut seçilip vizörün piksellenmesi önlenir).
     */
    static CameraController.SizeWH choosePreviewSize(
            List<CameraController.SizeWH> sizes, double targetRatio) {
        if (sizes == null || sizes.isEmpty()) return null;

        CameraController.SizeWH best = null;
        double bestDiff = Double.MAX_VALUE;
        long bestPixels = 0;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            if (pixels > MAX_PREVIEW_PIXELS) continue;
            double sizeRatio = aspectOf(size.width, size.height);
            double diff = Math.abs(sizeRatio - targetRatio);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;

        // Tümü 1080p üstünde: yine orana en yakın boyutu seç.
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            double sizeRatio = aspectOf(size.width, size.height);
            double diff = Math.abs(sizeRatio - targetRatio);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        return best != null ? best : sizes.get(0);
    }

    /**
     * Yönle tutarlı vizör boyutu. Hedef oran uzun/kısa değerdir; 90/270'de
     * görüntülenen oran tersi hedeflenir ve boyutlar takaslı karşılaştırılır.
     * 1080p üstü boyutlar atlanır, farklar 0.001 içindeyse daha çok pikselli
     * seçilir; hiçbiri 1080p altında değilse orana en yakın boyut döner.
     * Dönen boyut listedeki hâlidir, takaslı hâli değildir.
     */
    static CameraController.SizeWH choosePreviewSize(
            List<CameraController.SizeWH> sizes, double targetRatio,
            int orientationDegrees) {
        if (sizes == null || sizes.isEmpty()) return null;
        double target = targetRatio > 0
                ? targetDisplayAspect(targetRatio, orientationDegrees)
                : targetRatio;

        CameraController.SizeWH best = null;
        double bestDiff = Double.MAX_VALUE;
        long bestPixels = 0;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            if (pixels > MAX_PREVIEW_PIXELS) continue;
            double diff = Math.abs(
                    displayAspect(size, orientationDegrees) - target);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;

        // Tümü 1080p üstünde: görüntülenen orana en yakın boyutu seç.
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            long pixels = size.pixels();
            double diff = Math.abs(
                    displayAspect(size, orientationDegrees) - target);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        return best;
    }
}
