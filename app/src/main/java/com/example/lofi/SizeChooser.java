package com.example.lofi;

import java.util.List;

/**
 * Saf boyut seçimi yardımcısı (Android bağımlılığı yok, JVM'de test edilir).
 *
 * <p>Seçim kuralları legacy {@link CameraControls} ve eski
 * {@code MainActivity} içindeki boyut seçimleriyle birebirdir: fotoğrafta
 * 12 MP sınırı ve oran toleransı 0.02, vizörde 1080p sınırı; bağ kırma
 * kuralları (daha çok piksel / daha küçük fark) kaynak satırlara göredir.</p>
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
     * 0.001 içindeyse daha çok pikselli boyut seçilir. Uygun boyut yoksa
     * listenin ilk öğesi döner.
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
        return best != null ? best : sizes.get(0);
    }
}
