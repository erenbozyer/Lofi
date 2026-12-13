package com.example.lofi;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Kamera ayarlarının kalıcı deposu.
 *
 * <p>Tek sorumluluk: {@code lofi_settings} SharedPreferences dosyası üzerinden
 * tip güvenli okuma/yazma. Bozuk, eksik veya yanlış tipte kayıtlı değerler
 * sessizce güvenli varsayılana döner; hiçbir metot istisna fırlatmaz.</p>
 */
final class SettingsStore {

    private static final String PREFS_NAME = "lofi_settings";

    /** -1 = arka kamera (açılışta çözülür). */
    static final int DEFAULT_LENS_ID = -1;
    static final String DEFAULT_ASPECT_RATIO = "4:3";
    static final int DEFAULT_TIMER_SECONDS = 0;
    static final int DEFAULT_JPEG_QUALITY = 95;
    static final boolean DEFAULT_GRID_ENABLED = false;
    static final boolean DEFAULT_SHUTTER_SOUND_ENABLED = true;
    static final int DEFAULT_ORIENTATION_DEGREES = 90;

    /** Flaş ayarları; kameraya uygulanırken {@code Camera.Parameters} sabitine eşlenir. */
    static final String FLASH_AUTO = "auto";
    static final String FLASH_ON = "on";
    static final String FLASH_OFF = "off";
    static final String FLASH_TORCH = "torch";
    static final String DEFAULT_FLASH_MODE = FLASH_AUTO;

    /** Kamera API ayarları; varsayılan legacy, Camera2 kullanıcı seçimidir. */
    static final String CAMERA_API_LEGACY = "legacy";
    static final String CAMERA_API_CAMERA2 = "camera2";
    static final String DEFAULT_CAMERA_API = CAMERA_API_LEGACY;

    /** Burst kare sayısı (Aşama 3a); varsayılan 1 (kapalı, tek kare yolu). */
    static final int DEFAULT_BURST_FRAMES = 1;
    static final int MIN_BURST_FRAMES = 1;
    static final int MAX_BURST_FRAMES = 3;

    /** Deneysel RAW (DNG) çekim (Aşama 4); varsayılan kapalı. */
    static final boolean DEFAULT_RAW_CAPTURE_ENABLED = false;

    /** Canlı önizleme efekti (vizör overlay'i); varsayılan açık. */
    static final boolean DEFAULT_LIVE_PREVIEW_ENABLED = true;
    /** Canlı efekt yoğunluğu (yüzde); ham keskin vizörün üstünde film tonu. */
    static final int DEFAULT_LIVE_PREVIEW_ALPHA_PERCENT = 40;
    static final int MIN_LIVE_PREVIEW_ALPHA_PERCENT = 35;
    static final int MAX_LIVE_PREVIEW_ALPHA_PERCENT = 45;

    private static final String KEY_LENS_ID = "lens_id";
    private static final String KEY_ASPECT_RATIO = "aspect_ratio";
    private static final String KEY_TIMER_SECONDS = "timer_seconds";
    private static final String KEY_JPEG_QUALITY = "jpeg_quality";
    private static final String KEY_GRID_ENABLED = "grid_enabled";
    private static final String KEY_SHUTTER_SOUND_ENABLED = "shutter_sound_enabled";
    private static final String KEY_FLASH_MODE = "flash_mode";
    private static final String KEY_ORIENTATION_DEGREES = "orientation_degrees";
    private static final String KEY_CAMERA_API = "camera_api";
    private static final String KEY_BURST_FRAMES = "burst_frames";
    private static final String KEY_RAW_CAPTURE = "raw_capture";
    private static final String KEY_LIVE_PREVIEW = "live_preview_effect";
    private static final String KEY_LIVE_PREVIEW_ALPHA = "live_preview_alpha_percent";

