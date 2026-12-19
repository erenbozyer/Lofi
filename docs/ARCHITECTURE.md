# Architecture

Lofi'nin teknik sözleşmesi. Bu dosya; PRD ve DESIGN_SYSTEM ile birlikte uygulamanın sınırlarını, katmanlarını ve veri akışını tanımlar. Yeni dosya, bağımlılık veya katman eklenmeden önce buradan doğrulanır.

## 01 System Overview

- **Uygulama tipi:** Tek süreçli, tek `Activity`'li native Android uygulaması. Paket: `com.example.lofi`.
- **Çalışma modeli:** Tamamen istemci tarafı. Backend, veritabanı, auth, analitik, servis veya ağ çağrısı yoktur; tüm işlem cihazda yapılır.
- **Giriş noktası:** `MainActivity` (`app/src/main/java/com/example/lofi/MainActivity.java`). Arayüz layout XML'iyle değil, programatik `View` ağacıyla kurulur.
- **Kamera:** `android.hardware.Camera` legacy API; arka kamera (yoksa ilk kamera), `SurfaceView` önizleme ve `takePicture` ile JPEG yakalama.
- **Kalıcı veri:** Uygulama veritabanı yoktur. Çıktılar `Pictures/Lofi` altında `MediaStore` üzerinden tutulur; geçici JPEG'ler `filesDir/originals` ve `filesDir/effects` altında üretilir.
- **İzinler:** `CAMERA`; `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion=28`); `WAKE_LOCK`. `INTERNET` ve `ACCESS_WIFI_STATE` manifestte bildirilir, çalışma zamanında kullanılmaz.
- **Manifest:** `MainActivity` portrait, `configChanges="orientation|screenSize|keyboardHidden"`, `allowBackup="false"`.
- **Oturum koruması:** Kamera açılışları `cameraSession` sayacıyla izlenir; eski `takePicture` geri çağrıları yeni oturumun durumunu ezmez. Çekim sırasında `busy` deklanşörü kilitler.

```text
MainActivity (UI thread)
├─ SurfaceView + android.hardware.Camera (legacy)
├─ Film seçici: FilmPickerActivity (arama + AND filtreler)
├─ Galeri: GalleryActivity (dahili viewer + gruplama)
        │  takePicture JPEG
        ▼
ShotProcessor.process()  [thread: shot-processor]
├─ OriginalDenoiser.denoise() → ORIG_…
├─ GalleryPublisher.publish() → ORIG_ / LOFI_…
├─ BitmapFactory.decodeByteArray()
├─ Lut3D.parse() / FilmStock
└─ Developer.developSync()
        │
        ▼
Developer  [thread: lab + ExecutorService 2-6 parça, yerinde bantlar]
├─ WhiteBalance: 1/4 önizleme + tüm bantlar
└─ FilmEngine.processRow()  [64 satırlık bantlar]
        │
        ▼
JPEG kalite 92 → GalleryPublisher.publish() → LOFI_…
```

- **Katman sınırı:** UI ile arka plan arasındaki tek geri dönüş yolu `Handler(Looper.getMainLooper())`; `ShotProcessor.Listener.onSaved` ana iş parçacığında çağrılır.
- **Servis yok:** Arka planda çalışan `Service`, `JobScheduler` veya `WorkManager` kullanılmaz. İş, çekim başına açılan `shot-processor` thread'i ve `lab` thread'i içinde tamamlanır.

## 02 Tech Stack

