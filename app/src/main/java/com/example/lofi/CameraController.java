package com.example.lofi;

import android.view.SurfaceHolder;

import java.util.List;

/**
 * Kamera donanımı arayüzü (Aşama 0: legacy çıkarma).
 *
 * <p>Tek sorumluluk: kamera açma/kapama, vizör, çekim ve ayarları UI'dan
 * bağımsız tanımlamak. {@code LegacyCameraController} bu sözleşmenin legacy
 * {@link android.hardware.Camera} uygulamasıdır; Camera2 uygulaması aynı
 * sözleşmeyi dolduracaktır. Hiçbir metot UI iş parçacığı varsayımı yapmaz;
 * dinleyici çağrılarının iş parçacığı her metotta ayrıca belirtilir.</p>
 *
 * <p>Oturum belirteci ({@link #getSessionToken()}) her başarılı açılışta ve
 * her bırakmada artar. Çekim anında alınan belirteç, eski oturumdan gelen
 * geri çağrıları yeni oturumunkilerden ayırır.</p>
 *
 * <p>Görüntü yönü otomatik hesaplanmaz; kullanıcı {@link Config} veya
 * {@link #setOrientationDegrees(int)} ile 0/90/180/270 değerlerinden birini
 * manuel seçer. Aynı değer vizöre ({@code setDisplayOrientation}) ve JPEG'e
 * ({@code Camera.Parameters.setRotation}) uygulanır; bu iki çağrı aynı
 * görüntüye iki kez dönüş uygulamaz, çünkü hedefleri ayrıdır (vizör
 * yüzeyi ve JPEG etiketi). Varsayılan 90, tipik arka sensörde
 * ({@code CameraInfo.orientation} = 90) dikey ekranda dik görüntü veren
 * değerdir; ön kamera gibi farklı sensör yönünde dik görünmesi için
 * kullanıcı çipten uygun değeri seçer.</p>
 *
 * <p>Tek yön ilkesi: görüntüyü yalnızca HAL döndürür. Legacy'de HAL,
 * {@code setDisplayOrientation} + takaslı yüzey sabit boyutu; Camera2'de
 * takaslı yüzey sabit boyutu ve JPEG'de {@code JPEG_ORIENTATION}'dır.
 * UI yüzeyi yeniden döndürmez, yalnızca çerçeveyi belirler. NV21
 * önizleme kareleri HAL tarafından döndürülmez (sensör yönündedir);
 * canlı filtre overlay'i bu yüzden aynı değerle bir kez çevrilir.</p>
 */
interface CameraController {

    /** Varsayılan manuel görüntü yönü; {@code SettingsStore} varsayılanıyla aynı. */
    int DEFAULT_ORIENTATION_DEGREES = 90;

    /** Manuel yön yalnızca 0/90/180/270 olabilir. */
    static boolean isValidOrientationDegrees(int degrees) {
        return degrees == 0 || degrees == 90 || degrees == 180 || degrees == 270;
    }

    /** Geçersiz yönü varsayılan {@link #DEFAULT_ORIENTATION_DEGREES}'a indirger. */
    static int normalizeOrientationDegrees(int degrees) {
        return isValidOrientationDegrees(degrees)
                ? degrees : DEFAULT_ORIENTATION_DEGREES;
    }

    /** Boyut veya en-boy oranı tanımlayıcısı (piksel ya da oran paydası). */
    final class SizeWH {
        final int width;
        final int height;

        SizeWH(int width, int height) {
            this.width = width;
            this.height = height;
        }

        long pixels() {
            return (long) width * height;
        }

        double aspect() {
            return aspectOf(width, height);
        }

