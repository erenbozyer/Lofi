package com.example.lofi;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.Scroller;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Uygulama içi galeri.
 *
 * <p>Yerleşim ve davranış Google Photos'tan esinlenmiştir: yapışkan gün
 * başlıkları, düzenli kare ızgara ve minimal çubuklar. Renkler
 * {@code docs/DESIGN_SYSTEM.md} koyu lofi paletidir: koyu kahve zemin,
 * krem metin, tek amber vurgu.</p>
 *
 * <p>Pictures/Lofi albümündeki ORIG_ (orijinal) ve LOFI_ (film efektli)
 * görselleri MediaStore'dan okur; gün/ay/yıl grupları hâlinde gösterir.
 * Küçük resimler yalnızca kaydırma durunca arka plan havuzunda çözülür,
 * LruCache'te tutulur ve placeholder üzerine fade-in ile gelir. Kaydırma
 * sırasında decode yapılmaz. Görsele dokununca aynı ekranda yakınlaştırılabilir
 * ve yatay kaydırılabilir tam ekran görüntüleyici açılır. Harici uygulama
 * (ACTION_VIEW) kullanılmaz.</p>
 */
public class GalleryActivity extends Activity {

    private static final String TAG = "LofiGallery";

    private static final int SCOPE_DAY = 0;
    private static final int SCOPE_MONTH = 1;
    private static final int SCOPE_YEAR = 2;

    private static final int FILTER_ORIGINAL = 0;
    private static final int FILTER_ALL = 1;
    private static final int FILTER_FILM = 2;
    private static final int FILTER_COUNT = 3;

    private static final int COLUMNS = 4;
    private static final int ITEM_HEADER = 0;
    private static final int ITEM_ROW = 1;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    // Koyu lofi paleti (docs/DESIGN_SYSTEM.md); Google Photos yerleşimi korunur.
    private static final int COLOR_BG = 0xFF15110E;
    private static final int COLOR_TEXT = 0xFFF2E6D0;
    private static final int COLOR_TEXT_SECONDARY = 0xB3F2E6D0;
    private static final int COLOR_VIEWER_BG = 0xFF15110E;
    private static final int COLOR_ACCENT = 0xFFE8642A;
    // Amber thumb üzerindeki seçili etiket: koyu zemin yüksek kontrast verir.
    private static final int COLOR_ON_ACCENT = 0xFF15110E;
    private static final int COLOR_RAIL_MUTED = 0x80F2E6D0;
    private static final int COLOR_RAIL_OUTLINE = 0x33F2E6D0;

    private FrameLayout root;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private TextView backButton;
    private TextView topTitle;
    private TextView topScope;
    private TextView emptyView;
    private PhotoGrid grid;
    private FrameLayout filterBar;
    private View filterThumb;
    private final TextView[] filterLabels = new TextView[FILTER_COUNT];
    private IndexRail rail;

    private final List<Photo> allPhotos = new ArrayList<>();
    private List<Photo> visiblePhotos = new ArrayList<>();
    private List<Group> groups = new ArrayList<>();
    private List<GridEntry> entries = new ArrayList<>();
    private Map<Long, Integer> visibleIndex = new HashMap<>();
    private List<Integer> groupEntryStarts = new ArrayList<>();

    private int scope = SCOPE_DAY;
    private int filter = FILTER_ALL;
    private boolean loading = true;
    private long lastScopeChange;

    private ExecutorService io;
    // Filtre/kapsam grubu kurulumu tek arka plan iş parçacığında sırayla yapılır;
    // thumbnail decode havuzuyla yarışmaz.
    private ExecutorService dataIo;
    // Viewer tam boy decode'u thumbnail'larla aynı havuza girmez; onlarca
    // küçük resmin arkasında beklemez. Aktivite ömrüne bağlıdır, viewer
    // kapanışında kapatılmaz (bkz. onDestroy).
    private ExecutorService viewerIo;
    private Handler main;
    private int rebuildGeneration;
    private boolean gridOutRunning;
    private GalleryData pendingData;
    private long pendingAnchorMillis;
    private LruCache<Long, Bitmap> thumbCache;
    private LruCache<Long, Bitmap> fullCache;
    private final Set<Long> pendingThumbs = new HashSet<>();
    // Yalnızca ana iş parçacığından erişilir (submit + main.post + iptal).
    private final Map<Long, Future<?>> pendingThumbTasks = new HashMap<>();
    private final Map<Long, CancellationSignal> pendingThumbSignals = new HashMap<>();
    private int thumbTarget;
    private int fullTarget;
    private int tileSize;

    private SimpleDateFormat dayClock;
    private SimpleDateFormat monthClock;
    private SimpleDateFormat yearClock;
    private SimpleDateFormat viewerStamp;

    private ValueAnimator gridTransition;
    private ValueAnimator filterAnimator;
    private final ArgbEvaluator argbEvaluator = new ArgbEvaluator();

    private FrameLayout viewerOverlay;
    private FrameLayout viewerStage;
    private final ZoomImageView[] viewerImages = new ZoomImageView[2];
    private int viewerActive;
    private LinearLayout viewerHeader;
    private LinearLayout viewerFooter;
    private TextView viewerName;
    private TextView viewerMeta;
    private TextView viewerCounter;
    private List<Photo> viewerPhotos = new ArrayList<>();
    private int viewerPosition = -1;
    private Photo viewerPhoto;
    private ZoomImageView pendingViewerImage;
    private ValueAnimator viewerAnimator;
    // Arka plan görevleri başlangıçta bayat isteği atlamak için okur.
    private volatile int fullRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        applySystemBarTheme(true);
        getWindow().setBackgroundDrawableResource(R.color.lofi_bg);

        setContentView(R.layout.activity_gallery);

        root = findViewById(R.id.gallery_root);
        topBar = findViewById(R.id.gallery_top);
        bottomBar = findViewById(R.id.gallery_bottom);
        backButton = findViewById(R.id.gallery_back);
        topTitle = findViewById(R.id.gallery_top_title);
        topScope = findViewById(R.id.gallery_top_scope);
        emptyView = findViewById(R.id.gallery_empty);
        grid = findViewById(R.id.gallery_grid);
        filterBar = findViewById(R.id.gallery_filter);
        filterThumb = findViewById(R.id.gallery_filter_thumb);
        filterLabels[FILTER_ORIGINAL] = findViewById(R.id.gallery_filter_original);
        filterLabels[FILTER_ALL] = findViewById(R.id.gallery_filter_all);
        filterLabels[FILTER_FILM] = findViewById(R.id.gallery_filter_film);