| Alan | Teknoloji / sürüm | Kullanım |
|---|---|---|
| Dil | Java 17 (`sourceCompatibility` / `targetCompatibility`) | Tüm uygulama ve efekt motoru |
| Build | Android Gradle Plugin 8.5.2; Gradle 8.7 wrapper | `build.gradle.kts`, `settings.gradle.kts`, `gradlew` |
| Android SDK | compileSdk 34, targetSdk 34, minSdk 21 | `app/build.gradle.kts` |
| Uygulama çatısı | Android SDK; tek `Activity`; programatik `View` | Layout XML yok |
| Kamera | `android.hardware.Camera` (legacy API) | Önizleme ve `takePicture` |
| Görüntü | `android.graphics.Bitmap`, `BitmapFactory`, `int[]` ARGB | Decode, piksel işleme, JPEG sıkıştırma; Canvas çizimi yok |
| Galeri | `MediaStore` (API 29+), `MediaScannerConnection` (API 28 ve altı) | `Pictures/Lofi` albümü |
| JSON | `org.json` (`JSONObject`, `JSONArray`) | Film ve LUT kataloğu okuma |
| Efekt kataloğu | `assets/presets/film_presets.json` (451), `assets/luts/luts.json` + 64 `.cube` | `FilmLibrary` |
| 2-6 parçalı havuz, 64 satırlık bantlar, yerinde işleme |
| Dayanıklılık | `PowerManager.PARTIAL_WAKE_LOCK` (`Lofi:lab`) | İşlem boyunca uyanık kalma |
| Bağımlılık | `com.google.zxing:core:3.5.3` | Gradle'da tanımlı; mevcut Java kaynağında çağrı yok |
| Backend / veritabanı / auth / analitik | Yok | Tüm durum cihazda ve galeride |
| CI | GitHub Actions, `ubuntu-latest`, Temurin JDK 17 | `.github/workflows/build.yml` |
| Dağıtım | Debug APK; secret varsa imzalı release APK artifact | `assembleDebug`, `assembleRelease` |

- Release imzalama `app/build.gradle.kts` içinde `STORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` ortam değişkenlerini kullanır; CI keystore'u `KEYSTORE_B64` secret'ından çözer.
- `INTERNET` ve `ACCESS_WIFI_STATE` izinleri bildirilmiştir; kaynak kodda `java.net`, `HttpURLConnection`, `Socket` veya okhttp kullanımı yoktur.

## 03 Project Structure

```text
Lofi/
├─ .github/workflows/build.yml        # Debug + imzalı release APK CI
├─ app/
│  ├─ build.gradle.kts                # SDK, Java 17, ZXing, release imzası
│  ├─ proguard-rules.pro
│  └─ src/main/
│     ├─ AndroidManifest.xml          # 3 Activity: Main, Gallery, FilmPicker
│     ├─ assets/
│     │  ├─ presets/film_presets.json # 451 XMP türevi tarif
│     │  └─ luts/luts.json + 64 .cube # 3D LUT kataloğu; .cube dosyaları LF3D binary (text de destekli)
│     ├─ java/com/example/lofi/
│     │  ├─ MainActivity.java         # UI, delegasyonlar, durum/galeri/Wi-Fi
│     │  ├─ CameraController.java      # Arayüz + DTO (SizeWH, LensInfo, FlashMode, Config)
│     │  ├─ LegacyCameraController.java # Varsayılan kamera kontrolcüsü
│     │  ├─ Camera2Controller.java      # Aşama 1/3: Camera2 + burst yakalama
│     │  ├─ BurstMerger.java            # Bant bazlı medyan birleştirme (varsayılan kapalı)
│     │  ├─ RawSaver.java               # Deneysel DNG yazımı (API 24+, varsayılan kapalı)            # Bant bazlı medyan birleştirme (varsayılan kapalı)      # Aşama 1: yan yana, bayrak kapalı # Mevcut legacy kamera davranışı (Aşama 0)
│     │  ├─ SizeChooser.java           # Saf (w,h) boyut/oran seçimi (JVM test edilebilir)
│     │  ├─ PreviewFilter.java        # Düşük çözünürlüklü canlı film/LUT önizlemesi         # Kamera, zoom/lens/menü, izinler, vizör, deklanşör
│     │  ├─ CameraControls.java      # Lens listesi, dijital zoom, oran eşlemesi
│     │  ├─ GalleryActivity.java      # Özel PhotoGrid, animasyonlar, dahili viewer
│     │  ├─ FilmPickerActivity.java   # Arama, kategori/efekt filtreleri, sonuç döndürme
│     │  ├─ ShotProcessor.java        # Tek kare: ORIG + LOFI hattı, LUT önbelleği
│     │  ├─ GalleryPublisher.java     # MediaStore / MediaScanner yayını
│     │  ├─ PublishQueue.java          # Başarısız yayın kuyruğu + replay
│     │  ├─ ShareServer.java           # Yerel ağ token korumalı HTTP galeri          # Başarısız yayın kuyruğu + replay     # MediaStore / MediaScanner yayını
│     │  ├─ GalleryPublisher.java     # MediaStore / MediaScanner yayını
│     │  ├─ SettingsStore.java         # SharedPreferences: kalıcı kamera ayarları
│     │  └─ engine/OriginalDenoiser.java # Uyarlanır tek kare luma/kroma denoise
│     │  ├─ Developer.java            # WakeLock, WB lookup, 2-6 parçalı havuz, yerinde bantlar
│     │  └─ engine/
│     │     ├─ FilmLibrary.java       # Katalog yükleme, LUT okuma, isimle arama
│     │     ├─ FilmStock.java         # Film parametreleri + JSON dönüşümü
│     │     ├─ FilmEngine.java        # Satır hattı, önceden hesaplanmış eğri/gren tablaları
│     │     ├─ Lut3D.java             # .cube ayrıştırma + trilinear örnekleme
│     │     ├─ WhiteBalance.java      # Kazançlar + 768'lik lookup tablosu
│     │     └─ Noise.java             # Deterministik value noise
│     └─ res/
│        ├─ drawable/                 # Tema + galeri + filmpicker + camera shape XML
│        ├─ layout/                   # activity_gallery.xml, activity_film_picker.xml
│        └─ values/                   # colors.xml, strings.xml, styles.xml
│  └─ docs/
│     ├─ PRD.md
│     ├─ DESIGN_SYSTEM.md
│     └─ ARCHITECTURE.md              # Bu dosya
├─ AGENTS.md                          # AI ajan kuralları (kök)
├─ gradle/wrapper/                    # gradle-wrapper.jar + .properties
├─ build.gradle.kts                   # AGP 8.5.2
├─ settings.gradle.kts                # Kök proje: Lofi, modül: app
├─ gradle.properties
├─ gradlew
├─ gradlew.bat
├─ README.md                          # Kullanıcı/mağaza tanıtımı
└─ LICENSE
```

