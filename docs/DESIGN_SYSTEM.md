# Design System

Lofi'nin görsel sözleşmesi. UI ile ilgili her karar bu dosyadan doğrulanır.
Kaynaklar: `res/values/colors.xml`, `styles.xml`, `strings.xml`, `res/drawable/*.xml`, `MainActivity.java`.

## 01 Brand Identity

- Analog, sıcak, sakin, tek elle kullanılabilir.
- Karanlık oda hissi: koyu kahve zemin, krem metin, tek amber vurgu.
- Arayüz geri planda; vizör ve fotoğraf tek odak. Süsleme, gölge, kart yok.
- Yuvarlatılmış yarı saydam yüzeyler + ince 1dp çizgiler arayüzü taşır.
- Dil: kısa Türkçe, cümle düzeni ("Hazır · deklanşöre bas"). Yalnızca eyebrow etiketleri BÜYÜK HARF.

## 02 Colour Palette

Sekiz haneli değerler ARGB'dir; ilk iki hane alfa kanalıdır.

| Name | Hex | Use for |
|---|---|---|
| Background (`lofi_bg`) | #15110E | Uygulama zemini, `windowBackground`, navigasyon çubuğu |
| Surface (`lofi_surface`) | #1E1813 | Dialog zemini, film/galeri listesi arka planı, üst bar gradyanının üst ucu |
| Surface Alt (`lofi_surface_alt`) | #241D17 | Tanımlı ama şu an kullanılmıyor; ileride yükseltilmiş yüzey (kart/sheet) için ayrılmış ton |
| Cream (`lofi_cream`) | #F2E6D0 | Ana metin, nötr pill yazısı, `textColorPrimary` |
| Amber (`lofi_amber`) | #E8642A | Tek vurgu: deklanşör gövdesi, Film düğmesi yazısı, eyebrow, çip yazısı, tema `colorAccent` |
| Text Secondary (`lofi_text_secondary`) | #B3F2E6D0 | Durum satırı, galeri tarihi; krem %70 |
| Text Muted (`lofi_text_muted`) | #80F2E6D0 | Alt ipucu metni; krem %50 |
| Outline (`lofi_outline`) | #33F2E6D0 | Üst bar çerçevesi, 1dp ayırıcı, nötr pill çerçevesi; krem %20 |
| Outline Soft (`lofi_outline_soft`) | #1FF2E6D0 | Nötr pill dolgusu; krem %12 |
| Amber Soft (`lofi_amber_soft`) | #1FE8642A | Çip ve Film düğmesi dolgusu; amber %12 |
| Amber Outline (`lofi_amber_outline`) | #59E8642A | Çip, Film düğmesi ve deklanşör halkası çerçevesi; amber %35 |
| Amber Ripple (`lofi_amber_ripple`) | #4DE8642A | Dokunma ripple'ı; amber %30 |
| Scrim (`lofi_scrim`) | #F215110E | Alt kontrol gradyanının alt ucu; zemin %95 |

Drawable ve kod içinde gömülü, paletin parçası olan türetilmiş tonlar:

| Name | Hex | Use for |
|---|---|---|
| Top bar üst | #E61E1813 | `bg_top_bar` gradyan başlangıcı; surface %90 |
| Top bar alt | #CC15110E | `bg_top_bar` gradyan bitişi; background %80 |
| Deklanşör halkası dolgusu | #0DF2E6D0 | `bg_shutter_ring` iç dolgu; krem %5 |
| Deklanşör kenarı | #66F2E6D0 | `bg_shutter` 2dp çerçevesi; krem %40 |
| Liste seçimi | #33E8642A | Film ve galeri `ListView` selector rengi; amber %20 |
| Scrim başlangıcı | #0015110E | `bg_bottom_scrim` üst ucu; tam saydam |

Durum renkleri:

- Ayrı success/error rengi yok; kırmızı veya yeşil kullanılmaz.
- Hata ve başarı aynı durum satırında, `lofi_text_secondary` ile yazılır; ayrım metinden gelir (`status_camera_error`, `shoot_error`, `save_failed_default` / `status_ready`, `saved_default`).
- Durum noktası (`bg_dot`) her durumda amberdir; çekim sırasında renk değiştirmez.
- Yeni durum tonu eklenmez; gerekiyorsa metin + platform `Toast` kullanılır (özel Toast rengi yok).