        initCaches();
        io = Executors.newFixedThreadPool(
                Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        dataIo = Executors.newSingleThreadExecutor();
        viewerIo = Executors.newFixedThreadPool(2);
        main = new Handler(Looper.getMainLooper());

        backButton.setOnClickListener(v -> finish());
        grid.setBinder(new GridBinder());
        grid.setScopeListener(this::changeScopeByPinch);
        grid.setListener(new PhotoGrid.Listener() {
            @Override
            public void onScrollStateChanged(boolean scrolling) {
                if (!scrolling) grid.refreshVisibleThumbs();
            }

            @Override
            public void onGroupChanged(int groupIndex) {
                if (rail != null) rail.setCurrent(groupIndex);
            }
        });

        setupFilter();
        setupRail();
        // Viewer+formatter'lar ilk kullanımda kurulur (ensureViewerBuilt/get*).

        root.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (topBar.getHeight() <= 0 || filterBar.getWidth() <= 0) return;
                        applyInsets();
                        moveFilterThumb(false);
                        root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    }
                });

        updateTopBar();
        loadPhotos();
    }

    // Saat/damga formatter'ları yalnızca ilk kullanıldıkları kapsamda oluşur
    // ve yalnızca ana iş parçacığından (bind/viewer) erişilir. Grup başlıkları
    // arka plan kurulumunda ayrı yerel formatter ile üretilir.
    private SimpleDateFormat getDayClock() {
        if (dayClock == null) dayClock = new SimpleDateFormat("HH:mm", new Locale("tr", "TR"));
        return dayClock;
    }

    private SimpleDateFormat getMonthClock() {
        if (monthClock == null) monthClock = new SimpleDateFormat("dd MMM · HH:mm", new Locale("tr", "TR"));
        return monthClock;
    }

    private SimpleDateFormat getYearClock() {
        if (yearClock == null) yearClock = new SimpleDateFormat("dd.MM.yy · HH:mm", new Locale("tr", "TR"));
        return yearClock;
    }

    private SimpleDateFormat getViewerStamp() {
        if (viewerStamp == null) viewerStamp = new SimpleDateFormat("dd MMMM yyyy HH:mm", new Locale("tr", "TR"));
        return viewerStamp;
    }

    private void initCaches() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int content = dm.widthPixels - dp(12) - dp(38);
        tileSize = Math.max(dp(48), content / COLUMNS);
        // Kare gerçekte ~tileSize piksel; sample boyutları 2'nin kuvveti
        // olduğundan biraz pay bırakmak yeterli (ör. 750px yerine ~375px decode).
        thumbTarget = Math.max(dp(96), tileSize);
        fullTarget = Math.min(1600, Math.max(dm.widthPixels, dm.heightPixels));

        final int maxKb = (int) (Runtime.getRuntime().maxMemory() / 1024L);
        thumbCache = new LruCache<Long, Bitmap>(Math.min(Math.max(4096, maxKb / 8), 24 * 1024)) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
        fullCache = new LruCache<Long, Bitmap>(Math.min(Math.max(8192, maxKb / 4), 48 * 1024)) {
            @Override
            protected int sizeOf(Long key, Bitmap value) {
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
    }

    // ------------------------------------------------------------------
    // Yerleşim
    // ------------------------------------------------------------------

    private void applyInsets() {
        if (!isAlive() || root == null || topBar == null || bottomBar == null || grid == null) return;
        int top = topBar.getHeight();
        int bottom = Math.max(dp(16), bottomBar.getVisibility() == View.VISIBLE
                ? root.getHeight() - bottomBar.getTop() + dp(8) : dp(16));
        grid.setPadding(dp(6), top, dp(38), bottom);
        if (rail != null) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rail.getLayoutParams();
            lp.topMargin = top;
            lp.bottomMargin = bottom;
            rail.setLayoutParams(lp);
        }
    }

    private void setupFilter() {
        for (int i = 0; i < filterLabels.length; i++) {
            final int which = i;
            filterLabels[i].setOnClickListener(v -> selectFilter(which));
        }
        styleFilter();
    }

    private void selectFilter(int which) {
        if (which < 0 || which >= FILTER_COUNT || which == filter) return;
        long anchor = currentAnchorMillis();
        filter = which;
        moveFilterThumb(true);
        requestRebuild(anchor, true);
    }

    private void styleFilter() {
        for (int i = 0; i < FILTER_COUNT; i++) {
            boolean selected = i == filter;
            filterLabels[i].setTextColor(selected ? COLOR_ON_ACCENT : COLOR_TEXT_SECONDARY);
            filterLabels[i].setTypeface(medium());
        }
    }

    /** Amber thumb'ı ValueAnimator ile kaydırır; etiket renkleri de birlikte geçer. */
    private void moveFilterThumb(boolean animate) {
        if (filterBar == null || filterThumb == null) return;
        int width = filterBar.getWidth();
        if (width <= 0) return;
        int inset = dp(4);
        int segment = Math.max(1, (width - inset * 2) / FILTER_COUNT);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) filterThumb.getLayoutParams();
        if (lp.width != segment) {
            lp.width = segment;
            filterThumb.setLayoutParams(lp);
        }
        float target = (float) segment * filter;
        final int[] targetColors = new int[FILTER_COUNT];
        for (int i = 0; i < FILTER_COUNT; i++) {
            targetColors[i] = i == filter ? COLOR_ON_ACCENT : COLOR_TEXT_SECONDARY;
        }
        if (filterAnimator != null) filterAnimator.cancel();
        if (!animate) {
            filterThumb.setTranslationX(target);
            for (int i = 0; i < FILTER_COUNT; i++) {
                filterLabels[i].setTextColor(targetColors[i]);
            }
            return;
        }
        final float start = filterThumb.getTranslationX();
        final int[] startColors = new int[FILTER_COUNT];
        for (int i = 0; i < FILTER_COUNT; i++) startColors[i] = filterLabels[i].getCurrentTextColor();
        filterAnimator = ValueAnimator.ofFloat(0f, 1f);
        filterAnimator.setDuration(220);
        filterAnimator.setInterpolator(new DecelerateInterpolator());
        filterAnimator.addUpdateListener(a -> {
            float f = a.getAnimatedFraction();
            filterThumb.setTranslationX(start + (target - start) * f);
            for (int i = 0; i < FILTER_COUNT; i++) {
                int color = (Integer) argbEvaluator.evaluate(f, startColors[i], targetColors[i]);
                filterLabels[i].setTextColor(color);
            }
        });
        filterAnimator.start();
    }

    private void setupRail() {
        rail = new IndexRail(this);
        rail.setListener(groupIndex -> {
            if (groupIndex >= 0 && groupIndex < groupEntryStarts.size()) {
                grid.scrollToEntry(groupEntryStarts.get(groupIndex), true);
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(34), MP, Gravity.RIGHT);
        lp.rightMargin = 0;
        root.addView(rail, lp);
    }

    private void updateRail(int currentGroup) {
        if (rail == null) return;
        List<String> labels = new ArrayList<>(groups.size());
        for (Group group : groups) {
            labels.add(railLabelFromTitle(group.title));
        }
        rail.setData(labels, currentGroup);
        rail.setVisibility(visiblePhotos.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /**
     * Kısa rail etiketini tam grup başlığından üretir (tekrar format yok):
     * gün "dd MMMM yyyy" ilk sözcük (dd), ay "MMMM yyyy" ilk sözcüğün ilk 3
     * harfi (tr MMM kısaltması tam ay adının ilk 3 harfidir), yıl başlığın aynısı.
     */
    private String railLabelFromTitle(String title) {
        if (title == null || title.isEmpty() || scope == SCOPE_YEAR) {
            return title == null ? "" : title;
        }
        int space = title.indexOf(' ');
        String head = space >= 0 ? title.substring(0, space) : title;
        if (scope == SCOPE_MONTH && head.length() > 3) {
            return head.substring(0, 3);
        }
        return head;
    }

    private void updateTopBar() {
        if (topTitle == null) return;
        topTitle.setText(getString(R.string.gallery_title, visiblePhotos.size()));
        if (loading) {
            topScope.setText(R.string.gallery_scope_loading);
        } else {
            topScope.setText(getString(R.string.gallery_scope_summary,
                    scopeName(), visiblePhotos.size()));
        }
    }

    private String scopeName() {
        if (scope == SCOPE_MONTH) return getString(R.string.gallery_scope_month);
        if (scope == SCOPE_YEAR) return getString(R.string.gallery_scope_year);
        return getString(R.string.gallery_scope_day);
    }

    private void updateEmptyState() {
        boolean empty = !loading && visiblePhotos.isEmpty();
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        grid.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
        bottomBar.setVisibility(allPhotos.isEmpty() && !loading ? View.GONE : View.VISIBLE);
        if (empty) {
            emptyView.setText(allPhotos.isEmpty()
                    ? getString(R.string.gallery_empty)
                    : getString(R.string.gallery_filter_empty));
        }
        grid.post(this::applyInsets);
    }

    // ------------------------------------------------------------------
    // Veri
    // ------------------------------------------------------------------

    private void loadPhotos() {
        loading = true;
        updateTopBar();
        io.execute(() -> {
            List<Photo> result = new ArrayList<>();
            boolean[] failed = {false};
            String[] projection;
            String selection;
            String[] args;
            String fallbackSelection;
            if (Build.VERSION.SDK_INT >= 29) {
                projection = new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.DATE_ADDED
                };
                // İndeksli birebir yol sorgusu; LIKE '%Lofi%' taraması yok.
                selection = MediaStore.Images.Media.RELATIVE_PATH + " = ? AND "
                        + MediaStore.Images.Media.IS_PENDING + " = 0";
                args = new String[]{"Pictures/Lofi/"};
                fallbackSelection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ? AND "
                        + MediaStore.Images.Media.IS_PENDING + " = 0";
            } else {
                projection = new String[]{
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.DATA
                };
                // DATA mutlak yoldur (.../Pictures/Lofi/...); alt klasörler de eşleşir.
                selection = MediaStore.Images.Media.DATA + " LIKE ?";
                args = new String[]{"%Pictures/Lofi/%"};
                fallbackSelection = selection;
            }
            result.addAll(queryPhotos(projection, selection, args, failed));
            if (result.isEmpty() && !failed[0]) {
                // Dar sorgu boşsa eski geniş sorguya düş: farklı alt yoldaki
                // (örn. Pictures/Lofi dışında kalan) kayıtlar kaçmasın.
                boolean[] fallbackFailed = {false};
                List<Photo> fallback = queryPhotos(projection, fallbackSelection,
                        new String[]{"%Lofi%"}, fallbackFailed);
                if (!fallback.isEmpty()) {
                    result.addAll(fallback);
                } else {
                    failed[0] = fallbackFailed[0];
                }
            }
            final boolean queryFailed = failed[0];
            final List<Photo> loaded = result;
            main.post(() -> {
                if (!isAlive()) return;
                loading = false;
                allPhotos.clear();
                allPhotos.addAll(loaded);
                requestRebuild(0L, false);
                if (queryFailed) {
                    Toast.makeText(GalleryActivity.this,
                            R.string.gallery_error, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    /** Tek MediaStore sorgusunu çalıştırır; başarısızlık {@code failed[0]} ile döner. */
    private List<Photo> queryPhotos(String[] projection, String selection,
                                    String[] selectionArgs, boolean[] failed) {
        List<Photo> result = new ArrayList<>();
        Cursor cursor = null;
        try {
            Uri uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            cursor = getContentResolver().query(uri, projection, selection, selectionArgs,
                    MediaStore.Images.Media.DATE_ADDED + " DESC");
            if (cursor == null) {
                failed[0] = true;
            } else {
                int idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
                int nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
                int dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED);
                while (cursor.moveToNext()) {
                    long id = cursor.getLong(idCol);
                    String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                    long seconds = dateCol >= 0 ? cursor.getLong(dateCol) : 0L;
                    long millis = seconds > 0 ? seconds * 1000L : System.currentTimeMillis();
                    result.add(new Photo(id, name, millis));
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Galeri sorgusu başarısız", e);
            failed[0] = true;
        } finally {
            if (cursor != null) cursor.close();
        }
        return result;
    }

    /**
     * Filtre/kapsam değişimini arka planda kurar. Aynı anda yalnızca son istek
     * uygulanır (nesil denetimi); ızgara istenirse önce söner, veri hazır
     * olduğunda fade-in ile açılır.
     */
    private void requestRebuild(long anchorMillis, boolean fadeOut) {
        final int generation = ++rebuildGeneration;
        pendingData = null;
        final List<Photo> snapshot = new ArrayList<>(allPhotos);
        final int filterSnapshot = filter;
        final int scopeSnapshot = scope;
        if (fadeOut && grid != null && grid.getWidth() > 0 && grid.getAlpha() > 0.01f) {
            startGridFadeOut(generation);
        } else {
            if (gridTransition != null) {
                gridTransition.cancel();
                gridTransition = null;
            }
            gridOutRunning = false;
        }
        if (dataIo == null || dataIo.isShutdown()) return;
        try {
            dataIo.execute(() -> {
                if (generation != rebuildGeneration) return;
                final GalleryData data = buildData(
                        snapshot, filterSnapshot, scopeSnapshot, anchorMillis);
                main.post(() -> {
                    if (!isAlive() || generation != rebuildGeneration) return;
                    if (gridOutRunning) {
                        pendingData = data;
                        pendingAnchorMillis = anchorMillis;
                    } else {
                        applyData(data, anchorMillis);
                        startGridFadeIn();
                    }
                });
            });
        } catch (RuntimeException ignored) {
            // Aktivite kapanırken yeni iş kabul edilmez.
        }
    }

    /** Filtre/kapsam/ızgara verisini tek geçişte, ana iş parçacığı dışında kurar. */
    private static GalleryData buildData(List<Photo> photos, int filter, int scope,
                                         long anchorMillis) {
        List<Photo> visible = new ArrayList<>();
        for (Photo photo : photos) {
            if (matchesFilter(photo, filter)) visible.add(photo);
        }
        List<Group> nextGroups = buildGroups(visible, scope);
        List<GridEntry> nextEntries = new ArrayList<>();
        List<Integer> nextStarts = buildEntries(nextGroups, nextEntries);
        Map<Long, Integer> index = new HashMap<>();
        for (int i = 0; i < visible.size(); i++) {
            index.put(visible.get(i).id, i);
        }
        int anchorGroup = 0;
        if (anchorMillis > 0L && !nextGroups.isEmpty()) {
            anchorGroup = groupIndexForDate(nextGroups, anchorMillis);
        }
        return new GalleryData(visible, nextGroups, nextEntries, index, nextStarts,
                anchorGroup);
    }

    /** Arka planda hazırlanan veriyi ana iş parçacığında tek seferde uygular. */
    private void applyData(GalleryData data, long anchorMillis) {
        visiblePhotos = data.visiblePhotos;
        groups = data.groups;
        entries = data.entries;
        visibleIndex = data.visibleIndex;
        groupEntryStarts = data.groupEntryStarts;
        grid.setItems(entries);
        int anchorGroup = 0;
        if (anchorMillis > 0L && !groups.isEmpty()) {
            anchorGroup = data.anchorGroup;
            if (anchorGroup >= 0 && anchorGroup < groupEntryStarts.size()) {
                grid.scrollToEntry(groupEntryStarts.get(anchorGroup), false);
            }
        }
        updateTopBar();
        updateEmptyState();
        updateRail(anchorGroup);
    }

    private static boolean matchesFilter(Photo photo, int filter) {
        if (filter == FILTER_ORIGINAL) return photo.original;
        if (filter == FILTER_FILM) return photo.film;
        return true;
    }

    private static List<Group> buildGroups(List<Photo> photos, int scope) {
        // Sirali (DATE_ADDED DESC) listede ayni kovadaki fotolar yanyana gelir:
        // son kovanin [bucketStart, bucketEnd) araligindaki foto Calendar/
        // format/String.format adimlarinin hicbirine girmeden dogrudan gruba
        // eklenir. Aralik disinda kalinca Calendar bir kez calisir; baslik yalniz
        // YENI grup olusurken formatlanir. Map semantiği (dagink ayni gunun tek
        // grupta birlesmesi) Integer anahtarla aynen korunur.
        // Baslik formatter'i yalnizca bu arka plan çağrısına aittir (thread-safe
        // olmayan SimpleDateFormat ana iş parçacığıyla paylaşılmaz).
        SimpleDateFormat titleFormat;
        if (scope == SCOPE_MONTH) {
            titleFormat = new SimpleDateFormat("MMMM yyyy", new Locale("tr", "TR"));
        } else if (scope == SCOPE_YEAR) {
            titleFormat = new SimpleDateFormat("yyyy", new Locale("tr", "TR"));
        } else {
            titleFormat = new SimpleDateFormat("dd MMMM yyyy", new Locale("tr", "TR"));
        }
        LinkedHashMap<Integer, Group> map = new LinkedHashMap<>();
        Calendar calendar = Calendar.getInstance();
        Group cachedGroup = null;
        long bucketStart = 0L;
        long bucketEnd = 0L;
        for (Photo photo : photos) {
            long millis = photo.dateMillis;
            if (cachedGroup != null && millis >= bucketStart && millis < bucketEnd) {
                cachedGroup.photos.add(photo);
                continue;
            }
            calendar.setTimeInMillis(millis);
            int year = calendar.get(Calendar.YEAR);
            int month = calendar.get(Calendar.MONTH) + 1;
            int day = calendar.get(Calendar.DAY_OF_MONTH);
            int key;
            int bucketField;
            if (scope == SCOPE_MONTH) {
                key = year * 100 + month;
                bucketField = Calendar.MONTH;
                calendar.set(year, month - 1, 1, 0, 0, 0);
            } else if (scope == SCOPE_YEAR) {
                key = year;
                bucketField = Calendar.YEAR;
                calendar.set(year, Calendar.JANUARY, 1, 0, 0, 0);
            } else {
                key = year * 10000 + month * 100 + day;
                bucketField = Calendar.DAY_OF_MONTH;
                calendar.set(year, month - 1, day, 0, 0, 0);
            }
            calendar.set(Calendar.MILLISECOND, 0);
            bucketStart = calendar.getTimeInMillis();
            calendar.add(bucketField, 1);
            bucketEnd = calendar.getTimeInMillis();

            Group group = map.get(key);
            if (group == null) {
                String title = titleFormat.format(new Date(millis));
                group = new Group(String.valueOf(key), title, millis);
                map.put(key, group);
            }
            cachedGroup = group;
            group.photos.add(photo);
        }
        return new ArrayList<>(map.values());
    }

    private static List<Integer> buildEntries(List<Group> groupList,
                                              List<GridEntry> result) {
        List<Integer> starts = new ArrayList<>();
        for (int g = 0; g < groupList.size(); g++) {
            Group group = groupList.get(g);
            starts.add(result.size());
            result.add(GridEntry.header(g, group.title));
            for (int start = 0; start < group.photos.size(); start += COLUMNS) {
                int end = Math.min(start + COLUMNS, group.photos.size());
                result.add(GridEntry.row(g, new ArrayList<>(group.photos.subList(start, end))));
            }
        }
        return starts;
    }

    private static int groupIndexForDate(List<Group> list, long millis) {
        int target = 0;
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).dateMillis <= millis) target = i;
            else break;
        }
        return target;
    }

    private long currentAnchorMillis() {
        int groupIndex = currentGroupIndex();
        if (groupIndex < 0 || groupIndex >= groups.size()) return 0L;
        return groups.get(groupIndex).dateMillis;
    }

    private int currentGroupIndex() {
        return grid == null ? 0 : grid.getCurrentGroupIndex();
    }

    /** Pinch ile gün → ay → yıl geçişi; ValueAnimator ile yumuşak yeniden kurulum. */
    private void changeScopeByPinch(int delta) {
        int next = Math.max(SCOPE_DAY, Math.min(SCOPE_YEAR, scope + delta));
        if (next == scope) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastScopeChange < 420L) return;
        lastScopeChange = now;
        long anchor = currentAnchorMillis();
        scope = next;
        requestRebuild(anchor, true);
    }

    /** Izgarayı söndürür; veri hazırsa ızgara boşken bekletir, değilse bitişi bekler. */
    private void startGridFadeOut(final int generation) {
        if (grid == null) return;
        if (gridTransition != null) gridTransition.cancel();
        gridOutRunning = true;
        final float startAlpha = Math.max(0f, Math.min(1f, grid.getAlpha()));
        final ValueAnimator out = ValueAnimator.ofFloat(startAlpha, 0f);
        out.setDuration(100);
        out.setInterpolator(new DecelerateInterpolator());
        out.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            grid.setAlpha(v);
            float s = 0.97f + 0.03f * v;
            grid.setScaleX(s);
            grid.setScaleY(s);
        });
        out.addListener(new AnimatorListenerAdapter() {
            private boolean canceled;

            @Override
            public void onAnimationCancel(Animator animation) {
                canceled = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (canceled) return;
                if (gridTransition == out) gridTransition = null;
                gridOutRunning = false;
                if (generation != rebuildGeneration) return;
                if (pendingData != null) {
                    GalleryData data = pendingData;
                    long anchor = pendingAnchorMillis;
                    pendingData = null;
                    applyData(data, anchor);
                    startGridFadeIn();
                }
            }
        });
        gridTransition = out;
        out.start();
    }

    private void startGridFadeIn() {
        if (grid == null) return;
        if (gridTransition != null) gridTransition.cancel();
        gridOutRunning = false;
        pendingData = null;
        grid.setAlpha(0f);
        grid.setScaleX(0.985f);
        grid.setScaleY(0.985f);
        final ValueAnimator in = ValueAnimator.ofFloat(0f, 1f);
        in.setDuration(220);
        in.setInterpolator(new DecelerateInterpolator());
        in.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            grid.setAlpha(v);
            float s = 0.985f + 0.015f * v;
            grid.setScaleX(s);
            grid.setScaleY(s);
        });
        in.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (gridTransition == in) gridTransition = null;
            }
        });
        gridTransition = in;
        in.start();
    }

    // ------------------------------------------------------------------
    // Küçük resimler
    // ------------------------------------------------------------------

    private final class GridBinder implements PhotoGrid.Binder {
        @Override
        public void bindThumb(Photo photo, ImageView image, boolean allowLoad) {
            GalleryActivity.this.bindThumb(photo, image, allowLoad);
        }

        @Override
        public String stamp(Photo photo) {
            return tileStamp(photo);
        }

        @Override
        public String describe(Photo photo) {
            return displayName(photo) + ", " + fullStamp(photo);
        }

        @Override
        public void open(Photo photo) {
            openViewer(photo);
        }
    }

    /**
     * Placeholder'dan fade-in. Kaydırma sürerken ({@code allowLoad == false})
     * decode başlatılmaz; kaydırma durunca grid görünen satırları yeniler.
     */
    private void bindThumb(final Photo photo, final ImageView image, boolean allowLoad) {
        if (photo == null || image == null) return;
        Object current = image.getTag();
        boolean same = current instanceof Long && ((Long) current).longValue() == photo.id;
        Bitmap cached = thumbCache.get(photo.id);
        if (cached != null) {
            if (!same || image.getDrawable() == null) {
                image.animate().cancel();
                image.setAlpha(1f);
                image.setImageBitmap(cached);
                image.setTag(photo.id);
            }
            return;
        }
        if (same && image.getDrawable() != null) return;
        image.animate().cancel();
        image.setImageDrawable(null);
        image.setAlpha(1f);
        image.setTag(photo.id);
        if (!allowLoad) return;
        // Viewer açıkken yeni küçük resim kuyruğa girmez; closeViewer
        // bittiğinde grid.refreshVisibleThumbs() kaldığı yerden sürdürür.
        if (isViewerOpen()) return;
        if (!pendingThumbs.add(photo.id)) return;
        final CancellationSignal signal = new CancellationSignal();
        pendingThumbSignals.put(photo.id, signal);
        Future<?> task = submit(() -> {
            final Bitmap bitmap = decodeThumb(photo.id, thumbTarget, signal);
            main.post(() -> {
                // İptal edilmiş bayat görev, aynı fotoğrafın yeni kaydını silmesin.
                if (pendingThumbSignals.get(photo.id) == signal) {
                    pendingThumbs.remove(photo.id);
                    pendingThumbTasks.remove(photo.id);
                    pendingThumbSignals.remove(photo.id);
                }
                if (!isAlive() || bitmap == null) return;
                thumbCache.put(photo.id, bitmap);
                Object tag = image.getTag();
                if (tag instanceof Long && ((Long) tag).longValue() == photo.id
                        && image.isAttachedToWindow()) {
                    image.setImageBitmap(bitmap);
                    image.setAlpha(0f);
                    image.animate().alpha(1f).setDuration(180).start();
                }
            });
        });
        if (task != null) {
            // main.post ancak bu ana iş parçacığı işini bitirince çalışır;
            // görev önceden tamamlansa bile kayıt silinmeden önce yazılır.
            pendingThumbTasks.put(photo.id, task);
        } else {
            pendingThumbs.remove(photo.id);
            pendingThumbSignals.remove(photo.id);
        }
    }

    private Future<?> submit(Runnable task) {
        if (io == null || io.isShutdown()) return null;
        try {
            return io.submit(task);
        } catch (RuntimeException ignored) {
            // Aktivite kapanırken yeni iş kabul edilmez.
            return null;
        }
    }

    private void submitViewer(Runnable task) {
        if (viewerIo == null || viewerIo.isShutdown()) return;
        try {
            viewerIo.execute(task);
        } catch (RuntimeException ignored) {
            // Aktivite kapanırken yeni iş kabul edilmez.
        }
    }

    /**
     * Bekleyen küçük resim işlerini iptal eder: kuyruktakiler hiç başlamaz,
     * çalışmakta olanlar API 29+ üzerinde sinyal ile durdurulur. Yalnızca
     * ana iş parçacığından çağrılır.
     */
    private void cancelPendingThumbs() {
        for (Future<?> task : pendingThumbTasks.values()) {
            if (task != null) task.cancel(false);
        }
        for (CancellationSignal signal : pendingThumbSignals.values()) {
            if (signal != null) signal.cancel();
        }
        pendingThumbTasks.clear();
        pendingThumbSignals.clear();
        pendingThumbs.clear();
    }

    /**
     * OS küçük resim kaynağı: API 29+ {@code loadThumbnail}, API 21-28
     * {@code MINI_KIND}. Kaynak bulunamazsa/hata verirse örneklemeli
     * {@link #decode} fallback'ine düşülür. İptal edilmiş sinyalde
     * fallback çalıştırılmaz (viewer açıkken boşa decode yapılmaz).
     * Kırpma/ölçekleme ImageView'daki CENTER_CROP ile yapılır; dönen
     * bitmap küçük olabilir.
     */
    private Bitmap decodeThumb(long id, int target, CancellationSignal signal) {
        if (signal != null && signal.isCanceled()) return null;
        Uri uri = ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        Bitmap bitmap = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                bitmap = getContentResolver().loadThumbnail(
                        uri, new Size(target, target), signal);
            } else {
                bitmap = MediaStore.Images.Thumbnails.getThumbnail(
                        getContentResolver(), id,
                        MediaStore.Images.Thumbnails.MINI_KIND, null);
            }
        } catch (Exception | OutOfMemoryError e) {
            if (signal != null && signal.isCanceled()) return null;
            Log.w(TAG, "OS küçük resmi alınamadı, decode fallback", e);
        }
        if (bitmap != null) return downscaleToFit(bitmap, target);
        if (signal != null && signal.isCanceled()) return null;
        return decode(id, target, true);
    }

    /** Sağlayıcının hedef boyutu aşan küçük resmini en-boy koruyarak küçültür. */
    private Bitmap downscaleToFit(Bitmap source, int target) {
        if (source == null || target <= 0) return source;
        int width = source.getWidth();
        int height = source.getHeight();
        int longest = Math.max(width, height);
        if (longest <= target || width <= 0 || height <= 0) return source;
        float scale = target / (float) longest;
        int newWidth = Math.max(1, Math.round(width * scale));
        int newHeight = Math.max(1, Math.round(height * scale));
        try {
            // Kaynak geri dönüştürülmez: ölçekli kopya bağımsızdır.
            return Bitmap.createScaledBitmap(source, newWidth, newHeight, true);
        } catch (Exception | OutOfMemoryError e) {
            Log.w(TAG, "Küçük resim küçültülemedi", e);
            return source;
        }
    }

    /** Küçük resim ve tam boy görüntü için örnekleme yaparak decode eder. */
    private Bitmap decode(long id, int target, boolean thumb) {
        Uri uri = ContentUris.withAppendedId(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        ContentResolver resolver = getContentResolver();

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = resolver.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        } catch (Exception e) {
            return null;
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;

        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= target
                || bounds.outHeight / (sample * 2) >= target) {
            sample *= 2;
        }

        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sample;
        options.inPreferredConfig = thumb ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;
        try (InputStream in = resolver.openInputStream(uri)) {
            return BitmapFactory.decodeStream(in, null, options);
        } catch (Exception | OutOfMemoryError e) {
            Log.w(TAG, "Görsel çözülemedi", e);
            return null;
        }
    }

    private String tileStamp(Photo photo) {
        Date date = new Date(photo.dateMillis);
        if (scope == SCOPE_MONTH) return getMonthClock().format(date);
        if (scope == SCOPE_YEAR) return getYearClock().format(date);
        return getDayClock().format(date);
    }

    private String fullStamp(Photo photo) {
        return getViewerStamp().format(new Date(photo.dateMillis));
    }

    private String displayName(Photo photo) {
        return photo.name == null || photo.name.trim().isEmpty()
                ? getString(R.string.gallery_untitled) : photo.name;
    }

    private String typeLabel(Photo photo) {
        return photo.original
                ? getString(R.string.gallery_filter_original)
                : getString(R.string.gallery_filter_film);
    }

    // ------------------------------------------------------------------
    // Ortak yardımcılar
    // ------------------------------------------------------------------

    private boolean isAlive() {
        return !isFinishing() && !isDestroyed();
    }

    private Typeface medium() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    private void applySystemBarTheme(boolean light) {
        Window window = getWindow();
        View decor = window.getDecorView();
        // Galeri ve viewer zeminleri koyu; sistem çubukları da koyu kalır ve
        // açık ikonlar kullanılır (API 23+ LIGHT_* bayrakları eklenmez).
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
        if (light) {
            window.setStatusBarColor(COLOR_BG);
            window.setNavigationBarColor(COLOR_BG);
        } else {
            window.setStatusBarColor(COLOR_VIEWER_BG);
            window.setNavigationBarColor(COLOR_VIEWER_BG);
        }
        decor.setSystemUiVisibility(flags);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------
    // Dahili görüntüleyici
    // ------------------------------------------------------------------

    private boolean viewerPaging;

    private TextView text(String value, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (typeface != null) tv.setTypeface(typeface);
        return tv;
    }

    /** Viewer agaci ilk acilista kurulur; onCreate'te eager kurulum yok. */
    private void ensureViewerBuilt() {
        if (viewerOverlay != null) return;
        buildViewer();
    }

    private void buildViewer() {
        viewerOverlay = new FrameLayout(this);
        viewerOverlay.setBackgroundColor(COLOR_VIEWER_BG);
        viewerOverlay.setVisibility(View.GONE);
        viewerOverlay.setClickable(true);

        viewerStage = new FrameLayout(this);
        viewerStage.setBackgroundColor(COLOR_VIEWER_BG);
        viewerStage.setClipChildren(true);
        for (int i = 0; i < viewerImages.length; i++) {
            ZoomImageView zoom = new ZoomImageView(this);
            zoom.setBackgroundColor(COLOR_VIEWER_BG);
            zoom.setOnSwipeListener(this::moveViewer);
            zoom.setOnTapListener(() ->
                    setViewerChrome(viewerHeader.getVisibility() != View.VISIBLE, true));
            zoom.setVisibility(View.GONE);
            viewerStage.addView(zoom, new FrameLayout.LayoutParams(MP, MP));
            viewerImages[i] = zoom;
        }
        viewerOverlay.addView(viewerStage, new FrameLayout.LayoutParams(MP, MP));

        viewerHeader = new LinearLayout(this);
        viewerHeader.setOrientation(LinearLayout.VERTICAL);
        viewerHeader.setBackgroundResource(R.drawable.gallery_viewer_top_scrim);
        viewerHeader.setPadding(dp(18), dp(12), dp(18), dp(14));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);

        viewerName = text("", 15, COLOR_TEXT, medium());
        viewerName.setMaxLines(1);
        viewerName.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(viewerName, new LinearLayout.LayoutParams(MP, WC));

        viewerMeta = text("", 12, COLOR_TEXT_SECONDARY, null);
        viewerMeta.setMaxLines(1);
        viewerMeta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(MP, WC);
        metaLp.topMargin = dp(2);
        names.addView(viewerMeta, metaLp);

        headerRow.addView(names, new LinearLayout.LayoutParams(0, WC, 1f));

        TextView close = text(getString(R.string.gallery_viewer_close), 14,
                COLOR_TEXT, medium());
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(12), dp(12), dp(12), dp(12));
        close.setClickable(true);
        close.setFocusable(true);
        close.setOnClickListener(v -> closeViewer());
        headerRow.addView(close, new LinearLayout.LayoutParams(WC, dp(48)));

        viewerHeader.addView(headerRow, new LinearLayout.LayoutParams(MP, WC));
        viewerOverlay.addView(viewerHeader,
                new FrameLayout.LayoutParams(MP, WC, Gravity.TOP));

        viewerFooter = new LinearLayout(this);
        viewerFooter.setOrientation(LinearLayout.HORIZONTAL);
        viewerFooter.setGravity(Gravity.CENTER);
        viewerFooter.setBackgroundResource(R.drawable.gallery_viewer_bottom_scrim);
        viewerFooter.setPadding(dp(16), dp(20), dp(16), dp(24));

        viewerCounter = text("", 12, COLOR_TEXT_SECONDARY, null);
        viewerCounter.setLetterSpacing(0.06f);
        viewerFooter.addView(viewerCounter, new LinearLayout.LayoutParams(WC, WC));

        viewerOverlay.addView(viewerFooter,
                new FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM));

        root.addView(viewerOverlay, new FrameLayout.LayoutParams(MP, MP));
    }

    private void openViewer(Photo photo) {
        Integer index = visibleIndex.get(photo.id);
        if (index == null) return;
        ensureViewerBuilt();
        viewerPhotos = new ArrayList<>(visiblePhotos);
        if (viewerPhotos.isEmpty()) return;
        viewerPosition = Math.max(0, Math.min(index, viewerPhotos.size() - 1));
        viewerPhoto = viewerPhotos.get(viewerPosition);
        viewerActive = 0;
        viewerPaging = false;
        pendingViewerImage = null;
        fullRequest++;
        if (viewerAnimator != null) viewerAnimator.cancel();
        for (ZoomImageView zoom : viewerImages) {
            zoom.animate().cancel();
            zoom.setVisibility(View.GONE);
            zoom.setImageBitmap(null);
            zoom.setAlpha(1f);
            zoom.setTranslationX(0f);
            zoom.setScaleX(1f);
            zoom.setScaleY(1f);
        }
        final ZoomImageView first = viewerImages[0];
        first.setVisibility(View.VISIBLE);
        first.setAlpha(0f);
        first.setImageBitmap(thumbCache.get(viewerPhoto.id));
        updateViewerText();
        viewerOverlay.setVisibility(View.VISIBLE);
        viewerOverlay.setAlpha(0f);
        applySystemBarTheme(false);
        setViewerChrome(true, false);
        // Tam boy decode ayrı havuzda; bekleyen küçük resimler iptal edilir.
        cancelPendingThumbs();
        loadFull(viewerPhoto);

        final ValueAnimator open = ValueAnimator.ofFloat(0f, 1f);
        open.setDuration(230);
        open.setInterpolator(new DecelerateInterpolator());
        open.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            viewerOverlay.setAlpha(v);
            float s = 0.94f + 0.06f * v;
            first.setScaleX(s);
            first.setScaleY(s);
            first.setAlpha(v);
        });
        open.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (viewerAnimator == open) viewerAnimator = null;
            }
        });
        viewerAnimator = open;
        open.start();
    }

    private void setViewerChrome(boolean visible, boolean animate) {
        if (viewerHeader == null || viewerFooter == null) return;
        viewerHeader.animate().cancel();
        viewerFooter.animate().cancel();
        if (!visible) {
            if (!animate) {
                viewerHeader.setVisibility(View.GONE);
                viewerFooter.setVisibility(View.GONE);
                viewerHeader.setAlpha(1f);
                viewerFooter.setAlpha(1f);
                return;
            }
            viewerHeader.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                if (viewerHeader.getAlpha() == 0f) viewerHeader.setVisibility(View.GONE);
            }).start();
            viewerFooter.animate().alpha(0f).setDuration(150).withEndAction(() -> {
                if (viewerFooter.getAlpha() == 0f) viewerFooter.setVisibility(View.GONE);
            }).start();
            return;
        }
        viewerHeader.setVisibility(View.VISIBLE);
        viewerFooter.setVisibility(View.VISIBLE);
        if (!animate) {
            viewerHeader.setAlpha(1f);
            viewerFooter.setAlpha(1f);
            return;
        }
        viewerHeader.setAlpha(0f);
        viewerFooter.setAlpha(0f);
        viewerHeader.animate().alpha(1f).setDuration(170).start();
        viewerFooter.animate().alpha(1f).setDuration(170).start();
    }

    private void moveViewer(int direction) {
        if (viewerOverlay == null || viewerOverlay.getVisibility() != View.VISIBLE) return;
        if (viewerPaging || viewerPhotos.isEmpty()) return;
        int next = viewerPosition + direction;
        if (next < 0 || next >= viewerPhotos.size()) return;
        viewerPosition = next;
        viewerPhoto = viewerPhotos.get(next);
        updateViewerText();
        animateViewerPhoto(direction);
    }

    /** ViewPager2 benzeri yatay geçiş: eski görsel kayar, yenisi yandan girer. */
    private void animateViewerPhoto(int direction) {
        final float width = viewerStage.getWidth();
        if (width <= 0f) {
            viewerImages[viewerActive].setImageBitmap(thumbCache.get(viewerPhoto.id));
            loadFull(viewerPhoto);
            return;
        }
        final ZoomImageView out = viewerImages[viewerActive];
        final ZoomImageView in = viewerImages[1 - viewerActive];
        viewerPaging = true;
        pendingViewerImage = in;
        out.animate().cancel();
        in.animate().cancel();
        in.setVisibility(View.VISIBLE);
        in.setImageBitmap(thumbCache.get(viewerPhoto.id));
        in.setAlpha(1f);
        in.setScaleX(1f);
        in.setScaleY(1f);
        in.setTranslationX(direction * width);

        out.animate().translationX(-direction * width).alpha(0f)
                .setDuration(230).setInterpolator(new DecelerateInterpolator()).start();
        in.animate().translationX(0f).alpha(1f)
                .setDuration(230).setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    out.setVisibility(View.GONE);
                    out.setImageBitmap(null);
                    out.setAlpha(1f);
                    out.setTranslationX(0f);
                    out.setScaleX(1f);
                    out.setScaleY(1f);
                    viewerActive = 1 - viewerActive;
                    viewerPaging = false;
                    if (pendingViewerImage == in) pendingViewerImage = null;
                }).start();
        loadFull(viewerPhoto);
    }

    private void updateViewerText() {
        if (viewerPosition < 0 || viewerPosition >= viewerPhotos.size()) return;
        Photo photo = viewerPhotos.get(viewerPosition);
        viewerName.setText(displayName(photo));
        viewerMeta.setText(getString(R.string.gallery_viewer_meta,
                typeLabel(photo), fullStamp(photo)));
        viewerCounter.setText(getString(R.string.gallery_viewer_counter,
                viewerPosition + 1, viewerPhotos.size()));
    }

    private void loadFull(final Photo photo) {
        Bitmap cached = fullCache.get(photo.id);
        if (cached != null) {
            applyFull(photo, cached);
            return;
        }
        final int request = ++fullRequest;
        submitViewer(() -> {
            // Kuyrukta beklerken sayfa değiştiyse bayat decode yapılmaz.
            if (request != fullRequest) return;
            final Bitmap bitmap = decode(photo.id, fullTarget, false);
            if (bitmap != null) fullCache.put(photo.id, bitmap);
            main.post(() -> {
                if (!isAlive() || request != fullRequest || viewerOverlay == null
                        || viewerOverlay.getVisibility() != View.VISIBLE) return;
                if (bitmap != null) {
                    applyFull(photo, bitmap);
                } else if (viewerPhoto != null && viewerPhoto.id == photo.id) {
                    Toast.makeText(GalleryActivity.this,
                            R.string.gallery_open_error, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void applyFull(Photo photo, Bitmap bitmap) {
        if (viewerPhoto == null || viewerPhoto.id != photo.id) return;
        ZoomImageView target = pendingViewerImage != null
                ? pendingViewerImage : viewerImages[viewerActive];
        target.setBitmapFade(bitmap);
    }

    private void closeViewer() {
        if (viewerOverlay == null || viewerOverlay.getVisibility() != View.VISIBLE) return;
        fullRequest++;
        if (viewerAnimator != null) viewerAnimator.cancel();
        final ZoomImageView active = viewerImages[viewerActive];
        final ValueAnimator close = ValueAnimator.ofFloat(1f, 0f);
        close.setDuration(200);
        close.setInterpolator(new DecelerateInterpolator());
        close.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            viewerOverlay.setAlpha(v);
            float s = 0.96f + 0.04f * v;
            active.setScaleX(s);
            active.setScaleY(s);
        });
        close.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (viewerAnimator != close) return;
                viewerAnimator = null;
                viewerOverlay.setVisibility(View.GONE);
                viewerOverlay.setAlpha(1f);
                for (ZoomImageView zoom : viewerImages) {
                    zoom.animate().cancel();
                    zoom.setVisibility(View.GONE);
                    zoom.setImageBitmap(null);
                    zoom.setAlpha(1f);
                    zoom.setTranslationX(0f);
                    zoom.setScaleX(1f);
                    zoom.setScaleY(1f);
                }
                viewerPhotos = new ArrayList<>();
                viewerPosition = -1;
                viewerPhoto = null;
                pendingViewerImage = null;
                viewerPaging = false;
                applySystemBarTheme(true);
                // Viewer havuzu açık kalır; bekleyen küçük resimler sürsün.
                if (isAlive() && grid != null) grid.refreshVisibleThumbs();
            }
        });
        viewerAnimator = close;
        close.start();
    }

    private boolean isViewerOpen() {
        return viewerOverlay != null && viewerOverlay.getVisibility() == View.VISIBLE;
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(android.R.anim.fade_in, R.anim.gallery_exit);
    }

    @Override
    public void onBackPressed() {
        if (isViewerOpen()) {
            closeViewer();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        rebuildGeneration++;
        pendingData = null;
        pendingAnchorMillis = 0L;
        gridOutRunning = false;
        if (gridTransition != null) gridTransition.cancel();
        if (filterAnimator != null) filterAnimator.cancel();
        if (viewerAnimator != null) viewerAnimator.cancel();
        cancelPendingThumbs();
        if (io != null) io.shutdownNow();
        if (dataIo != null) dataIo.shutdownNow();
        if (viewerIo != null) viewerIo.shutdownNow();
        if (main != null) main.removeCallbacksAndMessages(null);
        if (thumbCache != null) thumbCache.evictAll();
        if (fullCache != null) fullCache.evictAll();
        pendingThumbs.clear();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Veri modelleri
    // ------------------------------------------------------------------

    private static final class Photo {
        final long id;
        final String name;
        final long dateMillis;
        final boolean original;
        final boolean film;

        Photo(long id, String name, long dateMillis) {
            this.id = id;
            this.name = name;
            this.dateMillis = dateMillis;
            String upper = name == null ? "" : name.toUpperCase(Locale.US);
            this.original = upper.startsWith("ORIG_");
            this.film = upper.startsWith("LOFI_");
        }
    }

    private static final class Group {
        final String key;
        final String title;
        final long dateMillis;
        final List<Photo> photos = new ArrayList<>();

        Group(String key, String title, long dateMillis) {
            this.key = key;
            this.title = title;
            this.dateMillis = dateMillis;
        }
    }

    private static final class GridEntry {
        final int type;
        final int groupIndex;
        final String title;
        final List<Photo> photos;

        private GridEntry(int type, int groupIndex, String title, List<Photo> photos) {
            this.type = type;
            this.groupIndex = groupIndex;
            this.title = title;
            this.photos = photos;
        }

        static GridEntry header(int groupIndex, String title) {
            return new GridEntry(ITEM_HEADER, groupIndex, title, null);
        }

        static GridEntry row(int groupIndex, List<Photo> photos) {
            return new GridEntry(ITEM_ROW, groupIndex, null, photos);
        }
    }

    /** Arka plan kurulumundan ana iş parçacığına tek seferde taşınan anlık görüntü. */
    private static final class GalleryData {
        final List<Photo> visiblePhotos;
        final List<Group> groups;
        final List<GridEntry> entries;
        final Map<Long, Integer> visibleIndex;
        final List<Integer> groupEntryStarts;
        final int anchorGroup;

        GalleryData(List<Photo> visiblePhotos, List<Group> groups, List<GridEntry> entries,
                    Map<Long, Integer> visibleIndex, List<Integer> groupEntryStarts,
                    int anchorGroup) {
            this.visiblePhotos = visiblePhotos;
            this.groups = groups;
            this.entries = entries;
            this.visibleIndex = visibleIndex;
            this.groupEntryStarts = groupEntryStarts;
            this.anchorGroup = anchorGroup;
        }
    }

    // ------------------------------------------------------------------
    // Akıcı ızgara: kendi geri dönüşümlü ViewGroup'umuz
    // (androidx RecyclerView bağımlılığı projede yok; build dosyasına
    //  dokunmadan aynı sözleşme: sabit boyut, view recycling, sticky header)
    // ------------------------------------------------------------------

    public static final class PhotoGrid extends ViewGroup {

        interface Binder {
            void bindThumb(Photo photo, ImageView image, boolean allowLoad);

            String stamp(Photo photo);

            String describe(Photo photo);

            void open(Photo photo);
        }

        interface ScopeListener {
            void onScopeStep(int delta);
        }

        interface Listener {
            void onScrollStateChanged(boolean scrolling);

            void onGroupChanged(int groupIndex);
        }

        private static final class ChildParams extends ViewGroup.LayoutParams {
            final int itemIndex;

            ChildParams(int width, int height, int itemIndex) {
                super(width, height);
                this.itemIndex = itemIndex;
            }
        }

        private final List<GridEntry> items = new ArrayList<>();
        private int[] itemTops = new int[0];
        private int[] itemHeights = new int[0];
        private int[] groupHeaderItem = new int[0];
        private String[] groupTitles = new String[0];

        private final List<TextView> headerPool = new ArrayList<>();
        private final List<PhotoRow> rowPool = new ArrayList<>();
        private final TextView sticky;
        private final int headerHeight;
        private final int gap;

        private int contentWidth;
        private int cellSize;
        private int contentHeight;
        private int maxScroll;
        private int scrollY;
        private int visibleFirst = -1;
        private int visibleLast = -1;
        private int calculatedFirst = -1;
        private int calculatedLast = -1;
        private int pendingEntry = -1;
        private boolean layoutDirty = true;

        private final Scroller scroller;
        private final int touchSlop;
        private final int minFling;
        private final ScaleGestureDetector scaleDetector;
        private VelocityTracker velocity;
        private float downX;
        private float downY;
        private float lastTouchY;
        private boolean dragging;
        private boolean scrolling;
        private boolean animatingScroll;
        private boolean pinchFired;
        private float pinchAccum = 1f;

        private Binder binder;
        private ScopeListener scopeListener;
        private Listener listener;

        public PhotoGrid(Context context) {
            this(context, null);
        }

        public PhotoGrid(Context context, AttributeSet attrs) {
            super(context, attrs);
            setFocusable(true);
            setClipToPadding(false);
            // Sticky başlık her zaman en üstte çizilir; bringChildToFront her
            // layout'ta requestLayout tetikleyip sonsuz ölçüm döngüsü açmasın.
            setChildrenDrawingOrderEnabled(true);
            float density = getResources().getDisplayMetrics().density;
            headerHeight = Math.round(54f * density);
            gap = Math.max(1, Math.round(2f * density));

            sticky = createHeaderView(context);
            sticky.setVisibility(View.GONE);
            addView(sticky);

            scroller = new Scroller(context);
            ViewConfiguration configuration = ViewConfiguration.get(context);
            touchSlop = configuration.getScaledTouchSlop();
            minFling = configuration.getScaledMinimumFlingVelocity();

            scaleDetector = new ScaleGestureDetector(context,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScaleBegin(ScaleGestureDetector detector) {
                            abortFling();
                            dragging = false;
                            setScrolling(false);
                            return true;
                        }

                        @Override
                        public boolean onScale(ScaleGestureDetector detector) {
                            if (pinchFired) return true;
                            float factor = detector.getScaleFactor();
                            if (factor <= 0f) return true;
                            pinchAccum *= factor;
                            if (pinchAccum >= 1.45f) {
                                pinchFired = true;
                                pinchAccum = 1f;
                                if (scopeListener != null) scopeListener.onScopeStep(1);
                            } else if (pinchAccum <= 0.72f) {
                                pinchFired = true;
                                pinchAccum = 1f;
                                if (scopeListener != null) scopeListener.onScopeStep(-1);
                            }
                            return true;
                        }

                        @Override
                        public void onScaleEnd(ScaleGestureDetector detector) {
                            pinchAccum = 1f;
                            pinchFired = false;
                        }
                    });
        }

        private static TextView createHeaderView(Context context) {
            float density = context.getResources().getDisplayMetrics().density;
            TextView tv = new TextView(context);
            tv.setTextColor(COLOR_TEXT);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f);
            tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tv.setBackgroundColor(COLOR_BG);
            tv.setPadding(Math.round(4f * density), 0, Math.round(4f * density),
                    Math.round(6f * density));
            tv.setGravity(Gravity.BOTTOM | Gravity.START);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            return tv;
        }

        void setBinder(Binder binder) {
            this.binder = binder;
        }

        void setScopeListener(ScopeListener listener) {
            this.scopeListener = listener;
        }

        void setListener(Listener listener) {
            this.listener = listener;
        }

        boolean isScrolling() {
            return scrolling;
        }

        int getCurrentGroupIndex() {
            int group = groupAtScroll();
            return group < 0 ? 0 : group;
        }

        void setItems(List<GridEntry> next) {
            abortFling();
            for (int i = getChildCount() - 1; i >= 0; i--) {
                View child = getChildAt(i);
                if (child == sticky) continue;
                removeView(child);
                recycle(child);
            }
            items.clear();
            items.addAll(next);
            buildGroupIndex();
            pendingEntry = -1;
            layoutDirty = true;
            visibleFirst = -1;
            visibleLast = -1;
            requestLayout();
            invalidate();
        }

        private void buildGroupIndex() {
            int maxGroup = -1;
            for (GridEntry entry : items) {
                if (entry.groupIndex > maxGroup) maxGroup = entry.groupIndex;
            }
            groupHeaderItem = new int[maxGroup + 1];
            groupTitles = new String[maxGroup + 1];
            for (int i = 0; i < groupHeaderItem.length; i++) groupHeaderItem[i] = -1;
            for (int i = 0; i < items.size(); i++) {
                GridEntry entry = items.get(i);
                if (entry.type == ITEM_HEADER && entry.groupIndex >= 0
                        && entry.groupIndex < groupHeaderItem.length) {
                    groupHeaderItem[entry.groupIndex] = i;
                    groupTitles[entry.groupIndex] = entry.title;
                }
            }
        }

        void scrollToEntry(int index, boolean smooth) {
            if (index < 0 || index >= items.size()) return;
            if (getWidth() == 0 || itemTops.length != items.size() || layoutDirty) {
                pendingEntry = index;
                return;
            }
            int target = clamp(itemTops[index]);
            if (smooth) {
                scroller.forceFinished(true);
                scroller.startScroll(0, scrollY, 0, target - scrollY, 320);
                animatingScroll = true;
                setScrolling(true);
                postInvalidateOnAnimation();
            } else {
                setScrollYInternal(target);
                setScrolling(false);
            }
        }

        void refreshVisibleThumbs() {
            if (binder == null) return;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child instanceof PhotoRow) {
                    ((PhotoRow) child).refreshThumbs(binder, true);
                }
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = resolveSize(getSuggestedMinimumWidth(), widthSpec);
            int height = resolveSize(getSuggestedMinimumHeight(), heightSpec);
            setMeasuredDimension(width, height);

            int newContentWidth = Math.max(0, width - getPaddingLeft() - getPaddingRight());
            int newCellSize = newContentWidth > 0
                    ? Math.max(1, (newContentWidth - gap * (COLUMNS - 1)) / COLUMNS) : 0;
            // Geometri onbellegi: itemTops/itemHeights yalniz setItems
            // (layoutDirty) veya genislik/hucre boyutu degisince yeniden
            // hesaplanir. Kaydirma sirasinda setScrollYInternal'in tetikledigi
            // requestLayout -> onMeasure artik O(n) dongu+tahsis yapmaz (O(1)).
            boolean geometryStale = layoutDirty
                    || newContentWidth != contentWidth
                    || newCellSize != cellSize
                    || itemTops.length != items.size()
                    || itemHeights.length != items.size();
            contentWidth = newContentWidth;
            cellSize = newCellSize;
            if (geometryStale) {
                if (itemTops.length != items.size()) itemTops = new int[items.size()];
                if (itemHeights.length != items.size()) itemHeights = new int[items.size()];
                int y = 0;
                for (int i = 0; i < items.size(); i++) {
                    GridEntry entry = items.get(i);
                    int itemHeight = entry.type == ITEM_HEADER ? headerHeight : cellSize;
                    itemTops[i] = y;
                    itemHeights[i] = itemHeight;
                    y += itemHeight;
                    if (entry.type == ITEM_ROW) y += gap;
                }
                contentHeight = y;
            }
            int viewportHeight = Math.max(0, height - getPaddingTop() - getPaddingBottom());
            maxScroll = Math.max(0, contentHeight - viewportHeight);
            scrollY = clamp(scrollY);
            layoutDirty = false;
            if (geometryStale) {
                sticky.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(headerHeight, MeasureSpec.EXACTLY));
            }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            if (items.isEmpty() || itemTops.length != items.size()) {
                recycleAllExceptSticky();
                sticky.setVisibility(View.GONE);
                visibleFirst = -1;
                visibleLast = -1;
                return;
            }
            if (pendingEntry >= 0 && pendingEntry < itemTops.length) {
                scrollY = clamp(itemTops[pendingEntry]);
                pendingEntry = -1;
            }
            calculateRange();
            visibleFirst = calculatedFirst;
            visibleLast = calculatedLast;
            if (visibleFirst < 0) {
                recycleAllExceptSticky();
                sticky.setVisibility(View.GONE);
                return;
            }
            for (int i = getChildCount() - 1; i >= 0; i--) {
                View child = getChildAt(i);
                if (child == sticky) continue;
                ChildParams lp = (ChildParams) child.getLayoutParams();
                if (lp.itemIndex < visibleFirst || lp.itemIndex > visibleLast) {
                    removeViewInLayout(child);
                    recycle(child);
                }
            }
            for (int i = visibleFirst; i <= visibleLast; i++) {
                GridEntry entry = items.get(i);
                View child = findChild(i);
                if (child != null && typeMismatch(child, entry)) {
                    removeViewInLayout(child);
                    recycle(child);
                    child = null;
                }
                if (child == null) {
                    child = entry.type == ITEM_HEADER ? obtainHeader() : obtainRow();
                    addViewInLayout(child, -1,
                            new ChildParams(contentWidth, itemHeights[i], i), true);
                    bind(child, entry);
                }
                child.measure(MeasureSpec.makeMeasureSpec(contentWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(itemHeights[i], MeasureSpec.EXACTLY));
                int top = getPaddingTop() + itemTops[i] - scrollY;
                child.layout(getPaddingLeft(), top,
                        getPaddingLeft() + contentWidth, top + itemHeights[i]);
            }
            positionSticky();
            notifyGroupChanged();
        }

        @Override
        protected int getChildDrawingOrder(int childCount, int drawingPosition) {
            int stickyIndex = indexOfChild(sticky);
            if (stickyIndex < 0) return drawingPosition;
            if (drawingPosition == childCount - 1) return stickyIndex;
            return drawingPosition < stickyIndex ? drawingPosition : drawingPosition + 1;
        }

        private boolean typeMismatch(View child, GridEntry entry) {
            boolean isRow = child instanceof PhotoRow;
            return (entry.type == ITEM_ROW) != isRow;
        }

        private View findChild(int itemIndex) {
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child == sticky) continue;
                ChildParams lp = (ChildParams) child.getLayoutParams();
                if (lp.itemIndex == itemIndex) return child;
            }
            return null;
        }

        private TextView obtainHeader() {
            if (!headerPool.isEmpty()) return headerPool.remove(headerPool.size() - 1);
            return createHeaderView(getContext());
        }

        private PhotoRow obtainRow() {
            if (!rowPool.isEmpty()) return rowPool.remove(rowPool.size() - 1);
            return new PhotoRow(getContext());
        }

        private void bind(View child, GridEntry entry) {
            if (child instanceof PhotoRow) {
                ((PhotoRow) child).bind(entry.photos, binder, !scrolling);
            } else if (child instanceof TextView) {
                ((TextView) child).setText(entry.title);
            }
        }

        private void recycle(View child) {
            if (child instanceof PhotoRow) {
                PhotoRow row = (PhotoRow) child;
                row.cancelAnimations();
                if (rowPool.size() < 10) rowPool.add(row);
            } else if (child instanceof TextView && child != sticky) {
                if (headerPool.size() < 8) headerPool.add((TextView) child);
            }
        }

        private void recycleAllExceptSticky() {
            for (int i = getChildCount() - 1; i >= 0; i--) {
                View child = getChildAt(i);
                if (child == sticky) continue;
                removeViewInLayout(child);
                recycle(child);
            }
        }

        private void calculateRange() {
            calculatedFirst = -1;
            calculatedLast = -1;
            int count = items.size();
            if (itemTops.length != count) return;
            int viewportHeight = getHeight() - getPaddingTop() - getPaddingBottom();
            if (viewportHeight <= 0) return;

            int low = 0;
            int high = count - 1;
            int first = -1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (itemTops[mid] + itemHeights[mid] > scrollY) {
                    first = mid;
                    high = mid - 1;
                } else {
                    low = mid + 1;
                }
            }
            if (first < 0) return;
            int limit = scrollY + viewportHeight;
            if (itemTops[first] >= limit) return;
            int last = first;
            while (last + 1 < count && itemTops[last + 1] < limit) last++;
            calculatedFirst = first;
            calculatedLast = last;
        }

        private int groupAtScroll() {
            int count = items.size();
            if (count == 0 || itemTops.length != count) return -1;
            int low = 0;
            int high = count - 1;
            int index = -1;
            while (low <= high) {
                int mid = (low + high) >>> 1;
                if (itemTops[mid] + itemHeights[mid] > scrollY) {
                    index = mid;
                    high = mid - 1;
                } else {
                    low = mid + 1;
                }
            }
            if (index < 0) index = count - 1;
            return items.get(index).groupIndex;
        }

        private void positionSticky() {
            if (items.isEmpty() || groupHeaderItem.length == 0
                    || itemTops.length != items.size()) {
                sticky.setVisibility(View.GONE);
                return;
            }
            int group = groupAtScroll();
            if (group < 0 || group >= groupHeaderItem.length || groupHeaderItem[group] < 0) {
                sticky.setVisibility(View.GONE);
                return;
            }
            int headerIndex = groupHeaderItem[group];
            if (headerIndex >= itemTops.length) {
                sticky.setVisibility(View.GONE);
                return;
            }
            int nextTop = group + 1 < groupHeaderItem.length
                    && groupHeaderItem[group + 1] >= 0
                    ? itemTops[groupHeaderItem[group + 1]] : Integer.MAX_VALUE;
            int top = getPaddingTop() + Math.min(0, nextTop - scrollY - headerHeight);
            sticky.setText(groupTitles[group]);
            sticky.setVisibility(View.VISIBLE);
            sticky.layout(getPaddingLeft(), top,
                    getPaddingLeft() + contentWidth, top + headerHeight);
        }

        private void setScrollYInternal(int value) {
            int clamped = clamp(value);
            if (clamped == scrollY) return;
            int delta = clamped - scrollY;
            scrollY = clamped;
            for (int i = 0; i < getChildCount(); i++) {
                View child = getChildAt(i);
                if (child == sticky) continue;
                child.offsetTopAndBottom(-delta);
            }
            calculateRange();
            if (calculatedFirst != visibleFirst || calculatedLast != visibleLast) {
                requestLayout();
            } else {
                positionSticky();
            }
            notifyGroupChanged();
            invalidate();
        }

        private void notifyGroupChanged() {
            if (listener == null) return;
            int group = groupAtScroll();
            if (group < 0) return;
            listener.onGroupChanged(group);
        }

        private void setScrolling(boolean value) {
            if (scrolling == value) return;
            scrolling = value;
            if (listener != null) listener.onScrollStateChanged(value);
        }

        private void startFling(float velocityY) {
            if (Math.abs(velocityY) < minFling) {
                setScrolling(false);
                return;
            }
            scroller.forceFinished(true);
            scroller.fling(0, scrollY, 0, (int) velocityY, 0, 0, 0, maxScroll);
            if (scroller.isFinished()) {
                animatingScroll = false;
                setScrolling(false);
                return;
            }
            animatingScroll = true;
            setScrolling(true);
            postInvalidateOnAnimation();
        }

        private void abortFling() {
            if (animatingScroll || !scroller.isFinished()) {
                scroller.forceFinished(true);
                animatingScroll = false;
                setScrolling(false);
            }
        }

        @Override
        public void computeScroll() {
            if (!animatingScroll) return;
            if (scroller.computeScrollOffset()) {
                setScrollYInternal(scroller.getCurrY());
                if (scroller.isFinished()) {
                    animatingScroll = false;
                    setScrolling(false);
                } else {
                    postInvalidateOnAnimation();
                }
            } else {
                animatingScroll = false;
                setScrolling(false);
            }
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            scaleDetector.onTouchEvent(event);
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                if (velocity == null) velocity = VelocityTracker.obtain();
                else velocity.clear();
                downX = event.getX();
                downY = event.getY();
                lastTouchY = event.getY();
                dragging = false;
            }
            if (velocity != null) velocity.addMovement(event);
            boolean handled = super.dispatchTouchEvent(event);
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (dragging) {
                    if (action == MotionEvent.ACTION_UP && velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        float vy = velocity.getYVelocity();
                        if (Math.abs(vy) >= minFling) startFling(-vy);
                        else setScrolling(false);
                    } else {
                        setScrolling(false);
                    }
                }
                if (velocity != null) {
                    velocity.recycle();
                    velocity = null;
                }
                dragging = false;
            }
            return handled;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    lastTouchY = event.getY();
                    dragging = false;
                    abortFling();
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() > 1) {
                        dragging = false;
                        abortFling();
                        return true;
                    }
                    if (!dragging) {
                        float dy = event.getY() - downY;
                        float dx = event.getX() - downX;
                        if (Math.abs(dy) > touchSlop && Math.abs(dy) >= Math.abs(dx)) {
                            dragging = true;
                            lastTouchY = event.getY();
                            abortFling();
                            setScrolling(true);
                            requestDisallowInterceptTouchEvent(true);
                            return true;
                        }
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    abortFling();
                    lastTouchY = event.getY();
                    dragging = true;
                    setScrolling(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (event.getPointerCount() > 1) {
                        lastTouchY = event.getY();
                        return true;
                    }
                    float y = event.getY();
                    float delta = lastTouchY - y;
                    lastTouchY = y;
                    if (delta != 0f) setScrollYInternal(scrollY + (int) delta);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    setScrolling(false);
                    return true;
                default:
                    return true;
            }
        }

        @Override
        protected int computeVerticalScrollOffset() {
            return scrollY;
        }

        @Override
        protected int computeVerticalScrollRange() {
            return contentHeight;
        }

        @Override
        protected int computeVerticalScrollExtent() {
            return Math.max(1, getHeight() - getPaddingTop() - getPaddingBottom());
        }

        private int clamp(int value) {
            return Math.max(0, Math.min(maxScroll, value));
        }
    }

    // ------------------------------------------------------------------
    // Izgara satırı: 4 kare, geri dönüşümlü tutucular
    // ------------------------------------------------------------------

    private static final class PhotoRow extends LinearLayout {
        private final FrameLayout[] tiles = new FrameLayout[COLUMNS];
        private final ImageView[] images = new ImageView[COLUMNS];
        private final TextView[] stamps = new TextView[COLUMNS];
        private final long[] boundIds = new long[COLUMNS];
        private List<Photo> photos = new ArrayList<>();

        PhotoRow(Context context) {
            super(context);
            setOrientation(HORIZONTAL);
            float density = getResources().getDisplayMetrics().density;
            int gap = Math.max(1, Math.round(2f * density));
            for (int i = 0; i < COLUMNS; i++) {
                boundIds[i] = -1L;
                FrameLayout tile = new FrameLayout(context);
                tile.setBackgroundResource(R.drawable.gallery_tile_bg);
                tile.setClipToOutline(true);
                tile.setClickable(true);
                tile.setFocusable(true);

                ImageView image = new ImageView(context);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                tile.addView(image, new FrameLayout.LayoutParams(MP, MP));

                TextView stamp = new TextView(context);
                stamp.setTextColor(COLOR_TEXT);
                stamp.setTextSize(10f);
                stamp.setMaxLines(1);
                stamp.setEllipsize(TextUtils.TruncateAt.END);
                stamp.setShadowLayer(Math.max(1f, 2f * density), 0f, density, 0xCC15110E);
                stamp.setPadding(Math.round(5f * density), Math.round(2f * density),
                        Math.round(5f * density), Math.round(2f * density));
                tile.addView(stamp, new FrameLayout.LayoutParams(WC, WC,
                        Gravity.BOTTOM | Gravity.START));

                LinearLayout.LayoutParams tileLp =
                        new LinearLayout.LayoutParams(0, MP, 1f);
                if (i < COLUMNS - 1) tileLp.rightMargin = gap;
                addView(tile, tileLp);

                tiles[i] = tile;
                images[i] = image;
                stamps[i] = stamp;
            }
        }

        void bind(List<Photo> list, PhotoGrid.Binder binder, boolean allowLoad) {
            photos = list == null ? new ArrayList<>() : list;
            for (int i = 0; i < COLUMNS; i++) {
                if (i >= photos.size()) {
                    tiles[i].setVisibility(View.INVISIBLE);
                    tiles[i].setOnClickListener(null);
                    tiles[i].setContentDescription(null);
                    stamps[i].setText("");
                    boundIds[i] = -1L;
                    images[i].animate().cancel();
                    images[i].setImageDrawable(null);
                    images[i].setTag(null);
                    continue;
                }
                final Photo photo = photos.get(i);
                tiles[i].setVisibility(View.VISIBLE);
                stamps[i].setText(binder.stamp(photo));
                tiles[i].setContentDescription(binder.describe(photo));
                tiles[i].setOnClickListener(v -> binder.open(photo));
                if (boundIds[i] != photo.id) {
                    boundIds[i] = photo.id;
                    images[i].animate().cancel();
                    images[i].setImageDrawable(null);
                    images[i].setAlpha(1f);
                    images[i].setTag(null);
                }
                binder.bindThumb(photo, images[i], allowLoad);
            }
        }

        void refreshThumbs(PhotoGrid.Binder binder, boolean allowLoad) {
            for (int i = 0; i < photos.size() && i < COLUMNS; i++) {
                binder.bindThumb(photos.get(i), images[i], allowLoad);
            }
        }

        void cancelAnimations() {
            for (ImageView image : images) {
                image.animate().cancel();
                image.setAlpha(1f);
            }
        }
    }

    // ------------------------------------------------------------------
    // Sağ hızlı gezinme çubuğu (animasyonlu thumb)
    // ------------------------------------------------------------------

    private static final class IndexRail extends View {
        interface Listener {
            void onGroupSelected(int index);
        }

        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<String> labels = new ArrayList<>();
        private final float density;
        private final int padTop;
        private final int padBottom;
        private final int amber;
        private final int muted;
        private final int outline;
        private float animatedIndex;
        private int current;
        private int lastTouched = -1;
        private Listener listener;
        private ValueAnimator animator;

        IndexRail(Context context) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            padTop = Math.round(12f * density);
            padBottom = Math.round(12f * density);
            amber = COLOR_ACCENT;
            muted = COLOR_RAIL_MUTED;
            outline = COLOR_RAIL_OUTLINE;
            textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f,
                    context.getResources().getDisplayMetrics()));
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            thumbPaint.setColor(amber);
        }

        void setListener(Listener listener) {
            this.listener = listener;
        }

        void setData(List<String> newLabels, int currentIndex) {
            boolean changed = labels.size() != newLabels.size();
            if (!changed) {
                for (int i = 0; i < labels.size(); i++) {
                    if (!labels.get(i).equals(newLabels.get(i))) {
                        changed = true;
                        break;
                    }
                }
            }
            labels.clear();
            labels.addAll(newLabels);
            int clamped = Math.max(0, Math.min(currentIndex, labels.size() - 1));
            current = clamped;
            if (changed) {
                if (animator != null) animator.cancel();
                animatedIndex = clamped;
                invalidate();
            } else {
                animateTo(clamped);
            }
        }

        void setCurrent(int index) {
            if (labels.isEmpty()) return;
            int clamped = Math.max(0, Math.min(index, labels.size() - 1));
            if (clamped == current) return;
            current = clamped;
            animateTo(clamped);
        }

        private void animateTo(float target) {
            if (animator != null) animator.cancel();
            animator = ValueAnimator.ofFloat(animatedIndex, target);
            animator.setDuration(200);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(a -> {
                animatedIndex = (Float) a.getAnimatedValue();
                invalidate();
            });
            animator.start();
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            super.onDraw(canvas);
            int count = labels.size();
            if (count == 0) return;
            int usable = getHeight() - padTop - padBottom;
            if (usable <= 0) return;

            int maxLabels = Math.max(2, usable / Math.max(1, Math.round(18f * density)));
            int step = Math.max(1, (int) Math.ceil(count / (double) maxLabels));
            float tickRight = getWidth() - Math.round(3f * density);
            float tickLeft = tickRight - Math.round(2f * density);

            float markerY = indexToY(animatedIndex, count, usable);
            float half = Math.round(7f * density);
            canvas.drawRoundRect(getWidth() - Math.round(9f * density), markerY - half,
                    getWidth() - Math.round(3f * density), markerY + half,
                    Math.round(3f * density), Math.round(3f * density), thumbPaint);

            for (int i = 0; i < count; i++) {
                float y = indexToY(i, count, usable);
                boolean active = i == current;
                boolean visibleTick = active || i == 0 || i == count - 1 || i % step == 0;
                if (!visibleTick) continue;
                tickPaint.setColor(active ? amber : outline);
                float thickness = active ? Math.max(2f, density * 2f) : Math.max(1f, density);
                canvas.drawRect(tickLeft, y - thickness / 2f, tickRight,
                        y + thickness / 2f, tickPaint);

                textPaint.setColor(active ? amber : muted);
                String label = labels.get(i);
                float tw = textPaint.measureText(label);
                float ty = y - (textPaint.ascent() + textPaint.descent()) / 2f;
                canvas.drawText(label, tickLeft - 3f * density - tw, ty, textPaint);
            }
        }

        private float indexToY(float index, int count, int usable) {
            if (count <= 1) return padTop + usable / 2f;
            float clamped = Math.max(0f, Math.min(index, count - 1));
            return padTop + usable * (clamped / (float) (count - 1));
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (labels.isEmpty()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    lastTouched = -1;
                    selectAt(event.getY());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    selectAt(event.getY());
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    lastTouched = -1;
                    return true;
                default:
                    return true;
            }
        }

        private void selectAt(float y) {
            int count = labels.size();
            if (count == 0) return;
            int usable = getHeight() - padTop - padBottom;
            int index;
            if (count == 1 || usable <= 0) {
                index = 0;
            } else {
                float t = (y - padTop) / usable;
                index = Math.round(t * (count - 1));
                index = Math.max(0, Math.min(count - 1, index));
            }
            if (index == lastTouched) return;
            lastTouched = index;
            current = index;
            animateTo(index);
            if (listener != null) listener.onGroupSelected(index);
        }
    }

    // ------------------------------------------------------------------
    // Görüntüleyici: pinch zoom + pan + yatay kaydırma
    // ------------------------------------------------------------------

    private static final class ZoomImageView extends ImageView {
        interface SwipeListener {
            void onSwipe(int direction);
        }

        interface TapListener {
            void onTap();
        }

        private final Matrix imageMatrix = new Matrix();
        private final float[] matrixValues = new float[9];
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector tapDetector;
        private Bitmap bitmap;
        private float minScale = 1f;
        private float maxScale = 4f;
        private float lastX;
        private float lastY;
        private float downX;
        private float downY;
        private boolean suppressSwipe;
        private SwipeListener swipeListener;
        private TapListener tapListener;

        ZoomImageView(Context context) {
            super(context);
            setScaleType(ScaleType.MATRIX);

            scaleDetector = new ScaleGestureDetector(context,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScale(ScaleGestureDetector detector) {
                            if (bitmap == null) return true;
                            float current = currentScale();
                            if (current <= 0f) return true;
                            float factor = detector.getScaleFactor();
                            float target = current * factor;
                            if (target < minScale) factor = minScale / current;
                            else if (target > maxScale) factor = maxScale / current;
                            imageMatrix.postScale(factor, factor,
                                    detector.getFocusX(), detector.getFocusY());
                            clamp();
                            setImageMatrix(imageMatrix);
                            return true;
                        }
                    });

            tapDetector = new GestureDetector(context,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override
                        public boolean onDown(MotionEvent e) {
                            return true;
                        }

                        @Override
                        public boolean onSingleTapConfirmed(MotionEvent e) {
                            if (tapListener != null) tapListener.onTap();
                            return true;
                        }

                        @Override
                        public boolean onDoubleTap(MotionEvent e) {
                            if (bitmap == null) return false;
                            float current = currentScale();
                            if (current > minScale * 1.05f) {
                                resetImage();
                                return true;
                            }
                            float target = Math.min(maxScale, current * 2.5f);
                            float factor = target / current;
                            imageMatrix.postScale(factor, factor, e.getX(), e.getY());
                            clamp();
                            setImageMatrix(imageMatrix);
                            return true;
                        }
                    });
        }

        void setOnSwipeListener(SwipeListener listener) {
            swipeListener = listener;
        }

        void setOnTapListener(TapListener listener) {
            tapListener = listener;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            bitmap = bm;
            if (bm == null) {
                imageMatrix.reset();
                setImageMatrix(imageMatrix);
                return;
            }
            resetImage();
        }

        /** Thumbnail'dan tam boya geçişte kısa cross-fade. */
        void setBitmapFade(Bitmap bm) {
            if (bm == null) {
                setImageBitmap(null);
                return;
            }
            Drawable previous = getDrawable();
            if (previous != null && bitmap != null && bitmap != bm) {
                TransitionDrawable transition = new TransitionDrawable(new Drawable[]{
                        previous, new BitmapDrawable(getResources(), bm)});
                transition.setCrossFadeEnabled(true);
                bitmap = bm;
                super.setImageDrawable(transition);
                resetImage();
                transition.startTransition(200);
            } else {
                setImageBitmap(bm);
            }
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (bitmap != null) resetImage();
        }

        private float currentScale() {
            imageMatrix.getValues(matrixValues);
            return matrixValues[Matrix.MSCALE_X];
        }

        private void resetImage() {
            if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
            float sx = getWidth() / (float) bitmap.getWidth();
            float sy = getHeight() / (float) bitmap.getHeight();
            minScale = Math.min(sx, sy);
            maxScale = minScale * 4f;
            imageMatrix.reset();
            imageMatrix.postScale(minScale, minScale);
            imageMatrix.postTranslate(
                    (getWidth() - bitmap.getWidth() * minScale) / 2f,
                    (getHeight() - bitmap.getHeight() * minScale) / 2f);
            setImageMatrix(imageMatrix);
        }

        private void clamp() {
            if (bitmap == null) return;
            float scale = currentScale();
            if (scale <= 0f) return;
            float dispW = bitmap.getWidth() * scale;
            float dispH = bitmap.getHeight() * scale;
            float viewW = getWidth();
            float viewH = getHeight();
            imageMatrix.getValues(matrixValues);
            float tx = matrixValues[Matrix.MTRANS_X];
            float ty = matrixValues[Matrix.MTRANS_Y];
            float dx = 0f;
            float dy = 0f;
            if (dispW <= viewW) {
                dx = (viewW - dispW) / 2f - tx;
            } else if (tx > 0f) {
                dx = -tx;
            } else if (tx + dispW < viewW) {
                dx = viewW - (tx + dispW);
            }
            if (dispH <= viewH) {
                dy = (viewH - dispH) / 2f - ty;
            } else if (ty > 0f) {
                dy = -ty;
            } else if (ty + dispH < viewH) {
                dy = viewH - (ty + dispH);
            }
            if (dx != 0f || dy != 0f) imageMatrix.postTranslate(dx, dy);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (bitmap == null) return true;
            scaleDetector.onTouchEvent(event);
            tapDetector.onTouchEvent(event);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = event.getX();
                    lastY = event.getY();
                    downX = lastX;
                    downY = lastY;
                    suppressSwipe = false;
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    suppressSwipe = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (scaleDetector.isInProgress()) {
                        suppressSwipe = true;
                        lastX = event.getX();
                        lastY = event.getY();
                        break;
                    }
                    if (event.getPointerCount() == 1) {
                        float dx = event.getX() - lastX;
                        float dy = event.getY() - lastY;
                        if (currentScale() > minScale + 0.01f) {
                            imageMatrix.postTranslate(dx, dy);
                            clamp();
                            setImageMatrix(imageMatrix);
                        }
                        lastX = event.getX();
                        lastY = event.getY();
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (!suppressSwipe && currentScale() <= minScale + 0.01f) {
                        float dx = event.getX() - downX;
                        float dy = event.getY() - downY;
                        float threshold = 64f * getResources().getDisplayMetrics().density;
                        if (Math.abs(dx) > threshold && Math.abs(dx) > Math.abs(dy)
                                && swipeListener != null) {
                            swipeListener.onSwipe(dx < 0f ? 1 : -1);
                        }
                    }
                    suppressSwipe = false;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    suppressSwipe = false;
                    break;
                default:
                    break;
            }
            return true;
        }
    }
}