- **`MainActivity`:** Kamera yaşam döngüsü, izin akışı, programatik vizör, deklanşör ve durum satırı. Film ve galeri ekranları ayrı Activity'lere taşındı; `showFilmPicker()` / `showGallery()` yalnızca bunları başlatır.
- **`FilmPickerActivity`:** Arama + marka/kaynak/ton/efekt filtreleri; aileler arası AND, aile içi OR; kategori sayıları; seçim `selected_film_name` + `selected_film_source` ile döner.
- **`GalleryActivity`:** MediaStore sorgusu, gün/ay/yıl gruplama, pinch kapsam değişimi, sağ gezinme çubuğu, Orijinal/Hepsi/Film slider'ı ve dahili tam ekran viewer.
- **`ShotProcessor`:** JPEG TEK kez çözülür; `OriginalDenoiser` megapiksele göre uyarlanır denoise uygular (≤5 MP tam, 5–8 MP azaltılmış kroma, >8 MP kroma kapalı/luma %35). `ORIG_…` ≤8 MP JPEG 95, >8 MP JPEG 92; `LOFI_…` JPEG 95. Aynı temiz bitmap kullanılır; `shot-processor` thread'inde çalışır, son LUT önbelleğe alınır.
- **`GalleryPublisher`:** API 29+ için `MediaStore` + `RELATIVE_PATH` + `IS_PENDING`; API 28 ve altı için `Pictures/Lofi` kopyası + `MediaScannerConnection.scanFile`.
- **`Developer`:** `PARTIAL_WAKE_LOCK`, 1/4 ölçekli önizlemeden `WhiteBalance.gains` + 768'lik lookup, `2-6` parçalı `ExecutorService`, 64 satırlık bantlar; bantlar `int[]` içinde yerinde işlenir (satır kopyası yok).
- **`FilmEngine`:** Kurulumda ton LUT'u, 1024 adımlı vignette eğrisi ve gren lattice tablaları üretilir; etkisiz aşamalar atlanır; `processRow` tablo okuma + bilinear + piksel aritmetiği yapar.
- **`FilmLibrary`:** `assets/presets/film_presets.json` ve `assets/luts/luts.json` dosyalarını okur; `findByName` ile filtre sonuçlarını çözümler.
- **`docs/` + `AGENTS.md`:** PRD, DESIGN_SYSTEM, ARCHITECTURE ve kökte AI ajan kuralları. Değişikliklerden sonra güncel tutulur.