## 03 Typography

- **Font:** Android sistem fontu Roboto. Regular, TextView varsayılanı; Medium, `Typeface.create("sans-serif-medium", NORMAL)`.
- Bold, italic, özel font, indirilebilir font yok.
- Tüm boyutlar `sp`; metin için dp kullanılmaz. Sistem font ölçeğiyle büyür.

| Role | Size | Weight | Color | Notes |
|---|---|---|---|---|
| Film adı (başlık) | 20sp | Medium | `lofi_cream` | En fazla 2 satır, END ellipsize |
| Bölüm etiketi (eyebrow) | 10sp | Medium | `lofi_amber` | Harf aralığı 0.18; "LOFI · SEÇİLİ FİLM" |
| Kaynak çipi | 10sp | Medium | `lofi_amber` | Harf aralığı 0.12; XMP / LUT / USER / — |
| Liste satırı adı | 15sp | Medium | `lofi_cream` (seçili: `lofi_amber`) | En fazla 2 satır; seçili satır "✓ " öneki alır |
| Pill düğme | 14sp | Medium | Film: amber, Galeri: cream | Harf aralığı 0.06, ortalı |
| Durum satırı | 13sp | Regular | `lofi_text_secondary` | En fazla 2 satır, satır aralığı +2dp |
| Galeri alt satırı | 12sp | Regular | `lofi_text_secondary` | Göreli tarih, 1 satır |
| Alt ipucu | 11sp | Regular | `lofi_text_muted` | Harf aralığı 0.02, ortalı |
| Dialog başlığı / sayaç | Platform varsayılanı | Platform | `lofi_cream` | "Film seç · 515", "Galeri · 24"; ayrı sp tanımı yok |
| Dialog "Kapat" | Platform varsayılanı | Platform | `lofi_amber` | `colorAccent` üzerinden |

- Kare/rulo sayacı yoktur; sayaç yalnızca dialog başlığındaki liste adedidir.
- Uzun film adları 2 satırda kesilir; taşma yerine ellipsize kullanılır.

## 04 Spacing

- Taban ölçek 8dp: **4, 8, 16, 24, 32, 48, 64dp**. Ara değerler yalnızca optik hizalama içindir.
- Ekran kenarı: üst bar dış `18dp`, üst bar iç `20dp`, alt bar iç `24dp`.
- Dikey ritim: üst bar `18dp` üst / `16dp` alt; alt bar `54dp` üst / `26dp` alt.
- Bileşen arası: `14dp` (Film/Galeri ile deklanşör, divider üstü, ipucu üstü), `12dp` (çip sol boşluğu, picker satır yatay dolgusu), `9dp` (durum noktası–metin), `3dp` (galeri alt satırı üstü).
- İç dolgu: pill `8dp` yatay; kaynak çipi `11dp / 5dp`; etiket çipi `10dp / 4dp`; liste satırı `18dp / 12dp`.
- Sabit ölçüler: durum noktası `6dp`, pill yüksekliği `48dp`, deklanşör iç gövdesi `76dp`, deklanşör halkası `104dp`, çizgi `1dp`, halka çerçevesi `2dp`.
- `5/9/11/18dp` gibi değerler mevcut bileşenlerde bilinçli optik değerlerdir; yeni boşluk önce 4/8/16/24/32 ölçeğinden seçilir, mevcut bileşen kopyalanırken aynı değer korunur.

## 05 Border Radius

- Üst bilgi çubuğu: `24dp` (`bg_top_bar`).
- Çipler ve pill düğmeler: `100dp`, yani tam yuvarlak (`bg_chip`, `bg_secondary_button`, `bg_secondary_button_accent`).
- Deklanşör halkası ve gövdesi: oval / %50 (`bg_shutter_ring`, `bg_shutter`); dış `104dp`, iç `76dp`.
- Durum noktası: oval (`bg_dot`), `6dp`.
- Alt scrim: `0dp`; yalnızca alt yarıda gradyan, üst ucu saydam (`bg_bottom_scrim`).
- Liste satırları: `0dp`, düz satır; kart bileşeni yok.
- Dialog (varsa): platform Material köşe yarıçapı; film seçici ve galeri tam ekran Activity olduğu için özel dialog köşe yarıçapı yok.

