package com.example.lofi;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.SurfaceHolder;

import java.util.ArrayList;
import java.util.List;

/**
 * {@link CameraController} sözleşmesinin legacy {@link Camera} uygulaması.
 *
 * <p>Bu sınıf eski {@code MainActivity} kamera donanımının birebir
 * taşınmış hâlidir: {@code Camera.open}, parametre kurulumu, NV21 tamponlu
 * önizleme geri çağrısı, {@code takePicture} (bir yeniden deneme ile),
 * flaş/torç, dijital zoom, lens ve oran seçimi, oturum belirteci ve boyut
 * senkronu. Görüntü yönü otomatik hesaplanmaz; {@link Config} veya
 * {@link #setOrientationDegrees(int)} ile gelen manuel 0/90/180/270 değeri
 * vizöre ve JPEG'e aynen uygulanır. Vizör dönüşünün tek noktası HAL'dir:
 * {@code setDisplayOrientation} önizleme yüzeyini döndürür, yüzeyin sabit
 * boyutu da görüntülenen (90/270'de takaslı) biçimi bildirir; UI yüzeyi
 * ayrıca döndürmez. {@code setRotation} yalnızca JPEG'e etikettir, vizöre
 * ikinci dönüş uygulamaz. Arayüz {@code Aşama 1} Camera2 uygulamasına
 * hazırdır.</p>
 *
 * <p>Yalnızca {@link CameraControls} yardımcıları (lens listesi, zoom,
 * flaş parametreleri) ve saf boyut seçimi ({@link SizeChooser}) kullanılır.</p>
 */
final class LegacyCameraController implements CameraController {

    private static final String TAG = "LofiLegacyCam";

    private final Context context;

    private volatile Camera camera;
    /** İstenen lens kimliği; -1 açılışta arka kameraya çözülür. */
    private int selectedLensId = -1;
    /** Açılan (çözümlenmiş) lens kimliği; bırakmada son değer korunur. */
    private int currentLensId = -1;
    /** startPreview() başarılıysa true; önizleme durdurulunca/bitince false. */
    private volatile boolean previewRunning;
    /**
     * Manuel görüntü yönü (0/90/180/270); açılışta {@code Config}'ten,
     * çalışma anında {@link #setOrientationDegrees(int)}'ten gelir.
     * Her vizör başlangıcında ve çekimde yeniden uygulanır.
     */
    private int orientationDegrees = CameraController.DEFAULT_ORIENTATION_DEGREES;
    /** takePicture başarıyla başladıysa true; JPEG geri çağrısında temizlenir. */
    private volatile boolean captureInFlight;
    /** Her kamera açılışında ve bırakmada artar. */
    private int cameraSession;

    private SurfaceHolder holder;
    private Listener listener;
    private byte[] frameBuffer;
    private int frameWidth;
    private int frameHeight;

    private CameraController.SizeWH currentPictureSize;
    private CameraController.SizeWH currentPreviewSize;
    /** Yüzeye bildirilen son sabit boyut; yinelenen surfaceChanged döngüsünü keser. */
    private int fixedSurfaceWidth;
    private int fixedSurfaceHeight;

    /** 1.0 = dijital zoom yok. */
    private float zoomRatio = 1f;
    private int ratioWidth = CameraControls.RATIO_4_3.width;
    private int ratioHeight = CameraControls.RATIO_4_3.height;
    private int jpegQuality = SettingsStore.DEFAULT_JPEG_QUALITY;
    private boolean shutterSoundEnabled = SettingsStore.DEFAULT_SHUTTER_SOUND_ENABLED;
    private FlashMode flashMode = FlashMode.AUTO;

    LegacyCameraController(Context context) {
        this.context = context.getApplicationContext();
    }

    // ------------------------------------------------------------------
    // Açma / bırakma
    // ------------------------------------------------------------------

