package com.example.lofi;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.example.lofi.engine.FilmLibrary;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Lofi film kamerası.
 *
 * <p>Her deklanşör basışı, ham JPEG'i {@link ShotProcessor} üzerinden geçirip
 * orijinal ve efektli kopyayı anında galeriye yazar. Rulo, laboratuvar veya
 * kare sayacı yoktur; film seçimi yalnızca bir sonraki kareyi etkiler.</p>
 */
public class MainActivity extends Activity {

    private static final String TAG = "LofiMain";
    private static final int REQ_PERMISSIONS = 7;
    private static final int REQ_FILM_PICKER = 8;
    private static final String DEFAULT_FILM = "Kodak Portra 400";
    private static final long SEED_FACTOR = 1000003L;

    /** Önizleme karesinin işlenecek en uzun kenarı için üst sınırlar. */
    private static final int FILTER_MAX_SIDE_CAP = 1080;
    private static final int FILTER_MAX_SIDE_HIGH = 720;
    private static final int FILTER_MAX_SIDE_LOW = 480;
    /** Önizleme filtresi için kare aralığı (~20 fps); yavaş cihazda kare atlanır. */
    private static final long FILTER_FRAME_INTERVAL_MS = 50L;
    /** Örnek kare maliyeti EMA'sı bu eşiği aşarsa sınır kademeli düşürülür. */
    private static final float FILTER_SLOW_EMA_MS = 40f;
    private static final int FILTER_SLOW_FRAMES_TO_DOWNGRADE = 3;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private CameraController controller;
    private int cameraId = -1;

    private final CameraController.Listener cameraListener = new CameraController.Listener() {
        @Override
        public void onPreviewFrame(byte[] data, int width, int height) {
            MainActivity.this.onPreviewFrame(data, width, height);
        }

        @Override
        public void onJpegCaptured(byte[] jpeg, int sessionToken) {
            handleJpegCaptured(jpeg, sessionToken);
        }

        @Override
        public void onCaptureFailed(int sessionToken) {
            handleCaptureFailed(sessionToken);
        }

        @Override
        public void onCameraError(String detail) {
            if (detail == null) {
                setStatus(getString(R.string.status_no_camera));
            } else {
                updateZoomUi();
                setStatus(getString(R.string.status_camera_error, detail));
            }
        }

        @Override
        public void onPreviewWillStop() {
            MainActivity.this.detachPreviewFilter();
        }
    };

    private PendingCapture pendingCapture;

    private static final class PendingCapture {
        final FilmLibrary.Entry recipe;
        final FilmLibrary library;
        final long seed;
        final int sessionToken;

        PendingCapture(FilmLibrary.Entry recipe, FilmLibrary library, long seed, int sessionToken) {
            this.recipe = recipe;
            this.library = library;
            this.seed = seed;
            this.sessionToken = sessionToken;
        }
    }
    private SurfaceView preview;
    private TextView filmName;
    private TextView sourceChip;
    private TextView status;
    private View shutterButton;

    private FrameLayout previewFrame;
    private FrameLayout previewHolder;
    private ImageView previewFilterView;
    private View gridOverlay;
    private LinearLayout countdownOverlay;
    private TextView countdownNumber;
    private TextView zoomLabel;
    private TextView zoomOutButton;
    private TextView zoomInButton;
    private AlertDialog cameraMenu;
    private LinearLayout cameraMenuContent;
    private ScrollView cameraMenuScroll;

    private final Handler countdownHandler = new Handler(Looper.getMainLooper());
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private Runnable countdownRunnable;
    private boolean countdownActive;
    private int countdownRemaining;