    private static final String[] ASPECT_RATIOS = { "4:3", "16:9", "1:1", "3:2" };
    private static final int[] TIMERS = { 0, 3, 10 };
    private static final int[] JPEG_QUALITIES = { 85, 95 };
    private static final String[] FLASH_MODES = { FLASH_AUTO, FLASH_ON, FLASH_OFF, FLASH_TORCH };
    private static final String[] CAMERA_APIS = { CAMERA_API_LEGACY, CAMERA_API_CAMERA2 };
    private static final int[] ORIENTATION_DEGREES = { 0, 90, 180, 270 };

    private final SharedPreferences prefs;

    SettingsStore(Context context) {
        prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------
    // Lens
    // ------------------------------------------------------------------

    /** Kalıcı lens kimliği; kayıt yoksa veya geçersizse -1 (arka kamera). */
    int getLensId() {
        int value;
        try {
            value = prefs.getInt(KEY_LENS_ID, DEFAULT_LENS_ID);
        } catch (ClassCastException e) {
            return DEFAULT_LENS_ID;
        }
        return value >= DEFAULT_LENS_ID ? value : DEFAULT_LENS_ID;
    }

    void setLensId(int id) {
        prefs.edit().putInt(KEY_LENS_ID, Math.max(DEFAULT_LENS_ID, id)).apply();
    }

    // ------------------------------------------------------------------
    // En-boy oranı
    // ------------------------------------------------------------------

    /** {@code "4:3"}, {@code "16:9"}, {@code "1:1"} veya {@code "3:2"}. */
    String getAspectRatio() {
        String value;
        try {
            value = prefs.getString(KEY_ASPECT_RATIO, DEFAULT_ASPECT_RATIO);
        } catch (ClassCastException e) {
            return DEFAULT_ASPECT_RATIO;
        }
        return isValidAspectRatio(value) ? value : DEFAULT_ASPECT_RATIO;
    }

    void setAspectRatio(String ratio) {
        prefs.edit().putString(KEY_ASPECT_RATIO,
                isValidAspectRatio(ratio) ? ratio : DEFAULT_ASPECT_RATIO).apply();
    }

    private static boolean isValidAspectRatio(String ratio) {
        if (ratio == null) return false;
        for (String candidate : ASPECT_RATIOS) {
            if (candidate.equals(ratio)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Zamanlayıcı
    // ------------------------------------------------------------------

    /** 0 (kapalı), 3 veya 10 saniye. */
    int getTimerSeconds() {
        int value;
        try {
            value = prefs.getInt(KEY_TIMER_SECONDS, DEFAULT_TIMER_SECONDS);
        } catch (ClassCastException e) {
            return DEFAULT_TIMER_SECONDS;
        }
        return contains(TIMERS, value) ? value : DEFAULT_TIMER_SECONDS;
    }

    void setTimerSeconds(int seconds) {
        prefs.edit().putInt(KEY_TIMER_SECONDS,
                contains(TIMERS, seconds) ? seconds : DEFAULT_TIMER_SECONDS).apply();
    }

    // ------------------------------------------------------------------
    // JPEG kalitesi
    // ------------------------------------------------------------------

    /** 85 veya 95. */
    int getJpegQuality() {
        int value;
        try {
            value = prefs.getInt(KEY_JPEG_QUALITY, DEFAULT_JPEG_QUALITY);
        } catch (ClassCastException e) {
            return DEFAULT_JPEG_QUALITY;
        }
        return contains(JPEG_QUALITIES, value) ? value : DEFAULT_JPEG_QUALITY;
    }

    void setJpegQuality(int quality) {
        prefs.edit().putInt(KEY_JPEG_QUALITY,
                contains(JPEG_QUALITIES, quality) ? quality : DEFAULT_JPEG_QUALITY).apply();
    }

    // ------------------------------------------------------------------
    // Izgara / deklanşör sesi
    // ------------------------------------------------------------------

    boolean isGridEnabled() {
        try {
            return prefs.getBoolean(KEY_GRID_ENABLED, DEFAULT_GRID_ENABLED);
        } catch (ClassCastException e) {
            return DEFAULT_GRID_ENABLED;
        }
    }

    void setGridEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_GRID_ENABLED, enabled).apply();
    }

    boolean isShutterSoundEnabled() {
        try {
            return prefs.getBoolean(KEY_SHUTTER_SOUND_ENABLED, DEFAULT_SHUTTER_SOUND_ENABLED);
        } catch (ClassCastException e) {
            return DEFAULT_SHUTTER_SOUND_ENABLED;
        }
    }

    void setShutterSoundEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_SHUTTER_SOUND_ENABLED, enabled).apply();
    }

