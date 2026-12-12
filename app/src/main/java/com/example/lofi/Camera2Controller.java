package com.example.lofi;

import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.SurfaceHolder;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * {@link CameraController} sözleşmesinin Camera2 uygulaması (Aşama 1).
 *
 * <p>Legacy denetleyiciyle yan yana durur; varsayılan yol hâlâ legacy'dir
 * ({@code MainActivity.USE_CAMERA2}). Bu sınıf hiçbir UI/bağımlılık eklemez:
 * {@link CameraManager} ile açılır, {@code YUV_420_888} ImageReader kareleri
 * paketlenmiş NV21'e çevrilip {@link Listener#onPreviewFrame} ile verilir,
 * JPEG ImageReader çıktısı {@link Listener#onJpegCaptured} ile
 * {@code ShotProcessor}'a aynen gider.</p>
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
 *       sabit boyuta alınır (SurfaceView dönüşümünün Camera2 karşılığı).</li>
 *   <li>HAL pikseli döndürürken EXIF orientation etiketi de yazabildiği için
 *       teslim edilen JPEG'de etiket 1'e (NORMAL) çekilir; çift dönüş ve
 *       {@code ExifWriter} kopyasıyla ikinci dönüş engellenir.</li>
 *   <li>Oturum, yüzey + JPEG + YUV birleşimi LEGACY cihazlarda reddedilirse
 *       giderek basitleşen basamaklarla yeniden denenir.</li>
 *   <li>TORCH (Aşama 2): {@code FLASH_INFO_AVAILABLE} true ve desteklenen
 *       AE modlarında {@code CONTROL_AE_MODE_ON} varsa destek listesine girer;
 *       vizörde sürekli yanar, still capture'da {@code FLASH_MODE_TORCH} kalır,
 *       JPEG/başarısızlık bitişinde söner ve vizör yeniden başlayınca seçili
 *       ise geri açılır (Legacy ile aynı sıra). TORCH durumunda AE precapture
 *       tetiklemesi yapılmaz. Deklanşör sesi Camera2'de genel API ile
 *       ayarlanamadığı için yalnızca saklanır.</li>
 * </ul>
 *
 * <p>Cihaz testi olmadan özellikle vizör dönüşü, takaslı yüzey boyutu ve
 * oturum basamakları doğrulanmış sayılmaz.</p>
 */
final class Camera2Controller implements CameraController {

    private static final String TAG = "LofiCam2";
    private static final long OPEN_TIMEOUT_MS = 3000L;
    private static final long SESSION_TIMEOUT_MS = 2000L;
    private static final long CAPTURE_WATCHDOG_MS = 6000L;
    /** Önizleme filtresi için YUV okuyucu uzun kenar üst sınırı (piksel). */
    private static final int MAX_YUV_READER_SIDE = 768;

    private final Context context;
    private final Object sessionLock = new Object();

    private HandlerThread bgThread;
    private Handler bgHandler;

    private volatile CameraDevice device;
    private volatile CameraCaptureSession session;
    private volatile ImageReader jpegReader;
    private volatile ImageReader yuvReader;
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
    private volatile Runnable captureWatchdog;
    /** Yalnızca kamera arka plan iş parçacığından dokunulur. */
    private byte[] previewNv21;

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
        // Oturum numarasını önce artır; eski geri çağrılar yeni oturuma
        // ait görünmesin (legacy ile aynı sıra).
        cameraSession++;
        previewRunning = false;
        repeatingActive = false;
        captureInFlight = false;
        torchOn = false;
        pendingListener = null;
        removeWatchdog();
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
        maxZoomRatioValue = 1f;
        afModeToUse = -1;
        // holder/listener bilinçli olarak korunur: selectLens() legacy gibi
        // release() sonrası aynı değerlerle yeniden açar.
    }

    @Override
    public boolean configure(Config config) {
        if (config == null) return false;
        storeConfig(config);
        if (device == null) return true;
        boolean wasRunning = previewRunning;
        boolean ok = createSessionWithFallback();
        if (ok && wasRunning) startPreviewInternal();
        return ok;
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
                    try { cameraDevice.close(); } catch (Exception ignored) { }
                    errorDetail.compareAndSet(null, "Kamera bağlantısı koptu");
                    latch.countDown();
                }

                @Override
                public void onError(CameraDevice cameraDevice, int error) {
                    try { cameraDevice.close(); } catch (Exception ignored) { }
                    errorDetail.compareAndSet(null, "Kamera açılış hatası: " + error);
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
            currentLensId = ids.indexOf(targetId);
            cameraSession++;
            zoomRatio = 1f;

            boolean configured = createSessionWithFallback();
            if (configured) startPreviewInternal();
            // Vizör kurulamasa bile kamera açıldıysa legacy gibi true döner;
            // boyutlar createSessionWithFallback içinde zaten seçilmiştir.
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Kamera açılamadı", e);
            releaseBrokenCamera();
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            if (listener != null) listener.onCameraError(detail);
            return false;
        }
    }

    private void releaseBrokenCamera() {
        cameraSession++;
        previewRunning = false;
        repeatingActive = false;
        captureInFlight = false;
        torchOn = false;
        pendingListener = null;
        removeWatchdog();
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
        maxZoomRatioValue = 1f;
        afModeToUse = -1;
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
            Integer facing = manager.getCameraCharacteristics(cameraId)
                    .get(CameraCharacteristics.LENS_FACING);
            if (facing != null
                    && facing == CameraCharacteristics.LENS_FACING_FRONT) {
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
        if (ids.isEmpty()) return null;
        if (requestedIndex >= 0 && requestedIndex < ids.size()) {
            return ids.get(requestedIndex);
        }
        // -1 (veya aralık dışı): ilk arka kamera, yoksa ilk kamera.
        for (String id : ids) {
            if (facingOf(manager, id) == LensInfo.FACING_BACK) return id;
        }
        return ids.get(0);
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
        release();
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

    private SizeWH chooseYuvReaderSize(List<SizeWH> yuvSizes, double ratioValue) {
        if (yuvSizes == null || yuvSizes.isEmpty()) return null;
        SizeWH oriented = SizeChooser.previewSizeFor(
                yuvSizes, ratioValue, orientationDegrees);
        if (oriented == null) oriented = SizeChooser.previewSizeFor(yuvSizes, ratioValue);
        if (oriented != null
                && Math.max(oriented.width, oriented.height) <= MAX_YUV_READER_SIDE) {
            return oriented;
        }
        // Filtre görüntüsü küçük yeter; gereksiz büyük okuyucu dönüşüm
        // maliyetini artırır. Orana yakın, sınır altı en büyük boyut seçilir.
        SizeWH best = null;
        long bestPixels = -1;
        for (SizeWH size : yuvSizes) {
            if (size == null) continue;
            if (Math.max(size.width, size.height) > MAX_YUV_READER_SIDE) continue;
            if (!SizeChooser.matchesAspect(size.width, size.height, ratioValue, 0.10)) {
                continue;
            }
            if (size.pixels() > bestPixels) {
                best = size;
                bestPixels = size.pixels();
            }
        }
        return best != null ? best : oriented;
    }

    private static void addLevel(List<int[]> levels, int useJpeg, int useYuv, int swap) {
        for (int[] level : levels) {
            if (level[0] == useJpeg && level[1] == useYuv && level[2] == swap) return;
        }
        levels.add(new int[]{useJpeg, useYuv, swap});
    }

    /**
     * Boyutları seçer ve ilk kurulan basamakta durarak oturum kurar.
     * Basamaklar: yüzey+JPEG+YUV (takaslı yüzey), aynı birleşim takassız
     * yüzey, yüzey+JPEG, yalnızca yüzey.
     *
     * @return bir oturum kurulduysa true
     */
    private boolean createSessionWithFallback() {
        List<SizeWH> jpegSizes = new ArrayList<>();
        List<SizeWH> yuvSizes = new ArrayList<>();
        List<SizeWH> surfaceSizes = new ArrayList<>();
        CameraCharacteristics chars = currentCharacteristics;
        try {
            if (chars != null) {
                StreamConfigurationMap map = chars.get(
                        CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
                if (map != null) {
                    jpegSizes = toSizeWHList(map.getOutputSizes(ImageFormat.JPEG));
                    yuvSizes = toSizeWHList(
                            map.getOutputSizes(ImageFormat.YUV_420_888));
                    surfaceSizes = toSizeWHList(map.getOutputSizes(Surface.class));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Çıkış boyutları okunamadı", e);
        }
        jpegSizesCache = jpegSizes;

        double ratioValue = SizeWH.aspectOf(ratioWidth, ratioHeight);
        if (ratioValue <= 0) ratioValue = 4.0 / 3.0;

        SizeWH picture = SizeChooser.pictureSizeFor(
                jpegSizes, ratioValue, orientationDegrees);
        if (picture == null) picture = SizeChooser.choosePictureSize(jpegSizes);

        List<SizeWH> displayCandidates = !surfaceSizes.isEmpty()
                ? surfaceSizes : yuvSizes;
        SizeWH preview = SizeChooser.previewSizeFor(
                displayCandidates, ratioValue, orientationDegrees);
        if (preview == null) {
            preview = SizeChooser.choosePreviewSize(
                    displayCandidates, ratioValue, orientationDegrees);
        }
        if (preview == null) preview = SizeChooser.choosePreviewSize(
                displayCandidates, ratioValue);

        SizeWH yuvReaderSize = chooseYuvReaderSize(yuvSizes, ratioValue);

        // Boyutlar basamak sonucundan bağımsız seçilmiştir; legacy de
        // vizör başlayamasa bile parametre boyutlarını bildirir.
        currentPictureSize = picture;
        currentPreviewSize = preview;

        boolean rotated = SizeChooser.isRotatedOrientation(orientationDegrees);
        List<int[]> levels = new ArrayList<>();
        addLevel(levels, picture != null ? 1 : 0, yuvReaderSize != null ? 1 : 0,
                rotated ? 1 : 0);
        addLevel(levels, picture != null ? 1 : 0, yuvReaderSize != null ? 1 : 0, 0);
        addLevel(levels, picture != null ? 1 : 0, 0, 0);
        addLevel(levels, 0, 0, 0);

        for (int[] level : levels) {
            if (tryCreateSession(level[0] == 1, level[1] == 1, level[2] == 1,
                    picture, preview, yuvReaderSize)) {
                return true;
            }
        }
        Log.w(TAG, "Hiçbir oturum basamağı kurulamadı");
        return false;
    }

    private boolean tryCreateSession(boolean useJpeg, boolean useYuv, boolean swapSurface,
                                     SizeWH picture, SizeWH preview, SizeWH yuvSize) {
        closeSessionAndReaders();
        CameraDevice dev = device;
        if (dev == null) return false;

        Surface previewSurface = previewSurface();
        if (previewSurface != null && preview != null) {
            int surfaceW = swapSurface ? preview.height : preview.width;
            int surfaceH = swapSurface ? preview.width : preview.height;
            try {
                if (holder != null) holder.setFixedSize(surfaceW, surfaceH);
            } catch (Exception e) {
                Log.w(TAG, "Vizör yüzeyi boyutu ayarlanamadı", e);
            }
        }

        final int creationToken = cameraSession;
        ImageReader newJpegReader = null;
        ImageReader newYuvReader = null;
        try {
            if (useJpeg && picture != null) {
                newJpegReader = ImageReader.newInstance(
                        picture.width, picture.height, ImageFormat.JPEG, 1);
                newJpegReader.setOnImageAvailableListener(
                        jpegListenerFor(newJpegReader), bgHandler);
                jpegReader = newJpegReader;
            }
            if (useYuv && yuvSize != null) {
                newYuvReader = ImageReader.newInstance(
                        yuvSize.width, yuvSize.height, ImageFormat.YUV_420_888, 2);
                final ImageReader reader = newYuvReader;
                newYuvReader.setOnImageAvailableListener(imageReader -> {
                    Image image = null;
                    try {
                        image = imageReader.acquireLatestImage();
                        if (image != null) {
                            onYuvImage(reader, image, creationToken);
                        }
                    } catch (Exception e) {
                        Log.w(TAG, "Önizleme karesi alınamadı", e);
                    } finally {
                        closeImageQuietly(image);
                    }
                }, bgHandler);
                yuvReader = newYuvReader;
            }
        } catch (Exception e) {
            Log.w(TAG, "ImageReader kurulamadı", e);
            closeReaderQuietly(newJpegReader);
            if (jpegReader == newJpegReader) jpegReader = null;
            closeReaderQuietly(newYuvReader);
            if (yuvReader == newYuvReader) yuvReader = null;
            return false;
        }

        List<Surface> outputs = new ArrayList<>();
        if (previewSurface != null) outputs.add(previewSurface);
        if (newJpegReader != null) outputs.add(newJpegReader.getSurface());
        if (newYuvReader != null) outputs.add(newYuvReader.getSurface());
        if (outputs.isEmpty()) {
            closeSessionAndReaders();
            return false;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicBoolean abandoned = new AtomicBoolean(false);
        final AtomicBoolean configured = new AtomicBoolean(false);
        CameraCaptureSession.StateCallback callback =
                new CameraCaptureSession.StateCallback() {
                    @Override
                    public void onConfigured(CameraCaptureSession newSession) {
                        if (abandoned.get()) {
                            try { newSession.close(); } catch (Exception ignored) { }
                            latch.countDown();
                            return;
                        }
                        synchronized (sessionLock) {
                            session = newSession;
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
        ImageReader oldYuv;
        synchronized (sessionLock) {
            oldSession = session;
            session = null;
            oldJpeg = jpegReader;
            jpegReader = null;
            oldYuv = yuvReader;
            yuvReader = null;
            repeatingActive = false;
            previewRunning = false;
            // Oturum kapanınca TORCH fiziksel olarak söner; seçim korunur,
            // sonraki startPreviewInternal() yeniden açar.
            torchOn = false;
        }
        if (oldYuv != null) {
            try { oldYuv.setOnImageAvailableListener(null, null); }
            catch (Exception ignored) { }
        }
        if (oldJpeg != null) {
            try { oldJpeg.setOnImageAvailableListener(null, null); }
            catch (Exception ignored) { }
        }
        if (oldSession != null) {
            try { oldSession.stopRepeating(); } catch (Exception ignored) { }
            try { oldSession.close(); } catch (Exception ignored) { }
        }
        closeReaderQuietly(oldJpeg);
        closeReaderQuietly(oldYuv);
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
        synchronized (sessionLock) {
            CameraDevice dev = device;
            CameraCaptureSession currentSession = session;
            if (dev == null || currentSession == null) {
                previewRunning = false;
                return false;
            }
            if (repeatingActive && previewRunning) return true;
            if (previewSurface() == null && yuvReader == null) {
                previewRunning = false;
                torchOn = false;
                return false;
            }
            // Legacy restoreTorchIfSelected ile aynı: vizör başlarken TORCH
            // seçiliyse (ve destekleniyorsa) geri açılır.
            torchOn = flashMode == FlashMode.TORCH && isTorchSupported();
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
        if (previewSurface != null) builder.addTarget(previewSurface);
        ImageReader currentYuvReader = yuvReader;
        if (currentYuvReader != null) builder.addTarget(currentYuvReader.getSurface());
        applyCommonRequestSettings(builder, false, flashMode);
        return builder.build();
    }

    private CaptureRequest buildStillRequest(CameraDevice dev, ImageReader targetReader,
                                             FlashMode effectiveFlashMode)
            throws CameraAccessException {
        CaptureRequest.Builder builder = dev.createCaptureRequest(
                CameraDevice.TEMPLATE_STILL_CAPTURE);
        builder.addTarget(targetReader.getSurface());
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

    private void applyCommonRequestSettings(CaptureRequest.Builder builder, boolean still,
                                            FlashMode effectiveFlashMode) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        if (afModeToUse >= 0) {
            builder.set(CaptureRequest.CONTROL_AF_MODE, afModeToUse);
        }
        FlashMode mode = effectiveFlashMode != null ? effectiveFlashMode : flashMode;
        if (!still) {
            if (mode == FlashMode.TORCH && torchOn && isTorchSupported()) {
                // El feneri: önizlemede sürekli yanar; AE precapture yok.
                builder.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON);
                builder.set(CaptureRequest.FLASH_MODE,
                        CaptureRequest.FLASH_MODE_TORCH);
            } else {
                // Diğer modlarda önizlemede flaş yakılmaz.
                builder.set(CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON);
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
            }
        } else if (mode == FlashMode.AUTO) {
            builder.set(CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH);
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
        } else if (mode == FlashMode.ON) {
            builder.set(CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_SINGLE);
            builder.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER,
                    CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
        } else if (mode == FlashMode.TORCH && isTorchSupported()) {
            // Still capture'da TORCH kalır; precapture tetiklemesi yapılmaz.
            builder.set(CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.FLASH_MODE,
                    CaptureRequest.FLASH_MODE_TORCH);
        } else {
            // OFF veya desteklenmeyen TORCH kapalı flaşla çekilir.
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF);
        }
        Rect crop = computeCropRegion();
        if (crop != null) {
            builder.set(CaptureRequest.SCALER_CROP_REGION, crop);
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
    // Önizleme kareleri: YUV_420_888 -> paketlenmiş NV21
    // ------------------------------------------------------------------

    private void onYuvImage(ImageReader reader, Image image, int creationToken) {
        if (reader != yuvReader) return;
        if (creationToken != cameraSession || !previewRunning) return;
        Listener currentListener = listener;
        if (currentListener == null) return;
        int width = image.getWidth();
        int height = image.getHeight();
        if (width <= 0 || height <= 0) return;
        byte[] nv21 = convertYuvToNv21(image, width, height);
        if (nv21 == null) return;
        if (creationToken != cameraSession || !previewRunning) return;
        currentListener.onPreviewFrame(nv21, width, height);
    }

    /**
     * YUV_420_888 düzlemlerini (değişken satır/piksel adımıyla) sıkışık
     * NV21'e (Y düzlemi + V,U aralıklı kroma) çevirir. Dönen tampon
     * denetleyicide yeniden kullanılır; dinleyici senkron okur.
     */
    private byte[] convertYuvToNv21(Image image, int width, int height) {
        try {
            Image.Plane[] planes = image.getPlanes();
            if (planes == null || planes.length != 3) return null;
            int chromaWidth = (width + 1) / 2;
            int chromaHeight = (height + 1) / 2;
            int needed = width * height + chromaWidth * chromaHeight * 2;
            byte[] out = previewNv21;
            if (out == null || out.length != needed) {
                out = new byte[needed];
                previewNv21 = out;
            }

            Image.Plane yPlane = planes[0];
            ByteBuffer yBuffer = yPlane.getBuffer();
            int yRowStride = yPlane.getRowStride();
            int yPixelStride = yPlane.getPixelStride();
            for (int y = 0; y < height; y++) {
                int srcRow = y * yRowStride;
                int dstRow = y * width;
                if (yPixelStride == 1 && yRowStride == width
                        && yBuffer.remaining() >= (y + 1) * width) {
                    // Hızlı yol: satır satır toplu kopya.
                    ByteBuffer row = yBuffer.duplicate();
                    row.position(srcRow);
                    row.get(out, dstRow, width);
                } else {
                    for (int x = 0; x < width; x++) {
                        out[dstRow + x] = yBuffer.get(srcRow + x * yPixelStride);
                    }
                }
            }

            Image.Plane uPlane = planes[1];
            Image.Plane vPlane = planes[2];
            ByteBuffer uBuffer = uPlane.getBuffer();
            ByteBuffer vBuffer = vPlane.getBuffer();
            int uRowStride = uPlane.getRowStride();
            int uPixelStride = uPlane.getPixelStride();
            int vRowStride = vPlane.getRowStride();
            int vPixelStride = vPlane.getPixelStride();
            int chromaBase = width * height;
            int chromaRowBytes = chromaWidth * 2;
            for (int cy = 0; cy < chromaHeight; cy++) {
                int uSrcRow = cy * uRowStride;
                int vSrcRow = cy * vRowStride;
                int dstRow = chromaBase + cy * chromaRowBytes;
                for (int cx = 0; cx < chromaWidth; cx++) {
                    out[dstRow + cx * 2] = vBuffer.get(vSrcRow + cx * vPixelStride);
                    out[dstRow + cx * 2 + 1] = uBuffer.get(uSrcRow + cx * uPixelStride);
                }
            }
            return out;
        } catch (RuntimeException e) {
            Log.w(TAG, "YUV->NV21 dönüşümü başarısız", e);
            return null;
        }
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
        // Flaş modu çekim anında sabitlenir; still isteği bu anlık görüntüyü kullanır.
        final FlashMode shotFlashMode = flashMode;
        final boolean torchShot = shotFlashMode == FlashMode.TORCH && isTorchSupported();
        pendingCaptureToken = shotToken;
        pendingListener = captureListener;
        captureInFlight = true;
        postCaptureWatchdog(shotToken);

        for (int attempt = 0; attempt < 2; attempt++) {
            if (cameraSession != shotToken || device != dev
                    || session != currentSession || jpegReader != currentJpegReader) {
                clearPendingCapture(shotToken);
                turnOffTorchForToken(shotToken);
                return false;
            }
            try {
                if (!previewRunning) startPreviewInternal();
                synchronized (sessionLock) {
                    if (repeatingActive && session == currentSession) {
                        try { currentSession.stopRepeating(); }
                        catch (Exception ignored) { }
                        repeatingActive = false;
                    }
                    previewRunning = false;
                    // Tekrarlı istek durdu; TORCH bu arada fiziksel olarak söner.
                    // Still isteği aşağıda TORCH'u yeniden uygular.
                    torchOn = false;
                }
                CaptureRequest request = buildStillRequest(dev, currentJpegReader,
                        shotFlashMode);
                final int callbackToken = shotToken;
                CameraCaptureSession.CaptureCallback callback =
                        new CameraCaptureSession.CaptureCallback() {
                            @Override
                            public void onCaptureCompleted(
                                    CameraCaptureSession captureSession,
                                    CaptureRequest captureRequest,
                                    TotalCaptureResult result) {
                                // JPEG ImageReader üzerinden gelir.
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
                        };
                int sequence = currentSession.capture(request, callback, bgHandler);
                if (sequence >= 0) {
                    torchOn = torchShot;
                    return true;
                }
                Log.w(TAG, "capture() negatif sıra döndü: " + sequence);
            } catch (Exception e) {
                Log.w(TAG, "Çekim başlatılamadı (deneme " + (attempt + 1) + ")", e);
            }
            if (attempt == 0) {
                // Legacy gibi önizlemeyi yeniden kurup bir kez daha dene.
                startPreviewInternal();
            }
        }
        clearPendingCapture(shotToken);
        turnOffTorchForToken(shotToken);
        return false;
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
                if (jpeg == null || jpeg.length == 0) {
                    clearPendingCapture(token);
                    captureListener.onCaptureFailed(token);
                    // Legacy JPEG finally sırası: bildir -> TORCH'u söndür ->
                    // vizörü yeniden başlat (seçiliyse geri açılır).
                    turnOffTorchForToken(token);
                    startPreviewInternal();
                    return;
                }
                neutralizeJpegOrientation(jpeg);
                clearPendingCapture(token);
                captureListener.onJpegCaptured(jpeg, token);
                turnOffTorchForToken(token);
                startPreviewInternal();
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

    private void failCapture(int token) {
        if (!captureInFlight || pendingCaptureToken != token) return;
        Listener captureListener = pendingListener;
        clearPendingCapture(token);
        if (captureListener != null) captureListener.onCaptureFailed(token);
        turnOffTorchForToken(token);
        startPreviewInternal();
    }

    /**
     * Çekim bitişinde TORCH'u söndürür (Legacy {@code finally} sırası).
     * Oturum değişmişse yeni oturumun durumuna dokunmaz.
     */
    private void turnOffTorchForToken(int token) {
        if (token != cameraSession) return;
        torchOn = false;
    }

    /**
     * TORCH destekleniyor mu? Flaş ünitesi var ve AE {@code ON} modu
     * listeleniyorsa (veya AE listesi okunamıyorsa mevcut AUTO/ON
     * iyimserliğiyle) true. Karakteristikler yoksa/okunamazsa false.
     */
    private boolean isTorchSupported() {
        CameraCharacteristics chars = currentCharacteristics;
        if (chars == null) return false;
        try {
            Boolean available = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (available == null || !available) return false;
            int[] aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES);
            if (aeModes == null) return true;
            for (int aeMode : aeModes) {
                if (aeMode == CaptureRequest.CONTROL_AE_MODE_ON) return true;
            }
            return false;
        } catch (Exception e) {
            Log.w(TAG, "TORCH yeteneği okunamadı", e);
            return false;
        }
    }

    private void clearPendingCapture(int token) {
        if (pendingCaptureToken == token) {
            pendingListener = null;
            captureInFlight = false;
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
        flashMode = mode;
        if (device == null) {
            torchOn = false;
            return false;
        }
        if (mode == FlashMode.TORCH) {
            if (!isTorchSupported()) {
                torchOn = false;
                refreshRepeatingIfActive();
                return false;
            }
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
        try {
            Boolean available = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            if (available == null || !available) return new ArrayList<>();
            int[] aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES);
            List<FlashMode> out = new ArrayList<>();
            boolean hasAutoFlash = false;
            boolean hasAlwaysFlash = false;
            boolean hasAeOn = false;
            if (aeModes != null) {
                for (int aeMode : aeModes) {
                    if (aeMode == CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH) {
                        hasAutoFlash = true;
                    } else if (aeMode == CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH) {
                        hasAlwaysFlash = true;
                    } else if (aeMode == CaptureRequest.CONTROL_AE_MODE_ON) {
                        hasAeOn = true;
                    }
                }
            }
            if (hasAutoFlash || aeModes == null) out.add(FlashMode.AUTO);
            if (hasAlwaysFlash || aeModes == null) out.add(FlashMode.ON);
            out.add(FlashMode.OFF);
            // TORCH, FLASH_MODE_TORCH'un geçerli olduğu AE_ON ile çalışır.
            if (hasAeOn || aeModes == null) out.add(FlashMode.TORCH);
            return out;
        } catch (Exception e) {
            Log.w(TAG, "Flaş yetenekleri okunamadı", e);
            return null;
        }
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
        boolean ok = createSessionWithFallback();
        if (ok && wasRunning) startPreviewInternal();
        return ok;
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
        boolean ok = createSessionWithFallback();
        if (ok && wasRunning) startPreviewInternal();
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
            if (bgThread == null || !bgThread.isAlive()) {
                bgThread = new HandlerThread("lofi-camera2");
                bgThread.start();
                bgHandler = new Handler(bgThread.getLooper());
            }
            return bgHandler;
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