## 04 Data Flow

1. **Açılış ve katalog:** `MainActivity.onCreate` arayüzü kurar, `loadCatalog()` ile `catalog` thread'inde `FilmLibrary.load(getApplicationContext())` çağırır. `assets/presets/film_presets.json` içindeki 451 tarif ve `assets/luts/luts.json` içindeki 64 `.cube` kaydı kataloğa alınır; `.cube` içeriği çekim anında `Lut3D.parse` ile okunur. UI thread'inde varsayılan tarif seçilir: `Kodak Portra 400` adlı kayıtlardan LUT olanı; LUT yoksa aynı adlı XMP kaydı; hiçbiri yoksa ilk kayıt. Durum "Hazır · deklanşöre bas" olur ve deklanşör açılır.
2. **Kamera kurulumu:** `CameraControls` mevcut kamera ID'lerini listeler; seçilen lens, oran (4:3/16:9/1:1/3:2) ve JPEG kalitesi `configureCamera` içinde uygulanır. Dijital zoom `setZoom`/`getZoomRatios` ile, zamanlayıcı `Handler` geri sayımıyla yönetilir; flaş `Otomatik/Açık/Kapalı/El feneri` arasından seçilir ve desteklenmeyen modlar pasifleştirilir. Vizörde `setPreviewCallbackWithBuffer` ile NV21 kareleri alınır; `PreviewFilter` uzun kenarı ≤480 piksele indirip seçili film/LUT'un ton/renk görünümünü ~20 fps'te overlay olarak çizer (gren/halation/bloom atlanır), çekim sırasında gizlenir.
3. **Film seçimi ve deklanşör:** **Film** düğmesi `FilmPickerActivity` ekranını açar; seçim `recipe` alanını günceller. Deklanşör (veya zamanlayıcı bitince) `busy`, kamera, katalog ve izin kontrollerinden sonra `seed` üretir; önizleme çalışmıyorsa `startPreviewSafely()` ile başlatılır, `Camera.takePicture` çağrılır; hata durumunda bir kez retry. Eski oturumdan gelen callback yoksayılır.
4. **Orijinal kaydı:** `Camera.PictureCallback` baytları `ShotProcessor.process(...)` çağrısına verilir; `shot-processor` thread'inde JPEG TEK kez çözülür. `OriginalDenoiser` 1/4 luma haritasıyla luma coring (%45) + hafif kroma coring (%30) uygular; temiz bitmap JPEG 95 ile `filesDir/originals/` altına yazılır ve `ORIG_<now>_<seedHex>.jpg` olarak `Pictures/Lofi` albümüne yayınlanır. Geçici dosya silinir; yayın `null` dönerse hata döner. **EXIF (tarih, GPS, kamera bilgisi) kaynaktan kopyalanır; ORIG artık byte-identical değildir** (EXIF düşer, yön pikseldedir).
5. **Efekt üretimi:** Aynı temizlenmiş bitmap kullanılır (ikinci decode yok). Kayıt LUT ise `Lut3D.parse(lib.readLut(recipe))` ve `FilmStock.NEUTRAL`; XMP türevi ise `recipe.stock` kullanılır. `Developer.developSync(ctx, bitmap, stock, seed, lut)` çağrılır:
   - 1/4 ölçekli `Bitmap` üzerinden `WhiteBalance.gains` hesaplanır; kazançlar 768'lik lookup ile uygulanır (max 1.15, strength 0.5, koyu sahnede sönümleme).
   - `FilmEngine` ton LUT'u, sıcaklık/tint, doygunluk/vibrance, renk ayrımı ve hue karışımını hazırlar; LUT varsa `setLut3D` ile 3B LUT bağlanır.
   - LUT yolunda 1/4 `midLuma` haritasıyla hafif luma coring + kroma blur (denoise) uygulanır; XMP yolunda gren/sharp/fade şiddeti azaltılmıştır. Görüntü 64 satırlık bantlara ayrılır; her bant `PARTS` (2-6) parçaya bölünüp yerinde işlenir. Son LUT önbelleğe alınır.
   - Satır hattı sırası: ton LUT'u + sıcaklık/tint → doygunluk/vibrance → renk ayrımı/hue → varsa 3B LUT (trilinear) → fade → gölge/vurgu tonu → keskinlik → deterministik gren → halation → bloom → vignette → `strength` ile orijinalle karışım.
   - `PowerManager.PARTIAL_WAKE_LOCK` işlem boyunca tutulur; `ExecutorService` `finally` bloğunda kapatılır.