    // ------------------------------------------------------------------
    // Flaş
    // ------------------------------------------------------------------

    /**
     * {@code "auto"}, {@code "on"}, {@code "off"} veya {@code "torch"}.
     * Varsayılan otomatiktir.
     */
    String getFlashMode() {
        String value;
        try {
            value = prefs.getString(KEY_FLASH_MODE, DEFAULT_FLASH_MODE);
        } catch (ClassCastException e) {
            return DEFAULT_FLASH_MODE;
        }
        return contains(FLASH_MODES, value) ? value : DEFAULT_FLASH_MODE;
    }

    void setFlashMode(String mode) {
        prefs.edit().putString(KEY_FLASH_MODE,
                contains(FLASH_MODES, mode) ? mode : DEFAULT_FLASH_MODE).apply();
    }

    // ------------------------------------------------------------------
    // Kamera API
    // ------------------------------------------------------------------

    /**
     * {@code "legacy"} veya {@code "camera2"}. Varsayılan legacy'dir;
     * bozuk değer legacy'ye döner.
     */
    String getCameraApi() {
        String value;
        try {
            value = prefs.getString(KEY_CAMERA_API, DEFAULT_CAMERA_API);
        } catch (ClassCastException e) {
            return DEFAULT_CAMERA_API;
        }
        return normalizeCameraApi(value);
    }

    void setCameraApi(String api) {
        prefs.edit().putString(KEY_CAMERA_API, normalizeCameraApi(api)).apply();
    }

    /** Camera2 seçiliyse true; bozuk değerde legacy olduğu için false. */
    boolean isCamera2Enabled() {
        return CAMERA_API_CAMERA2.equals(getCameraApi());
    }

    /** Tanınmayan kamera API değerini varsayılan legacy'ye indirger. */
    static String normalizeCameraApi(String api) {
        return contains(CAMERA_APIS, api) ? api : DEFAULT_CAMERA_API;
    }

    // ------------------------------------------------------------------
    // Burst kare sayısı (Aşama 3a; arayüzü yok, varsayılan 1 = kapalı)
    // ------------------------------------------------------------------

    /** 1..3 aralığında burst kare sayısı; bozuk değer varsayılan 1'e döner. */
    int getBurstFrames() {
        int value;
        try {
            value = prefs.getInt(KEY_BURST_FRAMES, DEFAULT_BURST_FRAMES);
        } catch (ClassCastException e) {
            return DEFAULT_BURST_FRAMES;
        }
        return normalizeBurstFrames(value);
    }

    void setBurstFrames(int frames) {
        prefs.edit().putInt(KEY_BURST_FRAMES, normalizeBurstFrames(frames)).apply();
    }

    /** Aralık dışı burst değerini 1..3 aralığına kenetler. */
    static int normalizeBurstFrames(int frames) {
        if (frames < MIN_BURST_FRAMES) return MIN_BURST_FRAMES;
        if (frames > MAX_BURST_FRAMES) return MAX_BURST_FRAMES;
        return frames;
    }

    // ------------------------------------------------------------------
    // Deneysel RAW (DNG) çekim (Aşama 4; arayüzü yok, varsayılan kapalı)
    // ------------------------------------------------------------------

