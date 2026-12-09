package com.example.lofi;

import android.Manifest;
import android.app.Activity;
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
import android.graphics.ImageFormat;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.hardware.Camera;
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

    /** Önizleme karesinin işlenecek en uzun kenarı; CPU'yu sınırlar. */
    private static final int FILTER_MAX_SIDE = 480;
    /** Önizleme filtresi için kare aralığı (~20 fps); yavaş cihazda kare atlanır. */
    private static final long FILTER_FRAME_INTERVAL_MS = 50L;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private volatile Camera camera;
    private int cameraId = -1;
    /** startPreview() başarılıysa true; önizleme durdurulunca/bitince false. */
    private volatile boolean previewRunning;
    /** Her kamera açılışında artar; eski yakalama geri çağrılarını ayırt eder. */
    private int cameraSession;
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
    private int filterPreviewW;
    private int filterPreviewH;
    private int filterStep = 1;
    private byte[] filterFrameBuffer;
    private long filterLastFrameAt;

    /** 1.0 = dijital zoom yok. */
    private float zoomRatio = 1f;
    private CameraControls.Ratio aspectRatio = CameraControls.RATIO_4_3;
    private Camera.Size currentPictureSize;
    private Camera.Size currentPreviewSize;
    private int timerSeconds;
    private int jpegQuality = 95;
    private boolean gridEnabled;
    private boolean shutterSoundEnabled = true;
    /** {@link SettingsStore} flaş anahtarı: auto / on / off / torch. */
    private String flashMode = SettingsStore.DEFAULT_FLASH_MODE;

    /** Kamera ayarlarının kalıcı deposu; menü seçimleri buraya yazılır. */
    private SettingsStore settings;

    private FilmLibrary library;
    private FilmLibrary.Entry recipe;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        settings = new SettingsStore(this);
        loadStoredSettings();
        shareServer = new ShareServer(this);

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
                previewRunning = false;
                openCamera();
            }

            @Override
            public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
                if (camera != null && !busy) restartPreview();
            }

            @Override
            public void surfaceDestroyed(SurfaceHolder holder) {
                releaseCamera();
            }
        });
        previewHolder.addView(preview, new FrameLayout.LayoutParams(MP, MP));

        // Vizörün üstünde, yalnızca işlenmiş kare hazırken görünen film katmanı.
        previewFilterView = new ImageView(this);
        previewFilterView.setScaleType(ImageView.ScaleType.FIT_XY);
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
     * bekler; {@code openCamera} → {@code configureCamera} bunları uygular.
     */
    private void loadStoredSettings() {
        cameraId = settings.getLensId();
        int cameraCount = 0;
        try {
            cameraCount = Camera.getNumberOfCameras();
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera sayısı okunamadı", e);
        }
        if (cameraCount <= 0 || cameraId >= cameraCount) {
            cameraId = SettingsStore.DEFAULT_LENS_ID;
        }
        aspectRatio = aspectRatioFromKey(settings.getAspectRatio());
        timerSeconds = settings.getTimerSeconds();
        jpegQuality = settings.getJpegQuality();
        gridEnabled = settings.isGridEnabled();
        shutterSoundEnabled = settings.isShutterSoundEnabled();
        flashMode = settings.getFlashMode();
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
                final FilmLibrary lib = FilmLibrary.load(getApplicationContext());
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
        if (camera != null) return;
        if (!hasCameraPermission()) return;
        if (preview == null) return;

        try {
            if (cameraId < 0) cameraId = findBackCamera();
            Camera opened = cameraId >= 0 ? Camera.open(cameraId) : Camera.open();
            if (opened == null) {
                setStatus(getString(R.string.status_no_camera));
                return;
            }

            camera = opened;
            cameraSession++;
            zoomRatio = 1f;
            applyShutterSound(opened);
            configureCamera(opened);
            syncCurrentSizes();
            startPreviewSafely();
            updateZoomUi();
            if (library != null && recipe != null) setShutterReady(true);
        } catch (Exception e) {
            Log.e(TAG, "Kamera açılamadı", e);
            releaseBrokenCamera();
            updateZoomUi();
            String detail = e.getMessage() == null ? e.toString() : e.getMessage();
            setStatus(getString(R.string.status_camera_error, detail));
        }
    }

    private void releaseBrokenCamera() {
        cameraSession++;
        previewRunning = false;
        Camera broken = camera;
        camera = null;
        if (broken != null) {
            turnOffTorch(broken);
            try { broken.release(); } catch (Exception ignored) { }
        }
    }

    /**
     * Kamera parametrelerini uygular. Seçilen fotoğraf/önizleme boyutu cihaz
     * tarafından reddedilirse desteklenen boyutları 12 MP sınırıyla tek tek
     * dener; hiçbiri olmazsa kamera varsayılanlarıyla devam eder.
     */
    private void configureCamera(Camera cam) {
        int orientation = computeDisplayOrientation();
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

        Camera.Size picture = CameraControls.pictureSizeFor(pictureSizes, aspectRatio);
        if (picture == null) picture = choosePictureSize(pictureSizes);
        Camera.Size previewSize = choosePreviewSize(previewSizes, aspectRatio);

        if (tryApplyParameters(cam, base, picture, previewSize, orientation)) return;

        // İlk kombinasyon reddedildi: desteklenen her fotoğraf boyutunu dene.
        if (pictureSizes != null) {
            for (Camera.Size size : pictureSizes) {
                if (size == null) continue;
                if ((long) size.width * size.height > 12000000L) continue;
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
                // Önizleme boyutunu değiştirmeyerek çakışan kombinasyonlardan kaçın.
                if (tryApplyParameters(cam, candidate, size, null, orientation)) return;
            }
        }

        // Son çare: kamera varsayılan parametreleriyle devam et.
        try {
            Camera.Parameters fallback = cam.getParameters();
            try {
                fallback.setPreviewFormat(ImageFormat.NV21);
            } catch (RuntimeException e) {
                Log.w(TAG, "Önizleme formatı ayarlanamadı", e);
            }
            applyFlashModeToParams(fallback);
            fallback.setJpegQuality(jpegQuality);
            fallback.setRotation(orientation);
            cam.setParameters(fallback);
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera varsayılan parametrelerle ayarlanamadı", e);
        }
    }

    private boolean tryApplyParameters(Camera cam, Camera.Parameters params,
                                       Camera.Size picture, Camera.Size previewSize,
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

    private int computeDisplayOrientation() {
        Camera.CameraInfo info = new Camera.CameraInfo();
        try {
            Camera.getCameraInfo(cameraId >= 0 ? cameraId : 0, info);
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera bilgisi okunamadı", e);
            return 0;
        }
        int degrees = getWindowManager().getDefaultDisplay().getRotation() * 90;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            int result = (info.orientation + degrees) % 360;
            return (360 - result) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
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

    private Camera.Size choosePictureSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = null;
        long bestPixels = 0;
        for (Camera.Size size : sizes) {
            long pixels = (long) size.width * size.height;
            if (pixels <= 12000000L && pixels > bestPixels) {
                best = size;
                bestPixels = pixels;
            }
        }
        if (best == null) {
            for (Camera.Size size : sizes) {
                long pixels = (long) size.width * size.height;
                if (pixels > bestPixels) {
                    best = size;
                    bestPixels = pixels;
                }
            }
        }
        return best;
    }

    private Camera.Size choosePreviewSize(List<Camera.Size> sizes,
                                          CameraControls.Ratio ratio) {
        if (sizes == null || sizes.isEmpty()) return null;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        double target = ratio != null
                ? ratio.value
                : (double) Math.max(metrics.widthPixels, metrics.heightPixels)
                / Math.max(1, Math.min(metrics.widthPixels, metrics.heightPixels));

        Camera.Size best = null;
        double bestDiff = Double.MAX_VALUE;
        long bestPixels = 0;
        for (Camera.Size size : sizes) {
            long pixels = (long) size.width * size.height;
            if (pixels > 1920L * 1080L) continue;
            double sizeRatio = (double) Math.max(size.width, size.height)
                    / Math.max(1, Math.min(size.width, size.height));
            double diff = Math.abs(sizeRatio - target);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        return best != null ? best : sizes.get(0);
    }

    private void applyShutterSound(Camera cam) {
        if (cam == null) return;
        try {
            cam.enableShutterSound(shutterSoundEnabled);
        } catch (RuntimeException e) {
            Log.w(TAG, "Deklanşör sesi ayarlanamadı", e);
        }
    }

    private void applyJpegQuality() {
        Camera cam = camera;
        if (cam == null || busy) return;
        try {
            Camera.Parameters params = cam.getParameters();
            params.setJpegQuality(jpegQuality);
            cam.setParameters(params);
        } catch (RuntimeException e) {
            Log.w(TAG, "JPEG kalitesi uygulanamadı", e);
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
        if (params == null || SettingsStore.FLASH_TORCH.equals(flashMode)) return false;
        String desired = CameraControls.flashParameterFor(flashMode);
        try {
            List<String> supported = params.getSupportedFlashModes();
            if (supported == null) return false;
            if (supported.contains(desired)) {
                params.setFlashMode(desired);
                return true;
            }
            if (!SettingsStore.FLASH_OFF.equals(flashMode)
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
        if (!SettingsStore.FLASH_TORCH.equals(flashMode)) return;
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

    /** Seçimi kaydeder ve açık kameraya uygular; HAL reddederse durum satırı bilgilendirir. */
    private void selectFlashMode(String mode) {
        if (busy || countdownActive) return;
        flashMode = mode;
        settings.setFlashMode(mode);
        boolean applied = CameraControls.setFlashMode(camera,
                CameraControls.flashParameterFor(mode));
        if (camera != null && !applied) {
            setStatus(getString(R.string.camera_flash_failed));
        }
        fillCameraMenu();
    }

    /** Seçilen lensi açar; eski kamera güvenli biçimde bırakılır. */
    private void switchCamera(int id) {
        if (id == cameraId && camera != null) return;
        if (busy || countdownActive) return;
        cameraId = id;
        releaseCamera();
        zoomRatio = 1f;
        openCamera();
        updateZoomUi();
    }

    /** Kamera parametrelerindeki gerçek boyutları okuyup vizörü yeniden ölçer. */
    private void syncCurrentSizes() {
        Camera cam = camera;
        if (cam == null) {
            updatePreviewLayout();
            return;
        }
        try {
            Camera.Parameters params = cam.getParameters();
            currentPreviewSize = params.getPreviewSize();
            currentPictureSize = params.getPictureSize();
            CameraControls.Ratio actual = CameraControls.ratioFor(currentPictureSize);
            if (actual != null) aspectRatio = actual;
        } catch (RuntimeException e) {
            Log.w(TAG, "Kamera boyutları okunamadı", e);
        }
        updatePreviewLayout();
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

        double frameRatio = aspectRatio != null ? aspectRatio.value : 4.0 / 3.0;
        if (currentPictureSize != null) {
            double actual = CameraControls.aspectOf(currentPictureSize);
            if (actual > 0) frameRatio = actual;
        }

        int frameWidth = screenWidth;
        int frameHeight = (int) Math.round(screenWidth * frameRatio);
        if (frameHeight > screenHeight) {
            frameHeight = screenHeight;
            frameWidth = (int) Math.round(screenHeight / frameRatio);
        }

        double previewRatio = currentPreviewSize != null
                ? CameraControls.aspectOf(currentPreviewSize)
                : frameRatio;
        if (previewRatio <= 0) previewRatio = frameRatio;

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
                        if (camera == null || busy) return false;
                        applyZoomFactor(gesture.getScaleFactor());
                        return true;
                    }
                });
        preview.setOnTouchListener((v, event) -> {
            if (camera != null && !busy) detector.onTouchEvent(event);
            return true;
        });
    }

    private void applyZoomFactor(float factor) {
        if (factor <= 0f || camera == null || busy) return;
        float max = CameraControls.maxZoomRatio(camera);
        if (max <= 1.001f) return;
        float target = zoomRatio * factor;
        if (target < 1f) target = 1f;
        if (target > max) target = max;
        float actual = CameraControls.setZoomRatio(camera, target);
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
        boolean supported = camera != null && CameraControls.isZoomSupported(camera);
        float max = supported ? CameraControls.maxZoomRatio(camera) : 1f;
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
        Camera cam = camera;
        if (cam == null) {
            aspectRatio = ratio;
            updatePreviewLayout();
            return true;
        }
        if (busy) return false;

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

        Camera.Size picture = CameraControls.pictureSizeFor(pictureSizes, ratio);
        if (picture == null) {
            setStatus(getString(R.string.camera_ratio_unavailable));
            return false;
        }
        Camera.Size previewSize = CameraControls.previewSizeFor(previewSizes, ratio);
        if (previewSize == null) previewSize = choosePreviewSize(previewSizes, ratio);

        previewRunning = false;
        detachPreviewFilter();
        try { cam.stopPreview(); } catch (Exception ignored) { }
        try {
            if (previewSize != null) {
                params.setPreviewSize(previewSize.width, previewSize.height);
            }
            params.setPictureSize(picture.width, picture.height);
            params.setJpegQuality(jpegQuality);
            cam.setParameters(params);
        } catch (RuntimeException e) {
            Log.w(TAG, "Oran uygulanamadı", e);
            setStatus(getString(R.string.camera_ratio_unavailable));
            startPreviewSafely();
            return false;
        }

        aspectRatio = ratio;
        syncCurrentSizes();
        startPreviewSafely();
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
        addMenuSection(cameraMenuContent, R.string.camera_section_ratio,
                buildRatioChips(), false);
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
        List<CameraControls.Lens> lenses = CameraControls.lenses();
        List<TextView> chips = new ArrayList<>();
        int back = 0;
        int front = 0;
        int extra = 2;
        for (CameraControls.Lens lens : lenses) {
            final int id = lens.id;
            String label;
            if (lens.facing == Camera.CameraInfo.CAMERA_FACING_BACK && back == 0) {
                label = getString(R.string.camera_lens_main);
                back++;
            } else if (lens.facing == Camera.CameraInfo.CAMERA_FACING_FRONT && front == 0) {
                label = getString(R.string.camera_lens_front);
                front++;
            } else {
                label = getString(R.string.camera_lens_extra, extra++);
            }
            chips.add(menuChip(label, id == cameraId, !busy, () -> {
                switchCamera(id);
                if (camera != null && cameraId == id) settings.setLensId(id);
                fillCameraMenu();
            }));
        }
        if (chips.isEmpty()) {
            return menuEmpty(getString(R.string.camera_lens_none));
        }
        return chipRow(chips);
    }

    private View buildRatioChips() {
        List<CameraControls.Ratio> supported = null;
        Camera cam = camera;
        if (cam != null) {
            try {
                List<Camera.Size> sizes = cam.getParameters().getSupportedPictureSizes();
                List<CameraControls.Ratio> found = CameraControls.supportedRatios(sizes);
                if (!found.isEmpty()) supported = found;
            } catch (RuntimeException e) {
                Log.w(TAG, "Desteklenen oranlar okunamadı", e);
            }
        }

        List<TextView> chips = new ArrayList<>();
        for (CameraControls.Ratio ratio : CameraControls.RATIOS) {
            boolean available = supported == null || supported.contains(ratio);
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

    private View buildFlashChips() {
        List<String> supported = CameraControls.supportedFlashModes(camera);
        String[] modes = { SettingsStore.FLASH_AUTO, SettingsStore.FLASH_ON,
                SettingsStore.FLASH_OFF, SettingsStore.FLASH_TORCH };
        int[] labels = { R.string.camera_flash_auto, R.string.camera_option_on,
                R.string.camera_option_off, R.string.camera_flash_torch };
        List<TextView> chips = new ArrayList<>();
        for (int i = 0; i < modes.length; i++) {
            final String mode = modes[i];
            boolean available = CameraControls.isFlashSettingAvailable(supported, mode);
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
                    applyJpegQuality();
                    fillCameraMenu();
                }));
        jpegChips.add(menuChip(getString(R.string.camera_jpeg_95), jpegQuality == 95,
                !busy, () -> {
                    jpegQuality = 95;
                    settings.setJpegQuality(95);
                    applyJpegQuality();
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
                    applyShutterSound(camera);
                    fillCameraMenu();
                }));
        soundChips.add(menuChip(getString(R.string.camera_option_on),
                shutterSoundEnabled, !busy, () -> {
                    shutterSoundEnabled = true;
                    settings.setShutterSoundEnabled(true);
                    applyShutterSound(camera);
                    fillCameraMenu();
                }));
        box.addView(settingsRow(R.string.camera_setting_sound,
                chipRow(soundChips), false));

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

    // ------------------------------------------------------------------
    // Zamanlayıcı
    // ------------------------------------------------------------------

    private void onShutterPressed() {
        if (busy || countdownActive) return;
        if (timerSeconds <= 0) {
            shoot();
            return;
        }
        if (camera == null || library == null || recipe == null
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
        setShutterReady(camera != null);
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
        // Oturum numarasını artır; eski yakalama geri çağrıları yeni oturuma
        // ait görünmesin.
        cameraSession++;
        previewRunning = false;
        Camera cam = camera;
        camera = null;
        currentPreviewSize = null;
        currentPictureSize = null;
        if (cam != null) {
            // El feneri açık kaldıysa serbest bırakmadan önce söndür.
            turnOffTorch(cam);
            try { cam.stopPreview(); } catch (Exception ignored) { }
            try { cam.setPreviewCallbackWithBuffer(null); } catch (Exception ignored) { }
            try { cam.setPreviewCallback(null); } catch (Exception ignored) { }
            try { cam.release(); } catch (Exception ignored) { }
        }
        // Kamera oturumu bitti; eski bir yakalama geri çağrısı kalan olsa bile
        // yeni oturumun deklanşörünü kilitlemesin.
        busy = false;
        updateZoomUi();
    }

    /**
     * Önizlemeyi yalnızca kamera ve geçerli bir yüzey varken başlatır.
     * Başarı durumunu {@link #previewRunning} bayrağına yansıtır.
     */
    private boolean startPreviewSafely() {
        Camera cam = camera;
        if (cam == null || preview == null) {
            previewRunning = false;
            return false;
        }
        SurfaceHolder holder = preview.getHolder();
        if (holder == null || holder.getSurface() == null
                || !holder.getSurface().isValid()) {
            previewRunning = false;
            return false;
        }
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

    private void restartPreview() {
        if (camera == null || isFinishing()) {
            previewRunning = false;
            return;
        }
        startPreviewSafely();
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
        return startPreviewSafely();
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

    /**
     * Önizleme başladığında kareleri tamponla ister. Kare boyutu uzun kenarı
     * {@link #FILTER_MAX_SIDE} ile sınırlayacak adımla örneklenir.
     */
    private void attachPreviewFilter() {
        Camera cam = camera;
        if (cam == null || previewFilterView == null || currentPreviewSize == null) return;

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

        int step = (int) Math.ceil(Math.max(w, h) / (double) FILTER_MAX_SIDE);
        if (step < 1) step = 1;
        final int ow = (w + step - 1) / step;
        final int oh = (h + step - 1) / step;
        if (ow <= 0 || oh <= 0) return;

        if (filterSamples == null || filterSampleW != ow || filterSampleH != oh) {
            try {
                filterSamples = new byte[ow * oh * 3];
                filterPixels = new int[ow * oh];
                filterBitmaps[0] = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
                filterBitmaps[1] = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
            } catch (RuntimeException e) {
                Log.w(TAG, "Önizleme karesi için bellek ayrılamadı", e);
                filterSamples = null;
                filterPixels = null;
                return;
            }
            filterBitmapIndex = 0;
            filterSampleW = ow;
            filterSampleH = oh;
            // Önceki boyutun karesi görünmesin.
            hidePreviewFilter();
        }
        filterStep = step;
        filterPreviewW = w;
        filterPreviewH = h;

        final int needed = w * h * 3 / 2;
        if (filterFrameBuffer == null || filterFrameBuffer.length != needed) {
            filterFrameBuffer = new byte[needed];
        }

        try {
            cam.setPreviewCallbackWithBuffer(this::onPreviewFrame);
            cam.addCallbackBuffer(filterFrameBuffer);
        } catch (RuntimeException e) {
            Log.w(TAG, "Önizleme geri çağrısı kurulamadı", e);
        }
    }

    /** Önizleme durunca geri çağrıyı ve katmanı temizler. */
    private void detachPreviewFilter() {
        Camera cam = camera;
        if (cam != null) {
            try {
                cam.setPreviewCallbackWithBuffer(null);
            } catch (RuntimeException ignored) {
                // Kamera kapanmış olabilir.
            }
        }
        filterGeneration++;
        filterInFlight = false;
        filterLastFrameAt = 0L;
        hidePreviewFilter();
    }

    /**
     * Kamera iş parçacığından gelen kare. Burada yalnızca küçük bir örnek
     * kopyalanır; YUV dönüşümü ve efekt {@code preview-filter} iş
     * parçacığında yapılır. Tampon her durumda kameraya geri verilir.
     */
    private void onPreviewFrame(byte[] data, Camera cam) {
        try {
            if (cam == null || data == null) return;
            if (cam != camera || !previewRunning) return;
            if (busy) {
                // Çekim/kayıt sırasında CPU'yu lab hattına bırak; vizör canlı kalsın.
                if (previewFilterView != null
                        && previewFilterView.getVisibility() == View.VISIBLE) {
                    hidePreviewFilter();
                }
                return;
            }
            if (filterInFlight || !filterPrepared
                    || filterSamples == null || filterPixels == null) return;

            final int w = filterPreviewW;
            final int h = filterPreviewH;
            if (w <= 0 || h <= 0 || data.length < w * h * 3 / 2) return;

            final long now = SystemClock.uptimeMillis();
            if (now - filterLastFrameAt < FILTER_FRAME_INTERVAL_MS) return;
            filterLastFrameAt = now;

            final int ow = filterSampleW;
            final int oh = filterSampleH;
            final byte[] samples = filterSamples;
            downsampleNv21(data, w, h, filterStep, samples, ow, oh);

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

    /** NV21 karesinden her {@code step} pikselde bir Y, V, U örneği alır. */
    private static void downsampleNv21(byte[] data, int w, int h, int step,
                                       byte[] out, int ow, int oh) {
        final int plane = ow * oh;
        final int vBase = plane;
        final int uBase = plane * 2;
        final int chromaBase = w * h;
        for (int oy = 0; oy < oh; oy++) {
            final int sy = oy * step;
            final int srcYRow = sy * w;
            final int srcCRow = chromaBase + (sy >> 1) * w;
            final int dstRow = oy * ow;
            for (int ox = 0; ox < ow; ox++) {
                final int sx = ox * step;
                out[dstRow + ox] = data[srcYRow + sx];
                final int c = srcCRow + (sx & ~1);
                out[vBase + dstRow + ox] = data[c];
                out[uBase + dstRow + ox] = data[c + 1];
            }
        }
    }

    /** Filtreyi uygular ve hazır kareyi UI iş parçacığına devreder. */
    private void renderFilterFrame(byte[] samples, int ow, int oh,
                                   int[] pixels, Bitmap target, int generation) {
        boolean ok = false;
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

        uiHandler.post(() -> {
            if (generation != filterGeneration) return;
            if (camera == null || !previewRunning) return;
            showPreviewFilter(target);
        });
    }

    private void showPreviewFilter(Bitmap bitmap) {
        if (previewFilterView == null || bitmap == null) return;
        previewFilterView.setImageBitmap(bitmap);
        if (previewFilterView.getVisibility() == View.VISIBLE) return;
        previewFilterView.setAlpha(0f);
        previewFilterView.setVisibility(View.VISIBLE);
        previewFilterView.animate().alpha(1f).setDuration(180).start();
    }

    private void hidePreviewFilter() {
        if (previewFilterView == null) return;
        previewFilterView.animate().cancel();
        previewFilterView.setAlpha(1f);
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
        if (camera == null) {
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

        final Camera shotCamera = camera;
        final int shotSession = cameraSession;
        final FilmLibrary.Entry shotRecipe = recipe;
        final FilmLibrary lib = library;
        final long seed = System.currentTimeMillis() * SEED_FACTOR;
        final boolean torchShot = SettingsStore.FLASH_TORCH.equals(flashMode);

        busy = true;
        setStatus(getString(R.string.status_shooting));

        boolean started;
        try {
            // Flaş modu çekim anında tazelenir; el feneri burada açılır ve
            // JPEG geri çağrısında kapatılır.
            CameraControls.setFlashMode(shotCamera,
                    CameraControls.flashParameterFor(flashMode));
            started = beginCapture(shotCamera, shotSession, shotRecipe, lib, seed, torchShot);
        } catch (Exception e) {
            Log.e(TAG, "Çekim başlatılamadı", e);
            started = false;
        }

        if (!started && camera == shotCamera && cameraSession == shotSession) {
            // Tüm denemeler başarısız: UI'yı kilitleme, anlaşılır bir durum göster.
            busy = false;
            setStatus(getString(R.string.shoot_error, getString(R.string.status_no_frame)));
            restartPreview();
        }
    }

    /**
     * Önizleme çalışırken takePicture çağırır. Önizleme durmuşsa önce
     * startPreview dener; takePicture RuntimeException atarsa önizlemeyi
     * yeniden kurup en fazla bir kez daha dener.
     *
     * @return takePicture çağrısı başarıyla yapıldıysa true
     */
    private boolean beginCapture(Camera shotCamera, int shotSession,
                                 FilmLibrary.Entry shotRecipe, FilmLibrary lib, long seed,
                                 boolean torchShot) {
        for (int attempt = 0; attempt < 2; attempt++) {
            if (camera != shotCamera || cameraSession != shotSession) return false;

            if (!previewRunning && !startPreviewSafely()) {
                // Yüzey geçici olarak hazırsız olabilir; bir kez yeniden dene.
                if (attempt == 0 && recoverPreviewForRetry(shotCamera, shotSession)) {
                    continue;
                }
                return false;
            }

            try {
                shotCamera.takePicture(null, null,
                        createPictureCallback(shotCamera, shotSession, shotRecipe, lib, seed,
                                torchShot));
                // takePicture önizlemeyi durdurur; geri çağrı yeniden başlatacak.
                previewRunning = false;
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
            final int shotSession, final FilmLibrary.Entry shotRecipe,
            final FilmLibrary lib, final long seed, final boolean torchShot) {
        return (data, cam) -> {
            try {
                if (data == null) {
                    runOnUiThread(() -> {
                        if (camera != shotCamera || cameraSession != shotSession) return;
                        busy = false;
                        setStatus(getString(R.string.status_no_frame));
                        restartPreview();
                    });
                    return;
                }

                // Vizörü hemen geri getir; kayıt arka planda sürsün.
                runOnUiThread(() -> {
                    if (camera == shotCamera && cameraSession == shotSession) restartPreview();
                });

                try {
                    ShotProcessor.process(getApplicationContext(), data, shotRecipe, lib, seed,
                            (ok, message) -> runOnUiThread(() -> {
                                // Kamera oturumu değiştiyse eski kaydın sonucu
                                // yeni çekimin durumunu ezmesin.
                                if (camera != shotCamera || cameraSession != shotSession) return;
                                busy = false;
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
                        if (camera != shotCamera || cameraSession != shotSession) return;
                        busy = false;
                        setStatus(getString(R.string.save_failed_default));
                        restartPreview();
                    });
                }
            } finally {
                // El feneri çekimden sonra her koşulda söndürülür; vizör
                // yeniden başlarken restoreTorchIfSelected tekrar açar.
                if (torchShot && camera == shotCamera && cameraSession == shotSession) {
                    turnOffTorch(shotCamera);
                }
            }
        };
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
