package com.example.lofi;

import android.hardware.Camera;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Legacy {@link Camera} yeteneklerini tek yerde toplar: lens listesi, dijital
 * zoom, fotoğraf/vizör oranı eşlemesi ve flaş modu yardımcıları.
 *
 * <p>UI'dan bağımsızdır ve hiçbir metot kamera yokken istisna fırlatmaz;
 * desteklenmeyen bir yetenek güvenli bir varsayılana düşer.</p>
 */
final class CameraControls {

    /** 12 MP üstü fotoğraf boyutları bellek riski taşıdığı için tercih edilmez. */
    static final long MAX_PICTURE_PIXELS = 12000000L;
    private static final long MAX_PREVIEW_PIXELS = 1920L * 1080L;
    private static final double RATIO_TOLERANCE = 0.02;
    private static final double PREVIEW_RATIO_TOLERANCE = 0.10;

    private CameraControls() {
    }

    /** Açık kamera kimliği ve yönü. */
    static final class Lens {
        final int id;
        final int facing;

        Lens(int id, int facing) {
            this.id = id;
            this.facing = facing;
        }
    }

    /** Vizör ve fotoğraf için desteklenen en-boy oranı. */
    static final class Ratio {
        final int width;
        final int height;
        final double value;
        final int labelRes;

        Ratio(int width, int height, int labelRes) {
            this.width = width;
            this.height = height;
            this.value = (double) width / height;
            this.labelRes = labelRes;
        }

        boolean matches(Camera.Size size) {
            if (size == null) return false;
            return Math.abs(aspectOf(size) - value) <= RATIO_TOLERANCE;
        }
    }

    static final Ratio RATIO_4_3 = new Ratio(4, 3, R.string.camera_ratio_4_3);
    static final Ratio RATIO_16_9 = new Ratio(16, 9, R.string.camera_ratio_16_9);
    static final Ratio RATIO_1_1 = new Ratio(1, 1, R.string.camera_ratio_1_1);
    static final Ratio RATIO_3_2 = new Ratio(3, 2, R.string.camera_ratio_3_2);

    static final Ratio[] RATIOS = { RATIO_4_3, RATIO_16_9, RATIO_1_1, RATIO_3_2 };

    /** Uzun kenar / kısa kenar; portre vizörde de aynı değer kullanılır. */
    static double aspectOf(Camera.Size size) {
        if (size == null || size.width <= 0 || size.height <= 0) return 0;
        return (double) Math.max(size.width, size.height)
                / Math.min(size.width, size.height);
    }

    static Ratio ratioFor(Camera.Size size) {
        if (size == null) return null;
        for (Ratio ratio : RATIOS) {
            if (ratio.matches(size)) return ratio;
        }
        return null;
    }

    static List<Lens> lenses() {
        List<Lens> out = new ArrayList<>();
        int count;
        try {
            count = Camera.getNumberOfCameras();
        } catch (RuntimeException e) {
            return out;
        }
        for (int i = 0; i < count; i++) {
            Camera.CameraInfo info = new Camera.CameraInfo();
            try {
                Camera.getCameraInfo(i, info);
            } catch (RuntimeException e) {
                continue;
            }
            out.add(new Lens(i, info.facing));
        }
        return out;
    }