        /** Uzun kenar / kısa kenar; geçersiz boyutta 0. */
        static double aspectOf(int width, int height) {
            if (width <= 0 || height <= 0) return 0;
            return (double) Math.max(width, height) / Math.min(width, height);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof SizeWH)) return false;
            SizeWH that = (SizeWH) other;
            return width == that.width && height == that.height;
        }

        @Override
        public int hashCode() {
            return width * 31 + height;
        }

        @Override
        public String toString() {
            return width + "x" + height;
        }
    }

    /** Açık/kullanılabilir bir lensin kimliği ve yönü. */
    final class LensInfo {
        /** {@code Camera.CameraInfo.CAMERA_FACING_FRONT} ile aynı değer. */
        static final int FACING_FRONT = 0;
        /** {@code Camera.CameraInfo.CAMERA_FACING_BACK} ile aynı değer. */
        static final int FACING_BACK = 1;

        final int id;
        final int facing;

        LensInfo(int id, int facing) {
            this.id = id;
            this.facing = facing;
        }

        boolean isFront() {
            return facing == FACING_FRONT;
        }
    }

    /** Flaş modu; {@link SettingsStore} anahtarlarıyla birebir eşleşir. */
    enum FlashMode {
        AUTO(SettingsStore.FLASH_AUTO),
        ON(SettingsStore.FLASH_ON),
        OFF(SettingsStore.FLASH_OFF),
        TORCH(SettingsStore.FLASH_TORCH);

        private final String setting;

        FlashMode(String setting) {
            this.setting = setting;
        }

        String toSetting() {
            return setting;
        }

        /** Tanınmayan değer otomatiğe düşer. */
        static FlashMode fromSetting(String setting) {
            if (setting != null) {
                for (FlashMode mode : values()) {
                    if (mode.setting.equals(setting)) return mode;
                }
            }
            return AUTO;
        }
    }

    /**
     * Açılış/kuruluma verilen kamera yapılandırması.
     *
     * <p>{@code lensId} -1 ise arka kamera açılır (yoksa ilk kamera).
     * {@code ratioWidth}/{@code ratioHeight} istenen fotoğraf oranıdır;
     * geçersiz değer 4:3'e düşer. {@link #orientationDegrees} kullanıcının
     * manuel görüntü yönüdür (0/90/180/270); kurucuda geçersiz değer
     * {@link #DEFAULT_ORIENTATION_DEGREES}'a iner, alan sonradan doğrudan
     * yazılırsa denetleyici {@link #configure(Config)} sırasında normalize eder.</p>
     */
    final class Config {
        final int lensId;
        final int ratioWidth;
        final int ratioHeight;
        final int jpegQuality;
        final FlashMode flashMode;
        final boolean shutterSoundEnabled;
        /** Manuel görüntü yönü (0/90/180/270); otomatik hesaplanmaz. */
        public int orientationDegrees =
                CameraController.DEFAULT_ORIENTATION_DEGREES;

        Config(int lensId, int ratioWidth, int ratioHeight, int jpegQuality,
               FlashMode flashMode, boolean shutterSoundEnabled) {
            this(lensId, ratioWidth, ratioHeight, jpegQuality, flashMode,
                    shutterSoundEnabled, CameraController.DEFAULT_ORIENTATION_DEGREES);
        }

        Config(int lensId, int ratioWidth, int ratioHeight, int jpegQuality,
               FlashMode flashMode, boolean shutterSoundEnabled,
               int orientationDegrees) {
            this.lensId = lensId;
            this.ratioWidth = ratioWidth > 0 ? ratioWidth : 4;
            this.ratioHeight = ratioHeight > 0 ? ratioHeight : 3;
            this.jpegQuality = jpegQuality;
            this.flashMode = flashMode != null ? flashMode : FlashMode.AUTO;
            this.shutterSoundEnabled = shutterSoundEnabled;
            this.orientationDegrees =
                    CameraController.normalizeOrientationDegrees(orientationDegrees);
        }
    }

    /** Donanım olaylarının UI'a iletildiği tek geri dönüş yolu. */
    interface Listener {

        /**
         * NV21 önizleme karesi. Tampon denetleyicide yönetilir; alan taraf
         * tamponu geri vermez. Çağrı kamera geri çağrı iş parçacığında
         * yapılır, UI'a yalnızca gerekli iş devredilmelidir.
         */
        void onPreviewFrame(byte[] data, int width, int height);

        /**
         * Çekilen JPEG (null değil). Oturum belirteci çekim anında alınandır;
         * oturum değişmişse bile çağrı yapılır, UI koruması çağırandedır.
         */
        void onJpegCaptured(byte[] jpeg, int sessionToken);

        /** JPEG baytı gelmeden çekim bitti (kamera "kare yok" bildirdi). */
        void onCaptureFailed(int sessionToken);

        /**
         * Açılış başarısız oldu. {@code detail} null ise kamera bulunamadı;
         * değilse ayrıntı metnidir. Açılış iş parçacığında senkron çağrılır.
         */
        void onCameraError(String detail);

        /**
         * Oran değişimi için vizör durdurulmadan hemen önce çağrılır.
         * Çekim ve bırakma bu çağrıyı yapmaz; varsayılanı boştur.
         */
        default void onPreviewWillStop() {
        }
    }

    /**
     * Kamerayı açar, yapılandırır ve vizörü başlatır.
     *
     * <p>Zaten açıksa dokunmadan {@code true} döner. Kamera bulunamazsa
     * {@link Listener#onCameraError(String)} null ayrıntıyla çağrılır ve
     * {@code false} döner; donanım istisnasında kırık kamera bırakılır,
     * ayrıntıyla {@code onCameraError} çağrılır ve {@code false} döner.
     * Vizör başlatılamasa bile kamera açılmışsa {@code true} döner.</p>
     *
     * @return kamera açıldıysa true
     */
    boolean open(Config config, SurfaceHolder holder, Listener listener);

    /** Kamerayı tamamen bırakır; {@link #release()} ile aynı, güvenlidir. */
    void close();

    /** Kamerayı tamamen bırakır (oturum belirteci artar); güvenlidir. */
    void release();

    /**
     * Açık kameraya yapılandırmayı yeniden uygular. Lens değişimi burada
     * uygulanmaz; bunun için {@link #selectLens(int)} kullanılır.
     *
     * @return yapılandırma saklandıysa ve (varsa) uygulandıysa true
     */
    boolean configure(Config config);

    /**
     * Vizörü (varsa) saklanan yüzeyle başlatır.
     *
     * @return vizör çalışıyorsa true
     */
    boolean startPreview();

    /** Vizörü durdurur ve kare geri çağrısını söker; kamerayı bırakmaz. */
    void stopPreview();

    /**
     * Tek kare çeker. Flaş modu çekim anında tazelenir; el feneri JPEG
     * geri çağrısının sonunda söndürülür. Başarısız ilk denemede vizör
     * yeniden kurulup bir kez daha denenir.
     *
     * @return çekim başlatıldıysa true
     */
    boolean capture();

    /**
     * Flaş modunu saklar ve açık kameraya uygular.
     *
     * @return açık kameraya uygulandıysa true; kamera kapalıysa false
     */
    boolean setFlash(FlashMode mode);

    /**
     * Dijital zoomu uygular (1..azami aralığına kenetlenir).
     *
     * @return uygulanan oran; desteklenmiyorsa veya kamera kapalıysa -1
     */
    float setZoom(float ratio);

    /** Son uygulanan zoom oranı; açılışta 1. */
    float getZoom();

    /** Desteklenen en yüksek zoom oranı; yoksa 1. */
    float getMaxZoom();

    /** Dijital zoom destekleniyor mu? */
    boolean isZoomSupported();

    /**
     * Lens değiştirir: açık kamerayı bırakıp istenen lensi açar.
     * Aynı lens zaten açıksa dokunmadan true döner.
     *
     * @return lens açıldıysa true
     */
    boolean selectLens(int lensId);

    /** Açılan (çözümlenmiş) lens kimliği; açılmadıysa son istenen değer. */
    int getCurrentLensId();

    /**
     * Fotoğraf oranını uygular; gerekirken vizör durdurulup yeniden kurulur.
     * Kamera kapalıyken yalnızca tercih saklanır.
     *
     * @return oran uygulandıysa (veya saklandıysa) true
     */
    boolean setAspectRatio(SizeWH ratio);

    /** Geçerli fotoğraf oranı (pay/payda); her zaman doludur. */
    SizeWH getAspectRatio();

    /**
     * JPEG kalitesini saklar ve açık kameraya uygular.
     *
     * @return kalite saklandı ve (varsa) uygulandıysa true
     */
    boolean setJpegQuality(int quality);

    /**
     * Deklanşör sesini saklar ve açık kameraya uygular.
     *
     * @return ayar saklandı ve (varsa) uygulandıysa true
     */
    boolean setShutterSoundEnabled(boolean enabled);

    /** Kullanılabilir lensler; kamera kapalıyken de listelenir. */
    List<LensInfo> getLenses();

    /**
     * Desteklenen flaş modları. Kamera kapalıyken veya okunamazken
     * {@code null} (bilinmiyor) döner; flaş donanımı yoksa boş liste.
     */
    List<FlashMode> getSupportedFlashModes();

    /**
     * Fotoğraf boyutlarına göre kullanılabilen oranlar.
     * Kamera kapalıyken veya okunamazken boş liste döner.
     */
    List<SizeWH> getSupportedAspectRatios();

    /** Geçerli fotoğraf boyutu; bilinmiyorsa null. */
    SizeWH getPictureSize();

    /** Geçerli önizleme boyutu; bilinmiyorsa null. */
    SizeWH getPreviewSize();

    /** Her açılışta ve bırakmada artan oturum belirteci. */
    int getSessionToken();

    /** Kamera donanımı açık mı? */
    boolean isOpen();

    /** Vizör çalışıyor mu? */
    boolean isPreviewRunning();

    /** Manuel görüntü yönü (derece: 0/90/180/270); açılış öncesi varsayılan döner. */
    int getOrientationDegrees();

    /**
     * Manuel görüntü yönünü uygular.
     *
     * <p>Geçerli değerler yalnızca 0/90/180/270'dir; başkası {@code false}
     * döner ve hiçbir şey değişmez. Kamera kapalıyken değer saklanır ve
     * açılışta uygulanır. Kamera açıkken vizör güvenle durdurulur, yön ve
     * boyutlar yeniden kurulur, vizör çalışıyorsa yeniden başlatılır;
     * oturum belirteci değişmez. Aktif çekim varken vizör durdurulmaz:
     * değer saklanır ve bir sonraki vizör başlangıcında/çekimde uygulanır.</p>
     *
     * @return değer geçerliyse (ve saklandı/uygulandıysa) true
     */
    boolean setOrientationDegrees(int degrees);

    /**
     * Vizöre uygulanan görüntü yönü (derece: 0/90/180/270).
     * Otomatik hesap kaldırıldığı için {@link #getOrientationDegrees()}
     * ile aynı manuel değeri döner; uyumluluk için korunur.
     */
    int getDisplayOrientation();
}
