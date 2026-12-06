package com.example.lofi;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Uygulama içi galeri.
 *
 * <p>Pictures/Lofi albümündeki ORIG_ (orijinal) ve LOFI_ (film efektli)
 * görselleri MediaStore'dan okur; gün/ay/yıl grupları halinde gösterir.
 * Küçük resimler arka planda yüklenir, görsele dokununca aynı ekranda
 * yakınlaştırılabilir bir görüntüleyici açılır. Harici uygulama yoktur.</p>
 */
public class GalleryActivity extends Activity {

    private static final String TAG = "LofiGallery";

    private static final int SCOPE_DAY = 0;
    private static final int SCOPE_MONTH = 1;
    private static final int SCOPE_YEAR = 2;

    private static final int FILTER_ORIGINAL = 0;
    private static final int FILTER_ALL = 1;
    private static final int FILTER_FILM = 2;

    private static final int ROW_HEADER = 0;
    private static final int ROW_PHOTOS = 1;
    private static final int COLUMNS = 3;

    private static final int MP = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = ViewGroup.LayoutParams.WRAP_CONTENT;

    private FrameLayout root;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private TextView topTitle;
    private TextView topScope;
    private TextView emptyView;
    private ListView listView;
    private SectionAdapter adapter;
    private FrameLayout filterBar;
    private View filterThumb;
    private final TextView[] filterLabels = new TextView[3];
    private IndexRail rail;

    private final List<Photo> allPhotos = new ArrayList<>();
    private List<Photo> visiblePhotos = new ArrayList<>();
    private List<Group> groups = new ArrayList<>();
    private List<Row> rows = new ArrayList<>();
    private final Map<Long, Integer> visibleIndex = new HashMap<>();
    private final List<Integer> groupRowStarts = new ArrayList<>();

    private int scope = SCOPE_DAY;
    private int filter = FILTER_ALL;
    private boolean loading = true;

    private ExecutorService io;
    private Handler main;
    private LruCache<Long, Bitmap> thumbCache;
    private LruCache<Long, Bitmap> fullCache;
    private int thumbTarget;
    private int fullTarget;
    private int tileSize;

    private SimpleDateFormat dayTitle;
    private SimpleDateFormat monthTitle;
    private SimpleDateFormat yearTitle;
    private SimpleDateFormat dayClock;
    private SimpleDateFormat monthClock;
    private SimpleDateFormat yearClock;
    private SimpleDateFormat viewerStamp;
    private SimpleDateFormat railDay;
    private SimpleDateFormat railMonth;
    private SimpleDateFormat railYear;

    private FrameLayout viewerOverlay;
    private ZoomImageView viewerImage;
    private LinearLayout viewerHeader;
    private LinearLayout viewerFooter;
    private TextView viewerName;
    private TextView viewerMeta;
    private TextView viewerCounter;
    private List<Photo> viewerPhotos = new ArrayList<>();
    private int viewerPosition = -1;
    private int fullRequest;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(c(R.color.lofi_bg));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        setContentView(R.layout.activity_gallery);

        root = findViewById(R.id.gallery_root);
        topBar = findViewById(R.id.gallery_top);
        bottomBar = findViewById(R.id.gallery_bottom);
        topTitle = findViewById(R.id.gallery_top_title);
        topScope = findViewById(R.id.gallery_top_scope);
        emptyView = findViewById(R.id.gallery_empty);
        listView = findViewById(R.id.gallery_list);
        filterBar = findViewById(R.id.gallery_filter);
        filterThumb = findViewById(R.id.gallery_filter_thumb);
        filterLabels[FILTER_ORIGINAL] = findViewById(R.id.gallery_filter_original);
        filterLabels[FILTER_ALL] = findViewById(R.id.gallery_filter_all);
        filterLabels[FILTER_FILM] = findViewById(R.id.gallery_filter_film);

        initFormatters();
        initCaches();
        io = Executors.newFixedThreadPool(
                Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        main = new Handler(Looper.getMainLooper());

        FrameLayout.LayoutParams topLp = (FrameLayout.LayoutParams) topBar.getLayoutParams();
        topLp.setMargins(dp(18), statusBarHeight() + dp(14), dp(18), 0);
        topBar.setLayoutParams(topLp);

        setupList();
        setupRail();
        setupFilter();
        buildViewer();

        root.getViewTreeObserver().addOnGlobalLayoutListener(
                new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                    @Override
                    public void onGlobalLayout() {
                        if (topBar.getHeight() <= 0) return;
                        applyInsets();
                        moveFilterThumb(false);
                        root.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                    }
                });

