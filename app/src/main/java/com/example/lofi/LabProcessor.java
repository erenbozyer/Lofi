package com.example.lofi;

import android.content.ContentValues;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import com.example.lofi.engine.FilmStock;
import com.example.lofi.engine.FilmLibrary;
import com.example.lofi.engine.Lut3D;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/** "Laboratuvar": rulo karelerini efektlerle yıkayıp baskı üretir ve galeriye yayınlar. */
public final class LabProcessor {

    private static final String TAG = "LofiLab";

    public interface Listener {
        void onProgress(int done, int total);
        void onDone(Roll roll);
        void onError(Exception e);
    }

    public static void develop(Context ctx, Roll roll, FilmLibrary lib, Listener listener) {
        final Context app = ctx.getApplicationContext();
        final Handler ui = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                process(app, roll, lib, (d, t) -> ui.post(() -> listener.onProgress(d, t)));
                ui.post(() -> listener.onDone(roll));
            } catch (Exception e) {
                Log.e(TAG, "lab failed", e);
                ui.post(() -> listener.onError(e));
            }
        }, "lab-batch").start();
    }

    private static void process(Context ctx, Roll roll, FilmLibrary lib, Progress progress)
            throws Exception {
        roll.state = "in_lab";
        RollStore store = new RollStore(ctx);

        FilmStock stock = FilmStock.NEUTRAL;
        Lut3D lut = null;
        if (roll.lut) {
            lut = Lut3D.parse(lib.readLutByPath(roll.lutPath));
        } else {
            FilmLibrary.Entry entry = lib.findByName(roll.recipeName);
            if (entry != null && !entry.isLut()) stock = entry.stock;
        }

        int total = roll.frames.size();
        for (int i = 0; i < total; i++) {
            Bitmap raw = BitmapFactory.decodeFile(roll.frames.get(i));
            if (raw == null) { progress.onProgress(i + 1, total); continue; }
            long seed = (roll.id.hashCode() * 1000003L) + (i * 7919L);
            Bitmap developed = Developer.developSync(ctx, raw, stock, seed, lut);
            File out = store.printFile(roll, i);
            OutputStream os = new java.io.FileOutputStream(out);
            developed.compress(Bitmap.CompressFormat.JPEG, 92, os);
            os.close();
            developed.recycle();
            raw.recycle();
            roll.prints.add(out.getAbsolutePath());
            roll.developed = i + 1;
            store.save(roll);
            progress.onProgress(i + 1, total);
        }

        publish(ctx, roll);
        roll.state = "developed";
        store.save(roll);
    }

    private static void publish(Context ctx, Roll roll) {
        for (String path : roll.prints) {
            File f = new File(path);
            if (!f.isFile()) continue;
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    ContentValues v = new ContentValues();
                    v.put(MediaStore.Images.Media.DISPLAY_NAME,
                            "LOFI24_" + roll.id + "_" + f.getName());
                    v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    v.put(MediaStore.Images.Media.RELATIVE_PATH,
                            Environment.DIRECTORY_PICTURES + "/Lofi");
                    Uri uri = ctx.getContentResolver().insert(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                    if (uri == null) continue;
                    OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                    if (os == null) continue;
                    FileInputStream in = new FileInputStream(f);
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    in.close();
                    os.close();
                } catch (Exception ignored) { }
            } else {
                MediaScannerConnection.scanFile(ctx, new String[]{path},
                        new String[]{"image/jpeg"}, null);
            }
        }
    }

    private interface Progress { void onProgress(int done, int total); }
}
