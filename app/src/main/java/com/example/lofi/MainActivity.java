package com.example.lofi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentUris;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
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
    private static final String DEFAULT_FILM = "Kodak Portra 400";
    private static final long SEED_FACTOR = 1000003L;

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

    private FilmLibrary library;
    private FilmLibrary.Entry recipe;
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(c(R.color.lofi_bg));
        window.getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(c(R.color.lofi_bg));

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
        root.addView(preview, new FrameLayout.LayoutParams(MP, MP));

        root.addView(buildBottomControls(), bottomParams());
        root.addView(buildTopBar(), topParams());

        setContentView(root);

        loadCatalog();
        requestMissingPermissions();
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
        shutter.setOnClickListener(v -> shoot());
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

        bottom.addView(row, new LinearLayout.LayoutParams(MP, WC));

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

        final List<FilmLibrary.Entry> entries = library.entries();
        ListView list = new ListView(this);
        styleList(list);
        list.setAdapter(new FilmAdapter(entries));

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.film_picker_title, entries.size()));
        builder.setView(list);
        builder.setNegativeButton(getString(R.string.close), null);
        final AlertDialog dialog = builder.create();

        list.setOnItemClickListener((parent, view, position, id) -> {
            FilmLibrary.Entry entry = entries.get(position);
            recipe = entry;
            updateFilmInfo();
            setStatus(getString(R.string.next_frame, entry.name));
            dialog.dismiss();
        });
        dialog.show();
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
        final List<GalleryItem> items = new ArrayList<>();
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
                        MediaStore.Images.Media.DATE_ADDED,
                        MediaStore.Images.Media.RELATIVE_PATH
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
                Toast.makeText(this, R.string.gallery_error, Toast.LENGTH_SHORT).show();
                return;
            }

            int idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID);
            int nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
            int dateCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED);
            while (cursor.moveToNext()) {
                long id = cursor.getLong(idCol);
                String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                long date = dateCol >= 0 ? cursor.getLong(dateCol) : 0L;
                items.add(new GalleryItem(id, name, date));
            }
        } catch (Exception e) {
            Log.e(TAG, "Galeri sorgusu başarısız", e);
            Toast.makeText(this, R.string.gallery_error, Toast.LENGTH_SHORT).show();
            return;
        } finally {
            if (cursor != null) cursor.close();
        }

        if (items.isEmpty()) {
            Toast.makeText(this, R.string.gallery_empty, Toast.LENGTH_SHORT).show();
            return;
        }

        ListView list = new ListView(this);
        styleList(list);
        list.setAdapter(new GalleryAdapter(items));

        AlertDialog.Builder builder = new AlertDialog.Builder(this);
        builder.setTitle(getString(R.string.gallery_title, items.size()));
        builder.setView(list);
        builder.setNegativeButton(getString(R.string.close), null);
        final AlertDialog dialog = builder.create();

        list.setOnItemClickListener((parent, view, position, id) -> {
            GalleryItem item = items.get(position);
            Uri contentUri = ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, item.id);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(contentUri, "image/*");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException | SecurityException e) {
                Toast.makeText(MainActivity.this, R.string.gallery_open_error,
                        Toast.LENGTH_SHORT).show();
            }
            dialog.dismiss();
        });
        dialog.show();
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
            cameraId = findBackCamera();
            Camera opened = cameraId >= 0 ? Camera.open(cameraId) : Camera.open();
            if (opened == null) {
                setStatus(getString(R.string.status_no_camera));
                return;
            }

            camera = opened;
            cameraSession++;
            configureCamera(opened);
            startPreviewSafely();
        } catch (Exception e) {
            Log.e(TAG, "Kamera açılamadı", e);
            releaseBrokenCamera();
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

        Camera.Size picture = choosePictureSize(pictureSizes);
        Camera.Size previewSize = choosePreviewSize(previewSizes);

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
            fallback.setJpegQuality(95);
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
            params.setJpegQuality(95);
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

    private Camera.Size choosePreviewSize(List<Camera.Size> sizes) {
        if (sizes == null || sizes.isEmpty()) return null;
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        double target = (double) Math.max(metrics.widthPixels, metrics.heightPixels)
                / Math.max(1, Math.min(metrics.widthPixels, metrics.heightPixels));

        Camera.Size best = null;
        double bestDiff = Double.MAX_VALUE;
        long bestPixels = 0;
        for (Camera.Size size : sizes) {
            long pixels = (long) size.width * size.height;
            if (pixels > 1920L * 1080L) continue;
            double ratio = (double) Math.max(size.width, size.height)
                    / Math.max(1, Math.min(size.width, size.height));
            double diff = Math.abs(ratio - target);
            if (best == null || diff < bestDiff - 0.001
                    || (Math.abs(diff - bestDiff) <= 0.001 && pixels > bestPixels)) {
                best = size;
                bestDiff = diff;
                bestPixels = pixels;
            }
        }
        return best != null ? best : sizes.get(0);
    }

    private void releaseCamera() {
        // Oturum numarasını artır; eski yakalama geri çağrıları yeni oturuma
        // ait görünmesin.
        cameraSession++;
        previewRunning = false;
        Camera cam = camera;
        camera = null;
        if (cam != null) {
            try { cam.stopPreview(); } catch (Exception ignored) { }
            try { cam.setPreviewCallback(null); } catch (Exception ignored) { }
            try { cam.release(); } catch (Exception ignored) { }
        }
        // Kamera oturumu bitti; eski bir yakalama geri çağrısı kalan olsa bile
        // yeni oturumun deklanşörünü kilitlemesin.
        busy = false;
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
            return true;
        } catch (Exception e) {
            previewRunning = false;
            Log.w(TAG, "startPreview başarısız", e);
            return false;
        }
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

        busy = true;
        setStatus(getString(R.string.status_shooting));

        boolean started;
        try {
            started = beginCapture(shotCamera, shotSession, shotRecipe, lib, seed);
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
                                 FilmLibrary.Entry shotRecipe, FilmLibrary lib, long seed) {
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
                        createPictureCallback(shotCamera, shotSession, shotRecipe, lib, seed));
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
            final FilmLibrary lib, final long seed) {
        return (data, cam) -> {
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
    }

    @Override
    protected void onPause() {
        super.onPause();
        releaseCamera();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        releaseCamera();
    }
}