## 06 Components

**Deklanşör**
- Ortada, `104dp` dokunma alanı; oval halka krem %5 dolgu + `2dp` amber %35 çerçeve.
- İç gövde `76dp`, düz amber dolgu + `2dp` krem %40 çerçeve; yazı/ikon yok.
- Basınca `0.94` ölçek, `90ms`; bırakınca `1.0`, `120ms`.
- Hazır değilken `alpha 0.55` ve tıklanamaz; `contentDescription` = "Fotoğraf çek".

**Film düğmesi**
- Sol tarafta, kalan genişliğin yarısı, yükseklik `48dp`, sağ boşluk `14dp`.
- Amber varyant: amber %12 dolgu, `1dp` amber %35 çerçeve, `14sp` amber Medium, ortalı.
- Ripple amber %30; tıklanınca tam ekran `FilmPickerActivity` açılır.

**Galeri düğmesi**
- Sağ tarafta, aynı ölçü; sol boşluk `14dp`.
- Nötr varyant: krem %12 dolgu, `1dp` krem %20 çerçeve, `14sp` krem Medium.
- Film düğmesinden görsel olarak daha geri planda; ripple aynı amber %30.

**Üst bilgi çubuğu**
- Vizörün üstünde, kenarlardan `18dp` içeride, durum çubuğunun `14dp` altında.
- `24dp` radius; üstten alta surface %90 → background %80 gradyan; `1dp` krem %20 çerçeve.
- İç dolgu `20/18/20/16dp`. Sıra: eyebrow (10sp amber) → film adı (20sp krem, 2 satır) → sağda kaynak çipi → `1dp` ayırıcı (üst `14dp`, alt `12dp`) → durum satırı.
- Kaynak çipi: pill, `11/5dp` dolgu, amber yazı; içerik XMP / LUT / USER, bilinmiyorsa "—". Çip tıklanabilir değil.
- Durum satırı: `6dp` amber nokta + `9dp` boşluk + 13sp ikincil metin.

**Film seçici ekranı (`FilmPickerActivity`)**
- Tam ekran, dikey düzen; zemin `lofi_background`, üstte `lofi_surface` başlık alanı.
- **Arama alanı:** `filmpicker_search` pill zemini, `1dp` `lofi_outline` çerçeve, `14sp` krem metin; yazarken anlık case-insensitive filtreleme.
- **Marka çipleri:** `filmpicker_chip` selector; seçili amber %12 dolgu + amber %35 çerçeve, seçilmemiş krem %12 dolgu. Her çipte marka adı + küçük `10sp` ikincil film sayısı (aktif aramaya göre güncellenir).
- **Üst filtre satırı:** kaynak (XMP / CUBE / USER), ton (renkli / siyah-beyaz) ve efekt türü (film stili / sinematik) çipleri; aynı aile içi OR, aileler arası AND.
- **Liste:** `lofi_surface` zemin, `1dp` `lofi_outline` ayırıcı, basılı satır amber %20; satır `18/12dp` dolgu, `15sp` krem ad + sağda kaynak etiketi.
- Filtre yok ve arama boşsa 515 filmin tamamı listelenir; seçim sonucu `RESULT_OK` ile döner ve alt bardaki film adını günceller.

