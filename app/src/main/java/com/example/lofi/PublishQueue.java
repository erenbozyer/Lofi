package com.example.lofi;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Galeriye yayınlanamayan geçici JPEG'leri uygulama özel depolamasında
 * ({@code files/pending_publish.json}) saklar ve sonraki denemede yeniden yayınlar.
 *
 * <p>Her kayıt; dosya yolu, görünen ad, tür ({@code ORIG}/{@code LOFI}),
 * oluşturulma zamanı ve deneme sayısı alanlarını taşır. Kuyruk en fazla
 * {@link #MAX_ENTRIES} kayıt tutar; bir kayıt {@link #MAX_ATTEMPTS} denemeden
 * sonra sessizce atlanır. Dosyalar asla bu sınıf tarafından silinmez; yayın
 * başarılı olduğunda geçici dosya çağıran tarafından temizlenir.</p>
 */
public final class PublishQueue {

    private static final String TAG = "LofiPublishQueue";

    /** Kuyruk dosyası: uygulama özel depolaması ({@code files/}). */
    private static final String QUEUE_FILE = "pending_publish.json";

    /** Kuyrukta tutulabilecek en fazla kayıt; dolunca en eski kayıt düşer. */
    private static final int MAX_ENTRIES = 20;

    /** Bir kayıt için en fazla yeniden deneme sayısı. */
    private static final int MAX_ATTEMPTS = 5;

    /** Kuyruk dosyasının okuma/yazma kilidi. */
    private static final Object LOCK = new Object();

    /**
     * Bellekte tutulan kuyruk listesi ({@link #LOCK} ile korunur). Diskten
     * bir kez yüklenir; böylece replay sırasında kayıt başına JSON okunmaz.
     * Kalıcılık yalnızca {@link #saveLocked} ile sağlanır (attempt sayacı
     * publish öncesi yine yazılır).
     */
    private static List<Entry> cachedEntries;

    /** Aynı anda yalnızca bir yeniden oynatma çalışır. */
    private static final AtomicBoolean REPLAYING = new AtomicBoolean(false);

    /** Süreç başına yalnızca bir kez arka plan yeniden denemesi başlatılır. */
    private static final AtomicBoolean REPLAY_REQUESTED = new AtomicBoolean(false);

    private PublishQueue() { }

    /**
     * Yayınlanamayan bir geçici dosyayı kuyruğa ekler. Aynı yol zaten
     * kuyruktaysa kayıt yinelenmez.
     *
     * @return kayıt kuyrukta kalıcıysa {@code true}
     */
    public static boolean enqueue(Context ctx, File file, String displayName, String kind) {
        if (ctx == null || file == null || !file.isFile() || file.length() <= 0L) {
            Log.w(TAG, "enqueue skipped: missing or empty file");
            return false;
        }

        final Context app = ctx.getApplicationContext();
        final String path = file.getAbsolutePath();
        final String name = displayName == null || displayName.trim().isEmpty()
                ? file.getName()
                : displayName.trim();
        final Entry entry = new Entry(path, name, kind == null ? "" : kind,
                System.currentTimeMillis(), 0);

        synchronized (LOCK) {
            List<Entry> entries = loadLocked(app);
            for (Entry existing : entries) {
                if (existing.path.equals(path)) return true;
            }
            entries.add(entry);
            while (entries.size() > MAX_ENTRIES) {
                Entry dropped = entries.remove(0);
                Log.w(TAG, "queue full, dropping oldest: " + dropped.path);
            }
            boolean saved = saveLocked(app, entries);
            if (saved) Log.i(TAG, "queued " + entry.kind + " " + name);
            return saved;
        }
    }

    /**
     * Kuyruktaki tüm kayıtları sırayla yeniden yayınlamayı dener.
     * Bu metot çağıran iş parçacığında çalışır; çağıran arka plan thread'i seçmelidir.
     */
    public static void replayAll(Context ctx) {
        if (ctx == null) return;
        if (!REPLAYING.compareAndSet(false, true)) return;

        final Context app = ctx.getApplicationContext();
        try {
            final List<String> paths = new ArrayList<>();
            synchronized (LOCK) {
                for (Entry entry : loadLocked(app)) paths.add(entry.path);
            }
            for (String path : paths) {
                try {
                    retryOne(app, path);
                } catch (Throwable t) {
                    Log.w(TAG, "replay entry failed: " + path, t);
                }
            }
        } finally {
            REPLAYING.set(false);
        }
    }

    /**
     * Yeniden denemeyi tek bir arka plan thread'inde başlatır. Süreç başına
     * yalnızca bir kez çalışır; uygulama açılışında veya ilk çekimde çağrılır.
     */
    public static void scheduleReplay(Context ctx) {
        if (ctx == null) return;
        if (!REPLAY_REQUESTED.compareAndSet(false, true)) return;

        final Context app = ctx.getApplicationContext();
        Thread thread = new Thread(() -> {
            try {
                replayAll(app);
            } catch (Throwable t) {
                Log.w(TAG, "replay failed", t);
            }
        }, "publish-replay");
        thread.setDaemon(true);
        try {
            thread.start();
        } catch (RuntimeException e) {
            // İş parçacığı açılamazsa tek seferlik işaret geri alınır;
            // bir sonraki çağrı (ör. ilk çekim) yeniden deneme başlatabilir.
            REPLAY_REQUESTED.set(false);
            Log.w(TAG, "replay thread could not start", e);
        }
    }

    /** Tek bir kaydı dener; deneme sayacını önce artırıp sonra yayınlar. */
    private static void retryOne(Context app, String path) {
        final Entry pending;
        synchronized (LOCK) {
            List<Entry> entries = loadLocked(app);
            Entry found = null;
            for (Entry entry : entries) {
                if (entry.path.equals(path)) {
                    found = entry;
                    break;
                }
            }
            if (found == null || found.attempts >= MAX_ATTEMPTS) return;
            found.attempts += 1;
            saveLocked(app, entries);
            pending = found;
        }

        final File file = new File(pending.path);
        final boolean readable = file.isFile() && file.length() > 0L;
        Uri uri = readable ? GalleryPublisher.publish(app, file, pending.name) : null;

        synchronized (LOCK) {
            List<Entry> entries = loadLocked(app);
            boolean removed = false;
            for (int i = entries.size() - 1; i >= 0; i--) {
                if (entries.get(i).path.equals(path)) {
                    entries.remove(i);
                    removed = true;
                }
            }
            if (removed && (uri != null || !readable)) saveLocked(app, entries);
        }

        if (uri != null) {
            deleteQuietly(file);
            Log.i(TAG, "replayed " + pending.kind + " " + pending.name);
        } else if (!readable) {
            Log.w(TAG, "dropped missing file: " + pending.path);
        } else {
            Log.w(TAG, "retry " + pending.attempts + "/" + MAX_ATTEMPTS
                    + " failed: " + pending.name);
        }
    }

    private static File queueFile(Context ctx) {
        return new File(ctx.getFilesDir(), QUEUE_FILE);
    }

    /**
     * Bellekteki kuyruk listesini döner; ilk çağrıda diskten yükler.
     * Çağıranlar aynı listeyi {@link #LOCK} altında değiştirir.
     * Kilit çağıranda olmalı.
     */
    private static List<Entry> loadLocked(Context ctx) {
        if (cachedEntries == null) cachedEntries = readDiskLocked(ctx);
        return cachedEntries;
    }

    /** Kuyruk dosyasını okur; bozuk/eksik dosyada boş liste döner. Kilit çağıranda olmalı. */
    private static List<Entry> readDiskLocked(Context ctx) {
        List<Entry> entries = new ArrayList<>();
        File file = queueFile(ctx);
        if (!file.isFile() || file.length() <= 0L) return entries;

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            StringBuilder raw = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) > 0) raw.append(buf, 0, n);

            JSONObject root = new JSONObject(raw.toString());
            JSONArray array = root.optJSONArray("entries");
            if (array == null) return entries;

            for (int i = 0; i < array.length() && entries.size() < MAX_ENTRIES; i++) {
                JSONObject obj = array.optJSONObject(i);
                if (obj == null) continue;
                String path = obj.optString("path", "");
                if (path.isEmpty()) continue;
                entries.add(new Entry(path,
                        obj.optString("name", ""),
                        obj.optString("kind", ""),
                        obj.optLong("created", 0L),
                        obj.optInt("attempts", 0)));
            }
        } catch (Exception e) {
            Log.w(TAG, "queue read failed", e);
        }
        return entries;
    }

    /** Kuyruğu atomik olarak yazar (geçici dosya + rename). Kilit çağıranda olmalı. */
    private static boolean saveLocked(Context ctx, List<Entry> entries) {
        File target = queueFile(ctx);
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");

        try {
            JSONArray array = new JSONArray();
            for (Entry entry : entries) {
                JSONObject obj = new JSONObject();
                obj.put("path", entry.path);
                obj.put("name", entry.name);
                obj.put("kind", entry.kind);
                obj.put("created", entry.created);
                obj.put("attempts", entry.attempts);
                array.put(obj);
            }
            JSONObject root = new JSONObject();
            root.put("entries", array);

            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
                writer.write(root.toString());
            }

            if (tmp.renameTo(target)) return true;
            if (target.exists() && target.delete() && tmp.renameTo(target)) return true;
            return false;
        } catch (Exception e) {
            Log.w(TAG, "queue write failed", e);
            return false;
        } finally {
            if (tmp.exists()) deleteQuietly(tmp);
        }
    }

    private static void deleteQuietly(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) { }
    }

    /** Kuyruktaki tek bir yayın kaydı. */
    private static final class Entry {
        final String path;
        final String name;
        final String kind;
        final long created;
        int attempts;

        Entry(String path, String name, String kind, long created, int attempts) {
            this.path = path;
            this.name = name;
            this.kind = kind;
            this.created = created;
            this.attempts = attempts;
        }
    }
}