        updateTopBar();
        loadPhotos();
    }

    private void initFormatters() {
        Locale tr = new Locale("tr", "TR");
        dayTitle = new SimpleDateFormat("dd MMMM yyyy", tr);
        monthTitle = new SimpleDateFormat("MMMM yyyy", tr);
        yearTitle = new SimpleDateFormat("yyyy", tr);
        dayClock = new SimpleDateFormat("HH:mm", tr);
        monthClock = new SimpleDateFormat("dd MMM · HH:mm", tr);
        yearClock = new SimpleDateFormat("dd.MM.yy · HH:mm", tr);
        viewerStamp = new SimpleDateFormat("dd MMMM yyyy HH:mm", tr);
        railDay = new SimpleDateFormat("dd", tr);
        railMonth = new SimpleDateFormat("MMM", tr);
        railYear = new SimpleDateFormat("yyyy", tr);
    }

    private void initCaches() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int content = dm.widthPixels - dp(16) - dp(44);
        tileSize = Math.max(dp(48), (content - dp(12)) / COLUMNS);
        thumbTarget = Math.max(dp(120), tileSize);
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
        if (root == null || topBar == null || bottomBar == null || listView == null) return;
        int top = topBar.getBottom() + dp(8);
        int bottom = Math.max(dp(24), root.getHeight() - bottomBar.getTop() + dp(8));
        listView.setPadding(dp(16), top, dp(16) + dp(28), bottom);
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
        if (which < 0 || which >= filterLabels.length || which == filter) return;
        long anchor = currentAnchorMillis();
        filter = which;
        styleFilter();
        moveFilterThumb(true);
        rebuild(anchor);
    }

    private void styleFilter() {
        for (int i = 0; i < filterLabels.length; i++) {
            boolean selected = i == filter;
            filterLabels[i].setTextColor(c(selected
                    ? R.color.lofi_amber : R.color.lofi_cream));
            filterLabels[i].setTypeface(medium());
        }
    }

    private void moveFilterThumb(boolean animate) {
        if (filterBar == null || filterThumb == null) return;
        int width = filterBar.getWidth();
        if (width <= 0) return;
        int segment = Math.max(1, (width - dp(8)) / COLUMNS);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) filterThumb.getLayoutParams();
        if (lp.width != segment) {
            lp.width = segment;
            filterThumb.setLayoutParams(lp);
        }
        float target = (float) segment * filter;
        filterThumb.animate().cancel();
        if (animate) {
            filterThumb.animate().translationX(target).setDuration(160).start();
        } else {
            filterThumb.setTranslationX(target);
        }
    }

    private void setupRail() {
        rail = new IndexRail(this);
        rail.setListener(groupIndex -> {
            if (groupIndex >= 0 && groupIndex < groupRowStarts.size()) {
                listView.setSelection(groupRowStarts.get(groupIndex));
            }
        });
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(30), MP, Gravity.RIGHT);
        lp.rightMargin = dp(2);
        root.addView(rail, lp);
    }

    private void updateRail() {
        if (rail == null) return;
        List<String> labels = new ArrayList<>();
        for (Group group : groups) {
            Date date = new Date(group.dateMillis);
            if (scope == SCOPE_MONTH) labels.add(railMonth.format(date));
            else if (scope == SCOPE_YEAR) labels.add(railYear.format(date));
            else labels.add(railDay.format(date));
        }
        rail.setData(labels, currentGroupIndex());
        rail.setVisibility(visiblePhotos.isEmpty() ? View.GONE : View.VISIBLE);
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
        listView.setVisibility(empty ? View.GONE : View.VISIBLE);
        bottomBar.setVisibility(allPhotos.isEmpty() && !loading ? View.GONE : View.VISIBLE);
        if (empty) {
            emptyView.setText(allPhotos.isEmpty()
                    ? getString(R.string.gallery_empty)
                    : getString(R.string.gallery_filter_empty));
        }
    }

    // ------------------------------------------------------------------
    // Veri
    // ------------------------------------------------------------------

    private void loadPhotos() {
        loading = true;
        updateTopBar();
        io.execute(() -> {
            List<Photo> result = new ArrayList<>();
            boolean failed = false;
            Cursor cursor = null;
            try {
                Uri uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                String[] projection;
                String selection;
                String[] args;
                if (Build.VERSION.SDK_INT >= 29) {
                    projection = new String[]{
                            MediaStore.Images.Media._ID,
                            MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.DATE_ADDED
                    };
                    selection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
                    args = new String[]{"%Lofi%"};
                } else {
                    projection = new String[]{
                            MediaStore.Images.Media._ID,
                            MediaStore.Images.Media.DISPLAY_NAME,
                            MediaStore.Images.Media.DATE_ADDED,
                            MediaStore.Images.Media.DATA
                    };
                    selection = MediaStore.Images.Media.DATA + " LIKE ?";
                    args = new String[]{"%Lofi%"};
                }
                cursor = getContentResolver().query(uri, projection, selection, args,
                        MediaStore.Images.Media.DATE_ADDED + " DESC");
                if (cursor == null) {
                    failed = true;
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
                failed = true;
            } finally {
                if (cursor != null) cursor.close();
            }
            final boolean queryFailed = failed;
            final List<Photo> loaded = result;
            main.post(() -> {
                if (!isAlive()) return;
                loading = false;
                allPhotos.clear();
                allPhotos.addAll(loaded);
                rebuild(0L);
                if (queryFailed) {
                    Toast.makeText(GalleryActivity.this,
                            R.string.gallery_error, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void rebuild(long anchorMillis) {
        visiblePhotos = new ArrayList<>();
        for (Photo photo : allPhotos) {
            if (matchesFilter(photo)) visiblePhotos.add(photo);
        }
        groups = buildGroups(visiblePhotos);
        rows = buildRows(groups);
        visibleIndex.clear();
        for (int i = 0; i < visiblePhotos.size(); i++) {
            visibleIndex.put(visiblePhotos.get(i).id, i);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (anchorMillis > 0L && !groups.isEmpty()) {
            int target = 0;
            for (int i = 0; i < groups.size(); i++) {
                if (groups.get(i).dateMillis <= anchorMillis) target = i;
                else break;
            }
            listView.setSelection(groupRowStarts.get(target));
        }
        updateTopBar();
        updateEmptyState();
        updateRail();
    }

    private boolean matchesFilter(Photo photo) {
        if (filter == FILTER_ORIGINAL) return photo.original;
        if (filter == FILTER_FILM) return photo.film;
        return true;
    }

    private List<Group> buildGroups(List<Photo> photos) {
        LinkedHashMap<String, Group> map = new LinkedHashMap<>();
        Calendar calendar = Calendar.getInstance();
        for (Photo photo : photos) {
            calendar.setTimeInMillis(photo.dateMillis);
            int year = calendar.get(Calendar.YEAR);
            int month = calendar.get(Calendar.MONTH) + 1;
            int day = calendar.get(Calendar.DAY_OF_MONTH);
            String key;
            String title;
            Date date = new Date(photo.dateMillis);
            if (scope == SCOPE_MONTH) {
                key = String.format(Locale.US, "%04d%02d", year, month);
                title = monthTitle.format(date);
            } else if (scope == SCOPE_YEAR) {
                key = String.format(Locale.US, "%04d", year);
                title = yearTitle.format(date);
            } else {
                key = String.format(Locale.US, "%04d%02d%02d", year, month, day);
                title = dayTitle.format(date);
            }
            Group group = map.get(key);
            if (group == null) {
                group = new Group(key, title, photo.dateMillis);
                map.put(key, group);
            }
            group.photos.add(photo);
        }
        return new ArrayList<>(map.values());
    }

    private List<Row> buildRows(List<Group> groupList) {
        List<Row> result = new ArrayList<>();
        groupRowStarts.clear();
        for (int g = 0; g < groupList.size(); g++) {
            Group group = groupList.get(g);
            groupRowStarts.add(result.size());
            result.add(Row.header(g, group.title));
            for (int start = 0; start < group.photos.size(); start += COLUMNS) {
                int end = Math.min(start + COLUMNS, group.photos.size());
                result.add(Row.photos(g, new ArrayList<>(group.photos.subList(start, end))));
            }
        }
        return result;
    }

    private long currentAnchorMillis() {
        int groupIndex = currentGroupIndex();
        if (groupIndex < 0 || groupIndex >= groups.size()) return 0L;
        return groups.get(groupIndex).dateMillis;
    }

    private int currentGroupIndex() {
        if (rows.isEmpty()) return 0;
        int position = listView == null ? 0 : listView.getFirstVisiblePosition();
        if (position < 0 || position >= rows.size()) return 0;
        return rows.get(position).groupIndex;
    }

    private String tileStamp(Photo photo) {
        Date date = new Date(photo.dateMillis);
        if (scope == SCOPE_MONTH) return monthClock.format(date);
        if (scope == SCOPE_YEAR) return yearClock.format(date);
        return dayClock.format(date);
    }

    private String fullStamp(Photo photo) {
        return viewerStamp.format(new Date(photo.dateMillis));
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

    private TextView text(String value, float sizeSp, int color, Typeface typeface) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (typeface != null) tv.setTypeface(typeface);
        return tv;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                getResources().getDisplayMetrics());
    }

    private int c(int resId) {
        return getResources().getColor(resId);
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : dp(24);
    }

    // ------------------------------------------------------------------
    // Liste / küçük resimler
    // ------------------------------------------------------------------

    private void setupList() {
        listView.setDivider(null);
        listView.setDividerHeight(0);
        listView.setSelector(new ColorDrawable(Color.TRANSPARENT));
        listView.setCacheColorHint(Color.TRANSPARENT);
        listView.setVerticalScrollBarEnabled(false);

        adapter = new SectionAdapter();
        listView.setAdapter(adapter);

        listView.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(AbsListView view, int scrollState) {
                // Grup vurgusu kaydırma sırasında güncellenir.
            }

            @Override
            public void onScroll(AbsListView view, int firstVisibleItem,
                                 int visibleItemCount, int totalItemCount) {
                if (rail != null && !groups.isEmpty()) {
                    rail.setCurrent(currentGroupIndex());
                }
            }
        });

        if (listView instanceof PinchListView) {
            ((PinchListView) listView).setScopeListener(this::changeScope);
        }
    }

    /**
     * Kapsam değiştirir: +1 gün → ay → yıl, -1 tersi.
     * İlk görünen grubun tarihi korunarak liste aynı döneme konumlanır.
     */
    private void changeScope(int delta) {
        int next = Math.max(SCOPE_DAY, Math.min(SCOPE_YEAR, scope + delta));
        if (next == scope) return;
        long anchor = currentAnchorMillis();
        scope = next;
        rebuild(anchor);
    }

    private void requestThumb(final Photo photo, final ImageView target) {
        submit(() -> {
            final Bitmap bitmap = decode(photo.id, thumbTarget, true);
            if (bitmap == null) return;
            thumbCache.put(photo.id, bitmap);
            main.post(() -> {
                if (!isAlive()) return;
                if (Long.valueOf(photo.id).equals(target.getTag())) {
                    target.setBackgroundColor(Color.TRANSPARENT);
                    target.setImageBitmap(bitmap);
                }
            });
        });
    }

    private void submit(Runnable task) {
        if (io == null || io.isShutdown()) return;
        try {
            io.execute(task);
        } catch (RuntimeException ignored) {
            // Aktivite kapanırken yeni iş kabul edilmez.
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

    private final class SectionAdapter extends BaseAdapter {

        @Override public int getCount() { return rows.size(); }

        @Override public Object getItem(int position) { return rows.get(position); }

        @Override public long getItemId(int position) { return position; }

        @Override public int getViewTypeCount() { return 2; }

        @Override public int getItemViewType(int position) { return rows.get(position).type; }

        @Override public boolean isEnabled(int position) {
            return rows.get(position).type == ROW_PHOTOS;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row row = rows.get(position);
            if (row.type == ROW_HEADER) return headerView(row, convertView);
            return photoRowView(row, convertView);
        }
    }

    private View headerView(Row row, View convertView) {
        TextView tv;
        if (convertView instanceof TextView) {
            tv = (TextView) convertView;
        } else {
            tv = text("", 15, c(R.color.lofi_cream), medium());
            tv.setMaxLines(1);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(0, dp(18), 0, dp(6));
        }
        tv.setText(row.title);
        return tv;
    }

    private View photoRowView(Row row, View convertView) {
        LinearLayout rowView;
        TileHolder[] holders;
        if (convertView instanceof LinearLayout && convertView.getTag() instanceof TileHolder[]) {
            rowView = (LinearLayout) convertView;
            holders = (TileHolder[]) rowView.getTag();
        } else {
            rowView = new LinearLayout(this);
            rowView.setOrientation(LinearLayout.HORIZONTAL);
            holders = new TileHolder[COLUMNS];
            for (int i = 0; i < COLUMNS; i++) {
                holders[i] = createTile();
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, tileSize, 1f);
                lp.setMargins(dp(2), dp(2), dp(2), dp(2));
                rowView.addView(holders[i].tile, lp);
            }
            rowView.setTag(holders);
        }

        for (int i = 0; i < COLUMNS; i++) {
            TileHolder holder = holders[i];
            if (i >= row.photos.size()) {
                holder.tile.setVisibility(View.INVISIBLE);
                holder.tile.setOnClickListener(null);
                continue;
            }
            final Photo photo = row.photos.get(i);
            holder.tile.setVisibility(View.VISIBLE);
            holder.stamp.setText(tileStamp(photo));
            holder.image.setTag(photo.id);
            Bitmap cached = thumbCache.get(photo.id);
            holder.image.setImageDrawable(null);
            if (cached != null) {
                holder.image.setBackgroundColor(Color.TRANSPARENT);
                holder.image.setImageBitmap(cached);
            } else {
                holder.image.setBackgroundColor(c(R.color.lofi_surface));
                requestThumb(photo, holder.image);
            }
            holder.tile.setContentDescription(displayName(photo) + ", " + fullStamp(photo));
            holder.tile.setOnClickListener(v -> openViewer(photo));
        }
        return rowView;
    }

    private TileHolder createTile() {
        FrameLayout tile = new FrameLayout(this);
        tile.setClickable(true);
        tile.setFocusable(true);

        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(c(R.color.lofi_surface));
        tile.addView(image, new FrameLayout.LayoutParams(MP, MP));

        TextView stamp = text("", 10, c(R.color.lofi_cream), null);
        stamp.setBackgroundResource(R.drawable.gallery_tile_scrim);
        stamp.setPadding(dp(6), dp(3), dp(6), dp(3));
        stamp.setMaxLines(1);
        stamp.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(stamp, new FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM));

        return new TileHolder(tile, image, stamp);
    }

    private static final class TileHolder {
        final FrameLayout tile;
        final ImageView image;
        final TextView stamp;

        TileHolder(FrameLayout tile, ImageView image, TextView stamp) {
            this.tile = tile;
            this.image = image;
            this.stamp = stamp;
        }
    }

    // ------------------------------------------------------------------
    // Sağ hızlı gezinme çubuğu
    // ------------------------------------------------------------------

    /**
     * İki parmaklı sıkıştırmayı yakalayan ListView. Dokunma olayı çocuk
     * görsele yönlense bile {@link #dispatchTouchEvent} üzerinden beslenir.
     */
    public static final class PinchListView extends ListView {
        interface ScopeListener {
            void onScopeStep(int delta);
        }

        private final ScaleGestureDetector detector;
        private float accum = 1f;
        private ScopeListener scopeListener;

        public PinchListView(Context context, AttributeSet attrs) {
            super(context, attrs);
            detector = new ScaleGestureDetector(context,
                    new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                        @Override
                        public boolean onScale(ScaleGestureDetector d) {
                            float factor = d.getScaleFactor();
                            if (factor <= 0f) return true;
                            accum *= factor;
                            if (accum >= 1.55f) {
                                accum = 1f;
                                if (scopeListener != null) scopeListener.onScopeStep(1);
                            } else if (accum <= 0.65f) {
                                accum = 1f;
                                if (scopeListener != null) scopeListener.onScopeStep(-1);
                            }
                            return true;
                        }

                        @Override
                        public void onScaleEnd(ScaleGestureDetector d) {
                            accum = 1f;
                        }
                    });
        }

        void setScopeListener(ScopeListener listener) {
            scopeListener = listener;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            detector.onTouchEvent(ev);
            return super.dispatchTouchEvent(ev);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent ev) {
            if (ev.getPointerCount() > 1) return true;
            return super.onInterceptTouchEvent(ev);
        }
    }

    private static final class IndexRail extends View {
        interface Listener {
            void onGroupSelected(int index);
        }

        private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final List<String> labels = new ArrayList<>();
        private final float density;
        private final int padTop;
        private final int padBottom;
        private final int amber;
        private final int muted;
        private final int outline;
        private int current;
        private Listener listener;

        IndexRail(Context context) {
            super(context);
            density = context.getResources().getDisplayMetrics().density;
            padTop = Math.round(12f * density);
            padBottom = Math.round(12f * density);
            amber = context.getResources().getColor(R.color.lofi_amber);
            muted = context.getResources().getColor(R.color.lofi_text_muted);
            outline = context.getResources().getColor(R.color.lofi_outline);
            textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f,
                    context.getResources().getDisplayMetrics()));
            textPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }

        void setListener(Listener listener) {
            this.listener = listener;
        }

        void setData(List<String> newLabels, int currentIndex) {
            labels.clear();
            labels.addAll(newLabels);
            current = Math.max(0, Math.min(currentIndex, labels.size() - 1));
            invalidate();
        }

        void setCurrent(int index) {
            int clamped = Math.max(0, Math.min(index, labels.size() - 1));
            if (clamped == current) return;
            current = clamped;
            invalidate();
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
            float tickLeft = getWidth() - Math.round(10f * density);
            float tickRight = getWidth() - Math.round(2f * density);

            for (int i = 0; i < count; i++) {
                float y = count == 1 ? padTop + usable / 2f
                        : padTop + usable * (i / (float) (count - 1));
                boolean active = i == current;
                tickPaint.setColor(active ? amber : outline);
                float thick = active ? Math.max(2f, density * 2f) : Math.max(1f, density);
                canvas.drawRect(tickLeft, y - thick / 2f, tickRight, y + thick / 2f, tickPaint);

                if (active || i == 0 || i == count - 1 || i % step == 0) {
                    textPaint.setColor(active ? amber : muted);
                    String label = labels.get(i);
                    float tw = textPaint.measureText(label);
                    float ty = y - (textPaint.ascent() + textPaint.descent()) / 2f;
                    canvas.drawText(label, tickLeft - 2f * density - tw, ty, textPaint);
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (labels.isEmpty()) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    selectAt(event.getY());
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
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
            current = index;
            invalidate();
            if (listener != null) listener.onGroupSelected(index);
        }
    }

    // ------------------------------------------------------------------
    // Dahili görüntüleyici
    // ------------------------------------------------------------------

    private void buildViewer() {
        viewerOverlay = new FrameLayout(this);
        viewerOverlay.setBackgroundColor(c(R.color.lofi_bg));
        viewerOverlay.setVisibility(View.GONE);
        viewerOverlay.setClickable(true);

        viewerImage = new ZoomImageView(this);
        viewerImage.setBackgroundColor(c(R.color.lofi_bg));
        viewerImage.setOnSwipeListener(this::moveViewer);
        viewerImage.setOnTapListener(() ->
                setViewerChrome(viewerHeader.getVisibility() != View.VISIBLE));
        viewerOverlay.addView(viewerImage, new FrameLayout.LayoutParams(MP, MP));

        viewerHeader = new LinearLayout(this);
        viewerHeader.setOrientation(LinearLayout.VERTICAL);
        viewerHeader.setBackgroundResource(R.drawable.gallery_top_scrim);
        viewerHeader.setPadding(dp(20), statusBarHeight() + dp(10), dp(20), dp(16));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);

        viewerName = text("", 15, c(R.color.lofi_cream), medium());
        viewerName.setMaxLines(1);
        viewerName.setEllipsize(TextUtils.TruncateAt.END);
        names.addView(viewerName, new LinearLayout.LayoutParams(MP, WC));

        viewerMeta = text("", 12, c(R.color.lofi_text_secondary), null);
        viewerMeta.setMaxLines(1);
        viewerMeta.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(MP, WC);
        metaLp.topMargin = dp(2);
        names.addView(viewerMeta, metaLp);

        headerRow.addView(names, new LinearLayout.LayoutParams(0, WC, 1f));

        TextView close = text(getString(R.string.gallery_viewer_close), 14,
                c(R.color.lofi_amber), medium());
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
        viewerFooter.setBackgroundResource(R.drawable.bg_bottom_scrim);
        viewerFooter.setPadding(dp(16), dp(16), dp(16), dp(24));

        viewerCounter = text("", 12, c(R.color.lofi_text_secondary), null);
        viewerCounter.setLetterSpacing(0.06f);
        viewerFooter.addView(viewerCounter, new LinearLayout.LayoutParams(WC, WC));

        viewerOverlay.addView(viewerFooter,
                new FrameLayout.LayoutParams(MP, WC, Gravity.BOTTOM));

        root.addView(viewerOverlay, new FrameLayout.LayoutParams(MP, MP));
    }

    private void openViewer(Photo photo) {
        Integer index = visibleIndex.get(photo.id);
        if (index == null) return;
        viewerPhotos = new ArrayList<>(visiblePhotos);
        if (viewerPhotos.isEmpty()) return;
        viewerPosition = Math.max(0, Math.min(index, viewerPhotos.size() - 1));
        viewerOverlay.setVisibility(View.VISIBLE);
        setViewerChrome(true);
        showViewerPhoto();
    }

    private void setViewerChrome(boolean visible) {
        int state = visible ? View.VISIBLE : View.GONE;
        viewerHeader.setVisibility(state);
        viewerFooter.setVisibility(state);
    }

    private void moveViewer(int direction) {
        int next = viewerPosition + direction;
        if (next < 0 || next >= viewerPhotos.size()) return;
        viewerPosition = next;
        showViewerPhoto();
    }

    private void showViewerPhoto() {
        if (viewerPosition < 0 || viewerPosition >= viewerPhotos.size()) return;
        Photo photo = viewerPhotos.get(viewerPosition);
        viewerName.setText(displayName(photo));
        viewerMeta.setText(getString(R.string.gallery_viewer_meta,
                typeLabel(photo), fullStamp(photo)));
        viewerCounter.setText(getString(R.string.gallery_viewer_counter,
                viewerPosition + 1, viewerPhotos.size()));

        Bitmap thumb = thumbCache.get(photo.id);
        viewerImage.setImageBitmap(thumb);
        loadFull(photo);
    }

    private void loadFull(final Photo photo) {
        Bitmap cached = fullCache.get(photo.id);
        if (cached != null) {
            viewerImage.setImageBitmap(cached);
            return;
        }
        final int request = ++fullRequest;
        submit(() -> {
            final Bitmap bitmap = decode(photo.id, fullTarget, false);
            if (bitmap != null) fullCache.put(photo.id, bitmap);
            main.post(() -> {
                if (!isAlive()) return;
                if (request != fullRequest
                        || viewerOverlay.getVisibility() != View.VISIBLE) return;
                if (bitmap != null) {
                    viewerImage.setImageBitmap(bitmap);
                } else {
                    Toast.makeText(GalleryActivity.this,
                            R.string.gallery_open_error, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void closeViewer() {
        fullRequest++;
        if (viewerOverlay != null) viewerOverlay.setVisibility(View.GONE);
        if (viewerImage != null) viewerImage.setImageBitmap(null);
        viewerPhotos = new ArrayList<>();
        viewerPosition = -1;
    }

    @Override
    public void onBackPressed() {
        if (viewerOverlay != null && viewerOverlay.getVisibility() == View.VISIBLE) {
            closeViewer();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (io != null) io.shutdownNow();
        if (main != null) main.removeCallbacksAndMessages(null);
        if (thumbCache != null) thumbCache.evictAll();
        if (fullCache != null) fullCache.evictAll();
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

    private static final class Row {
        final int type;
        final int groupIndex;
        final String title;
        final List<Photo> photos;

        private Row(int type, int groupIndex, String title, List<Photo> photos) {
            this.type = type;
            this.groupIndex = groupIndex;
            this.title = title;
            this.photos = photos;
        }

        static Row header(int groupIndex, String title) {
            return new Row(ROW_HEADER, groupIndex, title, null);
        }

        static Row photos(int groupIndex, List<Photo> photos) {
            return new Row(ROW_PHOTOS, groupIndex, null, photos);
        }
    }

    // ------------------------------------------------------------------
    // Görüntüleyici: pinch zoom + pan + kaydırma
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