    /** RAW çekim etkin mi? Varsayılan kapalı; bozuk değer kapalıya döner. */
    boolean isRawCaptureEnabled() {
        try {
            return prefs.getBoolean(KEY_RAW_CAPTURE, DEFAULT_RAW_CAPTURE_ENABLED);
        } catch (ClassCastException e) {
            return DEFAULT_RAW_CAPTURE_ENABLED;
        }
    }

    void setRawCaptureEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_RAW_CAPTURE, enabled).apply();
    }

    // ------------------------------------------------------------------
    // Canlı önizleme efekti
    // ------------------------------------------------------------------

    /** Canlı efekt overlay'i etkin mi? Varsayılan açık; bozuk değer açığa döner. */
    boolean isLivePreviewEnabled() {
        try {
            return prefs.getBoolean(KEY_LIVE_PREVIEW, DEFAULT_LIVE_PREVIEW_ENABLED);
        } catch (ClassCastException e) {
            return DEFAULT_LIVE_PREVIEW_ENABLED;
        }
    }

    void setLivePreviewEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_LIVE_PREVIEW, enabled).apply();
    }

    /** 35..45 aralığında canlı efekt yoğunluğu yüzdesi; bozuk değer varsayılana döner. */
    int getLivePreviewAlphaPercent() {
        int value;
        try {
            value = prefs.getInt(KEY_LIVE_PREVIEW_ALPHA,
                    DEFAULT_LIVE_PREVIEW_ALPHA_PERCENT);
        } catch (ClassCastException e) {
            return DEFAULT_LIVE_PREVIEW_ALPHA_PERCENT;
        }
        return normalizeLivePreviewAlphaPercent(value);
    }

    void setLivePreviewAlphaPercent(int percent) {
        prefs.edit().putInt(KEY_LIVE_PREVIEW_ALPHA,
                normalizeLivePreviewAlphaPercent(percent)).apply();
    }

    /** 0.35..0.45 aralığında canlı efekt katmanı alfası. */
    float getLivePreviewAlpha() {
        return getLivePreviewAlphaPercent() / 100f;
    }

    /** Aralık dışı yoğunluğu 35..45 aralığına kenetler. */
    static int normalizeLivePreviewAlphaPercent(int percent) {
        if (percent < MIN_LIVE_PREVIEW_ALPHA_PERCENT) {
            return MIN_LIVE_PREVIEW_ALPHA_PERCENT;
        }
        if (percent > MAX_LIVE_PREVIEW_ALPHA_PERCENT) {
            return MAX_LIVE_PREVIEW_ALPHA_PERCENT;
        }
        return percent;
    }

    // ------------------------------------------------------------------
    // Yön
    // ------------------------------------------------------------------

    /** 0, 90, 180 veya 270 derece; bozuk değer varsayılan 90'a döner. */
    int getOrientationDegrees() {
        int value;
        try {
            value = prefs.getInt(KEY_ORIENTATION_DEGREES, DEFAULT_ORIENTATION_DEGREES);
        } catch (ClassCastException e) {
            return DEFAULT_ORIENTATION_DEGREES;
        }
        return normalizeOrientationDegrees(value);
    }

    void setOrientationDegrees(int degrees) {
        prefs.edit().putInt(KEY_ORIENTATION_DEGREES,
                normalizeOrientationDegrees(degrees)).apply();
    }

    /** Geçerli olmayan yönü varsayılan 90'a indirger. */
    static int normalizeOrientationDegrees(int degrees) {
        return contains(ORIENTATION_DEGREES, degrees)
                ? degrees : DEFAULT_ORIENTATION_DEGREES;
    }

    private static boolean contains(int[] values, int target) {
        for (int value : values) {
            if (value == target) return true;
        }
        return false;
    }

    private static boolean contains(String[] values, String target) {
        if (target == null) return false;
        for (String value : values) {
            if (value.equals(target)) return true;
        }
        return false;
    }
}
