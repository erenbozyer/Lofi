package com.example.lofi;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.hardware.Camera;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.example.lofi.engine.FilmLibrary;

import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Kamera -> rulo -> laboratuvar -> galeri akışı. */
public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 7;

    private Camera camera;
    private SurfaceView preview;
    private TextView info;
    private TextView counter;
    private RollStore store;
    private Roll roll;
    private FilmLibrary library;
    private FilmLibrary.Entry recipe;
    private final ExecutorService saver = Executors.newSingleThreadExecutor();
    private boolean busy;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new RollStore(this);

        int pad = 16;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(21, 17, 14));
        root.setPadding(pad, pad, pad, pad);

        info = new TextView(this);
        info.setTextColor(Color.rgb(232, 100, 42));
        info.setTextSize(14f);
        info.setGravity(Gravity.CENTER);
        info.setText("Lofi başlıyor…");
        root.addView(info);

        FrameLayout frame = new FrameLayout(this);
        preview = new SurfaceView(this);
        preview.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) { openCamera(); }
            @Override public void surfaceChanged(SurfaceHolder h, int f, int w, int ht) { }
            @Override public void surfaceDestroyed(SurfaceHolder h) { releaseCamera(); }
        });
        frame.addView(preview, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        counter = new TextView(this);
        counter.setTextColor(Color.WHITE);
        counter.setTextSize(30f);
        counter.setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        counter.setPadding(0, 24, 0, 0);
        frame.addView(counter, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(frame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);

        Button shutter = new Button(this);
        shutter.setText("● ÇEK");
        shutter.setOnClickListener(v -> shoot());
        buttons.addView(shutter);

        Button film = new Button(this);
        film.setText("Film");
        film.setOnClickListener(v -> showFilmPicker());
        buttons.addView(film);

        Button gallery = new Button(this);
        gallery.setText("Galerii");
        gallery.setOnClickListener(v -> showGallery());
        buttons.addView(gallery);
        root.addView(buttons);

        setContentView(root);

        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);

        new Thread(() -> {
            try {
                FilmLibrary lib = FilmLibrary.load(getApplicationContext());
                runOnUiThread(() -> {
                    library = lib;
                    FilmLibrary.Entry def = lib.findByName("Kodak Portra 400");
                    if (def == null && !lib.entries().isEmpty()) def = lib.entries().get(0);
                    recipe = def;
                    roll = store.loadOrCreate(
                            def == null ? "Film" : def.name,
                            def == null ? "XMP" : def.source,
                            def == null ? "" : (def.lutAsset != null ? def.lutAsset :
                                    (def.lutFile != null ? def.lutFile.getAbsolutePath() : "")),
                            def != null && def.isLut());
                    updateInfo();
                });
            } catch (Exception e) {
                runOnUiThread(() -> info.setText("Katalog hatası: " + e.getMessage()));
            }
        }, "catalog").start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(req, perms, granted);
        if (req == REQ_CAMERA && granted.length > 0 && granted[0] == PackageManager.PERMISSION_GRANTED)
            openCamera();
    }

    private void openCamera() {
        if (camera != null) return;
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            camera = Camera.open();
            Camera.Parameters p = camera.getParameters();

            Camera.Size best = null;
            for (Camera.Size s : p.getSupportedPictureSizes()) {
                long pixels = (long) s.width * s.height;
                if (pixels <= 12000000L && (best == null || pixels > (long) best.width * best.height))
                    best = s;
            }
            if (best != null) p.setPictureSize(best.width, best.height);
            p.setJpegQuality(95);

            int rotation = getWindowManager().getDefaultDisplay().getRotation() * 90;
            Camera.CameraInfo ci = new Camera.CameraInfo();
            Camera.getCameraInfo(Camera.CameraInfo.CAMERA_FACING_BACK, ci);
            int degrees = (ci.orientation - rotation + 360) % 360;
            camera.setDisplayOrientation(degrees);
            p.setRotation(degrees);
            try { camera.setParameters(p); } catch (RuntimeException ignored) { }

            camera.setPreviewDisplay(preview.getHolder());
            camera.startPreview();
        } catch (Exception e) {
            info.setText("Kamera açılamadı: " + e.getMessage());
            camera = null;
        }
    }

    private void releaseCamera() {
        if (camera != null) {
            try { camera.stopPreview(); } catch (Exception ignored) { }
            camera.release();
            camera = null;
        }
    }

    @Override protected void onPause() { super.onPause(); releaseCamera(); }
    @Override protected void onResume() {
        super.onResume();
        if (camera == null && preview != null && preview.getHolder().getSurface() != null) openCamera();
    }

    private void shoot() {
        if (camera == null || roll == null || busy || roll.isFull()) {
            if (roll != null && roll.isFull()) info.setText("Rulo doldu — yıkanıyor");
            return;
        }
        busy = true;
        try {
            camera.takePicture(null, null, (data, cam) -> {
                saver.execute(() -> {
                    try {
                        FileOutputStream out = new FileOutputStream(store.frameFile(roll, roll.shots));
                        out.write(data);
                        out.close();
                    } catch (Exception e) {
                        runOnUiThread(() -> info.setText("Kare kaydedilemedi: " + e.getMessage()));
                    }
                    runOnUiThread(() -> {
                        roll.shots++;
                        store.save(roll);
                        updateInfo();
                        if (roll.isFull()) startLab();
                        else {
                            busy = false;
                            try { camera.startPreview(); } catch (Exception ignored) { }
                        }
                    });
                });
            });
        } catch (Exception e) {
            busy = false;
            info.setText("Çekim hatası: " + e.getMessage());
        }
    }

    private void updateInfo() {
        if (roll == null) return;
        counter.setText(roll.shots + " / " + roll.total);
        String state = "loading".equals(roll.state) ? "Ruloda"
                : "in_lab".equals(roll.state) ? "Yıkanıyor" : "Hazır";
        info.setText(roll.recipeName + "  ·  " + state + "  ·  " + roll.developed + " baskı");
    }

    private void startLab() {
        info.setText("Rulo laboratuvara gönderildi…");
        LabProcessor.develop(this, roll, library, new LabProcessor.Listener() {
            @Override public void onProgress(int done, int total) {
                info.setText("Yıkanıyor: " + done + " / " + total);
                updateInfo();
            }
            @Override public void onDone(Roll r) {
                busy = false;
                updateInfo();
                Toast.makeText(MainActivity.this, "Rulo hazır — galeriye bak", Toast.LENGTH_SHORT).show();
                roll = null; // bir sonraki çekim yeni rulo açar
                try { camera.startPreview(); } catch (Exception ignored) { }
            }
            @Override public void onError(Exception e) {
                busy = false;
                info.setText("Lab hatası: " + e.getMessage());
            }
        });
    }

    private void showFilmPicker() {
        if (library == null || library.entries().isEmpty()) return;
        final List<FilmLibrary.Entry> list = library.entries();
        String[] names = new String[list.size()];
        for (int i = 0; i < list.size(); i++)
            names[i] = list.get(i).name + "  [" + list.get(i).source + "]";
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Film seç (" + list.size() + ")");
        ListView lv = new ListView(this);
        lv.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        lv.setOnItemClickListener((p, v, pos, id) -> {
            FilmLibrary.Entry e = list.get(pos);
            recipe = e;
            String lutPath = e.lutAsset != null ? e.lutAsset
                    : (e.lutFile != null ? e.lutFile.getAbsolutePath() : "");
            roll = store.loadOrCreate(e.name, e.source, lutPath, e.isLut());
            updateInfo();
            Toast.makeText(this, "Film: " + e.name, Toast.LENGTH_SHORT).show();
        });
        b.setView(lv);
        b.setNegativeButton("Kapat", null);
        b.show();
    }

    private void showGallery() {
        final List<String> paths = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        for (Roll r : store.list()) {
            for (int i = 0; i < r.prints.size(); i++) {
                paths.add(r.prints.get(i));
                labels.add(r.recipeName + "  #" + (i + 1) + "  (" + r.id + ")");
            }
        }
        if (paths.isEmpty()) {
            Toast.makeText(this, "Henüz baskı yok", Toast.LENGTH_SHORT).show();
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setTitle("Baskılar (" + paths.size() + ")");
        ListView lv = new ListView(this);
        lv.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels));
        lv.setOnItemClickListener((p, v, pos, id) -> {
            Bitmap bmp = BitmapFactory.decodeFile(paths.get(pos));
            if (bmp == null) return;
            ImageView iv = new ImageView(this);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            new AlertDialog.Builder(this).setTitle(labels.get(pos)).setView(iv)
                    .setPositiveButton("Kapat", null).show();
        });
        b.setView(lv);
        b.setNegativeButton("Kapat", null);
        b.show();
    }
}
