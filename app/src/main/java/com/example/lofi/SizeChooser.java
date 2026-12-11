package com.example.lofi;

import java.util.List;

/**
 * Saf boyut seçimi yardımcısı (Android bağımlılığı yok, JVM'de test edilir).
 *
 * <p>Seçim kuralları legacy {@link CameraControls} ve eski
 * {@code MainActivity} içindeki boyut seçimleriyle birebirdir: fotoğrafta
 * 12 MP sınırı ve oran toleransı 0.02, vizörde 1080p sınırı; bağ kırma
 * kuralları (daha çok piksel / daha küçük fark) kaynak satırlara göredir.
 * Yönlü overload'lar 90/270'de boyutları görüntülenen boyutlara takaslar
 * ve hedefi tersine çevirir; dönen boyut her zaman listedeki hâlidir.</p>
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

    private static boolean matchesDisplayAspect(CameraController.SizeWH size,
                                                double targetDisplayAspect,
                                                double tolerance,
                                                int orientationDegrees) {
        double aspect = displayAspect(size, orientationDegrees);
        return aspect > 0 && Math.abs(aspect - targetDisplayAspect) <= tolerance;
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
     * (90/270'de takaslı) boyutlardan 12 MP altında en büyüğü (yoksa en
     * küçüğü) seçilir; cihazda böyle boyut yoksa uzun/kısa oran eşleşmesine
     * düşülür. Dönen boyut listedeki hâlidir, takaslı hâli değildir.
     */
    static CameraController.SizeWH pictureSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue,
            int orientationDegrees) {
        if (sizes == null || ratioValue <= 0) return null;
        double target = targetDisplayAspect(ratioValue, orientationDegrees);

        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesDisplayAspect(size, target, RATIO_TOLERANCE,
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
            if (!matchesDisplayAspect(size, target, RATIO_TOLERANCE,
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
     * (90/270'de takaslı) boyutlardan 1080p altında en büyüğü seçilir
     * (0.02, yoksa 0.10 tolerans); cihazda böyle boyut yoksa uzun/kısa
     * oran eşleşmesine düşülür. Dönen boyut listedeki hâlidir.
     */
    static CameraController.SizeWH previewSizeFor(
            List<CameraController.SizeWH> sizes, double ratioValue,
            int orientationDegrees) {
        if (sizes == null || ratioValue <= 0) return null;
        double target = targetDisplayAspect(ratioValue, orientationDegrees);

        CameraController.SizeWH exact = bestPreviewSizeForDisplay(
                sizes, target, RATIO_TOLERANCE, orientationDegrees);
        if (exact != null) return exact;
        CameraController.SizeWH within = bestPreviewSizeForDisplay(
                sizes, target, PREVIEW_RATIO_TOLERANCE, orientationDegrees);
        if (within != null) return within;
        return previewSizeFor(sizes, ratioValue);
    }

    private static CameraController.SizeWH bestPreviewSizeForDisplay(
            List<CameraController.SizeWH> sizes, double targetDisplayAspect,
            double tolerance, int orientationDegrees) {
        CameraController.SizeWH best = null;
        long bestPixels = -1;
        for (CameraController.SizeWH size : sizes) {
            if (size == null) continue;
            if (!matchesDisplayAspect(size, targetDisplayAspect, tolerance,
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
