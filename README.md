# Lofi — film kamerası + GitHub Actions ile APK derleme

Laptopa **Android Studio, Gradle, SDK veya ek bir uygulama kurmana gerek yok.**
Derleme tamamen GitHub'ın ubuntu runner'ında yapılır (Android SDK orada hazır gelir).

Lofi, 515 filmlik bir katalogdan seçilen tarifi kullanan bir film kamerasıdır.
**Rulo, laboratuvar veya 12 kare sayacı yoktur.** Her deklanşör basışı, o anki
kareyi işleyip **orijinal + efektli** iki görseli anında galeriye kaydeder.

## Kullanım

1. Bu klasörü (repo adı: **Lofi**) GitHub'daki `Lofi` repositorisine yükle:

   ```bash
   git init
   git add .
   git commit -m "initial build"
   git remote add origin https://github.com/<kullanici>/Lofi.git
   git push -u origin main
   ```

   Terminal istemezsen GitHub web arayüzünden "Upload files" ile de yapabilirsin.

2. Repo → **Actions** sekmesi → *Build Lofi APK* iş akışı otomatik çalışır.

3. İş bitince **Artifacts → lofi-debug-apk** dosyasını indir.
   İçinde `app-debug.apk` olur. Açılınca Lofi kamera arayüzü gelir.

## Uygulama akışı

1. **Açılış:** `FilmLibrary.load(context)` arka planda 515 filmi yükler.
   Varsayılan seçim **Kodak Portra 400** (bir 3D LUT). Katalog hazır olana kadar
   deklanşör yarı saydam ve pasiftir.
2. **Film seçimi:** Üstteki film adı veya **Film** düğmesi tüm katalogu kaynak
   etiketiyle (`XMP`, `CUBE`, `USER`) listeler. Seçim yalnızca **sıradaki kareyi**
   etkiler; rulo oluşturmaz, sayaç sıfırlamaz.
3. **Çekim:** Deklanşör `android.hardware.Camera` ile JPEG üretir ve
   `ShotProcessor.process(ctx, jpeg, recipe, library, seed, listener)` çağırır.
   `ShotProcessor` orijinali ve efektli kopyayı `GalleryPublisher` üzerinden
   `MediaStore`'a yazar. Üst bardaki durum satırı `Listener` mesajını gösterir
   (örn. *"Orijinal + efektli kaydedildi"*).
4. **Galeri:** **Galeri** düğmesi `MediaStore.Images.Media` üzerinde
   `RELATIVE_PATH` (API 29+) veya `DATA` (API 21–28) içinde `Lofi` geçen
   görselleri tarihe göre yeniden eskiye sorgular. Seçilen kare `ACTION_VIEW`
   ile açılır. Sorgu başarısız olursa uygulama çökmez, Toast gösterir.

İzinler: kamera API 23+ için çalışma zamanında istenir. API 23–28 arasında
`WRITE_EXTERNAL_STORAGE` da kamera izniyle birlikte istenir; API 29+ scoped
storage kullandığı için ek depolama izni gerekmez.

## Arayüz

- Tam ekran kamera önizlemesi (`SurfaceView`).
- Koyu kahve zemin (`#15110E`), krem metin (`#F2E6D0`), amber vurgu (`#E8642A`).
- Yarı saydam, yuvarlatılmış üst bar: seçili film adı, kaynak etiketi ve durum.
- Alt ortada büyük dairesel deklanşör; solda **Film**, sağda **Galeri** pill düğmeleri.
- Tüm yuvarlatılmış yüzeyler ve kenarlıklar `res/drawable/*.xml` ile tanımlıdır.

## Proje adları

| Yer | Değer |
|---|---|
| Repo / proje | `Lofi` |
| Uygulama adı | `Lofi` |
| Paket / namespace | `com.example.lofi` |
| Debug artifact | `lofi-debug-apk` |
| Release artifact | `lofi-release-apk` |

## Ne kurmana gerek yok?

- Android Studio ❌
- Android SDK ❌
- Gradle ❌
- JDK ❌ (runner'da JDK 17 var)
- Unity / Flutter ❌ (proje saf Java + Android Gradle Plugin)

## Yapı

```
settings.gradle.kts              rootProject.name = "Lofi"
build.gradle.kts                 AGP 8.5.2
gradle/wrapper/*                 Gradle 8.7 sarmalayıcısı (dosya, kurulum değil)
app/build.gradle.kts             compileSdk 34 / minSdk 21 / Java 17 / ZXing
app/src/main/AndroidManifest.xml izinler + giriş aktivitesi
app/src/main/java/com/example/lofi/
  MainActivity.java              kamera + film seçici + galeri arayüzü
  ShotProcessor.java             JPEG -> orijinal + efektli kayıt hattı
  GalleryPublisher.java          MediaStore yazımı
  Developer.java                 arka plan efekt hattı
  engine/FilmLibrary.java        515 filmlik katalog
  engine/FilmEngine.java         LUT + film efekti
app/src/main/res/values/         colors.xml, strings.xml, styles.xml
app/src/main/res/drawable/       yuvarlatılmış bar, pill, deklanşör çizimleri
.github/workflows/build.yml      CI iş akışı
```

## İmzalı release (opsiyonel)

Settings → Secrets and variables → Actions:

| Secret | Açıklama |
|---|---|
| `KEYSTORE_B64` | Keystore'un base64 hâli |
| `STORE_PASSWORD` | Keystore şifresi |
| `KEY_ALIAS` | Anahtar takma adı |
| `KEY_PASSWORD` | Anahtar şifresi |

Secret'ler varsa imzalı release de derlenir; yoksa release job'ı atlanır, debug yine çıkar.

Her push'ta Actions otomatik yeniden derler.