6. **Efektli kayıt:** Geliştirilen `Bitmap`, JPEG kalite **95** ile sıkıştırılır; `LOFI_<now>_<seedHex>.jpg` olarak galeriye yayınlanır. `ORIG_` temizlenmiş bitmap'den üretilmiştir; `LOFI_` aynı girdiden geliştirilir. `Listener.onSaved(ok, message)` UI thread'inde durum satırını günceller.
7. **Galeri:** **Galeri** düğmesi `GalleryActivity` ekranını açar. Özel recycling `PhotoGrid`, `Scroller` fling, `LruCache` thumbnail ve fade-in ile akıcı kaydırma; Google Photos açık teması (koyu lofi palet istisnası). Gün/ay/yıl kapsamı animasyonlu pinch ile değişir, sağ dizin çubuğu ve Orijinal/Hepsi/Film slider'ı animasyonludur; dahili viewer harici `ACTION_VIEW` kullanmaz.

## 05 Scalability

- **Katalog genişletme:** Yeni XMP türevi tarif `assets/presets/film_presets.json` içindeki `presets` dizisine, yeni 3D LUT ise `assets/luts/luts.json` kaydı + eşleşen `.cube` dosyası olarak eklenir. `FilmLibrary` ve `FilmStock.fromJson` genel yükleyici olduğu için Java kodu değişmez; yeni alan şeması eklenirse `FilmStock` güncellenir.
- **Hesaplama ölçeği:** CPU yoğun iş, 64 satırlık bantlar ve `Math.max(2, Math.min(6, availableProcessors()))` parçalı havuzla yapılır. Yeni efektler satır başına bağımsız veya kurulumda önceden hesaplanmış tablo olarak eklenmeli; satırlar arasında paylaşılan değiştirilebilir durum yaratılmamalıdır.
- **Bellek sınırı:** Tam boy `ARGB_8888` giriş ve çıkış bitmap'leri aynı anda tutulur; 12 MP karede her biri yaklaşık 48 MB'dir. Kamera, destekliyorsa 12 MP'yi aşmayan en büyük fotoğraf boyutunu seçer; 12 MP üstü yalnızca daha küçük boyut yoksa kullanılır. Daha büyük hedefler, düşük RAM'li eski cihazlarda OOM riski taşır.
- **Kamera katmanı (Aşama 0):** `CameraController` arayüzü + `LegacyCameraController` uygulaması; `MainActivity` yalnızca ince delegasyon yapar. `ShotProcessor`, `FilmEngine`, `PreviewFilter`, galeri ve Wi-Fi hattı değişmez. Camera2Controller Aşama 1'de eklendi; seçim artık `SettingsStore.camera_api` kullanıcı ayarıdır (varsayılan `legacy`, `camera2` deneysel). Menüden anında geçiş yapılır; çekim sırasında reddedilir, Camera2 açılışı başarısızsa otomatik Legacy fallback. Camera2 tarafı 29 metodu uygular; YUV→NV21, JPEG capture, session fallback, manuel yön, zoom ve flaş AUTO/ON/OFF çalışır; TORCH Camera2 tarafında da desteklenir (tekrarlı istek + still capture + hata/iptal yollarında söndürme); deklanşör sesi Camera2'de public karşılık olmadığı için yalnızca saklanır. Varsayılanın çevrilmesi cihaz matrisi doğrulamasına bağlıdır.
- **Canlı efekt (kaldırıldı):** Gerçek cihazda yarı saydam overlay ham vizörle hizasız kalıp çift/ghost görüntü oluşturduğu için `previewFilterView` ve tüm filtre işleme akışı `MainActivity`'den kaldırıldı; vizörde yalnızca ham `SurfaceView` kalır. `PreviewFilter` sınıfı ölü kod olarak durur, hiçbir yerden çağrılmaz. Film efekti yalnızca çekim sırasında `ShotProcessor` hattında uygulanır.
- **Canlı efekt (eski):** Filtre overlay'i artık yarı saydam (alfa ~0.40, 0.35–0.45) — keskin SurfaceView alttan görünür, film tonu üstte kalır. Örnek uzun kenar cihaz kapasitesine göre 480/720/1080; maliyet EMA'sı 1080→720→480 kademeli düşürür. `SettingsStore.live_preview_effect` (varsayılan açık) ve `live_preview_alpha_percent` (40); kapalıyken preview CPU'su tamamen durur, çekimde film yine uygulanır.
- **Vizör yönü (5. düzeltme):** NV21 örnekleri `SizeChooser.orientedSampleSize` ile çip yönünde bir kez döndürülüp filtre overlay'ine veriliyor (önce overlay hiç döndürülmüyordu); Legacy'de `holder.setFixedSize` hatırı yoktu, `applyFixedSurfaceSize` eklendi (sıra: `setDisplayOrientation` → sabit boyut → `setPreviewDisplay` → `startPreview`). `updatePreviewLayout` içindeki çift oran takası kaldırıldı. `setDisplayOrientation` (vizör) ve `setRotation`/`JPEG_ORIENTATION` (JPEG+EXIF) ayrı hedeflerdir, çift dönüş değildir. Varsayılan 90 korundu.
- **Yön (manuel):** Otomatik `CameraInfo` + `Display.getRotation()` hesabı kaldırıldı. Kullanıcı 0/90/180/270 dereceyi menüden seçer; `SettingsStore.orientation_degrees` (varsayılan 90) ile kalıcıdır. `setDisplayOrientation` ve `Parameters.setRotation` aynı manuel değerle uygulanır. 90/270 için `SizeChooser` boyutları karşılaştırma amacıyla takas eder (HAL'a gerçek boyut verilir), HAL reddinde yön uyumlu aday sıralaması kullanılır; vizör `updatePreviewLayout` oranı tersine çevirir, canlı filtre `CENTER_CROP`/`FIT_CENTER` ile gerilmez.
- **Oryantasyon (eski):** `setDisplayOrientation` her `startPreview` öncesinde yeniden uygulanır (oran değişiminde HAL yön sıfırlamasına karşı); 0/180° sensörlerde `updatePreviewLayout` görünen oranı tersine çevirir. 90/270° cihazlarda davranış aynen korunur.
- **Kamera sınırı:** `android.hardware.Camera` legacy API'dir; üretici HAL farkları, preview/picture boyutu reddi ve odak modu desteği değişkendir. `configureCamera` desteklenen boyutları sırayla dener, ancak Camera2'nin kontrol, oturum ve performans yetenekleri yoktur. Gelecek sürümde `camera2` geçişi ayrı bir mimari iş olarak ele alınmalıdır.
- **Ön kamera / flaş:** `LensMapping` saf yardımcısıyla lens ID/facing çözümü güvenli; flaşsız ön lenste desteklenmeyen AUTO/ON/TORCH istekleri HAL'e yazılmaz, `OFF`'a düşülür ve çipler pasifleşir. `switchCamera` başarısızlıkta lens/zoom seçimini geri alır. AUTO flaşta önizleme hedefli `AE_PRECAPTURE_TRIGGER` + `CONTROL_AE_STATE` beklemesi (700 ms timeout) ve still isteği; ON'da `AE_MODE_ON_ALWAYS_FLASH` (yoksa `FLASH_MODE_SINGLE` yedeği), flaş kare anında çakar; TORCH korunur. Watchdog 4 sn.
- **İmza:**
- **Vizör bütünlüğü:** Camera2 oturumunda gereksiz `YUV_420_888` ImageReader/kare dönüşümü kaldırıldı; preview yalnızca SurfaceView'ı hedefler. `setFixedSize` + `surfaceChanged` geometrisi oturum kurulmadan önce doğrulanır, yalnızca gerçek geometri değişiminde yeniden kurulum. Galeriden/film seçiciden dönüşte preview tek noktadan (~220 ms) geri yüklenir.
- **Galeri performansı:**
- **Güvenilirlik:**
- **Test otomasyonu:** `src/test` altında `Lut3D`, `WhiteBalance`, `Noise`, `FilmEngine`, `SizeChooser` (25), `CameraControllerDto` (18) ve `BurstMerger` (11) JVM testleri; `src/androidTest` altında `FilmStock.fromJson` ve paket adı smoke testi var. `testInstrumentationRunner = AndroidJUnitRunner` tanımlı. CI `testDebugUnitTest` + `assembleDebug` (+ secret varsa `assembleRelease`) çalıştırır; androidTest cihaz gerektirir ve CI'da koşmaz.
- **RAW (Aşama 4, deneysel):** `SettingsStore.raw_capture` varsayılan false; yalnızca API 24+ ve `REQUEST_AVAILABLE_CAPABILITIES_RAW` cihazlarda, Camera2 seçiliyken JPEG+RAW çift hedefli still capture yapılır. `android.hardware.camera2.DngCreator` + `RawSaver` DNG'yi `Pictures/Lofi` altına `image/x-adobe-dng` olarak yayınlar (`GalleryPublisher.publishRaw`). Çift hedef isteği reddedilirse tek seferlik JPEG-only retry ile ORIG/LOFI korunur; RAW hatası sessizce atlanır. Cihazda doğrulanmadı.
- **Çoklu kare (Aşama 3a):** `SettingsStore.burst_frames` varsayılan 1 (kapalı), yalnızca FULL hardware level'da 2–3 kareye izin verir. Kareler 64 satırlık bantlar halinde `BurstMerger.mergeRow` ile kanal bazlı medyan birleştirilir; 2 sn deadline aşılrsa eldeki karelerle/tek kareyle bitirilir. Doğrulama cihazda yapılmadı; varsayılan kapalı olduğu için kullanıcı etkilenmez.
- **Önizleme maliyeti:** Canlı filtre cihaz kapasitesine göre ≤720 pikselde (düşük RAM/maliyet artışında 480'e düşer, hafif luma unsharp), arka planda `preview-filter` thread'inde çalışır (~20 fps, gecikmede kare atlanır). Önizleme artık `WhiteBalance.gains` + WB uygulamasını da yapıyor (kare başına ~1.5–2 ms, %70/30 yumuşatma); sıra çekimle aynıdır: WB → ton → efekt. ORIG denoise uyarlanır hale geldi: 12 MP'de kroma adımı kapalı, ORIG JPEG 92 → süre ~0.30–0.65 sn.
- **Ayar durumu:** lens/oran/zamanlayıcı/JPEG/ızgara/ses **ve flaş modu** `SettingsStore` üzerinden `SharedPreferences` içinde kalıcıdır. `camera2` + multi-frame denoise/HDR hâlâ teknik borçtur (stock kamera temizliği için uzun vadeli çözüm).
- **Kod düzeni:** Sorumluluklar `MainActivity` (kamera), `GalleryActivity`, `FilmPickerActivity`, `ShotProcessor`, `Developer`, `GalleryPublisher` ve `engine/` arasında ayrılmıştır. Yeni özellikler bu sınırları büyütmeden eklenmeli; yeni Activity/sınıf eklenince bu dosya ve `AGENTS.md` orkestratör tarafından güncellenmelidir.
- **Optimizasyon (Dalga 1/2):** Band tamponu ve LUT önbelleği süreçte tek; `inMutable` decode + yerinde develop ile tepe ARGB 2×48 MB → ~48 MB. WB tam kare geçişi kalkıp ton LUT'larına katlandı (66 senaryoda 8-bit çıktı birebir). `FilmLibrary.getShared` katalog/parsed-LUT önbelleği; FilmPicker tek-geçiş sayaç + 150 ms debounce; PhotoGrid O(1) geometri; galeri OS thumbnail API + ayrı viewer havuzu; Camera2 HandlerThread nihai kapanışta kapatılıyor. 64 LUT 8-bit `LF3D` binary'ye çevrildi (maks kanal farkı 0.00195 < 1/255, APK ~1,65 MB küçüldü); text `.cube` içe aktarma korunuyor.
- **Ağ yüzeyi:** `ZXing` bağımlılığı kaldırıldı. `INTERNET` / `ACCESS_WIFI_STATE` izinleri `ShareServer` tarafından kullanılıyor: yalnızca yerel ağda, 8024 portunda, her başlatmada yenilenen rastgele token ile; `onPause` ve `onDestroy`'da durur; harici sunucu/host çağrısı yok. Foreground service olmadığından arka planda süreç öldürülebilir.
