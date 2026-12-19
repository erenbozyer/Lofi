package com.example.lofi;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link CameraController} sözleşmesinin Camera2 uygulaması (Aşama 1).
 *
 * <p>Camera2 denetleyicisi CameraController sözleşmesinin tek uygulamasıdır
 * (varsayılan ve tek desteklenen API Camera2'dir). Bu sınıf hiçbir UI/bağımlılık eklemez:
 * {@link CameraManager} ile açılır, önizleme doğrudan tek SurfaceView yüzeyine
 * verilir (ara YUV ImageReader/kare dönüşümü yoktur), JPEG ImageReader çıktısı
 * {@link Listener#onJpegCaptured} ile {@code ShotProcessor}'a aynen gider.</p>
 *
 * <p>Önemli uyum noktaları:</p>
 * <ul>
 *   <li>{@code openCamera} asenkrondur; açılış ve oturum kurulumu latch ile
 *       beklenir, böylece {@code open()} ve boyut okumaları legacy gibi senkron
 *       davranır.</li>
 *   <li>{@code lens_id} int kalır; Camera2 String kimlikleri sınıf içinde
 *       endeks eşlemesiyle tutulur, {@link LensInfo#id} endeks döner.</li>
 *   <li>Manuel yön legacy anlamıyla (sensör tamponuna saat yönü dönüş)
 *       {@code JPEG_ORIENTATION}'a yazılır; vizör yüzeyi 90/270'de takaslı
 *       sabit boyuta alınır (SurfaceView dönüşümünün Camera2 karşılığı).
 *       Bu, vizörün tek dönüş noktasıdır; UI yüzeyi ayrıca döndürmez.
 *       Sabit yüzey boyutu oturum kurulmadan önce bildirilir; SurfaceView
 *       yeni geometriyi uygulayıp {@code surfaceChanged} verene kadar oturum
 *       kurulmaz (eski/yeni tampon adımı uyuşmazlığından doğan çizik görüntü
 *       oluşmaz).</li>
 *   <li>HAL pikseli döndürürken EXIF orientation etiketi de yazabildiği için
 *       teslim edilen JPEG'de etiket 1'e (NORMAL) çekilir; çift dönüş ve
 *       {@code ExifWriter} kopyasıyla ikinci dönüş engellenir.</li>
 *   <li>Oturum, yüzey + JPEG (+ isteğe bağlı RAW) birleşimi cihazda
 *       reddedilirse giderek basitleşen basamaklarla yeniden denenir; önizleme
 *       isteği yalnızca tek SurfaceView yüzeyini hedefler.</li>
 *   <li>TORCH (Aşama 2): {@code FLASH_INFO_AVAILABLE} true ve desteklenen
 *       AE modlarında {@code CONTROL_AE_MODE_ON} varsa destek listesine girer;
 *       vizörde sürekli yanar, still capture boyunca tekrarlı önizleme
 *       durdurulmadan {@code FLASH_MODE_TORCH} ile devam eder (LED preview'den
 *       JPEG teslimine kadar sönmez), JPEG/başarısızlık bitişinde söner ve
 *       vizör yeniden başlayınca seçili ise geri açılır (Legacy ile aynı sıra).
 *       TORCH durumunda AE precapture tetiklemesi yapılmaz. Deklanşör sesi
 *       Camera2'de genel API ile ayarlanamadığı için yalnızca saklanır.</li>
 *   <li>Burst (Aşama 3a): {@code burst_frames} 1 ise tek kare yolu aynen
 *       korunur; 1'den büyükse aynı ayarlarla ardışık kareler JPEG baytı
 *       olarak biriktirilir, 64 satırlık bantlarda {@link BurstMerger} ile
 *       medyan birleştirilip tek JPEG teslim edilir. Varsayılan 1'dir.</li>
 *   <li>RAW (Aşama 4, deneysel): yalnızca API 24+, RAW yeteneği olan cihazda ve
 *       {@code raw_capture=true} iken still oturumuna ek {@code RAW_SENSOR}
 *       okuyucu eklenir; JPEG hattı aynen gider, DNG ayrı iş parçacığında
 *       yazılır. Herhangi bir RAW hatası sessizce atlanır.</li>
 *   <li>{@code lofi-camera2} HandlerThread tembel açılır. Lens değişimi gibi
 *       geçici yeniden açılışlar thread'i yeniden kullanır; nihai
 *       {@code release()}/{@code close()} oturum ve cihaz kapatıldıktan sonra
 *       thread'i {@code quitSafely()} ile kapatır (bkz.
 *       {@code releaseInternal(boolean)}).</li>
 * </ul>
 *
 * <p>Cihaz testi olmadan özellikle vizör dönüşü, takaslı yüzey boyutu ve
 * oturum basamakları doğrulanmış sayılmaz.</p>
 */
final class Camera2Controller implements CameraController {

    private static final String TAG = "LofiCam2";
    private static final long OPEN_TIMEOUT_MS = 3000L;
    private static final long SESSION_TIMEOUT_MS = 2000L;
    /**
     * Çekim watchdog'u: precapture beklemesi + still capture + JPEG teslimi
     * için üst sınır. HAL yanıt vermezse UI kilitli kalmasın diye kısaltıldı.
     */
    private static final long CAPTURE_WATCHDOG_MS = 4000L;
    /**
     * Flaş (AUTO/ON) precapture dizisi için üst sınır. AE_STATE_CONVERGED /
     * FLASH_REQUIRED beklenirken HAL takılırsa still capture yine gönderilir.
     */
    private static final long PRECAPTURE_TIMEOUT_MS = 700L;
    /** Burst hedefi: bu süre aşılırsa gelen karelerle (veya tek kareyle) bitirilir. */
    private static final long BURST_TARGET_MS = 2000L;
    /** Burst birleştirmede bant yüksekliği. */
    private static final int BURST_BAND_ROWS = 64;
    /** Oturum kurulum sonucu: hiçbir basamak kurulamadı. */
    private static final int SESSION_RESULT_FAILED = -1;
    /** Oturum kurulum sonucu: oturum hazır. */
    private static final int SESSION_RESULT_CONFIGURED = 0;
    /**
     * Oturum kurulum sonucu: sabit yüzey boyutu SurfaceView'a bildirildi ancak
     * yeni geometri henüz uygulanmadı; kurulum {@code surfaceChanged} sonrası
     * aynı basamaktan sürdürülür.
     */
    private static final int SESSION_RESULT_PENDING_SURFACE = 1;

    private final Context context;
    private final Object sessionLock = new Object();
    /** Oturum yeniden kurulumlarını serileştirir; UI/kamera iş parçacığı yarışını önler. */
    private final Object sessionSetupLock = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private volatile HandlerThread bgThread;
    private volatile Handler bgHandler;

    private volatile CameraDevice device;
    private volatile CameraCaptureSession session;
    /** Geçerli oturumun çıktılarına eklenen vizör yüzeyi; yoksa null. */
    private Surface sessionPreviewSurface;
    /** Oturumun kurulduğu andaki uygulanmış yüzey çerçevesi (0 = bilinmiyor). */
    private int sessionSurfaceWidth;
    private int sessionSurfaceHeight;
    /** Yüzeye bildirilen son sabit boyut; yinelenen setFixedSize çağrılarını keser. */
    private int fixedSurfaceWidth;
    private int fixedSurfaceHeight;
    /** Yüzey yerleşimi beklenirken kalınan basamak ve plan imzası; -1 = yok. */
    private int pendingLevelIndex = -1;
    private String pendingPlanKey;
    private volatile ImageReader jpegReader;
    /** Deneysel RAW okuyucu; yalnızca RAW'lı oturum basamağında kurulur. */
    private volatile ImageReader rawReader;
    /** Bekleyen RAW çekimi (sonuç + görüntü korelasyonu); bkz. RawPending. */
    private volatile RawPending rawPending;
    private volatile CameraCharacteristics currentCharacteristics;
    private volatile String currentCameraIdString;
    private volatile List<String> lensIdsCache = new ArrayList<>();

    private volatile SurfaceHolder holder;
    private volatile Listener listener;

    /** İstenen lens endeksi; -1 açılışta arka kameraya çözülür. */
    private int selectedLensId = -1;
    /** Açılan (çözümlenmiş) lens endeksi; bırakmada son değer korunur. */
    private int currentLensId = -1;

    private volatile boolean previewRunning;
    private volatile boolean repeatingActive;
    private volatile boolean captureInFlight;
    /** Her başarılı açılışta ve her bırakmada artar. */
    private volatile int cameraSession;

    private volatile int orientationDegrees = CameraController.DEFAULT_ORIENTATION_DEGREES;
    private int sensorOrientation = 90;
    private Rect activeArray;
    private float maxZoomRatioValue = 1f;
    /** Kullanılacak AF modu; hiçbiri yoksa -1. */
    private int afModeToUse = -1;

    private volatile SizeWH currentPictureSize;
    private volatile SizeWH currentPreviewSize;
    private volatile List<SizeWH> jpegSizesCache = new ArrayList<>();

    /** 1.0 = dijital zoom yok. */
    private volatile float zoomRatio = 1f;
    private int ratioWidth = CameraControls.RATIO_4_3.width;
    private int ratioHeight = CameraControls.RATIO_4_3.height;
    private int jpegQuality = SettingsStore.DEFAULT_JPEG_QUALITY;
    private boolean shutterSoundEnabled = SettingsStore.DEFAULT_SHUTTER_SOUND_ENABLED;
    private volatile FlashMode flashMode = FlashMode.AUTO;
    /**
     * O anki tekrarlı/still isteğinde TORCH'un fiziksel durumu. Seçili mod
     * {@link #flashMode}'da ayrıca korunur; vizör durunca/oturum kapanınca
     * söner, vizör yeniden başlayınca seçili mod TORCH ise geri açılır.
     */
    private volatile boolean torchOn;

    private volatile int pendingCaptureToken;
    private volatile Listener pendingListener;
    /**
     * RAW sağlamlaştırması: bekleyen çekimin uçuşan isteği RAW hedefi içeriyor
     * mu ve aynı çekim için JPEG-only retry tüketildi mi? (toplam deneme ≤ 2)
     */
    private volatile boolean rawAttemptForPendingShot;
    private volatile boolean rawJpegOnlyRetryDone;
    private volatile Runnable captureWatchdog;
    private volatile Runnable burstDeadline;

    /**
     * Flaş (AUTO/ON) ön çekim (precapture) durumu. Yalnızca tek bir çekim
     * için etkindir; görev/oturum değişince veya hata/iptal yolunda iptal edilir.
     */
    private final Object precaptureLock = new Object();
    private boolean precaptureActive;
    /** Her precapture denemesine özgü sıra; bayat callback/timeout'u ayırt eder. */
    private int precaptureSequence;
    private int precaptureToken = -1;
    private int precaptureResultCount;
    private boolean precaptureSawPrecapture;
    private volatile Runnable precaptureTimeoutRunnable;

    // Burst durumu (Aşama 3a). Kareler sıkıştırılmış JPEG baytı olarak
    // tutulur; tam Bitmap yalnızca birleştirme sırasında bant bant açılır.
    private final Object burstLock = new Object();
    private final List<byte[]> burstJpegs = new ArrayList<>();
    private int burstWantedFrames = 1;
    private boolean burstActive;
    private boolean burstFinishing;
    private boolean burstTorchShot;
    private FlashMode burstFlashMode = FlashMode.AUTO;
    private long burstStartUptimeMs;

    /**
     * Bir RAW çekiminin iki parçası: {@link CaptureResult} (çekim geri
     * çağrısından) ve RAW {@link Image} (okuyucu dinleyicisinden). Hangisi
     * önce gelirse gelsin öbürü saklanır; ikisi tamam olunca yazma ayrı
     * iş parçacığına devredilir ve görüntü sahipliği yazıcıya geçer.
     * Alanlar yalnızca bu nesne üzerinden senkronize edilir.
     */
    private static final class RawPending {
        final int token;
        final CameraCharacteristics characteristics;
        final long shotTimeMs;
        CaptureResult result;
        Image image;
        boolean writerStarted;
        boolean abandoned;

        RawPending(int token, CameraCharacteristics characteristics, long shotTimeMs) {
            this.token = token;
            this.characteristics = characteristics;
            this.shotTimeMs = shotTimeMs;
        }
    }

    Camera2Controller(Context context) {
        this.context = context.getApplicationContext();
    }

    // ------------------------------------------------------------------
    // Açma / bırakma
    // ------------------------------------------------------------------

    @Override
    public boolean open(Config config, SurfaceHolder surfaceHolder, Listener listener) {
        if (device != null) return true;
        if (config == null) return false;
        storeConfig(config);
        holder = surfaceHolder;
        this.listener = listener;
        return openInternal();
    }

    @Override
    public void close() {
        release();
    }

    @Override
    public void release() {
        // Nihai kapanış: MainActivity onPause/onDestroy'da çağırır.
        // Oturum/cihaz kapatıldıktan sonra arka plan thread'i de kapatılır;
        // aynı örnek open() ile yeniden açılırsa ensureBgHandler() tembel
        // olarak yeni thread kurar (biriken idle thread kalmaz).
        releaseInternal(true);
    }

    /**
     * Oturum/cihaz teardown'ı; nihai ve geçici kapanışı ayırır.
     *
     * @param shutdownThread true ise teardown sonunda HandlerThread
     *                       {@code quitSafely()} edilir. Yalnızca nihai
     *                       {@link #release()} çağrısı true verir; lens
     *                       değişimi ve kırık açılış temizliği (yeniden
     *                       deneme / terk edilmiş açılış geri çağrısının
     *                       drenajı için) thread'i canlı bırakıp yeniden
     *                       kullanır, her geçişte yeni thread açmaz.
     */
    private void releaseInternal(boolean shutdownThread) {
        // Oturum numarasını önce artır; eski geri çağrılar yeni oturuma
        // ait görünmesin (legacy ile aynı sıra).
        cameraSession++;
        previewRunning = false;
        repeatingActive = false;
        captureInFlight = false;
        torchOn = false;
        pendingListener = null;
        cancelFlashPrecapture();
        removeWatchdog();
        clearBurstState();
        closeSessionAndReaders();
        CameraDevice dev;
        synchronized (sessionLock) {
            dev = device;
            device = null;
        }
        if (dev != null) {
            try { dev.close(); } catch (Exception ignored) { }
        }
        currentCharacteristics = null;
        currentCameraIdString = null;
        currentPictureSize = null;
        currentPreviewSize = null;
        fixedSurfaceWidth = 0;
        fixedSurfaceHeight = 0;
        pendingLevelIndex = -1;
        pendingPlanKey = null;
        maxZoomRatioValue = 1f;
        afModeToUse = -1;
        // holder/listener bilinçli olarak korunur: selectLens() legacy gibi
        // teardown sonrası aynı değerlerle yeniden açar; onPause sonrası
        // aynı örnek open() ile yeniden açılınca da geçerlidir.
        // Thread kapatma en sonda: watchdog/burst geri çağrıları yukarıda
        // söküldü, oturum/cihaz kapatıldı; quitSafely() kuyruktaki mevcut
        // geri çağrıları drenaj edip thread'i bitirir.
        if (shutdownThread) shutdownBgThread();
    }

    @Override
    public boolean configure(Config config) {
        if (config == null) return false;
        storeConfig(config);
        if (device == null) return true;
        boolean wasRunning = previewRunning;
        int result = createSessionWithFallback();
        if (result == SESSION_RESULT_FAILED) return false;
        if (result == SESSION_RESULT_CONFIGURED && wasRunning) startPreviewInternal();
        return true;
    }

    private void storeConfig(Config config) {
        selectedLensId = config.lensId;
        ratioWidth = config.ratioWidth;
        ratioHeight = config.ratioHeight;
        jpegQuality = config.jpegQuality;
        flashMode = config.flashMode;
        shutterSoundEnabled = config.shutterSoundEnabled;
        orientationDegrees =
                CameraController.normalizeOrientationDegrees(config.orientationDegrees);
        pendingLevelIndex = -1;
        pendingPlanKey = null;
    }

    private boolean openInternal() {
        try {
            Handler handler = ensureBgHandler();
            CameraManager manager = cameraManager();
            if (manager == null) {
                if (listener != null) listener.onCameraError("CameraManager yok");
                return false;
            }
            List<String> ids = refreshLensIds(manager);
            if (ids.isEmpty()) {
                if (listener != null) listener.onCameraError(null);
                return false;
            }
            String targetId = resolveLensId(manager, selectedLensId, ids);
            if (targetId == null) {
                if (listener != null) listener.onCameraError(null);
                return false;
            }
            CameraCharacteristics chars = manager.getCameraCharacteristics(targetId);
            cacheCharacteristics(chars);

            final CountDownLatch latch = new CountDownLatch(1);
            final AtomicBoolean abandoned = new AtomicBoolean(false);
            final AtomicReference<CameraDevice> opened = new AtomicReference<>();
            final AtomicReference<String> errorDetail = new AtomicReference<>();
            CameraDevice.StateCallback callback = new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice cameraDevice) {
                    if (abandoned.get()) {
                        try { cameraDevice.close(); } catch (Exception ignored) { }
                        latch.countDown();
                        return;
                    }
                    opened.set(cameraDevice);
                    latch.countDown();
                }

                @Override
                public void onDisconnected(CameraDevice cameraDevice) {
                    if (!handleRuntimeDeviceFailure(cameraDevice, "Kamera bağlantısı koptu")) {
                        try { cameraDevice.close(); } catch (Exception ignored) { }
                        errorDetail.compareAndSet(null, "Kamera bağlantısı koptu");
                    }
                    latch.countDown();
                }

                @Override
                public void onError(CameraDevice cameraDevice, int error) {
                    String openDetail = "Kamera açılış hatası: " + error;
                    if (!handleRuntimeDeviceFailure(cameraDevice, "Kamera hatası: " + error)) {
                        try { cameraDevice.close(); } catch (Exception ignored) { }
                        errorDetail.compareAndSet(null, openDetail);
                    }
                    latch.countDown();
                }
            };
            manager.openCamera(targetId, callback, handler);

            boolean completed = awaitLatch(latch, OPEN_TIMEOUT_MS);
            if (!completed) {
                abandoned.set(true);
                Log.w(TAG, "Kamera açılış zaman aşımı");
                releaseBrokenCamera();
                if (listener != null) listener.onCameraError("Kamera açılış zaman aşımı");
                return false;
            }
            CameraDevice dev = opened.get();
            if (dev == null) {
                String detail = errorDetail.get();
                releaseBrokenCamera();
                if (listener != null) listener.onCameraError(detail);
                return false;
            }

            device = dev;
            currentCameraIdString = targetId;
            currentCharacteristics = chars;
            currentLensId = LensMapping.indexOfId(ids, targetId);
            cameraSession++;
            zoomRatio = 1f;

            int setupResult = createSessionWithFallback();
            if (setupResult == SESSION_RESULT_FAILED) {
                // Vizörsüz/oturumsuz açık kamera bırakılmaz: cihazı kapatıp
                // hatayı bildir; MainActivity Legacy'ye düşmeden kapalı kalır.
                Log.w(TAG, "Kamera oturumu kurulamadı");
                releaseBrokenCamera();
                if (listener != null) listener.onCameraError("Kamera oturumu kurulamadı");
                return false;
            }
            if (setupResult == SESSION_RESULT_PENDING_SURFACE) {
                // SurfaceView sabit boyutu henüz uygulamadı; oturum ve vizör
                // surfaceChanged geldiğinde startPreviewInternal() ile kurulur.
                return true;
            }
            if (!startPreviewInternal()) {
                Log.w(TAG, "Vizör başlatılamadı");
                releaseBrokenCamera();
                if (listener != null) listener.onCameraError("Vizör başlatılamadı");
                return false;
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Kamera açılamadı", e);
            releaseBrokenCamera();
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            if (listener != null) listener.onCameraError(detail);
            return false;
        }
    }

    /**
     * Açıldıktan sonra cihaz bağlantısı kopar veya hata verirse durumu
     * temizler ve dinleyiciye ana iş parçacığında bildirir. İlk açılış
     * sırasındaki hatalarda {@code false} döner (çağıran latch/errorDetail
     * yolunu işletir).
     */
    private boolean handleRuntimeDeviceFailure(CameraDevice cameraDevice, String detail) {
        boolean current;
        synchronized (sessionLock) {
            current = device == cameraDevice;
        }
        if (!current) return false;
        Log.w(TAG, detail);
        releaseInternal(false);
        final int failedSession = cameraSession;
        final Listener currentListener = listener;
        if (currentListener != null) {
            mainHandler.post(() -> {
                if (cameraSession == failedSession && device == null) {
                    currentListener.onCameraError(detail);
                }
            });
        }
        return true;
    }

    private void releaseBrokenCamera() {
        // Geçici temizlik: thread kapatılmaz. Açılış zaman aşımında terk
        // edilmiş onOpened geri çağrısı bu thread'de gelip cihazı kapatmalı
        // ve aynı örnek yeniden açılmayı deneyebilir. Nihai atma yolu
        // (fallback/API geçişi/onDestroy) public release() ile kapatır.
        releaseInternal(false);
    }

    private void cacheCharacteristics(CameraCharacteristics chars) {
        currentCharacteristics = chars;
        Integer sensor = null;
        Float maxZoom = null;
        try {
            sensor = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            maxZoom = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM);
            activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
        } catch (Exception e) {
            Log.w(TAG, "Sensör bilgileri okunamadı", e);
        }
        sensorOrientation = sensor != null ? sensor : 90;
        maxZoomRatioValue = maxZoom != null && maxZoom > 0f ? maxZoom : 1f;

        afModeToUse = -1;
        try {
            int[] afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
            if (afModes != null) {
                for (int mode : afModes) {
                    if (mode == CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) {
                        afModeToUse = mode;
                        break;
                    }
                    if (mode == CaptureRequest.CONTROL_AF_MODE_AUTO) {
                        afModeToUse = mode;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "AF modları okunamadı", e);
        }
    }

    // ------------------------------------------------------------------
    // Lens eşlemesi (int endeks <-> Camera2 String kimliği)
    // ------------------------------------------------------------------

    private CameraManager cameraManager() {
        try {
            return (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        } catch (Exception e) {
            Log.w(TAG, "CameraManager alınamadı", e);
            return null;
        }
    }

    private List<String> refreshLensIds(CameraManager manager) {
        List<String> ids = new ArrayList<>();
        try {
            String[] list = manager.getCameraIdList();
            if (list != null) ids.addAll(Arrays.asList(list));
        } catch (Exception e) {
            Log.w(TAG, "Kamera listesi okunamadı", e);
        }
        lensIdsCache = ids;
        return ids;
    }

    private List<String> lensIds() {
        List<String> cached = lensIdsCache;
        if (cached != null && !cached.isEmpty()) return cached;
        CameraManager manager = cameraManager();
        return manager == null ? new ArrayList<>() : refreshLensIds(manager);
    }

    private int facingOf(CameraManager manager, String cameraId) {
        try {
            if (manager == null || cameraId == null) return LensInfo.FACING_BACK;
            Integer facing = manager.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.LENS_FACING);
            if (LensMapping.isFrontFacing(facing)) {
                return LensInfo.FACING_FRONT;
            }
        } catch (Exception e) {
            Log.w(TAG, "Lens yönü okunamadı: " + cameraId, e);
        }
        // BACK ve EXTERNAL arka sayılır (legacy dürüst etiketleri için yeterli).
        return LensInfo.FACING_BACK;
    }

    private String resolveLensId(CameraManager manager, int requestedIndex,
                                 List<String> ids) {
        if (ids == null || ids.isEmpty()) return null;
        boolean[] frontFlags = new boolean[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            frontFlags[i] = facingOf(manager, ids.get(i)) == LensInfo.FACING_FRONT;
        }
        // Geçerli istek doğrudan; -1 (veya aralık dışı) ilk arka kamera,
        // o da yoksa ilk kamera. Saf kural LensMapping'de doğrulanabilir.
        int resolvedIndex = LensMapping.resolveIndex(requestedIndex, frontFlags);
        if (resolvedIndex < 0 || resolvedIndex >= ids.size()) return null;
        return ids.get(resolvedIndex);
    }

    @Override
    public List<LensInfo> getLenses() {
        List<String> ids = lensIds();
        CameraManager manager = cameraManager();
        List<LensInfo> out = new ArrayList<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            int facing = manager != null
                    ? facingOf(manager, ids.get(i)) : LensInfo.FACING_BACK;
            out.add(new LensInfo(i, facing));
        }
        return out;
    }

    @Override
    public boolean selectLens(int lensId) {
        if (lensId == currentLensId && device != null) return true;
        selectedLensId = lensId;
        // Geçici yeniden açılış: nihai release() değil; thread yeniden
        // kullanılır, her lens geçişinde yeni thread açılıp eskisi
        // quitSafely yarışına girmez.
        releaseInternal(false);
        zoomRatio = 1f;
        return openInternal();
    }

    @Override
    public int getCurrentLensId() {
        return currentLensId;
    }

    // ------------------------------------------------------------------
    // Oturum kurulumu (basamaklı fallback merdiveni)
    // ------------------------------------------------------------------

    private static List<SizeWH> toSizeWHList(Size[] sizes) {
        List<SizeWH> out = new ArrayList<>();
        if (sizes == null) return out;
        for (Size size : sizes) {
            if (size != null) out.add(new SizeWH(size.getWidth(), size.getHeight()));
        }
        return out;
    }

    private List<SizeWH> jpegSizesList() {
        List<SizeWH> cached = jpegSizesCache;
        if (cached != null && !cached.isEmpty()) return cached;
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return new ArrayList<>();
        try {
            StreamConfigurationMap map = chars.get(
                    CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                return toSizeWHList(map.getOutputSizes(ImageFormat.JPEG));
            }
        } catch (Exception e) {
            Log.w(TAG, "JPEG boyutları okunamadı", e);
        }
        return new ArrayList<>();
    }

    private static void addLevel(List<int[]> levels, int useJpeg, int swap,
                                 int useRaw) {
        for (int[] level : levels) {
            if (level[0] == useJpeg && level[1] == swap
                    && level[2] == useRaw) return;
        }
        levels.add(new int[]{useJpeg, swap, useRaw});
    }

    private int createSessionWithFallback() {
        synchronized (sessionSetupLock) {
            return createSessionWithFallbackInternal();
        }
    }

    /**
     * Boyutları seçer ve ilk kurulan basamakta durarak oturum kurar.
     * Basamaklar: yüzey+JPEG(+RAW, takaslı/takassız yüzey), yüzey+JPEG
     * (takaslı/takassız), yalnızca yüzey. Önizleme çıktısı her basamakta tek
     * SurfaceView yüzeyidir; YUV_420_888 okuyucu/akışı yoktur.
     *
     * <p>Sabit yüzey boyutu oturumdan önce bildirilir. SurfaceView yeni
     * geometriyi henüz uygulamadıysa oturum eski tampon boyutuyla kurulmaz;
     * sonuç {@link #SESSION_RESULT_PENDING_SURFACE} döner ve aynı basamak
     * {@code surfaceChanged} sonrasındaki çağrıda sürdürülür.</p>
     *
     * @return {@link #SESSION_RESULT_CONFIGURED},
     *         {@link #SESSION_RESULT_PENDING_SURFACE} veya
     *         {@link #SESSION_RESULT_FAILED}
     */
    private int createSessionWithFallbackInternal() {
        List<SizeWH> jpegSizes = new ArrayList<>();
        List<SizeWH> surfaceSizes = new ArrayList<>();
        List<SizeWH> rawSizes = new ArrayList<>();
        CameraCharacteristics chars = currentCharacteristics;
        try {
            if (chars != null) {
                StreamConfigurationMap map = chars.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    jpegSizes = toSizeWHList(map.getOutputSizes(ImageFormat.JPEG));
                    surfaceSizes = toSizeWHList(map.getOutputSizes(Surface.class));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Çıkış boyutları okunamadı", e);
        }
        // RAW boyutları ayrı dene: desteklenmeyen format JPEG/Surface
        // listelerini düşürmesin; RAW yalnızca API 24+ ve yetenek + ayar
        // açıkken etkinleşir.
        if (Build.VERSION.SDK_INT >= 24 && chars != null) {
            try {
                StreamConfigurationMap map = chars.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    rawSizes = toSizeWHList(map.getOutputSizes(ImageFormat.RAW_SENSOR));
                }
            } catch (Exception e) {
                Log.w(TAG, "RAW boyutları okunamadı, RAW kapatılıyor", e);
            }
        }
        jpegSizesCache = jpegSizes;

        double ratioValue = SizeWH.aspectOf(ratioWidth, ratioHeight);
        if (ratioValue <= 0) ratioValue = 4.0 / 3.0;

        SizeWH picture = SizeChooser.pictureSizeFor(
                jpegSizes, ratioValue, orientationDegrees);
        if (picture == null) picture = SizeChooser.choosePictureSize(jpegSizes);

        SizeWH preview = SizeChooser.previewSizeFor(
                surfaceSizes, ratioValue, orientationDegrees);
        if (preview == null) {
            preview = SizeChooser.choosePreviewSize(
                    surfaceSizes, ratioValue, orientationDegrees);
        }
        if (preview == null) preview = SizeChooser.choosePreviewSize(
                surfaceSizes, ratioValue);

        // Boyutlar basamak sonucundan bağımsız seçilmiştir; legacy de
        // vizör başlayamasa bile parametre boyutlarını bildirir.
        currentPictureSize = picture;
        currentPreviewSize = preview;

        // RAW basamakları en önce denenir; kurulamazsa aynı merdiven RAW'sız
        // yinelenir, böylece RAW reddi JPEG hattını hiç etkilemez.
        boolean rawEnabled = picture != null && !rawSizes.isEmpty()
                && isRawCaptureSettingEnabled() && isRawCapabilitySupported(chars);
        SizeWH rawSize = rawEnabled ? chooseRawSize(rawSizes, picture) : null;
        if (rawSize == null) rawEnabled = false;

        boolean rotated = SizeChooser.isRotatedOrientation(orientationDegrees);
        int useJpeg = picture != null ? 1 : 0;
        List<int[]> levels = new ArrayList<>();
        // Boyutlar: [0] JPEG, [1] yüzey takaslı mı, [2] RAW.
        if (rawEnabled) {
            addLevel(levels, useJpeg, rotated ? 1 : 0, 1);
            addLevel(levels, useJpeg, 0, 1);
        }
        addLevel(levels, useJpeg, rotated ? 1 : 0, 0);
        addLevel(levels, useJpeg, 0, 0);
        addLevel(levels, 0, 0, 0);

        // Bekleyen basamak yalnızca aynı plan (lens/oran/yön/boyut/RAW)
        // için sürdürülür; ayar değiştiyse merdiven baştan denenir.
        String planKey = (currentCameraIdString == null ? "?" : currentCameraIdString)
                + "|" + ratioWidth + "x" + ratioHeight
                + "|" + orientationDegrees
                + "|" + (rawEnabled ? 1 : 0)
                + "|" + picture + "|" + preview + "|" + rawSize;
        int startIndex = 0;
        if (pendingLevelIndex >= 0 && pendingLevelIndex < levels.size()
                && planKey.equals(pendingPlanKey)) {
            startIndex = pendingLevelIndex;
        }
        pendingLevelIndex = -1;
        pendingPlanKey = null;

        // Eski oturum yeni geometri/oturum öncesi kapatılır; yüzey beklenirken
        // eski oturumun yanlış geometriyle tekrarlı istek göndermesini engeller.
        closeSessionAndReaders();

        for (int i = startIndex; i < levels.size(); i++) {
            int[] level = levels.get(i);
            boolean useJpegLevel = level[0] == 1;
            boolean swapSurface = level[1] == 1;
            boolean useRawLevel = level[2] == 1;
            Surface previewTarget = preparePreviewSurface(preview, swapSurface);
            if (previewTarget == null) {
                pendingLevelIndex = i;
                pendingPlanKey = planKey;
                return SESSION_RESULT_PENDING_SURFACE;
            }
            if (tryCreateSession(previewTarget, useJpegLevel, picture,
                    useRawLevel, rawSize)) {
                return SESSION_RESULT_CONFIGURED;
            }
        }
        Log.w(TAG, "Hiçbir oturum basamağı kurulamadı");
        return SESSION_RESULT_FAILED;
    }

    /**
     * Sabit yüzey boyutunu oturumdan önce uygular ve geçerli vizör yüzeyini
     * döndürür. SurfaceView yeni geometriyi henüz uygulamadıysa null döner.
     */
    private Surface preparePreviewSurface(SizeWH preview, boolean swapSurface) {
        if (preview != null && preview.width > 0 && preview.height > 0) {
            int surfaceW = swapSurface ? preview.height : preview.width;
            int surfaceH = swapSurface ? preview.width : preview.height;
            applyFixedSurfaceSize(surfaceW, surfaceH);
            if (!surfaceFrameMatches(surfaceW, surfaceH)) return null;
        }
        return previewSurface();
    }

    /**
     * Yüzeyin sabit boyutunu bir kez bildirir (takaslı boyutlar hazır gelir).
     * Aynı boyut ikinci kez bildirilmez; gereksiz requestLayout/surfaceChanged
     * döngüsünü keser.
     */
    private void applyFixedSurfaceSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        SurfaceHolder currentHolder = holder;
        if (currentHolder == null) return;
        if (width == fixedSurfaceWidth && height == fixedSurfaceHeight) return;
        fixedSurfaceWidth = width;
        fixedSurfaceHeight = height;
        try {
            currentHolder.setFixedSize(width, height);
        } catch (RuntimeException e) {
            fixedSurfaceWidth = 0;
            fixedSurfaceHeight = 0;
            Log.w(TAG, "Vizör yüzeyi boyutu ayarlanamadı", e);
        }
    }

    /** Uygulanmış SurfaceView çerçevesi istenen sabit boyutla uyumlu mu? */
    private boolean surfaceFrameMatches(int width, int height) {
        int[] frame = currentSurfaceFrameSize();
        if (frame == null) return true; // çerçeve okunamıyorsa kurulumu engelleme
        return frame[0] == width && frame[1] == height;
    }

    /** Uygulanmış yüzey çerçevesi [genişlik, yükseklik]; bilinmiyorsa null. */
    private int[] currentSurfaceFrameSize() {
        SurfaceHolder currentHolder = holder;
        if (currentHolder == null) return null;
        try {
            Rect frame = currentHolder.getSurfaceFrame();
            if (frame != null && frame.width() > 0 && frame.height() > 0) {
                return new int[]{frame.width(), frame.height()};
            }
        } catch (RuntimeException ignored) { }
        return null;
    }

    private boolean tryCreateSession(final Surface previewTarget, boolean useJpeg,
                                     SizeWH picture, boolean useRaw, SizeWH rawSize) {
        closeSessionAndReaders();
        CameraDevice dev = device;
        if (dev == null || previewTarget == null || !previewTarget.isValid()) {
            closeSessionAndReaders();
            return false;
        }
        int[] configuredFrame = currentSurfaceFrameSize();
        final int configuredSurfaceWidth =
                configuredFrame != null ? configuredFrame[0] : 0;
        final int configuredSurfaceHeight =
                configuredFrame != null ? configuredFrame[1] : 0;

        final int creationToken = cameraSession;
        ImageReader newJpegReader = null;
        ImageReader newRawReader = null;
        try {
            if (useJpeg && picture != null) {
                newJpegReader = ImageReader.newInstance(
                        picture.width, picture.height, ImageFormat.JPEG, 1);
                newJpegReader.setOnImageAvailableListener(
                        jpegListenerFor(newJpegReader), bgHandler);
                jpegReader = newJpegReader;
            }
            if (useRaw && rawSize != null) {
                newRawReader = ImageReader.newInstance(
                        rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 1);
                newRawReader.setOnImageAvailableListener(
                        rawListenerFor(newRawReader), bgHandler);
                rawReader = newRawReader;
            }
        } catch (Exception e) {
            Log.w(TAG, "ImageReader kurulamadı", e);
            closeReaderQuietly(newJpegReader);
            if (jpegReader == newJpegReader) jpegReader = null;
            closeReaderQuietly(newRawReader);
            if (rawReader == newRawReader) rawReader = null;
            return false;
        }

        // Tek vizör çıktısı SurfaceView yüzeyidir; JPEG/RAW isteğe bağlı ek
        // still çıktılarıdır (YUV önizleme akışı yoktur).
        List<Surface> outputs = new ArrayList<>();
        outputs.add(previewTarget);
        if (newJpegReader != null) outputs.add(newJpegReader.getSurface());
        if (newRawReader != null) outputs.add(newRawReader.getSurface());

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final AtomicBoolean configured = new AtomicBoolean(false);
        CameraCaptureSession.StateCallback callback =
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession newSession) {
                        if (abandoned.get() || device != dev
                                || cameraSession != creationToken) {
                            try { newSession.close(); } catch (Exception ignored) { }
                            latch.countDown();
                            return;
                        }
                        synchronized (sessionLock) {
                            if (device != dev || cameraSession != creationToken) {
                                try { newSession.close(); } catch (Exception ignored) { }
                                latch.countDown();
                                return;
                            }
                            session = newSession;
                            sessionPreviewSurface = previewTarget.isValid()
                                    ? previewTarget : null;
                            sessionSurfaceWidth = configuredSurfaceWidth;
                            sessionSurfaceHeight = configuredSurfaceHeight;
                        }
                        configured.set(true);
                        latch.countDown();
                    }

                    @Override
                    public void onConfigureFailed(CameraCaptureSession newSession) {
                        if (newSession != null) {
                            try { newSession.close(); } catch (Exception ignored) { }
                        }
                        latch.countDown();
                    }
                };
        try {
            dev.createCaptureSession(outputs, callback, bgHandler);
        } catch (Exception e) {
            Log.w(TAG, "Oturum kurulamadı", e);
            closeSessionAndReaders();
            return false;
        }
        boolean completed = awaitLatch(latch, SESSION_TIMEOUT_MS);
        if (!completed) {
            abandoned.set(true);
            Log.w(TAG, "Oturum zaman aşımı (basamak atlanıyor)");
            closeSessionAndReaders();
            return false;
        }
        if (configured.get() && session != null) return true;
        Log.w(TAG, "Oturum reddedildi (basamak düşülüyor)");
        closeSessionAndReaders();
        return false;
    }

    private void closeSessionAndReaders() {
        CameraCaptureSession oldSession;
        ImageReader oldJpeg;
        ImageReader oldRaw;
        synchronized (sessionLock) {
            oldSession = session;
            session = null;
            sessionPreviewSurface = null;
            sessionSurfaceWidth = 0;
            sessionSurfaceHeight = 0;
            oldJpeg = jpegReader;
            jpegReader = null;
            oldRaw = rawReader;
            rawReader = null;
            repeatingActive = false;
            previewRunning = false;
            // Oturum kapanınca TORCH fiziksel olarak söner; seçim korunur,
            // sonraki startPreviewInternal() yeniden açar.
            torchOn = false;
        }
        // Bekleyen RAW görüntüsü varsa sahipliği burada bırak; yazıcı iş
        // parçacığı başladıysa görüntüyü o kapatır (bkz. abandonRawPending).
        abandonRawPending(rawPending);
        if (oldJpeg != null) {
            try { oldJpeg.setOnImageAvailableListener(null, null); }
            catch (Exception ignored) { }
        }
        if (oldRaw != null) {
            try { oldRaw.setOnImageAvailableListener(null, null); }
            catch (Exception ignored) { }
        }
        if (oldSession != null) {
            try { oldSession.stopRepeating(); } catch (Exception ignored) { }
            try { oldSession.close(); } catch (Exception ignored) { }
        }
        closeReaderQuietly(oldJpeg);
        closeReaderQuietly(oldRaw);
    }

    private static void closeReaderQuietly(ImageReader reader) {
        if (reader != null) {
            try { reader.close(); } catch (Exception ignored) { }
        }
    }

    private static void closeImageQuietly(Image image) {
        if (image != null) {
            try { image.close(); } catch (Exception ignored) { }
        }
    }

    private Surface previewSurface() {
        SurfaceHolder currentHolder = holder;
        if (currentHolder == null) return null;
        try {
            Surface surface = currentHolder.getSurface();
            return surface != null && surface.isValid() ? surface : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Vizör
    // ------------------------------------------------------------------

    @Override
    public boolean startPreview() {
        return startPreviewInternal();
    }

    @Override
    public void stopPreview() {
        // Bekleyen flaş ön çekimi (AUTO/ON) varsa sessizce iptal et; aksi
        // halde timeout/still geçişi durdurulmuş vizörü yeniden başlatmaya
        // çalışır.
        cancelFlashPrecapture();
        synchronized (sessionLock) {
            previewRunning = false;
            torchOn = false;
            CameraCaptureSession currentSession = session;
            if (repeatingActive && currentSession != null) {
                try { currentSession.stopRepeating(); } catch (Exception ignored) { }
            }
            repeatingActive = false;
        }
    }

    private boolean startPreviewInternal() {
        Surface currentSurface = previewSurface();
        boolean needRebuild;
        synchronized (sessionLock) {
            if (device == null) {
                previewRunning = false;
                return false;
            }
            // Tek vizör yüzeyi geçerli değilse oturum kurma/tekrarlı istek yok.
            if (currentSurface == null) {
                previewRunning = false;
                torchOn = false;
                return false;
            }
            // Oturum yoksa, vizör yüzeyi yenilendiyse veya SurfaceView sabit
            // boyutu uygulayıp yüzey çerçevesini değiştirdiyse yeniden kur.
            needRebuild = session == null
                    || sessionPreviewSurface == null
                    || sessionPreviewSurface != currentSurface
                    || !sessionGeometryMatchesSurface(currentSurface);
        }
        if (needRebuild) {
            HandlerThread thread = bgThread;
            if (thread != null && Looper.myLooper() == thread.getLooper()) {
                // onConfigured aynı HandlerThread'e gelir; burada latch beklemek
                // kilitlenir. Yeniden kurulumu ana iş parçacığına devret.
                mainHandler.post(this::startPreviewInternal);
                return false;
            }
            int result = createSessionWithFallback();
            if (result != SESSION_RESULT_CONFIGURED) return false;
        }
        synchronized (sessionLock) {
            CameraDevice dev = device;
            CameraCaptureSession currentSession = session;
            if (dev == null || currentSession == null) {
                previewRunning = false;
                return false;
            }
            boolean wantTorch = resolveEffectiveFlashMode(flashMode) == FlashMode.TORCH;
            // TORCH seçimi ile tekrarlı isteğin fiziksel durumu uyuşmuyorsa
            // (ör. TORCH çekimi bittiğinde söndürüldüyse) istek tazelenir.
            if (repeatingActive && previewRunning && torchOn == wantTorch) return true;
            if (previewSurface() == null) {
                previewRunning = false;
                torchOn = false;
                return false;
            }
            // Legacy restoreTorchIfSelected ile aynı: vizör başlarken (veya
            // TORCH çekimi bittikten sonra) TORCH seçiliyse ve bu lens için
            // destekleniyorsa geri açılır.
            torchOn = wantTorch;
            try {
                CaptureRequest request = buildPreviewRequest(dev);
                currentSession.setRepeatingRequest(request, null, bgHandler);
                repeatingActive = true;
                previewRunning = true;
                return true;
            } catch (Exception e) {
                Log.w(TAG, "Vizör başlatılamadı", e);
                repeatingActive = false;
                previewRunning = false;
                torchOn = false;
                return false;
            }
        }
    }

    /**
     * Oturumun kurulduğu yüzey çerçevesi hâlâ geçerli mi? SurfaceView
     * yerleşimi sabit boyutu uyguladığında çerçeve değişir; oturum yalnızca
     * bu gerçek değişimde yeniden kurulur (aynı yüzeyde gereksiz kurulum yok).
     */
    private boolean sessionGeometryMatchesSurface(Surface currentSurface) {
        if (currentSurface == null) return false;
        int fixedW = fixedSurfaceWidth;
        int fixedH = fixedSurfaceHeight;
        int[] frame = currentSurfaceFrameSize();
        if (frame == null) {
            // Çerçeve okunamıyorsa geometri karşılaştırılamaz; yüzey kimliği
            // ve oturum kaydı yeterlidir.
            return true;
        }
        if (fixedW > 0 && fixedH > 0
                && (frame[0] != fixedW || frame[1] != fixedH)) {
            return false;
        }
        int sessionW = sessionSurfaceWidth;
        int sessionH = sessionSurfaceHeight;
        return sessionW <= 0 || sessionH <= 0
                || (frame[0] == sessionW && frame[1] == sessionH);
    }

    /** Yalnızca tekrarlı istek çalışıyorsa zoom/flaş tazelenmesi için yeniden kurar. */
    private void refreshRepeatingIfActive() {
        synchronized (sessionLock) {
            CameraDevice dev = device;
            CameraCaptureSession currentSession = session;
            if (dev == null || currentSession == null || !repeatingActive) return;
            try {
                CaptureRequest request = buildPreviewRequest(dev);
                currentSession.setRepeatingRequest(request, null, bgHandler);
            } catch (Exception e) {
                Log.w(TAG, "Tekrarlı istek tazelenemedi", e);
                repeatingActive = false;
                previewRunning = false;
                torchOn = false;
            }
        }
    }

    private CaptureRequest buildPreviewRequest(CameraDevice dev)
            throws CameraAccessException {
        CaptureRequest.Builder builder = dev.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW);
        Surface previewSurface = previewSurface();
        if (previewSurface == null) {
            throw new CameraAccessException(CameraAccessException.CAMERA_ERROR,
                    "Vizör yüzeyi yok");
        }
        // Tekrarlı önizleme isteği yalnızca tek SurfaceView yüzeyini hedefler.
        builder.addTarget(previewSurface);
        applyCommonRequestSettings(builder, false, flashMode);
        return builder.build();
    }

    /**
     * Flaş ön çekim (precapture) dizisi için önizleme hedefli istek.
     * AUTO'da AE {@code ON_AUTO_FLASH}, ON'da (destekleniyorsa)
     * {@code ON_ALWAYS_FLASH}; ALWAYS_FLASH yoksa güvenli {@code AE_ON} +
     * still isteğinde {@code FLASH_MODE_SINGLE} yedeği kullanılır. Her üç
     * durumda da önizleme isteği {@code FLASH_MODE_OFF} taşır (önizlemede
     * flaş yakılmaz). Tetikleyici isteği START, izleyen tekrarlı önizleme
     * isteği IDLE taşır; böylece precapture dizisi kareler boyunca aynı AE
     * modunda sürer.
     */
    private CaptureRequest buildFlashPrecapturePreviewRequest(CameraDevice dev,
                                                              int precaptureTrigger,
                                                              FlashMode shotFlashMode)
            throws CameraAccessException {
        Surface previewSurface = previewSurface();
        if (previewSurface == null) {
            throw new CameraAccessException(CameraAccessException.CAMERA_ERROR,
                    "Vizör yüzeyi yok");
        }
        CaptureRequest.Builder builder = dev.createCaptureRequest(
                CameraDevice.TEMPLATE_PREVIEW);
        builder.addTarget(previewSurface);
        applyBaseRequestSettings(builder);
        int aeMode;
        if (shotFlashMode == FlashMode.ON && supportsAlwaysFlash()) {
            aeMode = CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH;
        } else if (shotFlashMode == FlashMode.AUTO && supportsAutoFlash()) {
            aeMode = CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH;
        } else {
            // Tek kare flaş yedeği (AE_ON + FLASH_MODE_SINGLE) veya
            // desteklenmeyen mod: güvenli tercih edilen AE modu.
            aeMode = preferredAeMode();
        }
        builder.set(CaptureRequest.CONTROL_AE_MODE, aeMode);
        builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, precaptureTrigger);
        return builder.build();
    }

    private CaptureRequest buildStillRequest(CameraDevice dev, ImageReader targetReader,
                                             FlashMode effectiveFlashMode)
            throws CameraAccessException {
        return buildStillRequest(dev, targetReader, effectiveFlashMode, false);
    }

    /**
     * @param includeRaw true ise aynı tek kare isteğine RAW okuyucu yüzeyi de
     *                   eklenir (JPEG + RAW aynı pozlama, tek sonuç nesnesi)
     */
    private CaptureRequest buildStillRequest(CameraDevice dev, ImageReader targetReader,
                                             FlashMode effectiveFlashMode,
                                             boolean includeRaw)
            throws CameraAccessException {
        CaptureRequest.Builder builder = dev.createCaptureRequest(
                CameraDevice.TEMPLATE_STILL_CAPTURE);
        builder.addTarget(targetReader.getSurface());
        if (includeRaw) {
            ImageReader currentRawReader = rawReader;
            if (currentRawReader != null) {
                builder.addTarget(currentRawReader.getSurface());
            }
        }
        applyCommonRequestSettings(builder, true, effectiveFlashMode);
        int quality = jpegQuality;
        if (quality < 1) quality = 1;
        if (quality > 100) quality = 100;
        builder.set(CaptureRequest.JPEG_QUALITY, (byte) quality);
        // Manuel yön legacy anlamıyla sensör tamponuna saat yönü dönüştür;
        // piksel dönüşü HAL tarafından yapılır, EXIF etiketi teslimde
        // etkisizleştirilir (bkz. neutralizeJpegOrientation).
        builder.set(CaptureRequest.JPEG_ORIENTATION, orientationDegrees);
        return builder.build();
    }

    /** Ortak kontrol/AF/kırpma ayarları (AE/flaş ayarları çağıranın sorumluluğunda). */
    private void applyBaseRequestSettings(CaptureRequest.Builder builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        if (afModeToUse >= 0) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, afModeToUse);
        }
        Rect crop = computeCropRegion();
        if (crop != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, crop);
        }
    }

    /**
     * Önizleme/still isteklerine AE ve flaş ayarlarını lens yeteneklerine göre
     * güvenli biçimde yazar. Desteklenmeyen modlar (ör. flaşsız ön kamerada
     * AUTO/ON/TORCH) asla HAL'e gönderilmez; OFF'a indirgenir.
     *
     * <p>AUTO ve ON'da precapture START tetikleyicisi burada yer almaz: ön
     * çekim dizisi önizleme hedefli ayrı istekle yürütülür (bkz.
     * {@link #startFlashPrecapture}). Still isteği AUTO'da AUTO_FLASH, ON'da
     * ALWAYS_FLASH (yoksa AE_ON + FLASH_MODE_SINGLE) modunu taşır; flaş,
     * pozlama karesiyle birlikte bir kez çakar.</p>
     */
    private void applyCommonRequestSettings(CaptureRequest.Builder builder, boolean still,
                                            FlashMode effectiveFlashMode) {
        applyBaseRequestSettings(builder);
        FlashMode requested = effectiveFlashMode != null ? effectiveFlashMode : flashMode;
        FlashMode mode = resolveEffectiveFlashMode(requested);
        builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE);
        if (!still) {
            if (mode == FlashMode.TORCH && torchOn) {
                // El feneri: önizlemede sürekli yanar; AE precapture yok.
                // resolveEffectiveFlashMode TORCH için AE_ON varlığını şart koşar.
                builder.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON);
                builder.set(CaptureRequest.FLASH_MODE,
                        CaptureRequest.FLASH_MODE_TORCH);
            } else {
                // Diğer modlarda önizlemede flaş yakılmaz.
                builder.set(CaptureRequest.CONTROL_AE_MODE, preferredAeMode());
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
            }
            return;
        }
        switch (mode) {
            case AUTO:
                if (supportsAutoFlash()) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE,
                            CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
                } else {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, preferredAeMode());
                }
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
                break;
            case ON:
                if (supportsAlwaysFlash()) {
                    // AE_ON_ALWAYS_FLASH + FLASH_MODE_OFF: flaş kareyle çakar.
                    builder.set(CaptureRequest.CONTROL_AE_MODE,
                            CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
                } else if (supportsSingleFlash()) {
                    // Yedek yol: AE_ON + FLASH_MODE_SINGLE tek kare flaşı.
                    builder.set(CaptureRequest.CONTROL_AE_MODE,
                            CaptureRequest.CONTROL_AE_MODE_ON);
                    builder.set(CaptureRequest.FLASH_MODE,
                            CaptureRequest.FLASH_MODE_SINGLE);
                } else {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, preferredAeMode());
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
                }
                break;
            case TORCH:
                // Still capture'da TORCH kalır; precapture tetiklemesi yapılmaz.
                builder.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON);
                builder.set(CaptureRequest.FLASH_MODE,
                        CaptureRequest.FLASH_MODE_TORCH);
                break;
            case OFF:
            default:
                // OFF, desteklenmeyen mod veya flaşsız lens: kapalı flaş.
                builder.set(CaptureRequest.CONTROL_AE_MODE, preferredAeMode());
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
                break;
        }
    }

    private Rect computeCropRegion() {
        float zoom = zoomRatio;
        Rect active = activeArray;
        if (active == null || zoom <= 1.001f) return null;
        int cropWidth = Math.max(1, Math.round(active.width() / zoom));
        int cropHeight = Math.max(1, Math.round(active.height() / zoom));
        int left = active.left + (active.width() - cropWidth) / 2;
        int top = active.top + (active.height() - cropHeight) / 2;
        return new Rect(left, top, left + cropWidth, top + cropHeight);
    }

    // ------------------------------------------------------------------
    // Çekim
    // ------------------------------------------------------------------

    @Override
    public boolean capture() {
        CameraDevice dev = device;
        CameraCaptureSession currentSession = session;
        ImageReader currentJpegReader = jpegReader;
        Listener captureListener = listener;
        if (dev == null || currentSession == null || currentJpegReader == null
                || captureListener == null) {
            return false;
        }
        if (captureInFlight) return false;

        final int shotToken = cameraSession;
        // Flaş modu çekim anında lens yeteneklerine göre çözülür ve sabitlenir;
        // flaşsız ön kamerada AUTO/ON/TORCH güvenli OFF'a iner.
        final FlashMode shotFlashMode = resolveEffectiveFlashMode(flashMode);
        final boolean torchShot = shotFlashMode == FlashMode.TORCH;
        // Burst (Aşama 3a): ayar 1 ise mevcut tek kare yolu aynen korunur.
        // Ayar çekim anında okunur; donanım FULL değilse güvenli aralığa iner.
        int burstRequested = SettingsStore.DEFAULT_BURST_FRAMES;
        try {
            burstRequested = new SettingsStore(context).getBurstFrames();
        } catch (RuntimeException e) {
            Log.w(TAG, "Burst ayarı okunamadı, tek kareye düşülüyor", e);
        }
        final int burstWanted = BurstMerger.chooseFrameCount(
                burstRequested, isHardwareLevelFull());
        // RAW (Aşama 4): okuyucu oturumda kuruluysa ve ayar/yetenek hâlâ
        // açıksa bu deklanşör için bir RAW bekleyeni aç. Burst'te RAW
        // yalnızca ilk karede istenir (bkz. issueNextBurstFrame).
        final boolean rawShot = rawReader != null
                && Build.VERSION.SDK_INT >= 24
                && isRawCaptureSettingEnabled()
                && isRawCapabilitySupported(currentCharacteristics);
        if (rawShot) {
            beginRawPending(shotToken, currentCharacteristics,
                    System.currentTimeMillis());
        } else if (rawPending != null) {
            abandonRawPending(rawPending);
        }
        synchronized (burstLock) {
            burstJpegs.clear();
            burstWantedFrames = burstWanted;
            burstActive = burstWanted > 1;
            burstFinishing = false;
            burstTorchShot = torchShot;
            burstFlashMode = shotFlashMode;
            burstStartUptimeMs = SystemClock.uptimeMillis();
        }
        pendingCaptureToken = shotToken;
        pendingListener = captureListener;
        rawAttemptForPendingShot = rawShot;
        rawJpegOnlyRetryDone = false;
        captureInFlight = true;
        postCaptureWatchdog(shotToken);
        if (burstWanted > 1) postBurstDeadline(shotToken);

        // AUTO ve ON (tek kare flaş): standart Camera2 precapture dizisi önce
        // önizleme üzerinde yürütülür; AE hazır olunca/timeout'ta still
        // isteği gönderilir (ON'da ALWAYS_FLASH / yedekte SINGLE).
        // OFF ve TORCH doğrudan still yolunu kullanır.
        if ((shotFlashMode == FlashMode.AUTO || shotFlashMode == FlashMode.ON)
                && startFlashPrecapture(shotToken, dev, currentSession,
                currentJpegReader, shotFlashMode)) {
            return true;
        }
        boolean started = issueStillCaptureSequence(shotToken, shotFlashMode,
                rawShot, torchShot);
        if (!started) {
            clearPendingCapture(shotToken);
            abandonRawPendingForToken(shotToken);
            turnOffTorchForToken(shotToken);
        }
        return started;
    }

    /**
     * Still capture dizisini (en fazla iki deneme: RAW'lı ilk deneme, gerekirse
     * JPEG-only retry) başlatır. TORCH dışındaki modlarda tekrarlı önizlemeyi
     * durdurur; TORCH'ta önizleme FLASH_MODE_TORCH ile çalışmaya devam eder ve
     * LED JPEG teslimine kadar sönmez. Still isteğini gönderir. Başarısızlıkta
     * bekleyen durumu temizlemek çağıranın işidir; böylece doğrudan çağrıda
     * {@code capture()} false dönebilir, async precapture sonrası çağrıda
     * {@link #failCapture(int)} bildirebilir.
     */
    private boolean issueStillCaptureSequence(final int token,
                                              final FlashMode shotFlashMode,
                                              final boolean rawShot,
                                              final boolean torchShot) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (token != cameraSession || !captureInFlight
                    || token != pendingCaptureToken) {
                return false;
            }
            try {
                if (!previewRunning) startPreviewInternal();
                CameraDevice dev = device;
                CameraCaptureSession currentSession = session;
                ImageReader currentJpegReader = jpegReader;
                if (token != cameraSession || dev == null
                        || currentSession == null || currentJpegReader == null) {
                    return false;
                }
                boolean sessionMatched;
                synchronized (sessionLock) {
                    sessionMatched = session == currentSession;
                    if (sessionMatched && !torchShot) {
                        if (repeatingActive) {
                            try { currentSession.stopRepeating(); }
                            catch (Exception ignored) { }
                            repeatingActive = false;
                        }
                        previewRunning = false;
                        // Tekrarlı istek durdu; TORCH dışı modlarda flaş kapalı.
                        torchOn = false;
                    }
                    // TORCH çekiminde tekrarlı önizleme isteği FLASH_MODE_TORCH
                    // ile çalışmaya devam eder; stopRepeating çağrılmaz, böylece
                    // LED preview'den JPEG teslimine kadar açık kalır. Still
                    // isteği de aşağıda AE_ON + FLASH_MODE_TORCH taşır.
                }
                if (!sessionMatched) {
                    // Oturum bu arada yenilendi; deneme başarısız sayılıp
                    // güncel oturumla yeniden denenir.
                    throw new IllegalStateException("Oturum çekim sırasında değişti");
                }
                // RAW yalnızca ilk denemede; senkron başarısızlıkta mevcut
                // tek retry JPEG-only gider (RAW JPEG'i engelleyemez).
                final boolean attemptRaw = rawShot && attempt == 0;
                rawAttemptForPendingShot = attemptRaw;
                if (attempt == 1) rawJpegOnlyRetryDone = true;
                CaptureRequest request = buildStillRequest(dev, currentJpegReader,
                        shotFlashMode, attemptRaw);
                int sequence = currentSession.capture(request,
                        captureCallbackFor(token), bgHandler);
                if (sequence >= 0) {
                    torchOn = torchShot;
                    return true;
                }
                Log.w(TAG, "capture() negatif sıra döndü: " + sequence);
            } catch (Exception e) {
                Log.w(TAG, "Çekim başlatılamadı (deneme " + (attempt + 1) + ")", e);
            }
            if (token != cameraSession || !captureInFlight
                    || token != pendingCaptureToken) {
                return false;
            }
            if (attempt == 0) {
                // İlk deneme başlatılamadı: RAW bekleyenini güvenli kapat,
                // Legacy gibi önizlemeyi yeniden kurup JPEG-only bir kez daha dene.
                abandonRawPendingForToken(token);
                startPreviewInternal();
            }
        }
        abandonRawPendingForToken(token);
        turnOffTorchForToken(token);
        return false;
    }

    // ------------------------------------------------------------------
    // Flaş precapture dizisi (AUTO ve ON; standart Camera2 akışı)
    // ------------------------------------------------------------------

    /**
     * AUTO veya ON flaş için precapture dizisini başlatır: önizleme hedefli tek
     * bir istekle {@code AE_PRECAPTURE_TRIGGER_START} gönderilir, tekrarlı
     * önizleme isteği AE durumunu izleyen callback ile IDLE tetikleyiciye
     * döner. Sonuçlar bgHandler'da işlenir; AE_STATE hazır olunca veya
     * timeout'ta still capture'a geçilir. Böylece ON modunda da flaş, önceden
     * tetiklenip kaybolmak yerine AE hazır olduktan sonra still kareyle bir
     * kez çakar.
     *
     * @return dizi başlatıldıysa true; false ise çağıran doğrudan still dener
     */
    private boolean startFlashPrecapture(final int token, final CameraDevice dev,
                                         final CameraCaptureSession currentSession,
                                         final ImageReader currentJpegReader,
                                         final FlashMode shotFlashMode) {
        if (shotFlashMode != FlashMode.AUTO && shotFlashMode != FlashMode.ON) {
            return false;
        }
        if (token != cameraSession || device != dev || session != currentSession
                || jpegReader != currentJpegReader) {
            return false;
        }
        Handler handler = bgHandler;
        if (handler == null) return false;
        if (!previewRunning) {
            if (!startPreviewInternal()) return false;
        }
        if (token != cameraSession || device != dev || session != currentSession
                || jpegReader != currentJpegReader) {
            return false;
        }
        final int sequence;
        synchronized (precaptureLock) {
            precaptureSequence++;
            sequence = precaptureSequence;
            precaptureActive = true;
            precaptureToken = token;
            precaptureResultCount = 0;
            precaptureSawPrecapture = false;
        }
        final CameraCaptureSession.CaptureCallback callback =
                precaptureCallbackFor(token, sequence);
        CaptureRequest normalPreview;
        CaptureRequest precapturePreview;
        CaptureRequest triggerRequest;
        try {
            normalPreview = buildPreviewRequest(dev);
            precapturePreview = buildFlashPrecapturePreviewRequest(dev,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_IDLE,
                    shotFlashMode);
            triggerRequest = buildFlashPrecapturePreviewRequest(dev,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START,
                    shotFlashMode);
        } catch (Exception e) {
            cancelFlashPrecapture();
            Log.w(TAG, "Flaş precapture isteği kurulamadı", e);
            return false;
        }
        try {
            synchronized (sessionLock) {
                if (token != cameraSession || device != dev
                        || session != currentSession) {
                    cancelFlashPrecapture();
                    return false;
                }
                // Tek isteklik START tetikleyicisi; tekrarlı önizleme isteği
                // AUTO_FLASH/ALWAYS_FLASH + IDLE ile diziyi sürdürür ve
                // sonuçları izler.
                int triggerSequence = currentSession.capture(
                        triggerRequest, callback, handler);
                if (triggerSequence < 0) {
                    cancelFlashPrecapture();
                    return false;
                }
                currentSession.setRepeatingRequest(
                        precapturePreview, callback, handler);
                repeatingActive = true;
                previewRunning = true;
            }
        } catch (Exception e) {
            cancelFlashPrecapture();
            Log.w(TAG, "Flaş precapture başlatılamadı", e);
            boolean restored = false;
            // Önizlemeyi callback'siz normal istekle geri kurmayı dene.
            try {
                synchronized (sessionLock) {
                    if (token == cameraSession && session == currentSession) {
                        currentSession.setRepeatingRequest(normalPreview, null, handler);
                        repeatingActive = true;
                        previewRunning = true;
                        restored = true;
                    }
                }
            } catch (Exception ignored) { }
            if (!restored) {
                repeatingActive = false;
                previewRunning = false;
            }
            return false;
        }
        postPrecaptureTimeout(token, sequence);
        return true;
    }

    private void postPrecaptureTimeout(final int token, final int sequence) {
        Runnable timeout = () -> completePrecapture(token, sequence);
        boolean active;
        synchronized (precaptureLock) {
            active = precaptureActive && precaptureToken == token
                    && precaptureSequence == sequence;
            if (active) precaptureTimeoutRunnable = timeout;
        }
        Handler handler = bgHandler;
        if (active && handler != null) {
            handler.postDelayed(timeout, PRECAPTURE_TIMEOUT_MS);
        }
    }

    private void removePrecaptureTimeout(Runnable timeout) {
        Handler handler = bgHandler;
        if (timeout != null && handler != null) {
            handler.removeCallbacks(timeout);
        }
    }

    private CameraCaptureSession.CaptureCallback precaptureCallbackFor(
            final int token, final int sequence) {
        return new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureCompleted(
                    CameraCaptureSession captureSession,
                    CaptureRequest captureRequest,
                    TotalCaptureResult result) {
                onPrecaptureResult(token, sequence, result);
            }

            @Override
            public void onCaptureFailed(
                    CameraCaptureSession captureSession,
                    CaptureRequest captureRequest,
                    CaptureFailure failure) {
                Log.w(TAG, "Flaş precapture isteği başarısız: "
                        + (failure != null ? failure.getReason() : -1));
                failFlashPrecapture(token, sequence);
            }

            @Override
            public void onCaptureSequenceAborted(
                    CameraCaptureSession captureSession, int seq) {
                failFlashPrecapture(token, sequence);
            }
        };
    }

    /**
     * Önizleme sonuçlarından AE durumunu izler. HAL PRECAPTURE durumunu
     * bildiriyorsa PRECAPTURE görüldükten sonra CONVERGED / FLASH_REQUIRED /
     * LOCKED beklenir; hiç bildirmiyorsa (null) veya flaş gerekmiyorsa iki
     * sonuçtan sonra beklemeden devam edilir. Üst sınır timeout'tur.
     */
    private void onPrecaptureResult(int token, int sequence, CaptureResult result) {
        Integer aeState = null;
        if (result != null) {
            try {
                aeState = result.get(CaptureResult.CONTROL_AE_STATE);
            } catch (Exception e) {
                aeState = null;
            }
        }
        boolean complete = false;
        synchronized (precaptureLock) {
            if (!precaptureActive || precaptureToken != token
                    || precaptureSequence != sequence) {
                return;
            }
            precaptureResultCount++;
            if (aeState != null
                    && aeState == CaptureResult.CONTROL_AE_STATE_PRECAPTURE) {
                precaptureSawPrecapture = true;
                return;
            }
            boolean readyState = aeState != null
                    && (aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                    || aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                    || aeState == CaptureResult.CONTROL_AE_STATE_LOCKED);
            if (precaptureSawPrecapture) {
                complete = readyState
                        || (aeState == null && precaptureResultCount >= 2);
            } else if (precaptureResultCount >= 2) {
                complete = readyState || aeState == null;
            }
        }
        if (complete) completePrecapture(token, sequence);
    }

    /** Etkin precapture dizisini tamamlar: timeout'u kaldırır, still'e geçer. */
    private void completePrecapture(final int token, final int sequence) {
        Runnable timeout;
        synchronized (precaptureLock) {
            if (!precaptureActive || precaptureToken != token
                    || precaptureSequence != sequence) {
                return;
            }
            precaptureActive = false;
            precaptureToken = -1;
            timeout = precaptureTimeoutRunnable;
            precaptureTimeoutRunnable = null;
        }
        removePrecaptureTimeout(timeout);
        issueStillAfterPrecapture(token);
    }

    /** Etkin flaş ön çekimini hata olarak kapatır ve çekimi başarısız bildirir. */
    private void failFlashPrecapture(final int token, final int sequence) {
        Runnable timeout;
        synchronized (precaptureLock) {
            if (!precaptureActive || precaptureToken != token
                    || precaptureSequence != sequence) {
                return;
            }
            precaptureActive = false;
            precaptureToken = -1;
            timeout = precaptureTimeoutRunnable;
            precaptureTimeoutRunnable = null;
        }
        removePrecaptureTimeout(timeout);
        failCapture(token);
    }

    /** Etkin flaş ön çekimini (AUTO/ON) sessizce iptal eder (kapanış/hata/temizlik). */
    private void cancelFlashPrecapture() {
        Runnable timeout;
        synchronized (precaptureLock) {
            precaptureActive = false;
            precaptureToken = -1;
            timeout = precaptureTimeoutRunnable;
            precaptureTimeoutRunnable = null;
        }
        removePrecaptureTimeout(timeout);
    }

    /**
     * PrecAPI (AUTO/ON) tamamlandıktan/timeout'tan sonra tetikleyiciyi IDLE'a
     * çevirir, tekrarlı önizlemeyi durdurup still capture dizisini başlatır.
     */
    private void issueStillAfterPrecapture(final int token) {
        if (token != cameraSession || !captureInFlight
                || token != pendingCaptureToken) {
            return;
        }
        CameraDevice dev = device;
        CameraCaptureSession currentSession = session;
        ImageReader currentJpegReader = jpegReader;
        if (dev == null || currentSession == null || currentJpegReader == null) {
            failCapture(token);
            return;
        }
        // Tetikleyiciyi IDLE'a çeviren normal önizleme isteği; callback'siz
        // tekrarlı istek eski precapture callback'ini devre dışı bırakır.
        try {
            if (previewSurface() != null) {
                CaptureRequest idlePreview = buildPreviewRequest(dev);
                synchronized (sessionLock) {
                    if (token == cameraSession && session == currentSession) {
                        currentSession.setRepeatingRequest(idlePreview, null, bgHandler);
                        repeatingActive = true;
                        previewRunning = true;
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Flaş precapture tetikleyicisi sıfırlanamadı", e);
        }
        if (token != cameraSession || !captureInFlight
                || token != pendingCaptureToken) {
            return;
        }
        FlashMode shotFlashMode;
        boolean torchShot;
        synchronized (burstLock) {
            shotFlashMode = burstFlashMode;
            torchShot = burstTorchShot;
        }
        boolean rawShot = rawAttemptForPendingShot;
        boolean started = issueStillCaptureSequence(token, shotFlashMode,
                rawShot, torchShot);
        if (!started) {
            // issueStillCaptureSequence RAW'ı ve TORCH'u temizledi; kalan
            // durumu failCapture kapatır ve dinleyiciye haber verir.
            failCapture(token);
        }
    }

    private ImageReader.OnImageAvailableListener jpegListenerFor(
            final ImageReader reader) {
        return imageReader -> {
            Image image = null;
            try {
                image = imageReader.acquireLatestImage();
                if (image == null) return;
                if (reader != jpegReader) return;
                if (!captureInFlight || pendingListener == null) return;

                final int token = pendingCaptureToken;
                final Listener captureListener = pendingListener;
                byte[] jpeg = readJpeg(image);
                if (isBurstActiveFor(token)) {
                    // Burst: kareyi teslim etme; biriktir ve sıradaki kareyi iste
                    // (veya hedef dolduysa birleştirip teslim et).
                    if (jpeg == null || jpeg.length == 0) {
                        failCapture(token);
                    } else {
                        onBurstJpeg(token, jpeg);
                    }
                    return;
                }
                if (jpeg == null || jpeg.length == 0) {
                    // failCapture, RAW'lı denemede önce tek seferlik JPEG-only
                    // retry'ı dener; RAW yoksa mevcut fail sırasının aynısıdır
                    // (bildir -> TORCH'u söndür -> vizörü yeniden başlat).
                    failCapture(token);
                    return;
                }
                neutralizeJpegOrientation(jpeg);
                clearPendingCapture(token);
                try {
                    captureListener.onJpegCaptured(jpeg, token);
                } finally {
                    // JPEG teslim edildi; TORCH ancak burada (veya hata/iptal/
                    // kapanışta) söndürülür, still çekim boyunca açık kalır.
                    turnOffTorchForToken(token);
                    startPreviewInternal();
                }
            } catch (Exception e) {
                Log.w(TAG, "JPEG görüntüsü işlenemedi", e);
                // Bekleyen çekim varsa watchdog failCapture ile kapatır;
                // burada yalnızca fiziksel durumu aynı oturumda söndür.
                if (captureInFlight) turnOffTorchForToken(pendingCaptureToken);
            } finally {
                closeImageQuietly(image);
            }
        };
    }

    private static byte[] readJpeg(Image image) {
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length == 0) return null;
        ByteBuffer buffer = planes[0].getBuffer();
        if (buffer == null || !buffer.hasRemaining()) return null;
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    // ------------------------------------------------------------------
    // Deneysel RAW (Aşama 4; varsayılan kapalı, hatalar sessizce atlanır)
    // ------------------------------------------------------------------

    /** {@code raw_capture} ayarı; API 24 altında ve hatada kapalı sayılır. */
    private boolean isRawCaptureSettingEnabled() {
        if (Build.VERSION.SDK_INT < 24) return false;
        try {
            return new SettingsStore(context).isRawCaptureEnabled();
        } catch (RuntimeException e) {
            Log.w(TAG, "RAW ayarı okunamadı, RAW kapalı sayılıyor", e);
            return false;
        }
    }

    /** Cihaz RAW yeteneği taşıyor mu? (REQUEST_AVAILABLE_CAPABILITIES_RAW) */
    private boolean isRawCapabilitySupported(CameraCharacteristics chars) {
        if (Build.VERSION.SDK_INT < 24 || chars == null) return false;
        try {
            int[] capabilities = chars.get(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            if (capabilities == null) return false;
            for (int capability : capabilities) {
                if (capability
                        == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW) {
                    return true;
                }
            }
            return false;
        } catch (Exception e) {
            Log.w(TAG, "RAW yeteneği okunamadı, RAW kapatılıyor", e);
            return false;
        }
    }

    /** RAW boyutu: JPEG boyutuyla birebir eşleşen, yoksa en büyük boyut. */
    private static SizeWH chooseRawSize(List<SizeWH> rawSizes, SizeWH picture) {
        if (rawSizes == null || rawSizes.isEmpty()) return null;
        if (picture != null) {
            for (SizeWH size : rawSizes) {
                if (size != null && size.equals(picture)) return size;
            }
        }
        SizeWH best = null;
        long bestPixels = -1L;
        for (SizeWH size : rawSizes) {
            if (size != null && size.pixels() > bestPixels) {
                best = size;
                bestPixels = size.pixels();
            }
        }
        return best;
    }

    private ImageReader.OnImageAvailableListener rawListenerFor(
            final ImageReader reader) {
        return imageReader -> {
            Image image = null;
            boolean handedOff = false;
            try {
                image = imageReader.acquireLatestImage();
                if (image == null) return;
                if (reader != rawReader) return;
                // Sahiplik bekleyene geçerse görüntü orada kapatılır;
                // geçmezse aşağıdaki finally kapatır.
                handedOff = storeRawImage(image);
            } catch (Exception e) {
                Log.w(TAG, "RAW görüntüsü işlenemedi, RAW atlanıyor", e);
            } finally {
                if (!handedOff) closeImageQuietly(image);
            }
        };
    }

    /** Görüntüyü bekleyene saklar; sahiplik alındıysa true döner. */
    private boolean storeRawImage(Image image) {
        RawPending pending = rawPending;
        if (pending == null) return false;
        synchronized (pending) {
            if (pending.abandoned || pending.image != null) return false;
            pending.image = image;
        }
        maybeStartRawWriter(pending);
        return true;
    }

    private void beginRawPending(int token, CameraCharacteristics chars,
                                 long shotTimeMs) {
        RawPending previous = rawPending;
        rawPending = new RawPending(token, chars, shotTimeMs);
        if (previous != null) abandonRawPending(previous);
    }

    private void onRawCaptureResult(int token, CaptureResult result) {
        RawPending pending = rawPending;
        if (pending == null || result == null || pending.token != token) return;
        synchronized (pending) {
            if (pending.abandoned || pending.result != null) return;
            pending.result = result;
        }
        maybeStartRawWriter(pending);
    }

    /**
     * Sonuç + görüntü ikisi de geldiyse yazmayı ayrı iş parçacığında başlatır.
     * Böylece büyük DNG yazımı kamera iş parçacığını (JPEG hattını) bloklamaz.
     * Görüntü sahipliği yazıcıya geçer; her durumda yazıcı kapatır.
     */
    private void maybeStartRawWriter(final RawPending pending) {
        final Image imageToWrite;
        final CaptureResult resultToWrite;
        final CameraCharacteristics charsToWrite;
        final long shotTimeMs;
        synchronized (pending) {
            if (pending.abandoned || pending.writerStarted
                    || pending.result == null || pending.image == null) {
                return;
            }
            pending.writerStarted = true;
            imageToWrite = pending.image;
            resultToWrite = pending.result;
            charsToWrite = pending.characteristics;
            shotTimeMs = pending.shotTimeMs;
        }
        Thread writer = new Thread(() -> {
            File dngFile = null;
            try {
                if (Build.VERSION.SDK_INT >= 24) {
                    dngFile = RawSaver.writeDng(context, charsToWrite,
                            resultToWrite, imageToWrite);
                    if (dngFile != null) {
                        GalleryPublisher.publishRaw(context, dngFile,
                                "RAW_" + shotTimeMs + "_"
                                        + Long.toHexString(System.nanoTime()) + ".dng");
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "RAW kaydı atlandı", e);
            } finally {
                closeImageQuietly(imageToWrite);
                deleteQuietly(dngFile);
                synchronized (pending) {
                    pending.image = null;
                    pending.result = null;
                }
                if (rawPending == pending) rawPending = null;
            }
        }, "lofi-raw-dng");
        try {
            writer.start();
        } catch (RuntimeException e) {
            Log.w(TAG, "RAW yazıcı iş parçacığı başlatılamadı, RAW atlanıyor", e);
            closeImageQuietly(imageToWrite);
            synchronized (pending) {
                pending.image = null;
                pending.result = null;
            }
            if (rawPending == pending) rawPending = null;
        }
    }

    /**
     * Bekleyeni iptal eder. Yazıcı başlamadıysa saklı görüntü burada kapatılır;
     * başladıysa sahiplik yazıcıdadır, yalnızca işaret bırakılır.
     */
    private void abandonRawPending(RawPending pending) {
        if (pending == null) return;
        Image toClose = null;
        synchronized (pending) {
            pending.abandoned = true;
            if (!pending.writerStarted && pending.image != null) {
                toClose = pending.image;
                pending.image = null;
            }
        }
        if (rawPending == pending) rawPending = null;
        closeImageQuietly(toClose);
    }

    private void abandonRawPendingForToken(int token) {
        RawPending pending = rawPending;
        if (pending != null && pending.token == token) {
            abandonRawPending(pending);
        }
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) { }
    }

    private void failCapture(int token) {
        if (!captureInFlight || pendingCaptureToken != token) return;
        cancelFlashPrecapture();
        boolean finishing;
        boolean hasFrames;
        synchronized (burstLock) {
            finishing = burstActive && burstFinishing;
            hasFrames = burstActive && !burstJpegs.isEmpty();
        }
        if (finishing) return; // finishBurst teslim yolunda; çift teslimi engelle.
        if (hasFrames) {
            // Kısmi burst: gelen karelerle medyan/devam et.
            finishBurst(token);
            return;
        }
        // RAW sağlamlaştırması: RAW hedefli ilk deneme async başarısız olduysa
        // (onCaptureFailed / sonuç gelmemesi -> watchdog) RAW bekleyenini
        // kapatıp aynı çekim için tek seferlik JPEG-only retry dene. Retry
        // başlatılırsa dinleyiciye hata bildirilmez, bekleyen durum korunur;
        // retry da başarısızsa aşağıdaki mevcut fail yolu aynen işler.
        if (rawAttemptForPendingShot && !rawJpegOnlyRetryDone) {
            rawJpegOnlyRetryDone = true;
            rawAttemptForPendingShot = false;
            abandonRawPendingForToken(token);
            if (retryStillWithoutRaw(token)) {
                removeWatchdog();
                postCaptureWatchdog(token);
                return;
            }
        }
        Listener captureListener = pendingListener;
        clearPendingCapture(token);
        abandonRawPendingForToken(token);
        try {
            if (captureListener != null) captureListener.onCaptureFailed(token);
        } finally {
            // Hata/timeout yolunda da flaş güvenle söndürülür ve vizör geri kurulur.
            turnOffTorchForToken(token);
            startPreviewInternal();
        }
    }

    /**
     * RAW'sız (JPEG-only) tek retry still isteği gönderir. Flaş/TORCH anlık
     * görüntüsü çekimde saklananlarla aynıdır; başarısızsa false döner ve
     * çağıran mevcut fail yoluna düşer. Toplam deneme sayısı 2'yi aşmaz:
     * bu yol yalnızca ilk (RAW'lı) deneme async başarısızsa bir kez tüketilir.
     */
    private boolean retryStillWithoutRaw(int token) {
        if (token != cameraSession || !captureInFlight
                || token != pendingCaptureToken) {
            return false;
        }
        CameraDevice dev = device;
        CameraCaptureSession currentSession = session;
        ImageReader currentJpegReader = jpegReader;
        if (dev == null || currentSession == null || currentJpegReader == null) {
            return false;
        }
        FlashMode shotFlashMode;
        boolean torchShot;
        synchronized (burstLock) {
            shotFlashMode = burstFlashMode;
            torchShot = burstTorchShot;
        }
        // AUTO ve ON flaşta JPEG-only retry da precapture dizisinden geçer;
        // aksi halde flaş kareyle çakmayabilirdi.
        if ((shotFlashMode == FlashMode.AUTO || shotFlashMode == FlashMode.ON)
                && startFlashPrecapture(token, dev, currentSession,
                currentJpegReader, shotFlashMode)) {
            return true;
        }
        try {
            CaptureRequest request = buildStillRequest(dev, currentJpegReader,
                    shotFlashMode, false);
            int sequence = currentSession.capture(request,
                    captureCallbackFor(token), bgHandler);
            if (sequence >= 0) {
                torchOn = torchShot;
                return true;
            }
            Log.w(TAG, "JPEG-only retry capture() negatif sıra döndü: " + sequence);
        } catch (Exception e) {
            Log.w(TAG, "JPEG-only retry başlatılamadı", e);
        }
        return false;
    }

    private CameraCaptureSession.CaptureCallback captureCallbackFor(final int callbackToken) {
        return new CameraCaptureSession.CaptureCallback() {
            @Override
            public void onCaptureCompleted(
                    CameraCaptureSession captureSession,
                    CaptureRequest captureRequest,
                    TotalCaptureResult result) {
                // JPEG ImageReader üzerinden gelir; RAW bekleyeni varsa
                // sonuç buradan korelasyona girer (DngCreator girdisi).
                onRawCaptureResult(callbackToken, result);
            }

            @Override
            public void onCaptureFailed(
                    CameraCaptureSession captureSession,
                    CaptureRequest captureRequest,
                    CaptureFailure failure) {
                Log.w(TAG, "Çekim isteği başarısız: "
                        + (failure != null ? failure.getReason() : -1));
                failCapture(callbackToken);
            }

            @Override
            public void onCaptureSequenceAborted(
                    CameraCaptureSession captureSession, int sequence) {
                Log.w(TAG, "Çekim dizisi iptal edildi: " + sequence);
                failCapture(callbackToken);
            }
        };
    }

    private boolean isBurstActiveFor(int token) {
        if (token != pendingCaptureToken) return false;
        synchronized (burstLock) {
            return burstActive && !burstFinishing;
        }
    }

    private int burstFrameCount() {
        synchronized (burstLock) {
            return burstJpegs.size();
        }
    }

    private boolean isHardwareLevelFull() {
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return false;
        try {
            Integer level = chars.get(
                    CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
            return level != null
                    && level == CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL;
        } catch (Exception e) {
            Log.w(TAG, "Donanım seviyesi okunamadı", e);
            return false;
        }
    }

    /** Burst karesi geldi: biriktir, hedef dolmadıysa sıradaki kareyi iste. */
    private void onBurstJpeg(int token, byte[] jpeg) {
        if (token != cameraSession || !captureInFlight) return;
        neutralizeJpegOrientation(jpeg);
        boolean shouldFinish;
        synchronized (burstLock) {
            if (!burstActive || burstFinishing || token != pendingCaptureToken) return;
            burstJpegs.add(jpeg);
            shouldFinish = burstJpegs.size() >= burstWantedFrames
                    || SystemClock.uptimeMillis() - burstStartUptimeMs >= BURST_TARGET_MS;
        }
        if (shouldFinish) {
            finishBurst(token);
            return;
        }
        if (!issueNextBurstFrame(token)) {
            // Sıradaki kare başlatılamadı: eldekilerle bitir (tek kare dahil).
            failCapture(token);
        }
    }

    /** Aynı still ayarlarıyla sıradaki burst karesini ister. */
    private boolean issueNextBurstFrame(int token) {
        if (token != cameraSession || !captureInFlight
                || token != pendingCaptureToken) {
            return false;
        }
        CameraDevice dev = device;
        CameraCaptureSession currentSession = session;
        ImageReader currentJpegReader = jpegReader;
        if (dev == null || currentSession == null || currentJpegReader == null) {
            return false;
        }
        FlashMode shotFlashMode;
        boolean torchShot;
        synchronized (burstLock) {
            shotFlashMode = burstFlashMode;
            torchShot = burstTorchShot;
        }
        try {
            CaptureRequest request = buildStillRequest(dev, currentJpegReader,
                    shotFlashMode);
            int sequence = currentSession.capture(request,
                    captureCallbackFor(token), bgHandler);
            if (sequence >= 0) {
                torchOn = torchShot;
                return true;
            }
            Log.w(TAG, "Burst capture() negatif sıra döndü: " + sequence);
        } catch (Exception e) {
            Log.w(TAG, "Burst karesi başlatılamadı", e);
        }
        return false;
    }

    /**
     * Biriken karelerle burst'ü bitirir. Tek kare kaldıysa ham JPEG aynen
     * teslim edilir (sessiz tek kareye düşüş); hiç yoksa çağıran fail yoluna
     * düşer. Teslim sırası tek kare yoluyla aynıdır.
     */
    private void finishBurst(int token) {
        if (!captureInFlight || pendingCaptureToken != token) return;
        List<byte[]> frames;
        Listener captureListener = pendingListener;
        synchronized (burstLock) {
            if (!burstActive || burstFinishing) return;
            burstFinishing = true;
            frames = new ArrayList<>(burstJpegs);
        }
        if (frames.isEmpty()) {
            synchronized (burstLock) { burstFinishing = false; }
            failCapture(token);
            return;
        }
        if (captureListener == null) {
            clearPendingCapture(token);
            turnOffTorchForToken(token);
            startPreviewInternal();
            return;
        }
        byte[] deliver;
        if (frames.size() == 1) {
            deliver = frames.get(0);
        } else {
            deliver = mergeBurstJpegs(frames);
            if (deliver == null) {
                Log.w(TAG, "Burst birleştirilemedi; tek kareyle devam ediliyor");
                deliver = frames.get(0);
            }
        }
        clearPendingCapture(token);
        try {
            captureListener.onJpegCaptured(deliver, token);
        } finally {
            turnOffTorchForToken(token);
            startPreviewInternal();
        }
    }

    /**
     * JPEG baytlarını 64 satırlık bantlarda birleştirir: her kare
     * {@link BitmapRegionDecoder} ile bant bant açılır, satırlar
     * {@link BurstMerger#mergeRow} ile medyanlanır ve tek çıkış Bitmap'ine
     * yazılır. Tepe bellek: 1 çıkış Bitmap'i + kare başına 1 bant tamponu.
     *
     * @return birleştirilmiş JPEG veya birleştirme yapılamadıysa null
     */
    private byte[] mergeBurstJpegs(List<byte[]> frames) {
        BitmapRegionDecoder[] decoders = new BitmapRegionDecoder[frames.size()];
        Bitmap outBitmap = null;
        try {
            byte[] first = frames.get(0);
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(first, 0, first.length, bounds);
            int width = bounds.outWidth;
            int height = bounds.outHeight;
            if (width <= 0 || height <= 0) return null;

            int validDecoders = 0;
            for (int i = 0; i < frames.size(); i++) {
                byte[] frame = frames.get(i);
                try {
                    decoders[i] = BitmapRegionDecoder.newInstance(frame, 0, frame.length);
                } catch (IOException e) {
                    Log.w(TAG, "Burst bandı açılamadı (" + i + ")", e);
                    decoders[i] = null;
                }
                if (decoders[i] != null) validDecoders++;
            }
            if (validDecoders < 2) return null;

            outBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            int[][] mergeRows = new int[frames.size()][];
            int[] outRow = new int[width];
            int[] bandOut = new int[width * BURST_BAND_ROWS];

            for (int y = 0; y < height; y += BURST_BAND_ROWS) {
                int rows = Math.min(BURST_BAND_ROWS, height - y);
                int[][] bandFlats = new int[frames.size()][];
                for (int f = 0; f < frames.size(); f++) {
                    BitmapRegionDecoder decoder = decoders[f];
                    if (decoder == null) continue;
                    Bitmap region = null;
                    try {
                        region = decoder.decodeRegion(
                                new Rect(0, y, width, y + rows), null);
                        if (region == null || region.getWidth() != width
                                || region.getHeight() != rows) {
                            return null;
                        }
                        bandFlats[f] = new int[width * rows];
                        region.getPixels(bandFlats[f], 0, width, 0, 0, width, rows);
                    } finally {
                        if (region != null) region.recycle();
                    }
                }
                for (int r = 0; r < rows; r++) {
                    for (int f = 0; f < frames.size(); f++) {
                        if (bandFlats[f] == null) {
                            mergeRows[f] = null;
                        } else {
                            if (mergeRows[f] == null || mergeRows[f].length != width) {
                                mergeRows[f] = new int[width];
                            }
                            System.arraycopy(bandFlats[f], r * width,
                                    mergeRows[f], 0, width);
                        }
                    }
                    BurstMerger.mergeRow(mergeRows, frames.size(), width, outRow);
                    System.arraycopy(outRow, 0, bandOut, r * width, width);
                }
                outBitmap.setPixels(bandOut, 0, width, 0, y, width, rows);
            }

            int quality = jpegQuality;
            if (quality < 1) quality = 1;
            if (quality > 100) quality = 100;
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            if (!outBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)) {
                return null;
            }
            // Kaynak EXIF segmentini taşı ki ExifWriter (ShotProcessor) bunu
            // birleştirilmiş JPEG'den kopyalayabilsin.
            return insertExifApp1(baos.toByteArray(), first);
        } catch (Throwable t) {
            Log.w(TAG, "Burst birleştirme başarısız", t);
            return null;
        } finally {
            if (outBitmap != null) outBitmap.recycle();
            for (BitmapRegionDecoder decoder : decoders) {
                if (decoder != null) {
                    try { decoder.recycle(); } catch (Exception ignored) { }
                }
            }
        }
    }

    /** İlk kaynağın EXIF APP1 segmentini birleştirilmiş JPEG'in başına ekler. */
    private static byte[] insertExifApp1(byte[] merged, byte[] source) {
        if (merged == null || merged.length < 2 || source == null || source.length < 4) {
            return merged;
        }
        if ((merged[0] & 0xFF) != 0xFF || (merged[1] & 0xFF) != 0xD8) return merged;
        byte[] segment = extractExifApp1(source);
        if (segment == null) return merged;
        byte[] out = new byte[merged.length + segment.length];
        out[0] = merged[0];
        out[1] = merged[1];
        System.arraycopy(segment, 0, out, 2, segment.length);
        System.arraycopy(merged, 2, out, 2 + segment.length, merged.length - 2);
        return out;
    }

    /** Kaynak JPEG içindeki ilk Exif APP1 segmentini (işaretçi dahil) kopyalar. */
    private static byte[] extractExifApp1(byte[] jpeg) {
        if (jpeg.length < 4 || (jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) {
            return null;
        }
        int offset = 2;
        while (offset + 4 <= jpeg.length) {
            if ((jpeg[offset] & 0xFF) != 0xFF) return null;
            int marker = jpeg[offset + 1] & 0xFF;
            int markerOffset = offset;
            while (marker == 0xFF) {
                markerOffset++;
                if (markerOffset + 1 >= jpeg.length) return null;
                marker = jpeg[markerOffset + 1] & 0xFF;
            }
            offset = markerOffset;
            if (marker == 0xDA || marker == 0xD9) return null; // SOS / EOI
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                offset += 2;
                continue;
            }
            int segmentLength = ((jpeg[offset + 2] & 0xFF) << 8)
                    | (jpeg[offset + 3] & 0xFF);
            if (segmentLength < 2 || offset + 2 + segmentLength > jpeg.length) return null;
            if (marker == 0xE1) {
                int payload = offset + 4;
                int segmentEnd = offset + 2 + segmentLength;
                if (payload + 6 <= segmentEnd
                        && jpeg[payload] == 'E' && jpeg[payload + 1] == 'x'
                        && jpeg[payload + 2] == 'i' && jpeg[payload + 3] == 'f'
                        && jpeg[payload + 4] == 0 && jpeg[payload + 5] == 0) {
                    int copyLength = segmentEnd - offset;
                    byte[] segment = new byte[copyLength];
                    System.arraycopy(jpeg, offset, segment, 0, copyLength);
                    return segment;
                }
                // Exif olmayan APP1 (ör. XMP): sonraki segmente devam et.
            }
            offset += 2 + segmentLength;
        }
        return null;
    }

    private void clearBurstState() {
        removeBurstDeadline();
        synchronized (burstLock) {
            burstJpegs.clear();
            burstActive = false;
            burstFinishing = false;
            burstWantedFrames = 1;
            burstTorchShot = false;
            burstStartUptimeMs = 0L;
        }
    }

    /**
     * Çekim bitişinde TORCH'u söndürür (Legacy {@code finally} sırası).
     * Oturum değişmişse yeni oturumun durumuna dokunmaz. TORCH çekiminde
     * önizleme tekrarlı isteği çekim boyunca durdurulmadığı için LED ancak
     * tekrarlı istek FLASH_MODE_OFF ile tazelenerek söndürülür; seçili mod
     * hâlâ TORCH ise sonraki {@link #startPreviewInternal()} bunu yeniden açar
     * (Legacy {@code restoreTorchIfSelected}).
     */
    private void turnOffTorchForToken(int token) {
        if (token != cameraSession) return;
        boolean hadTorch = torchOn;
        torchOn = false;
        if (hadTorch) refreshRepeatingIfActive();
    }

    /**
     * Flaş yetenekleri: tüm kararlar cihazın gerçek özelliklerine dayanır.
     * Flaşsız (ör. çoğu ön) kamerada AUTO/ON/TORCH asla HAL'e yazılmaz.
     */
    private boolean hasFlashUnit() {
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return false;
        try {
            Boolean available = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            return available != null && available;
        } catch (Exception e) {
            Log.w(TAG, "Flaş donanımı okunamadı", e);
            return false;
        }
    }

    private int[] aeAvailableModes() {
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return null;
        try {
            return chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES);
        } catch (Exception e) {
            Log.w(TAG, "AE modları okunamadı", e);
            return null;
        }
    }

    /** AE modu açıkça listelenmiyorsa (veya liste okunamıyorsa) desteklenmez. */
    private boolean supportsAeMode(int aeMode) {
        int[] modes = aeAvailableModes();
        if (modes == null) return false;
        for (int mode : modes) {
            if (mode == aeMode) return true;
        }
        return false;
    }

    private boolean supportsAutoFlash() {
        return hasFlashUnit()
                && supportsAeMode(CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
    }

    private boolean supportsAlwaysFlash() {
        return hasFlashUnit()
                && supportsAeMode(CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
    }

    /** Tek kare flaş yedeği: flaş ünitesi + AE_ON ile FLASH_MODE_SINGLE. */
    private boolean supportsSingleFlash() {
        return hasFlashUnit() && supportsAeMode(CaptureRequest.CONTROL_AE_MODE_ON);
    }

    /** TORCH: flaş ünitesi + AE_ON (FLASH_MODE_TORCH ile birlikte). */
    private boolean isTorchSupported() {
        return hasFlashUnit() && supportsAeMode(CaptureRequest.CONTROL_AE_MODE_ON);
    }

    /**
     * Önizleme ve flaşsız çekimler için geçerli AE modu: açıkça desteklenen
     * ON, yoksa OFF, yoksa listenin ilki; liste okunamıyorsa güvenli OFF.
     */
    private int preferredAeMode() {
        int[] modes = aeAvailableModes();
        if (modes == null) return CaptureRequest.CONTROL_AE_MODE_OFF;
        for (int mode : modes) {
            if (mode == CaptureRequest.CONTROL_AE_MODE_ON) return mode;
        }
        for (int mode : modes) {
            if (mode == CaptureRequest.CONTROL_AE_MODE_OFF) return mode;
        }
        return modes.length > 0 ? modes[0] : CaptureRequest.CONTROL_AE_MODE_OFF;
    }

    /**
     * İstenen flaş modunu bu lens için güvenli/etkin moda çevirir.
     * Desteklenmeyen AUTO/ON/TORCH OFF'a düşer; OFF her zaman geçerlidir.
     */
    private FlashMode resolveEffectiveFlashMode(FlashMode mode) {
        if (mode == null) return FlashMode.OFF;
        switch (mode) {
            case AUTO:
                return supportsAutoFlash() ? FlashMode.AUTO : FlashMode.OFF;
            case ON:
                return (supportsAlwaysFlash() || supportsSingleFlash())
                        ? FlashMode.ON : FlashMode.OFF;
            case TORCH:
                return isTorchSupported() ? FlashMode.TORCH : FlashMode.OFF;
            case OFF:
            default:
                return FlashMode.OFF;
        }
    }

    private void clearPendingCapture(int token) {
        if (pendingCaptureToken == token) {
            cancelFlashPrecapture();
            pendingListener = null;
            captureInFlight = false;
            rawAttemptForPendingShot = false;
            rawJpegOnlyRetryDone = false;
            clearBurstState();
        }
        removeWatchdog();
    }

    private void postCaptureWatchdog(final int token) {
        Runnable watchdog = () -> failCapture(token);
        captureWatchdog = watchdog;
        Handler handler = bgHandler;
        if (handler != null) handler.postDelayed(watchdog, CAPTURE_WATCHDOG_MS);
    }

    private void removeWatchdog() {
        Runnable watchdog = captureWatchdog;
        captureWatchdog = null;
        Handler handler = bgHandler;
        if (watchdog != null && handler != null) {
            handler.removeCallbacks(watchdog);
        }
    }

    /**
     * Burst hedef süresi dolunca gelen karelerle bitirir (sessizce tek
     * kareye düşüş dahil). Hiç kare yoksa mevcut watchdog devreye girer.
     */
    private void postBurstDeadline(final int token) {
        Runnable deadline = () -> {
            if (isBurstActiveFor(token) && burstFrameCount() > 0) {
                finishBurst(token);
            }
        };
        burstDeadline = deadline;
        Handler handler = bgHandler;
        if (handler != null) handler.postDelayed(deadline, BURST_TARGET_MS);
    }

    private void removeBurstDeadline() {
        Runnable deadline = burstDeadline;
        burstDeadline = null;
        Handler handler = bgHandler;
        if (deadline != null && handler != null) {
            handler.removeCallbacks(deadline);
        }
    }

    /**
     * Teslim edilen JPEG'deki EXIF orientation etiketini 1'e (NORMAL) çeker.
     * Camera2 HAL'i pikseli {@code JPEG_ORIENTATION} ile döndürür; etiket
     * ayrıca yazılırsa izleyiciler ve {@code ExifWriter} kopyası ikinci kez
     * döndürür. Segment sınırları denetlenir; anlaşılmayan JPEG aynen kalır.
     */
    private static void neutralizeJpegOrientation(byte[] jpeg) {
        if (jpeg == null || jpeg.length < 4) return;
        if ((jpeg[0] & 0xFF) != 0xFF || (jpeg[1] & 0xFF) != 0xD8) return;
        int offset = 2;
        while (offset + 4 <= jpeg.length) {
            if ((jpeg[offset] & 0xFF) != 0xFF) return;
            int marker = jpeg[offset + 1] & 0xFF;
            int markerOffset = offset;
            while (marker == 0xFF) {
                markerOffset++;
                if (markerOffset + 1 >= jpeg.length) return;
                marker = jpeg[markerOffset + 1] & 0xFF;
            }
            offset = markerOffset;
            if (marker == 0xDA || marker == 0xD9) return; // SOS / EOI
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                offset += 2;
                continue;
            }
            int segmentLength = ((jpeg[offset + 2] & 0xFF) << 8)
                    | (jpeg[offset + 3] & 0xFF);
            if (segmentLength < 2 || offset + 2 + segmentLength > jpeg.length) return;
            if (marker == 0xE1) {
                int payload = offset + 4;
                int segmentEnd = offset + 2 + segmentLength;
                if (payload + 6 <= segmentEnd
                        && jpeg[payload] == 'E' && jpeg[payload + 1] == 'x'
                        && jpeg[payload + 2] == 'i' && jpeg[payload + 3] == 'f'
                        && jpeg[payload + 4] == 0 && jpeg[payload + 5] == 0) {
                    neutralizeExifOrientation(jpeg, payload + 6, segmentEnd);
                }
                return;
            }
            offset += 2 + segmentLength;
        }
    }

    private static void neutralizeExifOrientation(byte[] jpeg, int tiffStart, int segmentEnd) {
        if (tiffStart + 8 > segmentEnd) return;
        boolean littleEndian;
        if (jpeg[tiffStart] == 'I' && jpeg[tiffStart + 1] == 'I') {
            littleEndian = true;
        } else if (jpeg[tiffStart] == 'M' && jpeg[tiffStart + 1] == 'M') {
            littleEndian = false;
        } else {
            return;
        }
        if (readU16(jpeg, tiffStart + 2, littleEndian) != 42) return;
        long ifdOffset = readU32(jpeg, tiffStart + 4, littleEndian);
        long ifdPositionLong = (long) tiffStart + ifdOffset;
        if (ifdPositionLong < tiffStart || ifdPositionLong + 2 > segmentEnd
                || ifdPositionLong > Integer.MAX_VALUE) {
            return;
        }
        int ifdPosition = (int) ifdPositionLong;
        int count = readU16(jpeg, ifdPosition, littleEndian);
        for (int i = 0; i < count; i++) {
            int entry = ifdPosition + 2 + i * 12;
            if (entry + 12 > segmentEnd) return;
            if (readU16(jpeg, entry, littleEndian) != 0x0112) continue;
            int type = readU16(jpeg, entry + 2, littleEndian);
            long valueCount = readU32(jpeg, entry + 4, littleEndian);
            if (type == 3 && valueCount >= 1) { // SHORT
                writeU16(jpeg, entry + 8, 1, littleEndian);
            } else if (type == 4 && valueCount >= 1) { // LONG
                writeU32(jpeg, entry + 8, 1, littleEndian);
            }
            return;
        }
    }

    private static int readU16(byte[] data, int offset, boolean littleEndian) {
        int first = data[offset] & 0xFF;
        int second = data[offset + 1] & 0xFF;
        return littleEndian ? (second << 8) | first : (first << 8) | second;
    }

    private static long readU32(byte[] data, int offset, boolean littleEndian) {
        long b0 = data[offset] & 0xFFL;
        long b1 = data[offset + 1] & 0xFFL;
        long b2 = data[offset + 2] & 0xFFL;
        long b3 = data[offset + 3] & 0xFFL;
        return littleEndian
                ? (b3 << 24) | (b2 << 16) | (b1 << 8) | b0
                : (b0 << 24) | (b1 << 16) | (b2 << 8) | b3;
    }

    private static void writeU16(byte[] data, int offset, int value, boolean littleEndian) {
        if (littleEndian) {
            data[offset] = (byte) value;
            data[offset + 1] = (byte) (value >> 8);
        } else {
            data[offset] = (byte) (value >> 8);
            data[offset + 1] = (byte) value;
        }
    }

    private static void writeU32(byte[] data, int offset, long value, boolean littleEndian) {
        if (littleEndian) {
            data[offset] = (byte) value;
            data[offset + 1] = (byte) (value >> 8);
            data[offset + 2] = (byte) (value >> 16);
            data[offset + 3] = (byte) (value >> 24);
        } else {
            data[offset] = (byte) (value >> 24);
            data[offset + 1] = (byte) (value >> 16);
            data[offset + 2] = (byte) (value >> 8);
            data[offset + 3] = (byte) value;
        }
    }

    // ------------------------------------------------------------------
    // Flaş / zoom / oran / ayarlar
    // ------------------------------------------------------------------

    @Override
    public boolean setFlash(FlashMode mode) {
        if (mode == null) return false;
        // İstenen seçim saklanır; lens değişince yeniden değerlendirilir.
        flashMode = mode;
        if (device == null) {
            torchOn = false;
            return false;
        }
        FlashMode effective = resolveEffectiveFlashMode(mode);
        if (mode != FlashMode.OFF && effective != mode) {
            // Bu lens (ör. flaşsız ön kamera) modu desteklemiyor: isteği
            // uygulamadan güvenli OFF ile tekrarlı isteği tazele.
            torchOn = false;
            refreshRepeatingIfActive();
            return false;
        }
        if (effective == FlashMode.TORCH) {
            // Tekrarlı önizleme isteği AE_ON + FLASH_MODE_TORCH ile tazelenir;
            // vizör çalışmıyorsa startPreviewInternal() açar.
            torchOn = true;
            refreshRepeatingIfActive();
            return true;
        }
        torchOn = false;
        refreshRepeatingIfActive();
        return true;
    }

    @Override
    public List<FlashMode> getSupportedFlashModes() {
        if (device == null) return null;
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return null;
        Boolean available;
        try {
            available = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
        } catch (Exception e) {
            Log.w(TAG, "Flaş yetenekleri okunamadı", e);
            return null;
        }
        // Flaş donanımı yoksa (ör. ön kamera) destekli mod listesi boştur;
        // OFF arayüzde her zaman seçilebilir kalır.
        if (available == null || !available) return new ArrayList<>();
        List<FlashMode> out = new ArrayList<>();
        if (supportsAutoFlash()) out.add(FlashMode.AUTO);
        if (supportsAlwaysFlash() || supportsSingleFlash()) out.add(FlashMode.ON);
        out.add(FlashMode.OFF);
        // TORCH, FLASH_MODE_TORCH'un geçerli olduğu AE_ON ile çalışır.
        if (isTorchSupported()) out.add(FlashMode.TORCH);
        return out;
    }

    @Override
    public boolean setAspectRatio(SizeWH ratio) {
        if (ratio == null || ratio.width <= 0 || ratio.height <= 0) return false;
        if (device == null) {
            ratioWidth = ratio.width;
            ratioHeight = ratio.height;
            return true;
        }
        double ratioValue = SizeWH.aspectOf(ratio.width, ratio.height);
        List<SizeWH> jpegSizes = jpegSizesList();
        if (SizeChooser.pictureSizeFor(jpegSizes, ratioValue, orientationDegrees) == null
                && SizeChooser.pictureSizeFor(jpegSizes, ratioValue) == null) {
            return false;
        }
        if (listener != null) listener.onPreviewWillStop();
        boolean wasRunning = previewRunning;
        ratioWidth = ratio.width;
        ratioHeight = ratio.height;
        pendingLevelIndex = -1;
        pendingPlanKey = null;
        int result = createSessionWithFallback();
        if (result == SESSION_RESULT_FAILED) return false;
        if (result == SESSION_RESULT_CONFIGURED && wasRunning) startPreviewInternal();
        return true;
    }

    @Override
    public SizeWH getAspectRatio() {
        return new SizeWH(ratioWidth, ratioHeight);
    }

    @Override
    public List<SizeWH> getSupportedAspectRatios() {
        List<SizeWH> out = new ArrayList<>();
        if (device == null) return out;
        List<SizeWH> jpegSizes = jpegSizesList();
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            if (SizeChooser.pictureSizeFor(jpegSizes, ratio.value) != null) {
                out.add(new SizeWH(ratio.width, ratio.height));
            }
        }
        return out;
    }

    @Override
    public SizeWH getPictureSize() {
        return currentPictureSize;
    }

    @Override
    public SizeWH getPreviewSize() {
        return currentPreviewSize;
    }

    @Override
    public float setZoom(float ratio) {
        if (device == null || ratio <= 0f || Float.isNaN(ratio)) return -1f;
        float max = getMaxZoom();
        if (max <= 1.001f) return -1f;
        float target = ratio;
        if (target < 1f) target = 1f;
        if (target > max) target = max;
        zoomRatio = target;
        refreshRepeatingIfActive();
        return target;
    }

    @Override
    public float getZoom() {
        return zoomRatio;
    }

    @Override
    public float getMaxZoom() {
        return device == null ? 1f : maxZoomRatioValue;
    }

    @Override
    public boolean isZoomSupported() {
        return device != null && maxZoomRatioValue > 1.001f;
    }

    @Override
    public boolean setJpegQuality(int quality) {
        jpegQuality = quality;
        // Çekim isteğinde uygulanır; oturum yeniden kurmaya gerek yoktur.
        return true;
    }

    @Override
    public boolean setShutterSoundEnabled(boolean enabled) {
        shutterSoundEnabled = enabled;
        // Camera2'de genel deklanşör sesi API'si yoktur: saklanır, no-op.
        return true;
    }

    // ------------------------------------------------------------------
    // Durum / yön
    // ------------------------------------------------------------------

    @Override
    public int getSessionToken() {
        return cameraSession;
    }

    @Override
    public boolean isOpen() {
        return device != null;
    }

    @Override
    public boolean isPreviewRunning() {
        return previewRunning;
    }

    @Override
    public int getOrientationDegrees() {
        return orientationDegrees;
    }

    @Override
    public boolean setOrientationDegrees(int degrees) {
        if (!CameraController.isValidOrientationDegrees(degrees)) return false;
        if (degrees == orientationDegrees) return true;
        orientationDegrees = degrees;
        if (device == null) return true; // saklanır; açılış/kurulumda uygulanır
        if (captureInFlight) {
            // Aktif çekimde vizör durdurulmaz (legacy ile aynı).
            return true;
        }
        boolean wasRunning = previewRunning;
        if (listener != null) listener.onPreviewWillStop();
        pendingLevelIndex = -1;
        pendingPlanKey = null;
        int result = createSessionWithFallback();
        if (result == SESSION_RESULT_CONFIGURED && wasRunning) startPreviewInternal();
        return true;
    }

    @Override
    public int getDisplayOrientation() {
        return orientationDegrees;
    }

    // ------------------------------------------------------------------
    // Yardımcılar
    // ------------------------------------------------------------------

    private Handler ensureBgHandler() {
        synchronized (this) {
            // shutdownBgThread() alanları null'ladığı için, quitSafely()
            // sonrası thread henüz ölmeden yeniden açılsa bile ölen
            // looper yeniden kullanılmaz; taze thread kurulur.
            if (bgThread == null || !bgThread.isAlive()) {
                bgThread = new HandlerThread("lofi-camera2");
                bgThread.start();
                bgHandler = new Handler(bgThread.getLooper());
            }
            return bgHandler;
        }
    }

    /**
     * Arka plan thread'ini nihai kapanışta kapatır. Alanlar önce (kilit
     * altında) null'lanır ki sonradan gelen işler kapatılmış thread'e
     * {@code Handler.post} yapmasın; {@code quitSafely()} kuyruktaki
     * mevcut geri çağrıları drenaj edip thread'i bitirir. İdempotenttir:
     * thread hiç açılmadıysa veya zaten kapatıldıysa no-op. Join yok;
     * UI thread'ini bloklamaz, geri çağrı thread'iyle kilitlenmez.
     */
    private void shutdownBgThread() {
        HandlerThread threadToQuit;
        synchronized (this) {
            threadToQuit = bgThread;
            bgThread = null;
            bgHandler = null;
        }
        if (threadToQuit != null) {
            try { threadToQuit.quitSafely(); } catch (Exception ignored) { }
        }
    }

    private static boolean awaitLatch(CountDownLatch latch, long timeoutMs) {
        try {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