**Galeri ekranı (`GalleryActivity`) — KOYU LOFİ TEMASI**
- Google Photos yerleşimi/davranışı (grid, gün/ay/yıl, hızlı gezinme, Orijinal/Hepsi/Film slider, dahili viewer) korunur; renkler uygulamanın koyu paletine uyarlanır: `#15110E` zemin, `#F2E6D0` metin, `#E8642A` vurgu. Açık tema kullanıcı şikayeti üzerine kaldırıldı; koyu durum/gezinme çubukları kullanılır.
- Özel recycling `PhotoGrid` (androidx bağımlılığı yok): sabit hücre boyutu, child pool, binary-search görünür aralık, `Scroller` ile fling. Kaydırma sırasında decode yapılmaz; durunca `LruCache`'ten thumbnail alınır ve placeholder → görsel **fade-in** ile geçilir.
- Yapışkan gün/ay/yıl başlıkları; kare başına tarih/saat etiketi korunur.
- Pinch ile gün↔ay↔yıl kapsamı `ValueAnimator` ile geçiş yapar, amaçlanan grup çapa olarak korunur (zıplama yok).
- Sağ kenarda ince dizin çubuğu; animasyonlu amber işaretçi, dokununca ilgili gruba kaydırma.
- Alt-orta **Orijinal / Hepsi / Film** slider'ı: kayan amber thumb + etiket renk geçişi; filtre değişiminde grid crossfade/scale animasyonu.
- Dahili viewer: pinch zoom, pan, çift dokunma zoom, yatay kaydırmada iki katmanlı geçiş, chrome toggle, geri tuşu. Harici uygulamaya çıkılmaz.


**Durum mesajı**
- Yalnızca üst barda; 13sp, ikincil krem, en fazla 2 satır, `+2dp` satır aralığı.
- Metinler `strings.xml`'den: "Hazır · deklanşöre bas", "Çekiliyor…", "Kare alınamadı", "Kamera izni gerekli" vb.
- Kayıt sonucu ayrıca platform Toast'u ile tekrarlanır; renkli ikon, banner veya snackbar yok.

**Kamera kontrolleri (`MainActivity` + `CameraControls`)**
- Üst barda sağda `···` "Kamera menüsü" düğmesi; açılan kaydırılabilir dialogda lens, oran, zamanlayıcı ve ayarlar çipleri.
- **Zoom satırı:** deklanşörün üstünde `−`, `1.0x`, `+`; vizörde pinch ile dijital zoom. Desteklenmiyorsa kontroller pasif. Oran `Camera.Parameters.getZoomRatios()` değerinden gösterilir.
- **Lens çipleri:** mevcut kamera ID'leri dürüst etiketlerle (`Ana`, `Ön`, `Yardımcı 2…`); seçimde preview yeniden kurulur, zoom 1.0'a döner. Optik ultrawide/tele iddiası yok.
- **Oran çipleri:** 4:3 varsayılan; 16:9, 1:1, 3:2 desteklenen boyuta göre aktif/pasif. Vizör mevcut orana göre letterbox olabilir.
- **Zamanlayıcı:** Kapalı / 3 sn / 10 sn; geri sayım overlay'i mevcut paletle, iptal edilebilir; süre bitince güvenli `shoot()` yolu kullanılır.
- **Ayarlar:** JPEG 85/95, ızgara Kapalı/3×3, deklanşör sesi Kapalı/Açık. Oturum içi tutulur; kalıcı ayarlar kapsam dışı. Flaş ve EV eklenmez.
- **Yön çipleri:** 0° / 90° / 180° / 270°; varsayılan 90°. Otomatik yön yok; seçim anında kaydedilir ve vizör yenilenir. Çekim/zamanlayıcı sırasında devre dışı.
- **Flaş çipleri:** Otomatik / Açık / Kapalı / El feneri; desteklenmeyen modlar `alpha 0.35` ile pasif. El feneri vizörde sürekli yanar, JPEG geri çağrısının `finally` bloğunda söner.
- **Ayar kalıcılığı:** lens, oran, zamanlayıcı, JPEG kalitesi, ızgara ve deklanşör sesi uygulama açılışlarında korunur.
- **Canlı film önizlemesi:** Vizör üzerinde ince bir overlay katmanı; seçili film/LUT'un ton/renk görünümü ≤480 pikselde ~20 fps gösterilir. Gren, halation, bloom ve keskinlik önizlemede yoktur (anlık çekimde uygulanır); çekim sırasında overlay gizlenir. LUT okunamadıysa düz vizör kalır.


**Dialog**
- Zemin `lofi_surface`, başlık krem, `Kapat` amber (`LofiDialog` stili); özel kart/radius yok.

## 07 Icons