    // ------------------------------------------------------------------
    // Wi-Fi paylaşım sunucusu
    // ------------------------------------------------------------------
    private ShareServer shareServer;
    private TextView shareStatusView;
    private TextView shareHintView;
    private final ShareServer.Listener shareListener = (running, url, error) ->
            uiHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                updateShareStatus(running, url, error);
                if (cameraMenu != null && cameraMenu.isShowing()) fillCameraMenu();
            });

    // ------------------------------------------------------------------
    // Canlı film önizlemesi (PreviewFilter + tek iş parçacığı)
    // ------------------------------------------------------------------
    private final PreviewFilter previewFilter = new PreviewFilter();
    private HandlerThread filterThread;
    private Handler filterHandler;
    /** Bir kare işlenirken yeni kare alınmaz; gecikmede kare atlanır. */
    private volatile boolean filterInFlight;
    /** Film/oran değişiminde artar; eski karelerin ekrana dönmesini engeller. */
    private volatile int filterGeneration;
    /** Her film hazırlama isteğinde artar; eski istek sonucu yok sayılır. */
    private volatile int filterPrepareId;
    private volatile boolean filterPrepared;
    /** İşlenecek kare: Y, V, U düzlemleri art arda. */
    private byte[] filterSamples;
    private int[] filterPixels;
    private final Bitmap[] filterBitmaps = new Bitmap[2];
    private int filterBitmapIndex;
    private int filterSampleW;
    private int filterSampleH;
    /** Örnek tamponlarının üretildiği yön; 90<->270 gibi aynı boyutlu değişimde yeniden tahsisi zorlar. */
    private int filterSampleOrientationDegrees = -1;
    private int filterStep = 1;
    private long filterLastFrameAt;
    /** Tahsis edilemediği için yeniden denenmeyen örnek boyutu (0 = kayıt yok). */
    private int filterAllocFailedW;
    private int filterAllocFailedH;
    /**
     * O anki örnek uzun kenar sınırı. Açılışta cihaz kapasitesine göre seçilir
     * (≤1080; düşük kapasitede 720/480); kare maliyeti artarsa önizleme iş
     * parçacığı bunu kademeli olarak 720'ye, oradan da 480'e düşürür, yeniden
     * tahsis bir sonraki karede önizleme geri çağrı iş parçacığında olur.
     */
    private volatile int filterEffectiveMaxSide = FILTER_MAX_SIDE_LOW;
    // Aşağıdakilere yalnızca preview-filter iş parçacığı dokunur.
    private float filterCostEmaMs;
    private boolean filterCostPrimed;
    private int filterSlowStreak;

    /** 1.0 = dijital zoom yok. */
    private float zoomRatio = 1f;
    private CameraControls.Ratio aspectRatio = CameraControls.RATIO_4_3;
    private int timerSeconds;
    private int jpegQuality = 95;
    private boolean gridEnabled;
    private boolean shutterSoundEnabled = true;
    /** {@link SettingsStore} flaş anahtarı: auto / on / off / torch. */
    private String flashMode = SettingsStore.DEFAULT_FLASH_MODE;
    /** Kullanıcının seçtiği görüntü yönü (derece: 0/90/180/270); otomatik hesaplanmaz. */
    private volatile int orientationDegrees = SettingsStore.DEFAULT_ORIENTATION_DEGREES;
    /** Canlı film efekti overlay'i açık mı? Kapalıyken ham keskin vizör görünür. */
    private volatile boolean livePreviewEnabled =
            SettingsStore.DEFAULT_LIVE_PREVIEW_ENABLED;

    /** Kamera ayarlarının kalıcı deposu; menü seçimleri buraya yazılır. */
    private SettingsStore settings;

    private FilmLibrary library;
    private FilmLibrary.Entry recipe;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        settings = new SettingsStore(this);
        controller = settings.isCamera2Enabled()
                ? new Camera2Controller(this) : new LegacyCameraController(this);
        loadStoredSettings();
        shareServer = new ShareServer(this);

        // Önceki oturumdan kalan yayın kuyruğu açılışta arka planda oynatılır.
        // scheduleReplay süreç başına tek seferliktir; ilk çekimdeki çağrısıyla çakışmaz.
        // Depolama izni yoksa açılışta oynatma deneme sayacını yakmasın;
        // izin sonucu dönünce aşağıda yeniden tetiklenir.
        if (hasStoragePermission()) PublishQueue.scheduleReplay(this);
        filterEffectiveMaxSide = preferredFilterMaxSide();

        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(c(R.color.lofi_bg));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(c(R.color.lofi_bg));

        filterThread = new HandlerThread("preview-filter");
        filterThread.start();
        filterHandler = new Handler(filterThread.getLooper());

        previewFrame = new FrameLayout(this);
        previewHolder = new FrameLayout(this);

        preview = new SurfaceView(this);
        preview.setKeepScreenOn(true);
        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                openCamera();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (controller.isOpen() && !busy) restartPreview();
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                releaseCamera();
            }
        });
        previewHolder.addView(preview, new FrameLayout.LayoutParams(MP, MP));

        // Vizörün üstünde yarı saydam film katmanı: örnek düşük çözünürlüklü
        // olduğu için tam opak olursa keskin SurfaceView'ı kapatıp
        // pikselleştirir; alfa ile ham vizör altından görünür, ton üstte kalır.
        previewFilterView = new ImageView(this);
        previewFilterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        previewFilterView.setAlpha(livePreviewAlpha());
        previewFilterView.setContentDescription(getString(R.string.preview_filter_description));
        previewFilterView.setVisibility(View.GONE);
        previewHolder.addView(previewFilterView, new FrameLayout.LayoutParams(MP, MP));

        gridOverlay = new GridOverlay();
        gridOverlay.setVisibility(gridEnabled ? View.VISIBLE : View.GONE);
        previewHolder.addView(gridOverlay, new FrameLayout.LayoutParams(MP, MP));

        countdownOverlay = buildCountdownOverlay();
        previewHolder.addView(countdownOverlay,
                new FrameLayout.LayoutParams(WC, WC, Gravity.CENTER));

        previewFrame.addView(previewHolder, new FrameLayout.LayoutParams(MP, MP));
        root.addView(previewFrame, new FrameLayout.LayoutParams(MP, MP));

        setupPreviewGestures();

        root.addView(buildBottomControls(), bottomParams());
        root.addView(buildTopBar(), topParams());

        setContentView(root);

        updatePreviewLayout();
        updateZoomUi();

        loadCatalog();
        requestMissingPermissions();
    }

    /**
     * Kalıcı kamera ayarlarını okur. Kamera henüz açılmadıysa değerler alanlarda
     * bekler; {@code openCamera} → {@code controller.open} bunları uygular.
     */
    private void loadStoredSettings() {
        cameraId = settings.getLensId();
        int cameraCount = controller.getLenses().size();
        if (cameraCount <= 0 || cameraId >= cameraCount) {
            cameraId = SettingsStore.DEFAULT_LENS_ID;
        }
        aspectRatio = aspectRatioFromKey(settings.getAspectRatio());
        timerSeconds = settings.getTimerSeconds();
        jpegQuality = settings.getJpegQuality();
        gridEnabled = settings.isGridEnabled();
        shutterSoundEnabled = settings.isShutterSoundEnabled();
        flashMode = settings.getFlashMode();
        orientationDegrees = settings.getOrientationDegrees();
        livePreviewEnabled = settings.isLivePreviewEnabled();
    }

    private static String aspectRatioKey(CameraControls.Ratio ratio) {
        if (ratio == null) return SettingsStore.DEFAULT_ASPECT_RATIO;
        return ratio.width + ":" + ratio.height;
    }

    private static CameraControls.Ratio aspectRatioFromKey(String key) {
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            if (aspectRatioKey(ratio).equals(key)) return ratio;
        }
        return CameraControls.RATIO_4_3;
    }

    // ------------------------------------------------------------------
    // Arayüz
    // ------------------------------------------------------------------

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setBackgroundResource(R.drawable.bg_top_bar);
        bar.setPadding(dp(20), dp(18), dp(20), dp(16));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);

        TextView label = text(getString(R.string.film_label), 10,
                c(R.color.lofi_amber), medium());
        label.setLetterSpacing(0.18f);
        names.addView(label);

        filmName = text(getString(R.string.film_loading), 20,
                c(R.color.lofi_cream), medium());
        filmName.setMaxLines(2);
        filmName.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(filmName);

        row.addView(names, new LinearLayout.LayoutParams(0, WC, 1f));

        sourceChip = text(getString(R.string.source_unknown), 10,
                c(R.color.lofi_amber), medium());
        sourceChip.setBackgroundResource(R.drawable.bg_chip);
        sourceChip.setPadding(dp(11), dp(5), dp(11), dp(5));
        sourceChip.setLetterSpacing(0.12f);
        LinearLayout.LayoutParams chipLp =
                new LinearLayout.LayoutParams(WC, WC);
        chipLp.leftMargin = dp(12);
        row.addView(sourceChip, chipLp);

        TextView more = text(getString(R.string.camera_more), 20,
                c(R.color.lofi_cream), medium());
        more.setGravity(Gravity.CENTER);
        more.setBackgroundResource(R.drawable.bg_secondary_button);
        more.setContentDescription(getString(R.string.camera_more_description));
        more.setClickable(true);
        more.setFocusable(true);
        more.setOnClickListener(v -> showCameraMenu());
        LinearLayout.LayoutParams moreLp =
                new LinearLayout.LayoutParams(dp(48), dp(48));
        moreLp.leftMargin = dp(8);
        row.addView(more, moreLp);

        bar.addView(row, new LinearLayout.LayoutParams(MP, WC));

        View divider = new View(this);
        divider.setBackgroundColor(c(R.color.lofi_outline));
        LinearLayout.LayoutParams dividerLp =
                new LinearLayout.LayoutParams(MP, dp(1));
        dividerLp.topMargin = dp(14);
        dividerLp.bottomMargin = dp(12);
        bar.addView(divider, dividerLp);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);

        View dot = new View(this);
        dot.setBackgroundResource(R.drawable.bg_dot);
        statusRow.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(6)));

        status = text(getString(R.string.status_loading), 13,
                c(R.color.lofi_text_secondary), null);
        status.setMaxLines(2);
        status.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams statusLp =
                new LinearLayout.LayoutParams(0, WC, 1f);
        statusLp.leftMargin = dp(9);
        statusRow.addView(status, statusLp);

        bar.addView(statusRow, new LinearLayout.LayoutParams(MP, WC));
        return bar;
    }

    private View buildBottomControls() {
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        bottom.setBackgroundResource(R.drawable.bg_bottom_scrim);
        bottom.setPadding(dp(24), dp(54), dp(24), dp(26));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView filmButton = pill(getString(R.string.film_button), true);
        filmButton.setOnClickListener(v -> showFilmPicker());
        LinearLayout.LayoutParams filmLp =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        filmLp.rightMargin = dp(14);
        row.addView(filmButton, filmLp);

        FrameLayout shutter = new FrameLayout(this);
        shutter.setBackgroundResource(R.drawable.bg_shutter_ring);
        shutter.setClickable(true);
        shutter.setFocusable(true);
        shutter.setContentDescription(getString(R.string.shutter_description));
        shutter.setOnClickListener(v -> onShutterPressed());
        shutter.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90).start();
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                    break;
                default:
                    break;
            }
            return false;
        });

        View inner = new View(this);
        inner.setBackgroundResource(R.drawable.bg_shutter);
        shutter.addView(inner,
                new FrameLayout.LayoutParams(dp(76), dp(76), Gravity.CENTER));

        shutterButton = shutter;
        shutterButton.setEnabled(false);
        shutterButton.setAlpha(0.55f);
        row.addView(shutter, new LinearLayout.LayoutParams(dp(104), dp(104)));

        TextView galleryButton = pill(getString(R.string.gallery_button), false);
        galleryButton.setOnClickListener(v -> showGallery());
        LinearLayout.LayoutParams galleryLp =
                new LinearLayout.LayoutParams(0, dp(48), 1f);
        galleryLp.leftMargin = dp(14);
        row.addView(galleryButton, galleryLp);

        bottom.addView(buildZoomRow(), new LinearLayout.LayoutParams(MP, WC));

        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(MP, WC);
        rowLp.topMargin = dp(14);
        bottom.addView(row, rowLp);

        TextView hint = text(getString(R.string.save_hint), 11,
                c(R.color.lofi_text_muted), null);
        hint.setGravity(Gravity.CENTER);
        hint.setLetterSpacing(0.02f);
        LinearLayout.LayoutParams hintLp =
                new LinearLayout.LayoutParams(MP, WC);
        hintLp.topMargin = dp(14);
        bottom.addView(hint, hintLp);

        return bottom;
    }

    private View buildZoomRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        zoomOutButton = zoomButton("−", R.string.camera_zoom_out,
                () -> applyZoomFactor(1f / 1.5f));
        zoomInButton = zoomButton("+", R.string.camera_zoom_in,
                () -> applyZoomFactor(1.5f));

        zoomLabel = text("", 14, c(R.color.lofi_amber), medium());
        zoomLabel.setGravity(Gravity.CENTER);
        zoomLabel.setBackgroundResource(R.drawable.bg_chip);
        zoomLabel.setPadding(dp(14), dp(6), dp(14), dp(6));
        zoomLabel.setMinWidth(dp(64));

        row.addView(zoomOutButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams labelLp =
                new LinearLayout.LayoutParams(WC, WC);
        labelLp.leftMargin = dp(12);
        labelLp.rightMargin = dp(12);
        row.addView(zoomLabel, labelLp);
        row.addView(zoomInButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return row;
    }

    private TextView zoomButton(String glyph, int descriptionRes, Runnable action) {
        TextView button = text(glyph, 20, c(R.color.lofi_cream), medium());
        button.setGravity(Gravity.CENTER);
        button.setBackgroundResource(R.drawable.bg_secondary_button);
        button.setContentDescription(getString(descriptionRes));
        button.setClickable(true);
        button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout buildCountdownOverlay() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundResource(R.drawable.camera_countdown_bg);
        box.setPadding(dp(24), dp(20), dp(24), dp(20));
        box.setVisibility(View.GONE);

        countdownNumber = text("", 48, c(R.color.lofi_cream), medium());
        countdownNumber.setGravity(Gravity.CENTER);
        box.addView(countdownNumber, new LinearLayout.LayoutParams(WC, WC));

        TextView cancel = text(getString(R.string.camera_timer_cancel), 12,
                c(R.color.lofi_cream), medium());
        cancel.setBackgroundResource(R.drawable.bg_secondary_button);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(dp(20), 0, dp(20), 0);
        cancel.setClickable(true);
        cancel.setFocusable(true);
        cancel.setOnClickListener(v -> cancelCountdown());
        LinearLayout.LayoutParams cancelLp =
                new LinearLayout.LayoutParams(WC, dp(48));
        cancelLp.topMargin = dp(16);
        box.addView(cancel, cancelLp);

        return box;
    }

    private TextView pill(String label, boolean accent) {
        TextView tv = text(label, 14,
                accent ? c(R.color.lofi_amber) : c(R.color.lofi_cream), medium());
        tv.setGravity(Gravity.CENTER);
        tv.setLetterSpacing(0.06f);
        tv.setBackgroundResource(accent
                ? R.drawable.bg_secondary_button_accent
                : R.drawable.bg_secondary_button);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setPadding(dp(8), 0, dp(8), 0);
        return tv;
    }

    private FrameLayout.LayoutParams topParams() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(MP, WC, Gravity.TOP);
        lp.setMargins(dp(18), statusBarHeight() + dp(14), dp(18), 0);
        return lp;
    }

    private FrameLayout.LayoutParams bottomParams() {
        return new FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM);
    }

    private TextView text(String value, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (typeface != null) tv.setTypeface(typeface);
        return tv;
    }

    private Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int c(int resId) {
        return getResources().getColor(resId);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    private void setStatus(String message) {
        if (status != null) status.setText(message);
    }

    private void setShutterReady(boolean ready) {
        if (shutterButton == null) return;
        shutterButton.setEnabled(ready);
        shutterButton.setAlpha(ready ? 1f : 0.55f);
    }

    /** Vizörün üzerine 3x3 ızgara çizer; kapalıyken görünmez. */
    private final class GridOverlay extends View {
        private final Paint paint = new Paint();

        GridOverlay() {
            super(MainActivity.this);
            paint.setColor(c(R.color.lofi_text_muted));
            paint.setStrokeWidth(dp(1));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            for (int i = 1; i <= 2; i++) {
                float x = width * i / 3f;
                float y = height * i / 3f;
                canvas.drawLine(x, 0, x, height, paint);
                canvas.drawLine(0, y, width, y, paint);
            }
        }
    }

    // ------------------------------------------------------------------
    // Katalog / film seçimi
    // ------------------------------------------------------------------

    private void loadCatalog() {
        new Thread(() -> {
            try {
                final FilmLibrary lib = FilmLibrary.getShared(getApplicationContext());
                runOnUiThread(() -> {
                    library = lib;
                    recipe = findDefaultFilm(lib);
                    updateFilmInfo();
                    setStatus(getString(R.string.status_ready));
                    setShutterReady(true);
                });
            } catch (final Exception e) {
                Log.e(TAG, "Film kataloğu yüklenemedi", e);
                runOnUiThread(() -> {
                    String detail = e.getMessage() == null ? e.toString() : e.getMessage();
                    setStatus(getString(R.string.status_catalog_error, detail));
                });
            }
        }, "catalog").start();
    }

    /**
     * "Kodak Portra 400" hem XMP preset hem de .cube LUT olarak bulunabildiği için
     * varsayılan seçimde LUT sürümünü tercih eder.
     */
    private static FilmLibrary.Entry findDefaultFilm(FilmLibrary lib) {
        FilmLibrary.Entry named = null;
        for (FilmLibrary.Entry entry : lib.entries()) {
            if (!DEFAULT_FILM.equals(entry.name)) continue;
            if (entry.isLut()) return entry;
            if (named == null) named = entry;
        }
        if (named != null) return named;
        return lib.entries().isEmpty() ? null : lib.entries().get(0);
    }

    private void updateFilmInfo() {
        preparePreviewFilter();
        if (recipe == null) {
            filmName.setText(R.string.film_loading);
            sourceChip.setText(R.string.source_unknown);
            return;
        }
        filmName.setText(recipe.name);
        String source = recipe.source == null ? "" : recipe.source.toUpperCase(Locale.US);
        sourceChip.setText(source.isEmpty() ? getString(R.string.source_unknown) : source);
    }

    private void showFilmPicker() {
        if (library == null || library.entries().isEmpty()) {
            Toast.makeText(this, R.string.catalog_not_ready, Toast.LENGTH_SHORT).show();
            return;
        }

        Intent intent = new Intent(this, FilmPickerActivity.class);
        if (recipe != null) {
            intent.putExtra(FilmPickerActivity.EXTRA_CURRENT_NAME, recipe.name);
            intent.putExtra(FilmPickerActivity.EXTRA_CURRENT_SOURCE, recipe.source);
        }
        startActivityForResult(intent, REQ_FILM_PICKER);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILM_PICKER || resultCode != RESULT_OK || data == null) return;

        String name = data.getStringExtra(FilmPickerActivity.EXTRA_SELECTED_NAME);
        if (name == null || library == null) return;

        // Aynı ad hem XMP hem .cube olarak bulunabildiği için kaynak alanı
        // varsa onunla eşleştir; yoksa ada göre ilk kaydı kullan.
        FilmLibrary.Entry chosen = null;
        String source = data.getStringExtra(FilmPickerActivity.EXTRA_SELECTED_SOURCE);
        if (source != null) {
            for (FilmLibrary.Entry candidate : library.entries()) {
                if (name.equals(candidate.name)
                        && source.equalsIgnoreCase(candidate.source)) {
                    chosen = candidate;
                    break;
                }
            }
        }
        if (chosen == null) chosen = library.findByName(name);
        if (chosen == null) return;

        recipe = chosen;
        updateFilmInfo();
        setStatus(getString(R.string.next_frame, chosen.name));
    }

    private void styleList(ListView list) {
        list.setBackgroundColor(c(R.color.lofi_surface));
        list.setDivider(new ColorDrawable(c(R.color.lofi_outline)));
        list.setDividerHeight(dp(1));
        list.setSelector(new ColorDrawable(0x33E8642A));
        list.setCacheColorHint(Color.TRANSPARENT);
        list.setFastScrollEnabled(true);
    }

    private final class FilmAdapter extends BaseAdapter {
        private final List<FilmLibrary.Entry> items;

        FilmAdapter(List<FilmLibrary.Entry> items) {
            this.items = items;
        }

        @Override public int getCount() { return items.size(); }

        @Override public Object getItem(int position) { return items.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            FilmLibrary.Entry entry = items.get(position);
            boolean selected = recipe == entry;

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(12), dp(18), dp(12));

            TextView name = text(selected ? "✓ " + entry.name : entry.name, 15,
                    selected ? c(R.color.lofi_amber) : c(R.color.lofi_cream), medium());
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(0, WC, 1f));

            String source = entry.source == null ? "" : entry.source.toUpperCase(Locale.US);
            TextView tag = text(source.isEmpty() ? "?" : source, 10,
                    c(R.color.lofi_amber), medium());
            tag.setBackgroundResource(R.drawable.bg_chip);
            tag.setPadding(dp(10), dp(4), dp(10), dp(4));
            tag.setLetterSpacing(0.12f);
            LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(WC, WC);
            tagLp.leftMargin = dp(12);
            row.addView(tag, tagLp);

            return row;
        }
    }

    // ------------------------------------------------------------------
    // Galeri
    // ------------------------------------------------------------------

    private void showGallery() {
        startActivity(new Intent(this, GalleryActivity.class));
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private final class GalleryAdapter extends BaseAdapter {
        private final List<GalleryItem> items;

        GalleryAdapter(List<GalleryItem> items) {
            this.items = items;
        }

        @Override public int getCount() { return items.size(); }

        @Override public Object getItem(int position) { return items.get(position); }

        @Override public long getItemId(int position) { return items.get(position).id; }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            GalleryItem item = items.get(position);

            LinearLayout row = new LinearLayout(MainActivity.this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(18), dp(12), dp(18), dp(12));

            String label = item.name == null || item.name.trim().isEmpty()
                    ? getString(R.string.gallery_untitled) : item.name;
            TextView name = text(label, 15, c(R.color.lofi_cream), medium());
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(name, new LinearLayout.LayoutParams(MP, WC));

            CharSequence when = item.date > 0
                    ? DateUtils.getRelativeTimeSpanString(item.date * 1000L,
                            System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                    : getString(R.string.gallery_date_unknown);
            TextView subtitle = text(when.toString(), 12,
                    c(R.color.lofi_text_secondary), null);
            LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(MP, WC);
            subLp.topMargin = dp(3);
            row.addView(subtitle, subLp);

            return row;
        }
    }

    private static final class GalleryItem {
        final long id;
        final String name;
        final long date;

        GalleryItem(long id, String name, long date) {
            this.id = id;
            this.name = name;
            this.date = date;
        }
    }

    // ------------------------------------------------------------------
    // İzinler
    // ------------------------------------------------------------------

    private boolean hasCameraPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** WRITE_EXTERNAL_STORAGE yalnızca API 23-28 arasında çalışma zamanı izni ister. */
    private boolean needsStoragePermission() {
        return Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28;
    }

    private boolean hasStoragePermission() {
        return !needsStoragePermission()
                || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void requestMissingPermissions() {
        if (Build.VERSION.SDK_INT < 23) return;

        List<String> missing = new ArrayList<>();
        if (!hasCameraPermission()) missing.add(Manifest.permission.CAMERA);
        if (needsStoragePermission() && !hasStoragePermission())
            missing.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);

        if (!missing.isEmpty())
            requestPermissions(missing.toArray(new String[0]), REQ_PERMISSIONS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSIONS) return;

        boolean cameraGranted = hasCameraPermission();
        boolean storageGranted = hasStoragePermission();

        if (storageGranted) PublishQueue.scheduleReplay(this);
        if (cameraGranted) openCamera();
        else setStatus(getString(R.string.status_permission));

        if (cameraGranted && !storageGranted) {
            setStatus(getString(R.string.status_storage_permission));
            Toast.makeText(this, R.string.status_storage_permission, Toast.LENGTH_LONG).show();
        }
    }

    // ------------------------------------------------------------------
    // Kamera
    // ------------------------------------------------------------------

    private void openCamera() {
        if (controller == null || controller.isOpen()) return;
        if (!hasCameraPermission()) return;
        if (preview == null) return;

        if (!tryOpenCurrentController()) {
            if (controller instanceof Camera2Controller
                    && settings != null && settings.isCamera2Enabled()) {
                fallbackToLegacyController();
            }
            return;
        }
        postOpenSync();
    }

    /** Açık denetleyiciyi açmayı dener; istisnayı durum satırına çevirir. */
    private boolean tryOpenCurrentController() {
        try {
            return controller.open(buildConfig(), preview.getHolder(), cameraListener);
        } catch (Exception e) {
            Log.e(TAG, "Kamera açılamadı", e);
            updateZoomUi();
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            setStatus(getString(R.string.status_camera_error, detail));
            return false;
        }
    }

    /**
     * Camera2 açılamazsa Legacy'ye geri düşer: ayarı {@code "legacy"} yapar,
     * yeni denetleyiciyi kurar ve açmayı bir kez dener. Legacy de açılamazsa
     * {@code tryOpenCurrentController} hata durumunu zaten göstermiştir.
     */
    private void fallbackToLegacyController() {
        settings.setCameraApi(SettingsStore.CAMERA_API_LEGACY);
        detachPreviewFilter();
        zoomRatio = 1f;
        try {
            controller.release();
        } catch (Exception e) {
            Log.w(TAG, "Camera2 bırakılamadı", e);
        }
        controller = new LegacyCameraController(this);
        if (tryOpenCurrentController()) {
            postOpenSync();
            setStatus(getString(R.string.camera_api_fallback));
        } else {
            updateZoomUi();
        }
    }

    private CameraController.Config buildConfig() {
        int ratioW = aspectRatio != null ? aspectRatio.width : CameraControls.RATIO_4_3.width;
        int ratioH = aspectRatio != null ? aspectRatio.height : CameraControls.RATIO_4_3.height;
        return new CameraController.Config(cameraId, ratioW, ratioH, jpegQuality,
                CameraController.FlashMode.fromSetting(flashMode), shutterSoundEnabled,
                SettingsStore.normalizeOrientationDegrees(orientationDegrees));
    }

    /** Açılış sonrası boyutları/zoom'u senkronlar ve deklanşörü hazırlar. */
    private void postOpenSync() {
        syncFromController();
        updateZoomUi();
        if (library != null && recipe != null) setShutterReady(true);
    }

    // ------------------------------------------------------------------
    // Flaş
    // ------------------------------------------------------------------

    /** Seçimi kaydeder ve açık kameraya uygular; HAL reddederse durum satırı bilgilendirir. */
    private void selectFlashMode(String mode) {
        if (busy || countdownActive) return;
        flashMode = mode;
        settings.setFlashMode(mode);
        boolean applied = controller.setFlash(CameraController.FlashMode.fromSetting(mode));
        if (controller.isOpen() && !applied) {
            setStatus(getString(R.string.camera_flash_failed));
        }
        fillCameraMenu();
    }

    /** Yönü kaydeder, denetleyiciye uygular ve vizörü yeniden ölçer. Çekim sürerken değişmez. */
    private void selectOrientationDegrees(int degrees) {
        if (busy || countdownActive) return;
        int normalized = SettingsStore.normalizeOrientationDegrees(degrees);
        orientationDegrees = normalized;
        settings.setOrientationDegrees(normalized);
        detachPreviewFilter();
        if (controller != null) controller.setOrientationDegrees(normalized);
        updatePreviewLayout();
        if (controller != null && controller.isOpen()) restartPreview();
        fillCameraMenu();
    }

    /**
     * Kamera API seçimini kaydeder ve anında geçiş yapar: eski denetleyici
     * bırakılır, yeni denetleyici kurulup {@code openCamera} ile açılır.
     * Çekim veya geri sayım sürerken reddedilir; Camera2 açılamazsa
     * {@link #fallbackToLegacyController()} Legacy'ye dönüp ayarı günceller.
     */
    private void selectCameraApi(String api) {
        String normalized = SettingsStore.normalizeCameraApi(api);
        boolean wantCamera2 = SettingsStore.CAMERA_API_CAMERA2.equals(normalized);
        if (settings == null || wantCamera2 == settings.isCamera2Enabled()) {
            fillCameraMenu();
            return;
        }
        if (busy || countdownActive) {
            setStatus(getString(R.string.camera_api_busy));
            return;
        }
        detachPreviewFilter();
        setShutterReady(false);
        if (controller != null) {
            try {
                controller.release();
            } catch (Exception e) {
                Log.w(TAG, "Eski kamera denetleyicisi bırakılamadı", e);
            }
        }
        settings.setCameraApi(normalized);
        controller = wantCamera2
                ? new Camera2Controller(this) : new LegacyCameraController(this);
        zoomRatio = 1f;
        pendingCapture = null;
        openCamera();
        boolean attempted = hasCameraPermission() && preview != null;
        if (settings.isCamera2Enabled() == wantCamera2
                && !(attempted && !controller.isOpen())) {
            // Açılış denenip başarısız olduysa hata durumu korunur; ayar
            // yalnızca seçildiğinde (izin/yüzey yokken) seçim mesajı gösterilir.
            setStatus(getString(wantCamera2
                    ? R.string.camera_api_camera2_status
                    : R.string.camera_api_legacy_status));
        }
        updateZoomUi();
        fillCameraMenu();
    }

    /** Seçilen lensi açar; eski kamera güvenli biçimde bırakılır. */
    private void switchCamera(int id) {
        if (controller == null) return;
        if (id == cameraId && controller.isOpen()) return;
        if (busy || countdownActive) return;
        detachPreviewFilter();
        cameraId = id;
        zoomRatio = 1f;
        boolean opened = controller.selectLens(id);
        if (opened) postOpenSync();
        updateZoomUi();
    }

    /** Denetleyicideki gerçek boyutları okuyup vizörü yeniden ölçer. */
    private void syncFromController() {
        if (controller != null && controller.isOpen()) {
            CameraController.SizeWH picture = controller.getPictureSize();
            if (picture != null) {
                CameraControls.Ratio actual = ratioForAspect(
                        CameraController.SizeWH.aspectOf(picture.width, picture.height));
                if (actual != null) aspectRatio = actual;
            }
            cameraId = controller.getCurrentLensId();
            zoomRatio = controller.getZoom();
        }
        updatePreviewLayout();
    }

    private static CameraControls.Ratio ratioForAspect(double aspect) {
        if (aspect <= 0) return null;
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            if (Math.abs(ratio.value - aspect) <= 0.02) return ratio;
        }
        return null;
    }

    /**
     * Fotoğraf oranına göre siyah letterbox'lı bir çerçeve, içine de gerçek
     * önizleme oranında ortalanmış bir SurfaceView yerleştirir. Böylece farklı
     * oranlarda görüntü esnetilmez.
     */
    private void updatePreviewLayout() {
        if (previewFrame == null || previewHolder == null) return;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int screenWidth = Math.max(1, metrics.widthPixels);
        int screenHeight = Math.max(1, metrics.heightPixels);

        // Tek yön noktası HAL'dir (Legacy: setDisplayOrientation + takaslı
        // yüzey boyutu; Camera2: takaslı yüzey boyutu). UI yüzeyi/oranı
        // ayrıca takaslayıp ikinci kez döndürmez; bu metot yalnızca
        // portrait ekran için dik çerçeveyi belirler. Çip değeri içeriğin
        // dönüşünü seçer, çerçeve her çipte diktir. NV21 filtre overlay'i
        // ayrıca örneklenirken çevrilir (bkz. downsampleNv21).
        if (previewFilterView != null) {
            previewFilterView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        }

        double frameRatio = aspectRatio != null ? aspectRatio.value : 4.0 / 3.0;
        CameraController.SizeWH picture = controller != null ? controller.getPictureSize() : null;
        if (picture != null) {
            double actual = CameraController.SizeWH.aspectOf(picture.width, picture.height);
            if (actual > 0) frameRatio = actual;
        }
        // frameRatio uzun/kısa (>=1); dik çerçevede h/w olarak kullanılır.

        int frameWidth = screenWidth;
        int frameHeight = (int) Math.round(screenWidth * frameRatio);
        if (frameHeight > screenHeight) {
            frameHeight = screenHeight;
            frameWidth = (int) Math.round(screenHeight / frameRatio);
        }

        CameraController.SizeWH previewSize = controller != null ? controller.getPreviewSize() : null;
        double previewRatio = previewSize != null
                ? CameraController.SizeWH.aspectOf(previewSize.width, previewSize.height)
                : frameRatio;
        if (previewRatio <= 0) previewRatio = frameRatio;
        // previewRatio uzun/kısa (>=1): dik holder'da h/w. Yön burada
        // takaslanmaz; takaslı yüzey boyutu HAL katmanındadır.

        int holderWidth = frameWidth;
        int holderHeight = (int) Math.round(frameWidth * previewRatio);
        if (holderHeight > frameHeight) {
            holderHeight = frameHeight;
            holderWidth = (int) Math.round(frameHeight / previewRatio);
        }

        previewFrame.setLayoutParams(new FrameLayout.LayoutParams(
                frameWidth, frameHeight, Gravity.CENTER));
        previewHolder.setLayoutParams(new FrameLayout.LayoutParams(
                holderWidth, holderHeight, Gravity.CENTER));
    }

    private void setupPreviewGestures() {
        final ScaleGestureDetector detector = new ScaleGestureDetector(this,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector gesture) {
                        if (controller == null || !controller.isOpen() || busy) return false;
                        applyZoomFactor(gesture.getScaleFactor());
                        return true;
                    }
                });
        preview.setOnTouchListener((v, event) -> {
            if (controller != null && controller.isOpen() && !busy) detector.onTouchEvent(event);
            return true;
        });
    }

    private void applyZoomFactor(float factor) {
        if (factor <= 0f || controller == null || !controller.isOpen() || busy) return;
        float actual = controller.setZoom(zoomRatio * factor);
        if (actual > 0f) {
            zoomRatio = actual;
            updateZoomUi();
        }
    }

    private void updateZoomUi() {
        if (zoomLabel != null) {
            zoomLabel.setText(String.format(Locale.US,
                    getString(R.string.camera_zoom_value), zoomRatio));
        }
        boolean supported = controller != null && controller.isZoomSupported();
        float max = supported ? controller.getMaxZoom() : 1f;
        setZoomButtonState(zoomOutButton, supported && !busy && zoomRatio > 1.001f);
        setZoomButtonState(zoomInButton, supported && !busy && zoomRatio < max - 0.001f);
    }

    private void setZoomButtonState(TextView button, boolean enabled) {
        if (button == null) return;
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : 0.4f);
    }

    /**
     * Fotoğraf oranını uygular: önizlemeyi durdurur, desteklenen boyutları
     * seçer ve vizörü yeniden kurar. Kamera kapalıyken yalnızca tercihi saklar.
     */
    private boolean applyAspectRatio(CameraControls.Ratio ratio) {
        if (ratio == null) return false;
        if (controller == null || !controller.isOpen()) {
            aspectRatio = ratio;
            updatePreviewLayout();
            return true;
        }
        if (busy) return false;

        boolean applied = controller.setAspectRatio(
                new CameraController.SizeWH(ratio.width, ratio.height));
        if (!applied) {
            setStatus(getString(R.string.camera_ratio_unavailable));
            return false;
        }

        aspectRatio = ratio;
        syncFromController();
        return true;
    }

    // ------------------------------------------------------------------
    // Kamera menüsü
    // ------------------------------------------------------------------

    private void showCameraMenu() {
        if (isFinishing()) return;
        if (cameraMenu != null && cameraMenu.isShowing()) {
            cameraMenu.dismiss();
            return;
        }
        cancelCountdown();

        cameraMenuContent = new LinearLayout(this);
        cameraMenuContent.setOrientation(LinearLayout.VERTICAL);
        cameraMenuContent.setPadding(dp(24), dp(8), dp(24), dp(8));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(cameraMenuContent);
        cameraMenuScroll = scroll;
        fillCameraMenu();

        cameraMenu = new AlertDialog.Builder(this)
                .setTitle(R.string.camera_menu_title)
                .setView(scroll)
                .setNegativeButton(R.string.close, null)
                .create();
        cameraMenu.show();

        Window window = cameraMenu.getWindow();
        if (window != null) {
            WindowManager.LayoutParams lp = window.getAttributes();
            lp.height = Math.round(getResources().getDisplayMetrics().heightPixels * 0.82f);
            window.setAttributes(lp);
        }
    }

    private void dismissCameraMenu() {
        if (cameraMenu != null && cameraMenu.isShowing()) cameraMenu.dismiss();
        cameraMenu = null;
        cameraMenuContent = null;
        cameraMenuScroll = null;
        shareStatusView = null;
        shareHintView = null;
    }

    private void fillCameraMenu() {
        if (cameraMenuContent == null) return;
        final ScrollView target = cameraMenuScroll;
        final int scrollY = target != null ? target.getScrollY() : 0;
        cameraMenuContent.removeAllViews();
        addMenuSection(cameraMenuContent, R.string.camera_section_lens,
                buildLensChips(), true);
        addMenuSection(cameraMenuContent, R.string.camera_section_api,
                buildCameraApiSection(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_ratio,
                buildRatioChips(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_orientation,
                buildOrientationChips(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_flash,
                buildFlashChips(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_timer,
                buildTimerChips(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_settings,
                buildSettingsChips(), false);
        addMenuSection(cameraMenuContent, R.string.camera_section_share,
                buildShareSection(), false);
        if (target != null) {
            target.post(() -> target.scrollTo(0, scrollY));
        }
    }

    private View buildLensChips() {
        List<CameraController.LensInfo> lenses = controller.getLenses();
        List<TextView> chips = new ArrayList<>();
        int back = 0;
        int front = 0;
        int extra = 2;
        for (CameraController.LensInfo lens : lenses) {
            final int id = lens.id;
            String label;
            if (lens.facing == CameraController.LensInfo.FACING_BACK && back == 0) {
                label = getString(R.string.camera_lens_main);
                back++;
            } else if (lens.facing == CameraController.LensInfo.FACING_FRONT && front == 0) {
                label = getString(R.string.camera_lens_front);
                front++;
            } else {
                label = getString(R.string.camera_lens_extra, extra++);
            }
            chips.add(menuChip(label, id == cameraId, !busy, () -> {
                switchCamera(id);
                if (controller.isOpen() && controller.getCurrentLensId() == id) settings.setLensId(id);
                fillCameraMenu();
            }));
        }
        if (chips.isEmpty()) {
            return menuEmpty(getString(R.string.camera_lens_none));
        }
        return chipRow(chips);
    }

    private View buildCameraApiSection() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        boolean camera2 = settings != null && settings.isCamera2Enabled();
        List<TextView> chips = new ArrayList<>();
        chips.add(menuChip(getString(R.string.camera_api_legacy), !camera2, true,
                () -> selectCameraApi(SettingsStore.CAMERA_API_LEGACY)));
        chips.add(menuChip(getString(R.string.camera_api_camera2), camera2, true,
                () -> selectCameraApi(SettingsStore.CAMERA_API_CAMERA2)));
        box.addView(chipRow(chips), new LinearLayout.LayoutParams(MP, WC));

        if (camera2) {
            TextView hint = text(getString(R.string.camera_api_experimental), 11,
                    c(R.color.lofi_text_muted), null);
            LinearLayout.LayoutParams hintLp =
                    new LinearLayout.LayoutParams(MP, WC);
            hintLp.topMargin = dp(4);
            box.addView(hint, hintLp);
        }
        return box;
    }

    private View buildRatioChips() {
        List<CameraController.SizeWH> supported = null;
        if (controller.isOpen()) {
            List<CameraController.SizeWH> found = controller.getSupportedAspectRatios();
            if (found != null && !found.isEmpty()) supported = found;
        }

        List<TextView> chips = new ArrayList<>();
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            boolean available = supported == null || containsRatio(supported, ratio);
            boolean selected = aspectRatio != null
                    && Math.abs(ratio.value - aspectRatio.value) < 0.001;
            chips.add(menuChip(getString(ratio.labelRes), selected,
                    available && !busy, () -> {
                        if (applyAspectRatio(ratio)) {
                            settings.setAspectRatio(aspectRatioKey(ratio));
                            fillCameraMenu();
                        }
                    }));
        }
        return chipRow(chips);
    }

    private static boolean containsRatio(List<CameraController.SizeWH> supported,
                                         CameraControls.Ratio ratio) {
        for (CameraController.SizeWH candidate : supported) {
            if (candidate.width == ratio.width && candidate.height == ratio.height) {
                return true;
            }
        }
        return false;
    }

    private View buildOrientationChips() {
        int[] values = { 0, 90, 180, 270 };
        int[] labels = { R.string.camera_orientation_0, R.string.camera_orientation_90,
                R.string.camera_orientation_180, R.string.camera_orientation_270 };
        boolean enabled = !busy && !countdownActive;
        List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            final int degrees = values[i];
            chips.add(menuChip(getString(labels[i]), orientationDegrees == degrees,
                    enabled, () -> selectOrientationDegrees(degrees)));
        }
        return chipRow(chips);
    }

    private View buildFlashChips() {
        List<CameraController.FlashMode> supported = controller.getSupportedFlashModes();
        String[] modes = { SettingsStore.FLASH_AUTO, SettingsStore.FLASH_ON,
                SettingsStore.FLASH_OFF, SettingsStore.FLASH_TORCH };
        int[] labels = { R.string.camera_flash_auto, R.string.camera_option_on,
                R.string.camera_option_off, R.string.camera_flash_torch };
        List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < modes.length; i++) {
            final String mode = modes[i];
            boolean available = supported == null
                    || SettingsStore.FLASH_OFF.equals(mode)
                    || supported.contains(CameraController.FlashMode.fromSetting(mode));
            chips.add(menuChip(getString(labels[i]), mode.equals(flashMode),
                    available && !busy && !countdownActive, () -> selectFlashMode(mode)));
        }
        return chipRow(chips);
    }

    private View buildTimerChips() {
        int[] values = { 0, 3, 10 };
        int[] labels = { R.string.camera_option_off, R.string.camera_timer_3,
                R.string.camera_timer_10 };
        List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            final int seconds = values[i];
            chips.add(menuChip(getString(labels[i]), timerSeconds == seconds, true,
                    () -> {
                        timerSeconds = seconds;
                        settings.setTimerSeconds(seconds);
                        fillCameraMenu();
                    }));
        }
        return chipRow(chips);
    }

    private View buildSettingsChips() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        List<TextView> jpegChips = new ArrayList<>();
        jpegChips.add(menuChip(getString(R.string.camera_jpeg_85), jpegQuality == 85,
                !busy, () -> {
                    jpegQuality = 85;
                    settings.setJpegQuality(85);
                    controller.setJpegQuality(85);
                    fillCameraMenu();
                }));
        jpegChips.add(menuChip(getString(R.string.camera_jpeg_95), jpegQuality == 95,
                !busy, () -> {
                    jpegQuality = 95;
                    settings.setJpegQuality(95);
                    controller.setJpegQuality(95);
                    fillCameraMenu();
                }));
        box.addView(settingsRow(R.string.camera_setting_jpeg,
                chipRow(jpegChips), true));

        List<TextView> gridChips = new ArrayList<>();
        gridChips.add(menuChip(getString(R.string.camera_option_off), !gridEnabled,
                true, () -> {
                    setGridEnabled(false);
                    settings.setGridEnabled(false);
                    fillCameraMenu();
                }));
        gridChips.add(menuChip(getString(R.string.camera_grid_3x3), gridEnabled,
                true, () -> {
                    setGridEnabled(true);
                    settings.setGridEnabled(true);
                    fillCameraMenu();
                }));
        box.addView(settingsRow(R.string.camera_setting_grid,
                chipRow(gridChips), false));

        List<TextView> soundChips = new ArrayList<>();
        soundChips.add(menuChip(getString(R.string.camera_option_off),
                !shutterSoundEnabled, !busy, () -> {
                    shutterSoundEnabled = false;
                    settings.setShutterSoundEnabled(false);
                    controller.setShutterSoundEnabled(false);
                    fillCameraMenu();
                }));
        soundChips.add(menuChip(getString(R.string.camera_option_on),
                shutterSoundEnabled, !busy, () -> {
                    shutterSoundEnabled = true;
                    settings.setShutterSoundEnabled(true);
                    controller.setShutterSoundEnabled(true);
                    fillCameraMenu();
                }));
        box.addView(settingsRow(R.string.camera_setting_sound,
                chipRow(soundChips), false));

        List<TextView> livePreviewChips = new ArrayList<>();
        livePreviewChips.add(menuChip(getString(R.string.camera_option_on),
                livePreviewEnabled, true, () -> {
                    setLivePreviewEnabled(true);
                    fillCameraMenu();
                }));
        livePreviewChips.add(menuChip(getString(R.string.camera_option_off),
                !livePreviewEnabled, true, () -> {
                    setLivePreviewEnabled(false);
                    fillCameraMenu();
                }));
        box.addView(settingsRow(R.string.camera_setting_live_preview,
                chipRow(livePreviewChips), false));

        return box;
    }

    private View buildShareSection() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        boolean running = shareServer != null && shareServer.isRunning();
        List<TextView> chips = new ArrayList<>();
        chips.add(menuChip(getString(R.string.share_start), !running, !running,
                this::startShareServer));
        chips.add(menuChip(getString(R.string.share_stop), running, running,
                this::stopShareServer));
        box.addView(chipRow(chips), new LinearLayout.LayoutParams(MP, WC));

        shareStatusView = text("", 13, c(R.color.lofi_text_secondary), null);
        shareStatusView.setLineSpacing(dp(2), 1f);
        shareStatusView.setMaxLines(2);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(MP, WC);
        statusLp.topMargin = dp(12);
        box.addView(shareStatusView, statusLp);

        TextView hint = text(getString(R.string.share_hint), 11,
                c(R.color.lofi_text_muted), null);
        shareHintView = hint;
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(MP, WC);
        hintLp.topMargin = dp(4);
        box.addView(hint, hintLp);

        updateShareStatus(running,
                shareServer != null ? shareServer.getUrl() : null,
                shareServer != null ? shareServer.getLastError() : null);
        return box;
    }

    private void startShareServer() {
        if (shareServer == null) shareServer = new ShareServer(this);
        shareServer.start(shareListener);
        updateShareStatus(shareServer.isRunning(), shareServer.getUrl(),
                shareServer.getLastError());
        fillCameraMenu();
    }

    private void stopShareServer() {
        if (shareServer != null) shareServer.stop();
        updateShareStatus(false, null, null);
        fillCameraMenu();
    }

    /** Paylaşım durum satırını günceller; çalışırken adres dokununca kopyalanır. */
    private void updateShareStatus(boolean running, String url, String error) {
        if (shareStatusView == null) return;

        if (running && url != null) {
            shareStatusView.setText(url);
            shareStatusView.setTextColor(c(R.color.lofi_amber));
            shareStatusView.setTypeface(medium());
            shareStatusView.setClickable(true);
            shareStatusView.setFocusable(true);
            shareStatusView.setContentDescription(getString(R.string.share_copy_description));
            shareStatusView.setOnClickListener(v -> copyShareUrl(url));
            if (shareHintView != null) shareHintView.setText(R.string.share_copy_hint);
            return;
        }

        shareStatusView.setOnClickListener(null);
        shareStatusView.setClickable(false);
        shareStatusView.setFocusable(false);
        shareStatusView.setTypeface(null);
        shareStatusView.setTextColor(c(R.color.lofi_text_secondary));
        shareStatusView.setContentDescription(null);
        shareStatusView.setText(error != null
                ? error : getString(R.string.share_status_off));
        if (shareHintView != null) shareHintView.setText(R.string.share_hint);
    }

    private void copyShareUrl(String url) {
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(
                ClipData.newPlainText(getString(R.string.share_clip_label), url));
        Toast.makeText(this, R.string.share_copied, Toast.LENGTH_SHORT).show();
    }

    private View settingsRow(int labelRes, View chips, boolean first) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        if (!first) {
            LinearLayout.LayoutParams rowLp =
                    new LinearLayout.LayoutParams(MP, WC);
            rowLp.topMargin = dp(12);
            row.setLayoutParams(rowLp);
        }

        TextView label = text(getString(labelRes), 11,
                c(R.color.lofi_text_secondary), null);
        row.addView(label, new LinearLayout.LayoutParams(MP, WC));

        LinearLayout.LayoutParams chipsLp =
                new LinearLayout.LayoutParams(MP, WC);
        chipsLp.topMargin = dp(6);
        row.addView(chips, chipsLp);
        return row;
    }

    private void addMenuSection(LinearLayout parent, int titleRes, View content,
                                boolean first) {
        TextView title = text(getString(titleRes), 10,
                c(R.color.lofi_amber), medium());
        title.setLetterSpacing(0.18f);
        LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(MP, WC);
        titleLp.topMargin = dp(first ? 0 : 20);
        parent.addView(title, titleLp);

        LinearLayout.LayoutParams contentLp =
                new LinearLayout.LayoutParams(MP, WC);
        contentLp.topMargin = dp(8);
        parent.addView(content, contentLp);
    }

    private View chipRow(List<TextView> chips) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < chips.size(); i++) {
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(WC, WC);
            if (i > 0) lp.leftMargin = dp(8);
            row.addView(chips.get(i), lp);
        }

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        scroll.addView(row);
        return scroll;
    }

    private TextView menuChip(String label, boolean selected, boolean enabled,
                              Runnable action) {
        TextView chip = text(label, 11,
                selected ? c(R.color.lofi_amber) : c(R.color.lofi_cream), medium());
        chip.setBackgroundResource(R.drawable.filmpicker_chip);
        chip.setSelected(selected);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(dp(14), dp(8), dp(14), dp(8));
        chip.setEnabled(enabled);
        chip.setAlpha(enabled ? 1f : 0.35f);
        if (enabled) {
            chip.setClickable(true);
            chip.setFocusable(true);
            chip.setOnClickListener(v -> action.run());
        }
        return chip;
    }

    private View menuEmpty(String message) {
        return text(message, 12, c(R.color.lofi_text_secondary), null);
    }

    private void setGridEnabled(boolean enabled) {
        gridEnabled = enabled;
        if (gridOverlay != null) {
            gridOverlay.setVisibility(enabled ? View.VISIBLE : View.GONE);
        }
    }

    /** Canlı efekti kaydeder; kapalıyken overlay'i hemen gizler, açıkken alfasını uygular. */
    private void setLivePreviewEnabled(boolean enabled) {
        livePreviewEnabled = enabled;
        if (settings != null) settings.setLivePreviewEnabled(enabled);
        if (!enabled) {
            detachPreviewFilter();
        } else if (previewFilterView != null) {
            previewFilterView.animate().cancel();
            previewFilterView.setAlpha(livePreviewAlpha());
        }
    }

    /** Canlı efekt katmanı alfası; ham vizörün üstünde film tonu yoğunluğu. */
    private float livePreviewAlpha() {
        if (settings != null) return settings.getLivePreviewAlpha();
        return SettingsStore.DEFAULT_LIVE_PREVIEW_ALPHA_PERCENT / 100f;
    }

    // ------------------------------------------------------------------
    // Zamanlayıcı
    // ------------------------------------------------------------------

    private void onShutterPressed() {
        if (busy || countdownActive) return;
        if (timerSeconds <= 0) {
            shoot();
            return;
        }
        if (!controller.isOpen() || library == null || recipe == null
                || !hasStoragePermission()) {
            // shoot() aynı guard'ları kullanıp doğru durum mesajını gösterir.
            shoot();
            return;
        }
        beginCountdown(timerSeconds);
    }

    private void beginCountdown(int seconds) {
        countdownActive = true;
        countdownRemaining = seconds;
        setShutterReady(false);
        showCountdownNumber();
        setStatus(getString(R.string.camera_status_timer, countdownRemaining));
        scheduleCountdownTick();
    }

    private void scheduleCountdownTick() {
        countdownRunnable = () -> {
            if (!countdownActive) return;
            countdownRemaining--;
            if (countdownRemaining <= 0) {
                finishCountdown();
            } else {
                showCountdownNumber();
                setStatus(getString(R.string.camera_status_timer, countdownRemaining));
                countdownHandler.postDelayed(countdownRunnable, 1000);
            }
        };
        countdownHandler.postDelayed(countdownRunnable, 1000);
    }

    private void finishCountdown() {
        countdownActive = false;
        countdownRunnable = null;
        hideCountdown();
        setShutterReady(true);
        shoot();
    }

    private void cancelCountdown() {
        if (!countdownActive) {
            hideCountdown();
            return;
        }
        stopCountdown();
        setShutterReady(controller.isOpen());
        setStatus(getString(R.string.status_ready));
    }

    /** Geri sayımı sessizce durdurur; yaşam döngüsü ve lens değişimi kullanır. */
    private void stopCountdown() {
        countdownActive = false;
        if (countdownRunnable != null) {
            countdownHandler.removeCallbacks(countdownRunnable);
            countdownRunnable = null;
        }
        hideCountdown();
    }

    private void showCountdownNumber() {
        if (countdownOverlay == null || countdownNumber == null) return;
        countdownNumber.setText(String.valueOf(countdownRemaining));
        countdownOverlay.setVisibility(View.VISIBLE);
    }

    private void hideCountdown() {
        if (countdownOverlay != null) countdownOverlay.setVisibility(View.GONE);
    }

    private void releaseCamera() {
        stopCountdown();
        detachPreviewFilter();
        if (controller != null) controller.release();
        // Kamera oturumu bitti; eski bir yakalama geri çağrısı kalan olsa bile
        // yeni oturumun deklanşörünü kilitlemesin.
        busy = false;
        updateZoomUi();
    }

    /**
     * Önizlemeyi yalnızca kamera ve geçerli bir yüzey varken başlatır.
     */
    private boolean startPreviewSafely() {
        if (controller == null || !controller.isOpen() || preview == null) return false;
        return controller.startPreview();
    }

    private void restartPreview() {
        if (controller == null || !controller.isOpen() || isFinishing()) return;
        startPreviewSafely();
    }

    // ------------------------------------------------------------------
    // Canlı film önizlemesi
    // ------------------------------------------------------------------

    /**
     * Seçili film için önizleme görünümünü arka planda hazırlar. LUT kayıtları
     * burada bir kez ayrıştırılır; hazır olana kadar vizör katmanı gizli kalır.
     */
    private void preparePreviewFilter() {
        final FilmLibrary lib = library;
        final FilmLibrary.Entry target = recipe;
        final Handler handler = filterHandler;
        final int requestId = ++filterPrepareId;

        filterGeneration++;
        filterPrepared = false;
        hidePreviewFilter();
        if (handler == null) return;

        handler.post(() -> {
            if (requestId != filterPrepareId) return;
            boolean ok;
            try {
                ok = previewFilter.prepare(target, lib);
            } catch (Throwable t) {
                Log.w(TAG, "Önizleme filtresi hazırlanamadı", t);
                ok = false;
            }
            if (requestId == filterPrepareId) filterPrepared = ok;
        });
    }

    /** Önizleme filtresi katmanını temizler; donanım geri çağrısı denetleyicidedir. */
    private void detachPreviewFilter() {
        filterGeneration++;
        filterInFlight = false;
        filterLastFrameAt = 0L;
        hidePreviewFilter();
    }

    /**
     * Denetleyiciden gelen kare. Burada yalnızca küçük bir örnek
     * kopyalanır; YUV dönüşümü ve efekt {@code preview-filter} iş
     * parçacığında yapılır. Tampon denetleyici tarafından geri verilir.
     */
    private void onPreviewFrame(byte[] data, int width, int height) {
        if (data == null || width <= 0 || height <= 0) return;
        if (controller == null || !controller.isOpen() || !controller.isPreviewRunning()) return;
        if (!livePreviewEnabled) return;
        if (busy) {
            // Çekim/kayıt sırasında CPU'yu lab hattına bırak; vizör canlı kalsın.
            if (previewFilterView != null
                    && previewFilterView.getVisibility() == View.VISIBLE) {
                hidePreviewFilter();
            }
            return;
        }
        if (filterInFlight || !filterPrepared) return;
        if (data.length < width * height * 3 / 2) return;
        if (!ensureFilterSamples(width, height)) return;
        if (filterSamples == null || filterPixels == null) return;

        final long now = SystemClock.uptimeMillis();
        if (now - filterLastFrameAt < FILTER_FRAME_INTERVAL_MS) return;
        filterLastFrameAt = now;

        final int ow = filterSampleW;
        final int oh = filterSampleH;
        final byte[] samples = filterSamples;
        downsampleNv21(data, width, height, filterStep, samples, ow, oh,
                SettingsStore.normalizeOrientationDegrees(orientationDegrees));

        final int[] pixels = filterPixels;
        final Bitmap target = filterBitmaps[filterBitmapIndex];
        if (pixels == null || target == null) return;
        filterBitmapIndex ^= 1;

        final int generation = filterGeneration;
        final Handler handler = filterHandler;
        if (handler == null) return;

        filterInFlight = true;
        if (!handler.post(() -> renderFilterFrame(samples, ow, oh, pixels, target, generation))) {
            filterInFlight = false;
        }
    }

    /**
     * Cihaz kapasitesine göre başlangıç örnek sınırını seçer. Düşük RAM'li
     * cihazlar 480'de kalır, orta kapasiteliler 720 kullanır; diğerleri
     * en fazla 1080 kullanır. Gerçek örnek adımı önizleme uzun kenarından
     * türetilir ({@link #ensureFilterSamples}); kare maliyeti artarsa sınır
     * çalışma sırasında kademeli olarak 720'ye, oradan 480'e düşülür.
     */
    private int preferredFilterMaxSide() {
        try {
            ActivityManager manager =
                    (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (manager != null) {
                boolean lowRam = Build.VERSION.SDK_INT >= 19 && manager.isLowRamDevice();
                if (lowRam || manager.getMemoryClass() < 192) {
                    return FILTER_MAX_SIDE_LOW;
                }
                if (manager.getMemoryClass() < 256) {
                    return FILTER_MAX_SIDE_HIGH;
                }
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Önizleme örnek sınırı belirlenemedi", e);
        }
        return FILTER_MAX_SIDE_CAP;
    }

    /**
     * Kare boyutuna ve o anki örnek sınırına göre örnek tamponlarını hazırlar.
     * Boyut değiştiyse (veya maliyet nedeniyle sınır düştüyse) eski kare
     * gizlenir; bellek ayrılamazsa sınır kademeli düşürülür, aynı boyutta tekrarlanmaz.
     */
    private boolean ensureFilterSamples(int w, int h) {
        for (int attempt = 0; attempt < 3; attempt++) {
            final int maxSide = filterEffectiveMaxSide;
            int step = (int) Math.ceil(Math.max(w, h) / (double) maxSide);
            if (step < 1) step = 1;
            // NV21 sensör yönündedir; overlay örnekleri görüntülenen yöne
            // çevrilir (90/270'de boyutlar takaslanır). HAL'a bu boyut
            // verilmez, yalnızca overlay tamponları bununla hazırlanır.
            final int orientation =
                    SettingsStore.normalizeOrientationDegrees(orientationDegrees);
            CameraController.SizeWH sampleSize =
                    SizeChooser.orientedSampleSize(w, h, step, orientation);
            if (sampleSize == null) return false;
            final int ow = sampleSize.width;
            final int oh = sampleSize.height;
            if (ow <= 0 || oh <= 0) return false;

            if (ow == filterSampleW && oh == filterSampleH
                    && orientation == filterSampleOrientationDegrees
                    && filterSamples != null && filterPixels != null
                    && filterBitmaps[0] != null && filterBitmaps[1] != null) {
                return true;
            }
            if (ow == filterAllocFailedW && oh == filterAllocFailedH) return false;

            final byte[] samples;
            final int[] pixels;
            final Bitmap bitmap0;
            final Bitmap bitmap1;
            try {
                samples = new byte[ow * oh * 3];
                pixels = new int[ow * oh];
                bitmap0 = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
                bitmap1 = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
            } catch (RuntimeException e) {
                Log.w(TAG, "Önizleme karesi için bellek ayrılamadı", e);
                filterAllocFailedW = ow;
                filterAllocFailedH = oh;
                if (maxSide > FILTER_MAX_SIDE_HIGH) {
                    filterEffectiveMaxSide = FILTER_MAX_SIDE_HIGH;
                    continue;
                }
                if (maxSide > FILTER_MAX_SIDE_LOW) {
                    filterEffectiveMaxSide = FILTER_MAX_SIDE_LOW;
                    continue;
                }
                return false;
            }

            filterSamples = samples;
            filterPixels = pixels;
            filterBitmaps[0] = bitmap0;
            filterBitmaps[1] = bitmap1;
            filterBitmapIndex = 0;
            filterSampleW = ow;
            filterSampleH = oh;
            filterSampleOrientationDegrees = orientation;
            filterStep = step;
            filterAllocFailedW = 0;
            filterAllocFailedH = 0;
            // Önceki boyutun karesi görünmesin; eski nesil kare ekrana dönmesin.
            filterGeneration++;
            hidePreviewFilter();
            return true;
        }
        return false;
    }

    /**
     * NV21 karesinden her {@code step} pikselde bir Y, V, U örneği alır ve
     * örneği görüntülenen yöne çevirir. NV21 kareleri sensör yönündedir
     * ({@code setDisplayOrientation} geri çağrı verisini döndürmez); bu
     * dönüş, HAL'ın vizör yüzeyine uyguladığı dönüşün overlay karşılığıdır
     * ve yüzeyden ayrı ikinci bir yüzey dönüşü değildir. 90/270'de çıktı
     * boyutları takaslıdır ({@code ow}/{@code oh} öyle hazırlanır).
     */
    private static void downsampleNv21(byte[] data, int w, int h, int step,
                                       byte[] out, int ow, int oh,
                                       int orientationDegrees) {
        final int plane = ow * oh;
        final int vBase = plane;
        final int uBase = plane * 2;
        final int chromaBase = w * h;
        final int srcSampleW = (w + step - 1) / step;
        final int srcSampleH = (h + step - 1) / step;
        for (int oy = 0; oy < oh; oy++) {
            final int dstRow = oy * ow;
            for (int ox = 0; ox < ow; ox++) {
                final int sampleX = SizeChooser.sourceSampleX(
                        ox, oy, srcSampleW, srcSampleH, orientationDegrees);
                final int sampleY = SizeChooser.sourceSampleY(
                        ox, oy, srcSampleW, srcSampleH, orientationDegrees);
                int sx = sampleX * step;
                int sy = sampleY * step;
                if (sx < 0) sx = 0; else if (sx >= w) sx = w - 1;
                if (sy < 0) sy = 0; else if (sy >= h) sy = h - 1;
                final int c = chromaBase + (sy >> 1) * w + (sx & ~1);
                out[dstRow + ox] = data[sy * w + sx];
                out[vBase + dstRow + ox] = data[c];
                out[uBase + dstRow + ox] = data[c + 1];
            }
        }
    }

    /**
     * Kare maliyetini izler. EMA üst üste yavaşsa sınır önce 720'ye, orada
     * da yavaşsa 480'e kalıcı düşürülür; tamponların yeniden tahsisini
     * sonraki kare yapar. Yalnızca {@code preview-filter} iş parçacığından
     * çağrılır.
     */
    private void noteFilterFrameCost(long elapsedMs, int longestSide) {
        if (longestSide <= FILTER_MAX_SIDE_LOW) return;
        if (!filterCostPrimed) {
            filterCostEmaMs = elapsedMs;
            filterCostPrimed = true;
        } else {
            filterCostEmaMs = filterCostEmaMs * 0.7f + elapsedMs * 0.3f;
        }
        if (filterCostEmaMs > FILTER_SLOW_EMA_MS) {
            if (++filterSlowStreak >= FILTER_SLOW_FRAMES_TO_DOWNGRADE) {
                int reduced = filterEffectiveMaxSide > FILTER_MAX_SIDE_HIGH
                        ? FILTER_MAX_SIDE_HIGH : FILTER_MAX_SIDE_LOW;
                filterEffectiveMaxSide = reduced;
                filterSlowStreak = 0;
                // Yeni çözünürlük taze ölçülmeli; eski EMA ikinci düşüşü tetiklemesin.
                filterCostPrimed = false;
                filterCostEmaMs = 0f;
                Log.i(TAG, "Önizleme karesi pahalı; örnek sınırı " + reduced + "'e düştü");
            }
        } else {
            filterSlowStreak = 0;
        }
    }

    /** Filtreyi uygular ve hazır kareyi UI iş parçacığına devreder. */
    private void renderFilterFrame(byte[] samples, int ow, int oh,
                                   int[] pixels, Bitmap target, int generation) {
        boolean ok = false;
        final long startedAt = SystemClock.uptimeMillis();
        try {
            previewFilter.apply(samples, ow, oh, pixels);
            target.setPixels(pixels, 0, ow, 0, 0, ow, oh);
            ok = true;
        } catch (Throwable t) {
            Log.w(TAG, "Önizleme karesi işlenemedi", t);
        } finally {
            filterInFlight = false;
        }
        if (!ok) return;
        noteFilterFrameCost(SystemClock.uptimeMillis() - startedAt,
                Math.max(ow, oh));

        uiHandler.post(() -> {
            if (generation != filterGeneration) return;
            if (!controller.isOpen() || !controller.isPreviewRunning()) return;
            showPreviewFilter(target);
        });
    }

    private void showPreviewFilter(Bitmap bitmap) {
        if (previewFilterView == null || bitmap == null) return;
        if (!livePreviewEnabled) return;
        previewFilterView.setImageBitmap(bitmap);
        if (previewFilterView.getVisibility() == View.VISIBLE) return;
        // Tam opaklığa değil ayardaki alfaya açıl: örnek düşük çözünürlüklü
        // olsa da keskin ham vizör altından görünür, pikselleşme olmaz.
        previewFilterView.setAlpha(0f);
        previewFilterView.setVisibility(View.VISIBLE);
        previewFilterView.animate().alpha(livePreviewAlpha()).setDuration(180).start();
    }

    private void hidePreviewFilter() {
        if (previewFilterView == null) return;
        previewFilterView.animate().cancel();
        previewFilterView.setAlpha(livePreviewAlpha());
        previewFilterView.setImageBitmap(null);
        previewFilterView.setVisibility(View.GONE);
    }

    /** Activity kapanırken iş parçacığını ve bekleyen kareleri bırakır. */
    private void shutdownPreviewFilter() {
        detachPreviewFilter();
        Handler handler = filterHandler;
        filterHandler = null;
        if (handler != null) handler.removeCallbacksAndMessages(null);
        if (filterThread != null) {
            filterThread.quitSafely();
            filterThread = null;
        }
        filterPrepareId++;
        filterPrepared = false;
        previewFilter.reset();
    }

    // ------------------------------------------------------------------
    // Çekim
    // ------------------------------------------------------------------

    private void shoot() {
        if (busy) return;
        if (controller == null || !controller.isOpen()) {
            setStatus(getString(R.string.status_no_camera));
            return;
        }
        if (library == null || recipe == null) {
            setStatus(getString(R.string.catalog_not_ready));
            return;
        }
        if (!hasStoragePermission()) {
            setStatus(getString(R.string.status_storage_permission));
            requestMissingPermissions();
            return;
        }

        final int token = controller.getSessionToken();
        pendingCapture = new PendingCapture(recipe, library,
                System.currentTimeMillis() * SEED_FACTOR, token);

        busy = true;
        setStatus(getString(R.string.status_shooting));

        boolean started;
        try {
            started = controller.capture();
        } catch (Exception e) {
            Log.e(TAG, "Çekim başlatılamadı", e);
            started = false;
        }

        if (!started && controller.getSessionToken() == token) {
            // Tüm denemeler başarısız: UI'yı kilitleme, anlaşılır bir durum göster.
            busy = false;
            pendingCapture = null;
            setStatus(getString(R.string.shoot_error, getString(R.string.status_no_frame)));
            restartPreview();
        }
    }

    /** JPEG geldiğinde vizörü geri getirip kaydı başlatır. */
    private void handleJpegCaptured(byte[] data, int token) {
        final PendingCapture shot = pendingCapture;
        if (shot == null || shot.sessionToken != token) return;

        runOnUiThread(() -> {
            if (controller != null && controller.getSessionToken() == token) restartPreview();
        });

        try {
            ShotProcessor.process(getApplicationContext(), data, shot.recipe, shot.library,
                    shot.seed,
                    (ok, message) -> runOnUiThread(() -> {
                        // Kamera oturumu değiştiyse eski kaydın sonucu
                        // yeni çekimin durumunu ezmesin.
                        if (controller == null || controller.getSessionToken() != token) return;
                        busy = false;
                        pendingCapture = null;
                        String text = message;
                        if (text == null || text.trim().isEmpty()) {
                            text = getString(ok
                                    ? R.string.saved_default
                                    : R.string.save_failed_default);
                        }
                        setStatus(text);
                        Toast.makeText(MainActivity.this, text, Toast.LENGTH_SHORT).show();
                        restartPreview();
                    }));
        } catch (Exception e) {
            Log.e(TAG, "Fotoğraf işlenemedi", e);
            runOnUiThread(() -> {
                // Oturum değiştiyse releaseCamera zaten busy=false yaptı;
                // yeni oturumun bayrağını ezme.
                if (controller == null || controller.getSessionToken() != token) return;
                busy = false;
                pendingCapture = null;
                setStatus(getString(R.string.save_failed_default));
                restartPreview();
            });
        }
    }

    /** JPEG baytı gelmediğinde UI'yı kilitlemeden durum gösterir. */
    private void handleCaptureFailed(int token) {
        runOnUiThread(() -> {
            if (controller == null || controller.getSessionToken() != token) return;
            PendingCapture shot = pendingCapture;
            if (shot == null || shot.sessionToken != token) return;
            busy = false;
            pendingCapture = null;
            setStatus(getString(R.string.status_no_frame));
            restartPreview();
        });
    }

    // ------------------------------------------------------------------
    // Yaşam döngüsü
    // ------------------------------------------------------------------

    @Override
    protected void onResume() {
        super.onResume();
        if (library != null && recipe != null && hasCameraPermission() && hasStoragePermission())
            setStatus(getString(R.string.status_ready));
        if (preview != null && preview.getHolder().getSurface() != null) openCamera();
        updateZoomUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        dismissCameraMenu();
        // Ön plan servisi yok; arka planda süreç öldürülebilir. Sunucu arka
        // planda kalmasın: dönüşte kullanıcı menüden yeni token ile başlatır.
        if (shareServer != null) shareServer.stop();
        releaseCamera();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Activity yeniden kurulmaz (manifest configChanges); vizörü yeni
        // genişliğe göre yeniden ölç.
        updatePreviewLayout();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        dismissCameraMenu();
        releaseCamera();
        shutdownPreviewFilter();
        if (shareServer != null) {
            shareServer.stop();
            shareServer = null;
        }
    }
}
