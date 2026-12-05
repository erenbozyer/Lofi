# Lofi — GitHub Actions ile APK derleme

Laptopa **Android Studio, Gradle, SDK veya ek bir uygulama kurmana gerek yok.**
Derleme tamamen GitHub'ın ubuntu runner'ında yapılır (Android SDK orada hazır gelir).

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
   İçinde `app-debug.apk` olur. Açılınca ekranda **"BUILD OK — Lofi"** yazısını görmelisin.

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
app/src/main/java/com/example/lofi/MainActivity.java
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

## Sonraki adım

Efekt motorunu buraya ekle:
- `app/src/main/java/com/example/lofi/engine/FilmEngine.java` → LUT + `processRow()`
- `engine/Noise.java` → deterministik value noise
- `engine/FilmStock.java` → film parametreleri
- `Developer.java` → arkaplan thread havuzu + WakeLock

Her push'ta Actions otomatik yeniden derler.