    @Override
    public boolean open(Config config, SurfaceHolder surfaceHolder, Listener listener) {
        if (camera != null) return true;
        if (config == null) return false;
        storeConfig(config);
        if (holder != surfaceHolder) {
            fixedSurfaceWidth = 0;
            fixedSurfaceHeight = 0;
        }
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
        // Oturum numarasını artır; eski yakalama geri çağrıları yeni oturuma
        // ait görünmesin.
        cameraSession++;
        previewRunning = false;
        captureInFlight = false;
        Camera cam = camera;
        camera = null;
        currentPreviewSize = null;
        currentPictureSize = null;
        fixedSurfaceWidth = 0;
        fixedSurfaceHeight = 0;
        if (cam != null) {
            // El feneri açık kaldıysa serbest bırakmadan önce söndür.
            turnOffTorch(cam);
            try { cam.stopPreview(); } catch (Exception ignored) { }
            try { cam.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
            try { cam.setPreviewCallback(null); } catch (Exception ignored) { }
            try { cam.release(); } catch (Exception ignored) { }
        }
    }

    @Override
    public boolean configure(Config config) {
        if (config == null) return false;
        storeConfig(config);
        Camera cam = camera;
        if (cam == null) return true;
        applyShutterSound(cam);
        configureCamera(cam);
        syncCurrentSizes();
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
    }

    private boolean openInternal() {
        try {
            if (selectedLensId < 0) selectedLensId = findBackCamera();
            Camera opened = selectedLensId >= 0
                    ? Camera.open(selectedLensId) : Camera.open();
            if (opened == null) {
                if (listener != null) listener.onCameraError(null);
                return false;
            }

            camera = opened;
            currentLensId = selectedLensId;
            cameraSession++;
            zoomRatio = 1f;
            applyShutterSound(opened);
            configureCamera(opened);
            syncCurrentSizes();
            startPreviewInternal();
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
        captureInFlight = false;
        Camera broken = camera;
        camera = null;
        if (broken != null) {
            turnOffTorch(broken);
            try { broken.release(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------
    // Parametre kurulumu
    // ------------------------------------------------------------------

    /**
     * Kamera parametrelerini uygular. Seçilen fotoğraf/önizleme boyutu cihaz
     * tarafından reddedilirse desteklenen boyutları 12 MP sınırıyla tek tek
     * dener; hiçbiri olmazsa kamera varsayılanlarıyla devam eder.
     */
    private void configureCamera(Camera cam) {
        // Yön otomatik hesaplanmaz; manuel değer vizöre ve JPEG'e aynen gider.
        // setDisplayOrientation yalnızca vizörü, setRotation yalnızca JPEG
        // etiketini etkiler; aynı görüntüye iki dönüş yapılmaz.
        int orientation = orientationDegrees;
        try {
            cam.setDisplayOrientation(orientation);
        } catch (RuntimeException e) {
            Log.w(TAG, "Görüntü yönü ayarlanamadı", e);
        }

        Camera.Parameters base;
        try {
            base = cam.getParameters();
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera parametreleri okunamadı", e);
            return;
        }

        List<Camera.Size> pictureSizes = null;
        List<Camera.Size> previewSizes = null;
        try { pictureSizes = base.getSupportedPictureSizes(); }
        catch (RuntimeException e) { Log.w(TAG, "Fotoğraf boyutları okunamadı", e); }
        try { previewSizes = base.getSupportedPreviewSizes(); }
        catch (RuntimeException e) { Log.w(TAG, "Önizleme boyutları okunamadı", e); }

        List<SizeWH> pictureWH = toSizeWHList(pictureSizes);
        List<SizeWH> previewWH = toSizeWHList(previewSizes);
        CameraControls.Ratio ratio = currentRatio();

        // Boyutlar yönle tutarlı seçilir (90/270'de takaslı görüntü oranı);
        // HAL'a listedeki boyutun kendisi verilir, takaslı hâli verilmez.
        SizeWH picture = SizeChooser.pictureSizeFor(pictureWH, ratio.value, orientation);
        if (picture == null) picture = SizeChooser.choosePictureSize(pictureWH);
        SizeWH previewSize = SizeChooser.previewSizeFor(previewWH, ratio.value, orientation);
        if (previewSize == null) {
            previewSize = SizeChooser.choosePreviewSize(
                    previewWH, targetPreviewRatio(ratio), orientation);
        }

        if (tryApplyParameters(cam, base, picture, previewSize, orientation)) return;

        // İlk kombinasyon reddedildi: fotoğraf boyutları yönle tutarlı sırada
        // denenir (önce görüntülenen oranı hedefe uyanlar, 12 MP kuralıyla);
        // listedeki orijinal boyutlar verilir, takaslı hâlleri verilmez.
        // Vizör boyutu her denemede korunur; aksi hâlde cihazın küçük
        // varsayılan önizleme boyutu kalır ve görüntü piksellenir.
        if (pictureWH != null) {
            List<SizeWH> rankedPictures = SizeChooser.rankedPictureSizes(
                    pictureWH, ratio.value, orientation);
            for (SizeWH size : rankedPictures) {
                if (size == null) continue;
                if (size.pixels() > 12000000L) continue;
                if (picture != null && size.width == picture.width
                        && size.height == picture.height) {
                    continue; // zaten denendi
                }
                Camera.Parameters candidate;
                try {
                    candidate = cam.getParameters();
                } catch (RuntimeException e) {
                    continue;
                }
                if (tryApplyParameters(cam, candidate, size, previewSize, orientation)) return;
            }
            // Seçili vizör boyutuyla hiçbir fotoğraf boyutu kabul edilmediyse
            // vizör boyutunu değiştirmeden (cihaz varsayılanıyla) yeniden dene.
            for (SizeWH size : rankedPictures) {
                if (size == null) continue;
                if (size.pixels() > 12000000L) continue;
                Camera.Parameters candidate;
                try {
                    candidate = cam.getParameters();
                } catch (RuntimeException e) {
                    continue;
                }
                if (tryApplyParameters(cam, candidate, size, null, orientation)) return;
            }
        }

        // Son çare: önce seçili vizör boyutuyla, sonra kamera
        // varsayılanlarıyla devam et; yön her durumda uygulanır.
        SizeWH[] fallbackPreviews = { previewSize, null };
        for (SizeWH fallbackPreview : fallbackPreviews) {
            try {
                Camera.Parameters fallback = cam.getParameters();
                if (fallbackPreview != null) {
                    fallback.setPreviewSize(
                            fallbackPreview.width, fallbackPreview.height);
                }
                try {
                    fallback.setPreviewFormat(ImageFormat.NV21);
                } catch (RuntimeException e) {
                    Log.w(TAG, "Önizleme formatı ayarlanamadı", e);
                }
                applyFlashModeToParams(fallback);
                fallback.setJpegQuality(jpegQuality);
                fallback.setRotation(orientation);
                cam.setParameters(fallback);
                return;
            } catch (RuntimeException e) {
                Log.w(TAG, "Kamera varsayılan parametrelerle ayarlanamadı", e);
            }
        }
    }

    private boolean tryApplyParameters(Camera cam, Camera.Parameters params,
                                       SizeWH picture, SizeWH previewSize,
                                       int orientation) {
        try {
            if (previewSize != null) {
                params.setPreviewSize(previewSize.width, previewSize.height);
            }
            if (picture != null) {
                params.setPictureSize(picture.width, picture.height);
            }
            // Canlı film önizlemesi NV21 kareleri okur; desteklenmeyen bir
            // birleşimde setParameters aşağıdaki catch'e düşer.
            try {
                params.setPreviewFormat(ImageFormat.NV21);
            } catch (RuntimeException e) {
                Log.w(TAG, "Önizleme formatı ayarlanamadı", e);
            }
            applyFlashModeToParams(params);
            params.setJpegQuality(jpegQuality);
            List<String> focusModes = params.getSupportedFocusModes();
            if (focusModes != null
                    && focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            params.setRotation(orientation);
            cam.setParameters(params);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera parametreleri uygulanamadı", e);
            return false;
        }
    }

    private int findBackCamera() {
        int count = Camera.getNumberOfCameras();
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < count; i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return i;
        }
        return count > 0 ? 0 : -1;
    }

    private CameraControls.Ratio currentRatio() {
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            if (ratio.width == ratioWidth && ratio.height == ratioHeight) return ratio;
        }
        return new CameraControls.Ratio(ratioWidth, ratioHeight, 0);
    }

    private double targetPreviewRatio(CameraControls.Ratio ratio) {
        if (ratio != null) return ratio.value;
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        return (double) Math.max(metrics.widthPixels, metrics.heightPixels)
                / Math.max(1, Math.min(metrics.widthPixels, metrics.heightPixels));
    }

    private void applyShutterSound(Camera cam) {
        if (cam == null) return;
        try {
            cam.enableShutterSound(shutterSoundEnabled);
        } catch (RuntimeException e) {
            Log.w(TAG, "Deklanşör sesi ayarlanamadı", e);
        }
    }

    // ------------------------------------------------------------------
    // Flaş
    // ------------------------------------------------------------------

    /**
     * Seçili flaş modunu kamera parametrelerine iliştirir. El feneri burada
     * uygulanmaz; vizör başladıktan sonra {@link #restoreTorchIfSelected}
     * açar. Mod desteklenmiyorsa güvenli biçimde kapalıya düşer.
     *
     * @return seçili mod parametrelere yazıldıysa true
     */
    private boolean applyFlashModeToParams(Camera.Parameters params) {
        if (params == null || flashMode == FlashMode.TORCH) return false;
        String desired = CameraControls.flashParameterFor(flashMode.toSetting());
        try {
            List<String> supported = params.getSupportedFlashModes();
            if (supported == null) return false;
            if (supported.contains(desired)) {
                params.setFlashMode(desired);
                return true;
            }
            if (flashMode != FlashMode.OFF
                    && supported.contains(Camera.Parameters.FLASH_MODE_OFF)) {
                params.setFlashMode(Camera.Parameters.FLASH_MODE_OFF);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Flaş modu parametrelere uygulanamadı", e);
        }
        return false;
    }

    /** El feneri seçiliyse ve kamera henüz fenerde değilse torcu yeniden açar. */
    private void restoreTorchIfSelected(Camera cam) {
        if (cam == null || cam != camera) return;
        if (flashMode != FlashMode.TORCH) return;
        try {
            if (Camera.Parameters.FLASH_MODE_TORCH.equals(
                    cam.getParameters().getFlashMode())) {
                return;
            }
        } catch (RuntimeException e) {
            return;
        }
        CameraControls.setFlashMode(cam, Camera.Parameters.FLASH_MODE_TORCH);
    }

    /** El fenerini söndürür; HAL reddederse sessizce loglar. */
    private void turnOffTorch(Camera cam) {
        if (cam == null) return;
        try {
            Camera.Parameters params = cam.getParameters();
            if (!Camera.Parameters.FLASH_MODE_TORCH.equals(params.getFlashMode())) return;
            params.setFlashMode(Camera.Parameters.FLASH_MODE_OFF);
            cam.setParameters(params);
        } catch (RuntimeException e) {
            Log.w(TAG, "El feneri kapatılamadı", e);
        }
    }

    /**
     * Yüzeyin sabit boyutunu görüntülenen biçime bildirir (90/270'de takaslı).
     * {@code setDisplayOrientation} dönüşü ancak yüzey boyutu dönüşmüş
     * biçime uyarsa bazı HAL'lerde (örn. Xiaomi) devreye girer; boyut
     * bildirilmezse yatay tampon dikey yüzeye dönüşsüz yerleştirilir.
     * Aynı boyut ikinci kez bildirilmez; böylece surfaceChanged ->
     * startPreview döngüsü oluşmaz. Bu çağrı piksel döndürmez, HAL'a
     * beklenen yüzey geometrisini bildirir.
     */
    private void applyFixedSurfaceSize(CameraController.SizeWH previewSize) {
        SurfaceHolder currentHolder = holder;
        if (currentHolder == null || previewSize == null
                || previewSize.width <= 0 || previewSize.height <= 0) {
            return;
        }
        CameraController.SizeWH display =
                SizeChooser.displaySize(previewSize, orientationDegrees);
        if (display == null || display.width <= 0 || display.height <= 0) return;
        if (display.width == fixedSurfaceWidth
                && display.height == fixedSurfaceHeight) {
            return;
        }
        fixedSurfaceWidth = display.width;
        fixedSurfaceHeight = display.height;
        try {
            currentHolder.setFixedSize(display.width, display.height);
        } catch (RuntimeException e) {
            fixedSurfaceWidth = 0;
            fixedSurfaceHeight = 0;
            Log.w(TAG, "Vizör yüzeyi boyutu ayarlanamadı", e);
        }
    }

    /** JPEG yönünü ({@code setRotation}) açık kameraya yazar; vizör yönü başlangıçta uygulanır. */
    private void applyOrientationToCamera(Camera cam) {
        if (cam == null) return;
        try {
            Camera.Parameters params = cam.getParameters();
            params.setRotation(orientationDegrees);
            cam.setParameters(params);
        } catch (RuntimeException e) {
            Log.w(TAG, "JPEG yönü ayarlanamadı", e);
        }
    }

    @Override
    public boolean setFlash(FlashMode mode) {
        if (mode == null) return false;
        flashMode = mode;
        return CameraControls.setFlashMode(camera,
                CameraControls.flashParameterFor(mode.toSetting()));
    }

    @Override
    public List<FlashMode> getSupportedFlashModes() {
        List<String> supported = CameraControls.supportedFlashModes(camera);
        if (supported == null) return null;
        List<FlashMode> out = new ArrayList<>(supported.size());
        for (String mode : supported) {
            if (Camera.Parameters.FLASH_MODE_AUTO.equals(mode)) {
                out.add(FlashMode.AUTO);
            } else if (Camera.Parameters.FLASH_MODE_ON.equals(mode)) {
                out.add(FlashMode.ON);
            } else if (Camera.Parameters.FLASH_MODE_OFF.equals(mode)) {
                out.add(FlashMode.OFF);
            } else if (Camera.Parameters.FLASH_MODE_TORCH.equals(mode)) {
                out.add(FlashMode.TORCH);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Lens / oran / zoom / kalite
    // ------------------------------------------------------------------

    @Override
    public boolean selectLens(int lensId) {
        if (lensId == currentLensId && camera != null) return true;
        selectedLensId = lensId;
        release();
        zoomRatio = 1f;
        return openInternal();
    }

    @Override
    public int getCurrentLensId() {
        return currentLensId;
    }

    /**
     * Fotoğraf oranını uygular: önizlemeyi durdurur, desteklenen boyutları
     * seçer ve vizörü yeniden kurar. Kamera kapalıyken yalnızca tercihi saklar.
     */
    @Override
    public boolean setAspectRatio(SizeWH ratio) {
        if (ratio == null || ratio.width <= 0 || ratio.height <= 0) return false;
        Camera cam = camera;
        if (cam == null) {
            ratioWidth = ratio.width;
            ratioHeight = ratio.height;
            return true;
        }

        Camera.Parameters params;
        List<Camera.Size> pictureSizes;
        List<Camera.Size> previewSizes;
        try {
            params = cam.getParameters();
            pictureSizes = params.getSupportedPictureSizes();
            previewSizes = params.getSupportedPreviewSizes();
        } catch (RuntimeException e) {
            Log.w(TAG, "Oran için kamera parametreleri okunamadı", e);
            return false;
        }

        double ratioValue = SizeWH.aspectOf(ratio.width, ratio.height);
        SizeWH picture = SizeChooser.pictureSizeFor(
                toSizeWHList(pictureSizes), ratioValue, orientationDegrees);
        if (picture == null) return false;
        SizeWH previewSize = SizeChooser.previewSizeFor(
                toSizeWHList(previewSizes), ratioValue, orientationDegrees);
        if (previewSize == null) {
            previewSize = SizeChooser.choosePreviewSize(
                    toSizeWHList(previewSizes), ratioValue, orientationDegrees);
        }

        if (listener != null) listener.onPreviewWillStop();
        previewRunning = false;
        try { cam.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
        try { cam.stopPreview(); } catch (Exception ignored) { }
        try {
            if (previewSize != null) {
                params.setPreviewSize(previewSize.width, previewSize.height);
            }
            params.setPictureSize(picture.width, picture.height);
            params.setJpegQuality(jpegQuality);
            params.setRotation(orientationDegrees);
            cam.setParameters(params);
        } catch (RuntimeException e) {
            Log.w(TAG, "Oran uygulanamadı", e);
            startPreviewInternal();
            return false;
        }

        ratioWidth = ratio.width;
        ratioHeight = ratio.height;
        syncCurrentSizes();
        startPreviewInternal();
        return true;
    }

    @Override
    public SizeWH getAspectRatio() {
        return new SizeWH(ratioWidth, ratioHeight);
    }

    @Override
    public List<SizeWH> getSupportedAspectRatios() {
        List<SizeWH> out = new ArrayList<>();
        Camera cam = camera;
        if (cam == null) return out;
        List<Camera.Size> sizes;
        try {
            sizes = cam.getParameters().getSupportedPictureSizes();
        } catch (RuntimeException e) {
            Log.w(TAG, "Desteklenen oranlar okunamadı", e);
            return out;
        }
        List<SizeWH> supported = toSizeWHList(sizes);
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            if (SizeChooser.pictureSizeFor(supported, ratio.value) != null) {
                out.add(new SizeWH(ratio.width, ratio.height));
            }
        }
        return out;
    }

    /** Kamera parametrelerindeki gerçek boyutları okur. */
    private void syncCurrentSizes() {
        Camera cam = camera;
        if (cam == null) return;
        try {
            Camera.Parameters params = cam.getParameters();
            currentPreviewSize = fromSize(params.getPreviewSize());
            currentPictureSize = fromSize(params.getPictureSize());
            applyFixedSurfaceSize(currentPreviewSize);
            CameraControls.Ratio actual = CameraControls.ratioFor(params.getPictureSize());
            if (actual != null) {
                ratioWidth = actual.width;
                ratioHeight = actual.height;
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera boyutları okunamadı", e);
        }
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
        if (camera == null || ratio <= 0f) return -1f;
        float max = getMaxZoom();
        if (max <= 1.001f) return -1f;
        float target = ratio;
        if (target < 1f) target = 1f;
        if (target > max) target = max;
        float actual = CameraControls.setZoomRatio(camera, target);
        if (actual > 0f) zoomRatio = actual;
        return actual;
    }

    @Override
    public float getZoom() {
        return zoomRatio;
    }

    @Override
    public float getMaxZoom() {
        return CameraControls.maxZoomRatio(camera);
    }

    @Override
    public boolean isZoomSupported() {
        return CameraControls.isZoomSupported(camera);
    }

    @Override
    public boolean setJpegQuality(int quality) {
        jpegQuality = quality;
        Camera cam = camera;
        if (cam == null) return true;
        try {
            Camera.Parameters params = cam.getParameters();
            params.setJpegQuality(jpegQuality);
            cam.setParameters(params);
            return true;
        } catch (RuntimeException e) {
            Log.w(TAG, "JPEG kalitesi uygulanamadı", e);
            return false;
        }
    }

    @Override
    public boolean setShutterSoundEnabled(boolean enabled) {
        shutterSoundEnabled = enabled;
        applyShutterSound(camera);
        return true;
    }

    @Override
    public List<LensInfo> getLenses() {
        List<CameraControls.Lens> lenses = CameraControls.lenses();
        List<LensInfo> out = new ArrayList<>(lenses.size());
        for (CameraControls.Lens lens : lenses) {
            out.add(new LensInfo(lens.id, lens.facing));
        }
        return out;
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
        Camera cam = camera;
        if (cam == null) {
            previewRunning = false;
            return;
        }
        previewRunning = false;
        try { cam.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
        try { cam.stopPreview(); } catch (Exception ignored) { }
    }

    /**
     * Önizlemeyi yalnızca kamera ve geçerli bir yüzey varken başlatır.
     * Başarı durumunu {@code previewRunning} bayrağına yansıtır.
     */
    private boolean startPreviewInternal() {
        Camera cam = camera;
        if (cam == null || holder == null) {
            previewRunning = false;
            return false;
        }
        if (holder.getSurface() == null || !holder.getSurface().isValid()) {
            previewRunning = false;
            return false;
        }
        // Vizör yönü her başlangıçta yeniden uygulanır (HAL sıfırlamasına karşı).
        // Sıra: dönüş + görüntülenen yüzey boyutu, sonra yüzey/startPreview.
        try {
            cam.setDisplayOrientation(orientationDegrees);
        } catch (RuntimeException e) {
            Log.w(TAG, "Görüntü yönü ayarlanamadı", e);
        }
        applyFixedSurfaceSize(currentPreviewSize);
        if (!previewRunning) {
            try {
                cam.setPreviewDisplay(holder);
            } catch (Exception e) {
                Log.w(TAG, "Önizleme yüzeyi ayarlanamadı", e);
            }
        }
        try {
            cam.startPreview();
            previewRunning = true;
        } catch (Exception e) {
            previewRunning = false;
            Log.w(TAG, "startPreview başarısız", e);
            return false;
        }
        attachPreviewFilter();
        restoreTorchIfSelected(cam);
        return true;
    }

    /**
     * Önizleme başladığında kareleri tamponla ister. Yalnızca NV21
     * önizlemede geri çağrı kurulur; tamponlar burada yönetilir.
     */
    private void attachPreviewFilter() {
        Camera cam = camera;
        if (cam == null || listener == null || currentPreviewSize == null) return;

        final int w = currentPreviewSize.width;
        final int h = currentPreviewSize.height;
        if (w <= 0 || h <= 0) return;

        int format;
        try {
            format = cam.getParameters().getPreviewFormat();
        } catch (RuntimeException e) {
            return;
        }
        if (format != ImageFormat.NV21) {
            Log.w(TAG, "Önizleme formatı NV21 değil, filtre kapalı: " + format);
            return;
        }

        frameWidth = w;
        frameHeight = h;

        final int needed = w * h * 3 / 2;
        if (frameBuffer == null || frameBuffer.length != needed) {
            frameBuffer = new byte[needed];
        }

        try {
            cam.setPreviewCallbackWithBuffer(this::onLegacyPreviewFrame);
            cam.addCallbackBuffer(frameBuffer);
        } catch (RuntimeException e) {
            Log.w(TAG, "Önizleme geri çağrısı kurulamadı", e);
        }
    }

    /**
     * Kamera iş parçacığından gelen kare. Dinleyiciye iletilir; tampon her
     * durumda kameraya geri verilir.
     */
    private void onLegacyPreviewFrame(byte[] data, Camera cam) {
        try {
            if (cam == null || data == null) return;
            if (cam != camera || !previewRunning) return;
            Listener current = listener;
            if (current != null) {
                current.onPreviewFrame(data, frameWidth, frameHeight);
            }
        } finally {
            if (data != null && cam != null && cam == camera) {
                try {
                    cam.addCallbackBuffer(data);
                } catch (RuntimeException ignored) {
                    // Kamera kapanmış olabilir.
                }
            }
        }
    }

    /** Başarısız bir takePicture sonrası önizlemeyi yeniden kurar. */
    private boolean recoverPreviewForRetry(Camera shotCamera, int shotSession) {
        if (camera != shotCamera || cameraSession != shotSession) return false;
        previewRunning = false;
        try {
            camera.stopPreview();
        } catch (Exception ignored) {
            // Zaten durmuş olabilir.
        }
        return startPreviewInternal();
    }

    // ------------------------------------------------------------------
    // Çekim
    // ------------------------------------------------------------------

    @Override
    public boolean capture() {
        Camera shotCamera = camera;
        if (shotCamera == null) return false;
        final int shotSession = cameraSession;
        final boolean torchShot = flashMode == FlashMode.TORCH;
        final Listener captureListener = listener;

        boolean started;
        try {
            // Flaş modu çekim anında tazelenir; el feneri burada açılır ve
            // JPEG geri çağrısında kapatılır.
            CameraControls.setFlashMode(shotCamera,
                    CameraControls.flashParameterFor(flashMode.toSetting()));
            // JPEG yönü çekim anında tazelenir (parametre sıfırlanmış olabilir).
            if (!captureInFlight) applyOrientationToCamera(shotCamera);
            started = beginCapture(shotCamera, shotSession, torchShot, captureListener);
        } catch (Exception e) {
            Log.e(TAG, "Çekim başlatılamadı", e);
            started = false;
        }
        return started;
    }

    /**
     * Önizleme çalışırken takePicture çağırır. Önizleme durmuşsa önce
     * startPreview dener; takePicture RuntimeException atarsa önizlemeyi
     * yeniden kurup en fazla bir kez daha dener.
     *
     * @return takePicture çağrısı başarıyla yapıldıysa true
     */
    private boolean beginCapture(Camera shotCamera, int shotSession,
                                 boolean torchShot, Listener captureListener) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (camera != shotCamera || cameraSession != shotSession) return false;

            if (!previewRunning && !startPreviewInternal()) {
                // Yüzey geçici olarak hazırsız olabilir; bir kez yeniden dene.
                if (attempt == 0 && recoverPreviewForRetry(shotCamera, shotSession)) {
                    continue;
                }
                return false;
            }

            try {
                shotCamera.takePicture(null, null,
                        createPictureCallback(shotCamera, shotSession, torchShot,
                                captureListener));
                // takePicture önizlemeyi durdurur; geri çağrı yeniden başlatacak.
                previewRunning = false;
                captureInFlight = true;
                return true;
            } catch (RuntimeException e) {
                Log.w(TAG, "takePicture başarısız (deneme " + (attempt + 1) + ")", e);
                previewRunning = false;
                if (attempt == 0) {
                    if (!recoverPreviewForRetry(shotCamera, shotSession)) return false;
                }
            }
        }
        return false;
    }

    private Camera.PictureCallback createPictureCallback(final Camera shotCamera,
            final int shotSession, final boolean torchShot,
            final Listener captureListener) {
        return (data, cam) -> {
            try {
                if (data == null) {
                    if (captureListener != null) {
                        captureListener.onCaptureFailed(shotSession);
                    }
                    return;
                }

                if (captureListener != null) {
                    captureListener.onJpegCaptured(data, shotSession);
                }
            } finally {
                // Aynı oturumdaysa çekim sürüyor işaretini kaldır; eski
                // oturumun geri çağrısı yeni çekimin işaretini ezmesin.
                // El feneri çekimden sonra her koşulda söndürülür; vizör
                // yeniden başlarken restoreTorchIfSelected tekrar açar.
                if (camera == shotCamera && cameraSession == shotSession) {
                    captureInFlight = false;
                    if (torchShot) turnOffTorch(shotCamera);
                }
            }
        };
    }

    // ------------------------------------------------------------------
    // Durum
    // ------------------------------------------------------------------

    @Override
    public int getSessionToken() {
        return cameraSession;
    }

    @Override
    public boolean isOpen() {
        return camera != null;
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
        Camera cam = camera;
        if (cam == null) return true; // saklanır; açılış/kurulumda uygulanır
        if (captureInFlight) {
            // Aktif çekim varken vizör durdurulmaz; değer saklanır ve bir
            // sonraki vizör başlangıcında/çekimde uygulanır. Oturum korunur.
            return true;
        }

        boolean wasRunning = previewRunning;
        if (listener != null) listener.onPreviewWillStop();
        previewRunning = false;
        try { cam.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
        try { cam.stopPreview(); } catch (Exception ignored) { }
        configureCamera(cam);
        syncCurrentSizes();
        if (wasRunning) startPreviewInternal();
        return true;
    }

    @Override
    public int getDisplayOrientation() {
        return orientationDegrees;
    }

    private static SizeWH fromSize(Camera.Size size) {
        return size == null ? null : new SizeWH(size.width, size.height);
    }

    private static List<SizeWH> toSizeWHList(List<Camera.Size> sizes) {
        if (sizes == null) return null;
        List<SizeWH> out = new ArrayList<>(sizes.size());
        for (Camera.Size size : sizes) {
            out.add(fromSize(size));
        }
        return out;
    }
}