    static boolean isZoomSupported(Camera camera) {
        if (camera == null) return false;
        try {
            return camera.getParameters().isZoomSupported();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Desteklenen en yüksek dijital zoom oranı; zoom yoksa 1. */
    static float maxZoomRatio(Camera camera) {
        if (camera == null) return 1f;
        try {
            Camera.Parameters params = camera.getParameters();
            if (!params.isZoomSupported()) return 1f;
            List<Integer> ratios = params.getZoomRatios();
            if (ratios == null || ratios.isEmpty()) return 1f;
            int index = Math.max(0, Math.min(params.getMaxZoom(), ratios.size() - 1));
            return ratios.get(index) / 100f;
        } catch (RuntimeException e) {
            return 1f;
        }
    }

    /**
     * İstenen dijital zoom oranını desteklenen en yakın kademeye uygular.
     *
     * @return uygulanan oran; zoom desteklenmiyorsa veya uygulanamazsa -1
     */
    static float setZoomRatio(Camera camera, float ratio) {
        if (camera == null || ratio <= 0f) return -1f;
        try {
            Camera.Parameters params = camera.getParameters();
            if (!params.isZoomSupported()) return -1f;
            List<Integer> ratios = params.getZoomRatios();
            if (ratios == null || ratios.isEmpty()) return -1f;

            int best = 0;
            float bestDiff = Float.MAX_VALUE;
            for (int i = 0; i < ratios.size(); i++) {
                float value = ratios.get(i) / 100f;
                float diff = Math.abs(value - ratio);
                if (diff < bestDiff) {
                    bestDiff = diff;
                    best = i;
                }
            }
            float actual = ratios.get(best) / 100f;
            if (params.getZoom() == best) return actual;

            params.setZoom(best);
            camera.setParameters(params);
            return actual;
        } catch (RuntimeException e) {
            return -1f;
        }
    }

    /**
     * Orana uyan fotoğraf boyutu. 12 MP altındaki en büyük boyut tercih edilir;
     * hiçbiri yoksa aynı orandaki en küçük boyut döner. Oran yoksa {@code null}.
     */
    static Camera.Size pictureSizeFor(List<Camera.Size> sizes, Ratio ratio) {
        if (sizes == null || ratio == null) return null;

        Camera.Size best = null;
        long bestPixels = -1;
        for (Camera.Size size : sizes) {
            if (size == null) continue;
            if (!ratio.matches(size)) continue;
            long pixels = pixels(size);
            if (pixels <= MAX_PICTURE_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        if (best != null) return best;

        long smallest = Long.MAX_VALUE;
        for (Camera.Size size : sizes) {
            if (size == null) continue;
            if (!ratio.matches(size)) continue;
            long pixels = pixels(size);
            if (pixels < smallest) {
                smallest = pixels;
                best = size;
            }
        }
        return best;
    }

    /**
     * Orana en yakın vizör boyutu. 1080p üstü boyutlar tercih edilmez; orana
     * makul yakınlıkta aday yoksa {@code null} döner ve mevcut boyut korunur.
     */
    static Camera.Size previewSizeFor(List<Camera.Size> sizes, Ratio ratio) {
        if (sizes == null || ratio == null) return null;
        Camera.Size exact = bestPreviewSize(sizes, ratio, RATIO_TOLERANCE);
        if (exact != null) return exact;
        return bestPreviewSize(sizes, ratio, PREVIEW_RATIO_TOLERANCE);
    }

    private static Camera.Size bestPreviewSize(List<Camera.Size> sizes, Ratio ratio,
                                               double tolerance) {
        Camera.Size best = null;
        long bestPixels = -1;
        for (Camera.Size size : sizes) {
            if (size == null) continue;
            if (Math.abs(aspectOf(size) - ratio.value) > tolerance) continue;
            long pixels = pixels(size);
            if (pixels <= MAX_PREVIEW_PIXELS && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        return best;
    }

    /** Fotoğraf boyutlarına göre gerçekten kullanılabilen oranlar. */
    static List<Ratio> supportedRatios(List<Camera.Size> sizes) {
        List<Ratio> out = new ArrayList<>();
        if (sizes == null) return out;
        for (Ratio ratio : RATIOS) {
            if (pictureSizeFor(sizes, ratio) != null) out.add(ratio);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Flaş
    // ------------------------------------------------------------------

    /**
     * {@link SettingsStore} flaş ayarının {@link Camera.Parameters} sabiti
     * karşılığı. Tanınmayan değer otomatiğe düşer.
     */
    static String flashParameterFor(String setting) {
        if (SettingsStore.FLASH_ON.equals(setting)) return Camera.Parameters.FLASH_MODE_ON;
        if (SettingsStore.FLASH_OFF.equals(setting)) return Camera.Parameters.FLASH_MODE_OFF;
        if (SettingsStore.FLASH_TORCH.equals(setting)) return Camera.Parameters.FLASH_MODE_TORCH;
        return Camera.Parameters.FLASH_MODE_AUTO;
    }

    /**
     * Kameranın bildirdiği flaş modları. Kamera açık değilse {@code null}
     * (bilinmiyor, seçenekler açık kalır); flaş donanımı yoksa boş liste döner.
     */
    static List<String> supportedFlashModes(Camera camera) {
        if (camera == null) return null;
        try {
            List<String> modes = camera.getParameters().getSupportedFlashModes();
            return modes != null ? modes : Collections.emptyList();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Saklanan flaş ayarının destek listesinde kullanılabilir olup olmadığı.
     * Kapalı her zaman seçilebilir; liste {@code null} ise kamera kapalıdır ve
     * seçenekler devre dışı bırakılmaz.
     */
    static boolean isFlashSettingAvailable(List<String> supported, String setting) {
        if (SettingsStore.FLASH_OFF.equals(setting)) return true;
        if (supported == null) return true;
        return supported.contains(flashParameterFor(setting));
    }

    /**
     * Flaş modunu kameraya uygular. Desteklenmeyen modda veya HAL reddettiğinde
     * istisna fırlatmaz, {@code false} döner.
     */
    static boolean setFlashMode(Camera camera, String parameterMode) {
        if (camera == null || parameterMode == null) return false;
        try {
            Camera.Parameters params = camera.getParameters();
            if (!Camera.Parameters.FLASH_MODE_OFF.equals(parameterMode)) {
                List<String> supported = params.getSupportedFlashModes();
                if (supported == null || !supported.contains(parameterMode)) return false;
            }
            if (parameterMode.equals(params.getFlashMode())) return true;
            params.setFlashMode(parameterMode);
            camera.setParameters(params);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static long pixels(Camera.Size size) {
        return (long) size.width * size.height;
    }
}
