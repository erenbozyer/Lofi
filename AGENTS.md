# Agent Instructions

## 01 Purpose
- Bu dosya, AI kod ajanlarının Lofi projesini anlaması için gereken bağlamı ve kuralları verir.
- Her oturumda uyulur; istisna yoktur.
- Kök `README.md` kullanıcıya/mağazaya dönük tanıtımdır, geliştirici dökümanı değildir.

## 02 Before You Start
- `docs/PRD.md` → ürün kapsamı, hedefler ve "Out of Scope".
- `docs/DESIGN_SYSTEM.md` → renk, tipografi, ölçü ve bileşen kuralları; her UI işinden önce.
- `docs/ARCHITECTURE.md` → sınıflar, katmanlar ve veri akışı; yeni dosya/klasör açmadan önce.
- Mevcut sınıfları ve bileşenleri kontrol et; yenisini yazmadan önce yeniden kullan.

## 03 General Rules
- Tüm görevler alt ajanlara verilir; orkestratör kod yazmaz, yalnızca yönlendirir ve doğrular.
- Alt ajanlar ana proje dosyalarını değiştirmez: `README.md`, `LICENSE`, `VERSION_HISTORY.md`, `AndroidManifest.xml`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/*`, `.github/*`, kök `AGENTS.md`.
- Görev kapsamı dışındaki dosyalara dokunulmaz.
- Alt ajanlar commit/push/build çalıştırmaz; bunları yalnızca orkestratör yapar.
- Gereksiz build/push yapılmaz; döküman-only değişikliklerde commit mesajına `[skip ci]` eklenir.
- Her push'tan önce orkestratör `VERSION_HISTORY.md` dosyasına en üste TEK satır ekler: tarih, commit, çok kısa değişiklik ve döküman durumu (✅ güncellendi / ⚠️ sonraki push'ta işlendi / — gerekmedi). Alt ajanlar bu dosyaya yazmaz.
- `README.md` kullanıcı/mağaza odaklıdır; build/CI geliştirici bilgisi README'ye yazılmaz (ARCHITECTURE.md'de durur).
- PRD'de olmayan özellik eklenmez; "Out of Scope" maddelerine dokunulmaz.
- Mevcut bileşenleri yeniden kullan; gereksiz dosya oluşturma.
- Yeni Activity/sınıf/özellik eklendiğinde sistem `.md` dosyalarını (`docs/*`, kök `AGENTS.md`) **orkestratör** günceller; alt ajanlar bu dosyalara dokunmaz.

## 04 Code Guidelines
- Java 17 kullan; `minSdk 21` ile uyumlu kal.
- API 23+ çağrılarını `Build.VERSION.SDK_INT` kontrolüyle koru.
- Tek sorumluluk: bir sınıf/metot tek iş yapsın.
- Hata ve boş durumları yönet; kullanıcıya durumu göster.
- UI değişikliğinde `docs/DESIGN_SYSTEM.md`'ye bak.
- Renk, font ve ölçüleri palet dışına çıkarma.

## 05 Security
- Sır veya anahtar koda girmez; imza bilgileri ortam değişkeni/CI secret'ından gelir.
- Fotoğraflar cihazdan çıkmaz; ağ çağrısı eklenmez.
- İzinler yalnızca gerektiği kadar eklenir; mevcut izin yüzeyi gerekçesiz büyütülmez.
- Kullanıcıya olmayan özellik vaat etme; `.cube` içe aktarma YOK.

## 06 Useful Commands
- `./gradlew assembleDebug` → debug APK (`app/build/outputs/apk/debug/`); yalnızca orkestratör çalıştırır.
- CI: `main`/`master` push'u GitHub Actions derlemesini tetikler; debug artifact adı `lofi-debug-apk`.
- CI ortamı: Temurin JDK 17 + Gradle 8.7 wrapper; ayrı Gradle kurulumu gerekmez.
- Döküman-only değişiklikte build gerekmez; commit mesajına `[skip ci]` eklenir.

## 07 When Unsure
- Önce `docs/` klasörüne bak.
- Mevcut kodun aynı işi nasıl yaptığına bak.
- Büyük değişiklikten önce sor.
- Tahmin etme.
