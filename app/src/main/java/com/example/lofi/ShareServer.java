package com.example.lofi;

import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Aynı yerel ağdaki cihazlara galeriyi açan token korumalı HTTP sunucusu.
 *
 * <p>Sunucu yalnızca istek geldiğinde {@code ContentResolver} üzerinden akış
 * yapar; dosya kopyalamaz, dışarıya istek göndermez. Tüm yollar rastgele
 * üretilen {@code /<token>} önekiyle başlamak zorundadır; aksi hâlde 404
 * döner. Sunucu sabit {@value #PORT} portuna tüm arayüzlerde bağlanır.</p>
 */
public final class ShareServer {

    private static final String TAG = "LofiShare";

    /** Sabit paylaşım portu. */
    public static final int PORT = 8024;

    private static final int MAX_CONNECTIONS = 12;
    private static final int ACCEPT_TIMEOUT_MS = 1500;
    private static final int SOCKET_TIMEOUT_MS = 12000;
    private static final int MAX_REQUEST_LINE = 2048;
    private static final int MAX_HEADER_LINES = 64;
    private static final int THUMB_MAX_SIDE = 320;
    private static final int THUMB_JPEG_QUALITY = 80;
    private static final int MAX_THUMB_DECODES = 3;
    private static final int COPY_BUFFER = 16384;
    private static final String ALBUM_LIKE = "%Lofi%";
    private static final String ZIP_NAME = "lofi-fotograflar.zip";

    /** Sunucu durumu değiştiğinde çağrılır; ana iş parçacığına post etmek çağırana aittir. */
    public interface Listener {
        void onServerState(boolean running, String url, String error);
    }

    private final Context app;
    /** Her {@link #start} çağrısında yenilenir; işçi iş parçacıklarından okunur. */
    private volatile String token;
    private final Set<Socket> clients =
            Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final AtomicInteger connections = new AtomicInteger();
    /** Aynı anda en fazla birkaç küçük görsel decode edilir; bellek tepesini sınırlar. */
    private final Semaphore thumbGate = new Semaphore(MAX_THUMB_DECODES);

    private volatile ServerSocket serverSocket;
    private Thread serverThread;
    private volatile boolean running;
    private volatile String localIp;
    private volatile String lastError;
    private volatile Listener listener;

    public ShareServer(Context context) {
        this.app = context.getApplicationContext();
        this.token = newToken();
    }

    // ------------------------------------------------------------------
    // Yaşam döngüsü
    // ------------------------------------------------------------------

    /**
     * Sunucuyu başlatır. Port bağlama ve Wi-Fi IP çözümleme bu çağrıda
     * yapılır; kabul döngüsü ayrı {@code share-server} iş parçacığında çalışır.
     * Her çağrıda yeni bir token üretilir; adres ({@link #getUrl}) buna göre değişir.
     *
     * @return sunucu çalışıyorsa {@code true}; Wi-Fi yok veya port doluysa {@code false}
     */
    public synchronized boolean start(Listener callback) {
        this.listener = callback;
        // Her başlatma yeni bir adres üretir; önceki token ile açılan
        // sayfalar ve bağlantılar bundan sonra 404 alır.
        this.token = newToken();
        if (running) {
            notifyState();
            return true;
        }

        String ip = wifiIpv4();
        if (ip == null) {
            lastError = app.getString(R.string.share_no_wifi);
            notifyState();
            return false;
        }

        ServerSocket socket = null;
        try {
            socket = new ServerSocket();
            socket.setReuseAddress(true);
            // 0.0.0.0: yerel ağdaki tüm arayüzlerden erişilebilsin.
            socket.bind(new InetSocketAddress(InetAddress.getByName("0.0.0.0"), PORT), 32);
            socket.setSoTimeout(ACCEPT_TIMEOUT_MS);
        } catch (Exception e) {
            closeQuietly(socket);
            lastError = app.getString(R.string.share_port_busy);
            Log.w(TAG, "Sunucu " + PORT + " portuna bağlanamadı", e);
            notifyState();
            return false;
        }

        serverSocket = socket;
        localIp = ip;
        lastError = null;
        running = true;

        Thread thread = new Thread(this::acceptLoop, "share-server");
        thread.setDaemon(true);
        serverThread = thread;
        thread.start();

        notifyState();
        return true;
    }

    /** Sunucuyu, açık istemci soketlerini ve kabul iş parçacığını kapatır. */
    public synchronized void stop() {
        boolean wasRunning = running || serverSocket != null;
        running = false;
        closeQuietly(serverSocket);
        serverSocket = null;
        for (Socket client : clients) closeQuietly(client);
        clients.clear();

        Thread thread = serverThread;
        serverThread = null;
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(400L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        if (wasRunning) notifyState();
    }

    public synchronized boolean isRunning() {
        return running;
    }

    /** Çalışırken tarayıcı adresi; aksi hâlde {@code null}. */
    public synchronized String getUrl() {
        if (!running || localIp == null) return null;
        return "http://" + localIp + ":" + PORT + "/" + token;
    }

    /** Son başlatma hatası; hata yoksa {@code null}. */
    public synchronized String getLastError() {
        return lastError;
    }

    private void notifyState() {
        Listener target = listener;
        if (target == null) return;
        target.onServerState(running, getUrl(), lastError);
    }

    // ------------------------------------------------------------------
    // Kabul döngüsü ve bağlantı işleme
    // ------------------------------------------------------------------

    private void acceptLoop() {
        while (running) {
            ServerSocket socket = serverSocket;
            if (socket == null) break;

            Socket client = null;
            try {
                client = socket.accept();
                if (connections.incrementAndGet() > MAX_CONNECTIONS) {
                    connections.decrementAndGet();
                    closeQuietly(client);
                    continue;
                }
                clients.add(client);

                final Socket accepted = client;
                Thread worker = new Thread(() -> handleConnection(accepted), "share-conn");
                worker.setDaemon(true);
                try {
                    worker.start();
                } catch (RuntimeException e) {
                    clients.remove(client);
                    connections.decrementAndGet();
                    closeQuietly(client);
                    Log.w(TAG, "Bağlantı iş parçacığı açılamadı", e);
                }
            } catch (SocketTimeoutException e) {
                // accept zaman aşımı: running durumunu yeniden kontrol et.
            } catch (IOException e) {
                if (running) {
                    Log.w(TAG, "Bağlantı kabul edilemedi", e);
                    running = false;
                    closeQuietly(socket);
                    lastError = app.getString(R.string.share_server_error, message(e));
                    notifyState();
                }
                break;
            } catch (RuntimeException e) {
                if (running) Log.w(TAG, "Bağlantı hatası", e);
            }
        }
    }

    private void handleConnection(Socket client) {
        try {
            client.setSoTimeout(SOCKET_TIMEOUT_MS);
            client.setTcpNoDelay(true);

            InputStream in = client.getInputStream();
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), COPY_BUFFER);

            String requestLine = readLine(in, MAX_REQUEST_LINE);
            if (requestLine == null) return;

            // Başlıkları tüket; gövde beklenmiyor (yalnızca GET).
            int headerLines = 0;
            String header;
            while ((header = readLine(in, MAX_REQUEST_LINE)) != null && !header.isEmpty()) {
                if (++headerLines > MAX_HEADER_LINES) return;
            }

            route(requestLine, out);
            out.flush();
        } catch (Exception e) {
            Log.w(TAG, "İstek işlenemedi", e);
        } finally {
            clients.remove(client);
            closeQuietly(client);
            connections.decrementAndGet();
        }
    }

    private void route(String requestLine, OutputStream out) throws IOException {
        String[] parts = requestLine.split(" ");
        if (parts.length < 2) {
            sendError(out, 400, "Bad Request", app.getString(R.string.share_error_bad_request));
            return;
        }
        if (!"GET".equals(parts[0])) {
            sendError(out, 405, "Method Not Allowed", app.getString(R.string.share_error_method));
            return;
        }

        String target = parts[1];
        int query = target.indexOf('?');
        if (query >= 0) target = target.substring(0, query);

        String base = "/" + token;
        if (!target.equals(base) && !target.startsWith(base + "/")) {
            sendError(out, 404, "Not Found", app.getString(R.string.share_error_not_found));
            return;
        }

        String rest = target.substring(base.length());
        if (rest.isEmpty() || "/".equals(rest)) {
            sendGallery(out);
        } else if ("/zip".equals(rest)) {
            sendZip(out);
        } else if (rest.startsWith("/p/")) {
            sendPhoto(out, rest.substring(3), false);
        } else if (rest.startsWith("/t/")) {
            sendPhoto(out, rest.substring(3), true);
        } else {
            sendError(out, 404, "Not Found", app.getString(R.string.share_error_not_found));
        }
    }

    // ------------------------------------------------------------------
    // Rotalar
    // ------------------------------------------------------------------

    private void sendGallery(OutputStream out) throws IOException {
        List<Photo> photos = listPhotos();
        if (photos == null) {
            sendError(out, 503, "Service Unavailable",
                    app.getString(R.string.share_error_gallery));
            return;
        }
        byte[] body = buildGalleryHtml(photos).getBytes(StandardCharsets.UTF_8);
        writeFixedResponse(out, 200, "OK", "text/html; charset=utf-8", body,
                "Cache-Control: no-store\r\n");
    }

    private void sendPhoto(OutputStream out, String idPart, boolean thumbnail)
            throws IOException {
        long id = parseId(idPart);
        Photo photo = id > 0L ? findPhoto(id) : null;
        if (photo == null) {
            sendError(out, 404, "Not Found", app.getString(R.string.share_error_not_found));
            return;
        }

        Uri uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id);
        if (thumbnail) {
            byte[] jpeg = renderThumbnail(uri);
            if (jpeg == null) {
                sendError(out, 500, "Internal Server Error",
                        app.getString(R.string.share_error_thumbnail));
                return;
            }
            writeFixedResponse(out, 200, "OK", "image/jpeg", jpeg,
                    "Cache-Control: max-age=60\r\n");
            return;
        }

        InputStream in = null;
        try {
            in = app.getContentResolver().openInputStream(uri);
            if (in == null) {
                sendError(out, 404, "Not Found", app.getString(R.string.share_error_not_found));
                return;
            }
            writeStreamHeaders(out, 200, "OK", "image/jpeg",
                    photo.size > 0L ? photo.size : -1L,
                    "Cache-Control: max-age=60\r\n");
            copy(in, out);
            out.flush();
        } catch (Exception e) {
            Log.w(TAG, "Fotoğraf akışı başarısız: " + id, e);
        } finally {
            closeQuietly(in);
        }
    }

    private void sendZip(OutputStream out) throws IOException {
        List<Photo> photos = listPhotos();
        if (photos == null) {
            sendError(out, 503, "Service Unavailable",
                    app.getString(R.string.share_error_gallery));
            return;
        }
        writeStreamHeaders(out, 200, "OK", "application/zip", -1L,
                "Content-Disposition: attachment; filename=\"" + ZIP_NAME + "\"\r\n"
                        + "Cache-Control: no-store\r\n");

        ZipOutputStream zip = new ZipOutputStream(out);
        Set<String> usedNames = new HashSet<>();
        byte[] buffer = new byte[COPY_BUFFER];
        for (Photo photo : photos) {
            Uri uri = ContentUris.withAppendedId(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, photo.id);
            InputStream in;
            try {
                in = app.getContentResolver().openInputStream(uri);
            } catch (Exception e) {
                Log.w(TAG, "ZIP kaydı açılamadı: " + photo.id, e);
                continue;
            }
            if (in == null) continue;

            try {
                ZipEntry entry = new ZipEntry(uniqueName(photo, usedNames));
                entry.setTime(System.currentTimeMillis());
                zip.putNextEntry(entry);
                int read;
                while ((read = in.read(buffer)) > 0) zip.write(buffer, 0, read);
                zip.closeEntry();
            } catch (IOException e) {
                // İstemci bağlantısı koptuysa kalan kayıtları denemenin anlamı yok.
                Log.w(TAG, "ZIP akışı kesildi: " + photo.id, e);
                break;
            } catch (Exception e) {
                Log.w(TAG, "ZIP kaydı atlandı: " + photo.id, e);
            } finally {
                closeQuietly(in);
            }
        }
        zip.finish();
        zip.flush();
    }

    // ------------------------------------------------------------------
    // Medya sorgusu
    // ------------------------------------------------------------------

    /** Galeriyi okur; sorgu başarısızsa {@code null}, fotoğraf yoksa boş liste döner. */
    private List<Photo> listPhotos() {
        List<Photo> result = new ArrayList<>();
        Cursor cursor = null;
        try {
            String selection;
            String[] args;
            if (Build.VERSION.SDK_INT >= 29) {
                selection = MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
                args = new String[]{ALBUM_LIKE};
            } else {
                selection = MediaStore.Images.Media.DATA + " LIKE ?";
                args = new String[]{ALBUM_LIKE};
            }
            cursor = app.getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    photoProjection(),
                    selection,
                    args,
                    MediaStore.Images.Media.DATE_ADDED + " DESC");
            while (cursor != null && cursor.moveToNext()) {
                Photo photo = readPhoto(cursor);
                if (photo != null) result.add(photo);
            }
        } catch (Exception e) {
            Log.w(TAG, "Galeri sorgusu başarısız", e);
            return null;
        } finally {
            closeQuietly(cursor);
        }
        return result;
    }

    private Photo findPhoto(long id) {
        Cursor cursor = null;
        try {
            String selection;
            String[] args;
            if (Build.VERSION.SDK_INT >= 29) {
                selection = MediaStore.Images.Media._ID + "=? AND "
                        + MediaStore.Images.Media.RELATIVE_PATH + " LIKE ?";
                args = new String[]{String.valueOf(id), ALBUM_LIKE};
            } else {
                selection = MediaStore.Images.Media._ID + "=? AND "
                        + MediaStore.Images.Media.DATA + " LIKE ?";
                args = new String[]{String.valueOf(id), ALBUM_LIKE};
            }
            cursor = app.getContentResolver().query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    photoProjection(),
                    selection,
                    args,
                    null);
            if (cursor != null && cursor.moveToFirst()) return readPhoto(cursor);
        } catch (Exception e) {
            Log.w(TAG, "Fotoğraf sorgulanamadı: " + id, e);
        } finally {
            closeQuietly(cursor);
        }
        return null;
    }

    private static String[] photoProjection() {
        return new String[]{
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE
        };
    }

    private static Photo readPhoto(Cursor cursor) {
        int idColumn = cursor.getColumnIndex(MediaStore.Images.Media._ID);
        if (idColumn < 0) return null;
        long id = cursor.getLong(idColumn);
        if (id <= 0L) return null;
        int nameColumn = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME);
        int sizeColumn = cursor.getColumnIndex(MediaStore.Images.Media.SIZE);
        String name = nameColumn >= 0 && !cursor.isNull(nameColumn)
                ? cursor.getString(nameColumn) : null;
        long size = sizeColumn >= 0 && !cursor.isNull(sizeColumn)
                ? cursor.getLong(sizeColumn) : -1L;
        return new Photo(id, name, size);
    }

    // ------------------------------------------------------------------
    // HTML
    // ------------------------------------------------------------------

    private String buildGalleryHtml(List<Photo> photos) {
        String base = "/" + token;
        StringBuilder html = new StringBuilder(4096);
        html.append("<!DOCTYPE html><html lang=\"tr\"><head><meta charset=\"utf-8\">")
                .append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
                .append("<title>").append(esc(app.getString(R.string.share_html_title)))
                .append("</title><style>")
                .append("body{margin:0;background:#15110E;color:#F2E6D0;")
                .append("font-family:Roboto,Arial,sans-serif;padding:24px}")
                .append("header{margin-bottom:24px}")
                .append(".eyebrow{font-size:10px;letter-spacing:.18em;color:#E8642A;")
                .append("text-transform:uppercase}")
                .append("h1{font-size:20px;font-weight:500;margin:8px 0 4px}")
                .append(".meta{font-size:13px;color:#B3F2E6D0;margin:0 0 16px}")
                .append(".zip{display:inline-block;padding:10px 16px;border-radius:999px;")
                .append("background:#1FE8642A;border:1px solid #59E8642A;color:#E8642A;")
                .append("text-decoration:none;font-size:14px}")
                .append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(140px,1fr));")
                .append("gap:12px}")
                .append(".item{display:block;text-decoration:none;color:#F2E6D0}")
                .append(".item img{width:100%;aspect-ratio:1/1;object-fit:cover;")
                .append("border-radius:12px;background:#1E1813;display:block}")
                .append(".item span{display:block;font-size:11px;color:#B3F2E6D0;")
                .append("margin-top:4px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}")
                .append(".empty{font-size:13px;color:#B3F2E6D0}")
                .append("footer{margin-top:32px;font-size:11px;color:#80F2E6D0}")
                .append("</style></head><body><header>")
                .append("<div class=\"eyebrow\">")
                .append(esc(app.getString(R.string.share_html_eyebrow)))
                .append("</div><h1>")
                .append(esc(app.getString(R.string.share_html_heading)))
                .append("</h1><p class=\"meta\">")
                .append(esc(app.getString(R.string.share_html_meta, photos.size())))
                .append("</p><a class=\"zip\" href=\"").append(base).append("/zip\">")
                .append(esc(app.getString(R.string.share_html_zip)))
                .append("</a></header>");

        if (photos.isEmpty()) {
            html.append("<p class=\"empty\">")
                    .append(esc(app.getString(R.string.share_html_empty)))
                    .append("</p>");
        } else {
            html.append("<div class=\"grid\">");
            for (Photo photo : photos) {
                String name = photo.name != null && !photo.name.trim().isEmpty()
                        ? photo.name : "lofi_" + photo.id + ".jpg";
                html.append("<a class=\"item\" href=\"").append(base).append("/p/")
                        .append(photo.id).append("\"><img loading=\"lazy\" src=\"")
                        .append(base).append("/t/").append(photo.id)
                        .append("\" alt=\"").append(esc(name))
                        .append("\"><span>").append(esc(name))
                        .append("</span></a>");
            }
            html.append("</div>");
        }

        html.append("<footer>").append(esc(app.getString(R.string.share_html_footer)))
                .append("</footer></body></html>");
        return html.toString();
    }

    private static String esc(String value) {
        if (value == null || value.isEmpty()) return "";
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '&': out.append("&amp;"); break;
                case '<': out.append("&lt;"); break;
                case '>': out.append("&gt;"); break;
                case '"': out.append("&quot;"); break;
                case '\'': out.append("&#39;"); break;
                default: out.append(ch);
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------
    // Küçük görsel ve ZIP adları
    // ------------------------------------------------------------------

    private byte[] renderThumbnail(Uri uri) {
        boolean acquired = false;
        Bitmap bitmap = null;
        InputStream in = null;
        try {
            thumbGate.acquire();
            acquired = true;

            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            in = app.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.decodeStream(in, null, bounds);
            closeQuietly(in);
            in = null;

            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            int longest = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (longest / (sample * 2) >= THUMB_MAX_SIDE) sample *= 2;

            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            in = app.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            bitmap = BitmapFactory.decodeStream(in, null, options);
            if (bitmap == null) return null;

            ByteArrayOutputStream buffer = new ByteArrayOutputStream(COPY_BUFFER);
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, THUMB_JPEG_QUALITY, buffer)) {
                return null;
            }
            return buffer.toByteArray();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            Log.w(TAG, "Küçük görsel üretilemedi", e);
            return null;
        } finally {
            closeQuietly(in);
            if (bitmap != null) bitmap.recycle();
            if (acquired) thumbGate.release();
        }
    }

    private static String uniqueName(Photo photo, Set<String> used) {
        String base = photo.name;
        if (base == null || base.trim().isEmpty()) base = "lofi_" + photo.id + ".jpg";
        base = base.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
        // ZIP adları API 21'de de güvenli olsun diye ASCII tutulur.
        base = base.replaceAll("[^\\x20-\\x7E]", "_");
        if (!base.toLowerCase(Locale.US).endsWith(".jpg")) base = base + ".jpg";

        String name = base;
        int index = 2;
        while (!used.add(name)) {
            int dot = base.lastIndexOf('.');
            String stem = dot > 0 ? base.substring(0, dot) : base;
            name = stem + "_" + index++ + ".jpg";
        }
        return name;
    }

    // ------------------------------------------------------------------
    // HTTP yardımcıları
    // ------------------------------------------------------------------

    private static String readLine(InputStream in, int max) throws IOException {
        StringBuilder line = new StringBuilder(64);
        int value;
        while ((value = in.read()) != -1) {
            if (value == '\n') {
                int length = line.length();
                if (length > 0 && line.charAt(length - 1) == '\r') line.setLength(length - 1);
                return line.toString();
            }
            if (line.length() >= max) throw new IOException("Satır çok uzun");
            line.append((char) value);
        }
        return line.length() > 0 ? line.toString() : null;
    }

    private static long parseId(String value) {
        if (value == null || value.isEmpty() || value.length() > 18) return -1L;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < '0' || ch > '9') return -1L;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static void writeFixedResponse(OutputStream out, int code, String reason,
                                           String contentType, byte[] body, String extra)
            throws IOException {
        writeHeaders(out, code, reason, contentType, body.length, extra);
        out.write(body);
        out.flush();
    }

    private static void writeStreamHeaders(OutputStream out, int code, String reason,
                                           String contentType, long length, String extra)
            throws IOException {
        writeHeaders(out, code, reason, contentType, length, extra);
        out.flush();
    }

    private static void writeHeaders(OutputStream out, int code, String reason,
                                     String contentType, long length, String extra)
            throws IOException {
        StringBuilder headers = new StringBuilder(256);
        headers.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
                .append("Content-Type: ").append(contentType).append("\r\n")
                .append("Connection: close\r\n")
                .append("X-Content-Type-Options: nosniff\r\n");
        if (length >= 0L) headers.append("Content-Length: ").append(length).append("\r\n");
        if (extra != null) headers.append(extra);
        headers.append("\r\n");
        out.write(headers.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void sendError(OutputStream out, int code, String reason, String message)
            throws IOException {
        byte[] body = (message + "\n").getBytes(StandardCharsets.UTF_8);
        writeFixedResponse(out, code, reason, "text/plain; charset=utf-8", body,
                "Cache-Control: no-store\r\n");
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[COPY_BUFFER];
        int read;
        while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
    }

    // ------------------------------------------------------------------
    // Ağ ve güvenlik yardımcıları
    // ------------------------------------------------------------------

    /** Cihazın Wi-Fi IPv4 adresi; bağlı değilse {@code null}. */
    @SuppressWarnings("deprecation")
    private String wifiIpv4() {
        try {
            WifiManager manager = (WifiManager) app.getSystemService(Context.WIFI_SERVICE);
            if (manager == null) return null;
            WifiInfo info = manager.getConnectionInfo();
            if (info == null) return null;
            int raw = info.getIpAddress();
            if (raw == 0) return null;
            String address = String.format(Locale.US, "%d.%d.%d.%d",
                    raw & 0xff, (raw >> 8) & 0xff, (raw >> 16) & 0xff, (raw >> 24) & 0xff);

            InetAddress parsed = InetAddress.getByName(address);
            if (!(parsed instanceof Inet4Address)
                    || parsed.isAnyLocalAddress()
                    || parsed.isLoopbackAddress()) {
                return null;
            }
            return address;
        } catch (Exception e) {
            Log.w(TAG, "Wi-Fi IP adresi okunamadı", e);
            return null;
        }
    }

    private static String newToken() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = hex[value >>> 4];
            out[i * 2 + 1] = hex[value & 0x0f];
        }
        return new String(out);
    }

    private static String message(Exception e) {
        String text = e.getMessage();
        return text != null && !text.isEmpty() ? text : e.getClass().getSimpleName();
    }

    private static void closeQuietly(ServerSocket socket) {
        if (socket != null) {
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    private static void closeQuietly(Cursor cursor) {
        if (cursor != null) {
            try { cursor.close(); } catch (Exception ignored) { }
        }
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try { in.close(); } catch (Exception ignored) { }
        }
    }

    private static final class Photo {
        final long id;
        final String name;
        final long size;

        Photo(long id, String name, long size) {
            this.id = id;
            this.name = name;
            this.size = size;
        }
    }
}