- Harici ikon kütüphanesi **yok**; projede Lucide, Material Icons, Font Awesome veya benzeri paket bulunmuyor.
- Vektör ikon veya `ImageView` yok. Tüm işaretler metin glifi veya drawable şekli:
  - "·" ayırıcı (eyebrow ve buton metinlerinde),
  - "✓ " seçili film satırı,
  - "—" bilinmeyen kaynak,
  - "?" eksik kaynak etiketi,
  - "…" yükleniyor/çekiliyor metinlerinde.
- Şekil ikonlar: `6dp` amber durum noktası (`bg_dot`), oval deklanşör (`bg_shutter_ring`, `bg_shutter`), pill yüzeyler (`bg_chip`, `bg_secondary_button*`).
- Yeni ikon kütüphanesi eklenmeyecek. Zorunlu bir ikon gerekirse tek renkli (krem veya amber) shape drawable olarak çizilir ve bu bölüme işlenir.
- Galeri ekranı da koyu lofi paletini kullanır; Google Photos kaynağından yalnızca etkileşim ve düzen alınmıştır.

## 08 Breakpoints

- Uygulama yalnızca **Android telefon, portrait** için tasarlandı; `AndroidManifest.xml` içinde `screenOrientation="portrait"`. Landscape düzeni yok.
- `minSdk 21`, `targetSdk/compileSdk 34`; tek APK, tek ekran.
- Tüm arayüz `MainActivity.java` içinde programatik kurulur; `layout/`, `layout-sw600dp`, `values-land`, `values-w600dp` gibi qualifier'lar yok. Bu nedenle breakpoint tablosu yoktur.
- Hedef telefon genişliği `320–480dp`. `360dp`'de üst bar iç genişliği `320dp`; alt satırda `104dp` deklanşör + `2 × 14dp` boşluk + iki eşit pill yer alır.
- `320dp`'de kenar dolgularından sonra `272dp` kalır; iki pill yaklaşık `70dp` genişlik alır ve "Film"/"Galeri" tek satıra sığar. Daha dar genişlik desteklenmez.
- Katlanır açık veya tablet: aynı portrait düzen tam genişliğe yayılır; üst bar ve alt bar `MATCH_PARENT`, maksimum genişlik sınırı yok, ayrı tablet düzeni yok.
- `configChanges="orientation|screenSize|keyboardHidden"` sayesinde katlanma/ekran değişiminde activity yeniden kurulmaz; programatik view'lar mevcut genişliğe göre yeniden ölçülür.
- Yazı `sp` ile ölçeklenir; film adı ve durum 2 satırla, galeri adı 1 satırla sınırlı olduğu için büyük font ölçeğinde taşma yerine ellipsize olur.
- Sistem çubukları: durum çubuğu saydam, üst bar `statusBarHeight + 14dp` ile aşağıda; navigasyon çubuğu `lofi_bg`. Masaüstü veya web breakpoint'i tanımlanmaz.

## Rules

- Yalnızca bu dosyadaki renkler kullanılır; yeni hex önce 02'ye eklenir, sonra kodda kullanılır.
- Palet dışı renk, kırmızı/yeşil success-error tonu, gölge veya ek gradyan yok.
- Yeni font eklenmez: Roboto + `sans-serif-medium`. Bold/italic ve indirilebilir font yasak.
- Mevcut drawable'lar yeniden kullanılır: `bg_top_bar`, `bg_shutter_ring`, `bg_shutter`, `bg_secondary_button`, `bg_secondary_button_accent`, `bg_chip`, `bg_dot`, `bg_bottom_scrim`. Aynı görünüm için kopya drawable üretilmez.
- İkon kütüphanesi eklenmez; metin glifleri ve shape drawable dili korunur.
- Portrait dışı düzen tasarlanmaz; masaüstü/tablet breakpoint'i uydurulmaz.
- Dokunulabilir hedefler: pill `48dp`, deklanşör `104dp`. Çipler tıklanabilir değildir.
- Tüm kullanıcı metinleri `strings.xml`'de Türkçe tutulur; aynı metin kod içinde tekrar yazılmaz.
- UI'da renk, ölçü, radius veya bileşen değişirse bu dosya aynı değişiklikte güncellenir.
