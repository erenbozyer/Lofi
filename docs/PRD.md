# Product Requirements Document

## 01 Product Overview
- **Product Name:** Lofi
- **Tagline:** Analog film ruhunu, düzenleme yapmadan tek deklanşörle yakalayan Android film kamerası.
- **Description:** Lofi, telefon kamerasını sade bir analog fotoğraf makinesine dönüştüren native Android (Java) uygulamasıdır. Kullanıcı 515 film tarifinden birini seçer, deklanşöre basar ve aynı kare için iki görsel kaydedilir: hafif denoise uygulanmış `ORIG_…` ve seçilen filmin efektli `LOFI_…` hâli. Tüm işleme cihazda yapılır; hesap, bulut, yükleme, rulo sayacı veya laboratuvar beklemesi yoktur.

## 02 Problem
- Analog film görünümü, preset yönetimi veya çok adımlı düzenleme uygulamalarında uzun renk ayarı gerektirir.
- Hesap ve bulut tabanlı uygulamalar fotoğrafların yüklenmesini, internet bağlantısını ve bekleme süresini zorunlu kılar.
- Film simülasyonu uygulamaları 12 karelik rulo, kare sayacı ve laboratuvar beklemesi gibi gereksiz sürtünme ekler.
- Kullanıcılar genellikle ya ham kareyi ya da efektli kareyi saklar; orijinali kaybetmeden hızlı film sonucu almak zordur.
- Fotoğrafların sunucuya gönderilmesi gizlilik ve çevrimdışı kullanım konusunda endişe yaratır.

## 03 Goal
Kullanıcının filmini seçip deklanşöre basmasından itibaren 2 saniyeden kısa sürede hem `ORIG_…` hem `LOFI_…` görselini cihaz galerisine kaydetmesini sağlamak.

## 04 Target Users
- Analog film estetiğini seven, dijital fotoğrafta klasik stok görünümü arayan kullanıcılar.
- Telefonuyla hızlıca film görünümü elde etmek isteyen amatör fotoğrafçılar.
- Renk ayarı, preset yönetimi veya düzenleme uygulamalarıyla uğraşmak istemeyen günlük kullanıcılar.

## 05 Core Features (Version 1)
- **Anlık çift kayıt:** Deklanşör anında kare işlenir; `ORIG_…` (hafif denoiseli) ve `LOFI_…` (efektli) iki görsel galeriye kaydedilir. Rulo, 12 kare sayacı veya laboratuvar beklemesi yoktur.
- **515 film tarifi:** 451 Lightroom XMP preset + 64 adet 3D `.cube` LUT; Kodak/Fuji klasik stokları, siyah-beyaz ve sinematik görünümler.
- **Film efekt motoru:** 256 kademeli ton eğrisi, otomatik beyaz denge, sıcaklık/tint, doygunluk+vibrance, gölge/vurgu renk tonlaması, keskinleştirme, deterministik film greni, halation, bloom ve vignette.
- **3D LUT işleme:** `.cube` LUT'lar trilinear örneklemeyle uygulanır; LUT bir kez ayrıştırılıp önbelleğe alınır.
- **Wi-Fi paylaşımı:** Yerel ağda 8024 portunda, rastgele token korumalı HTTP galerisi; aynı Wi-Fi'deki cihazlar fotoğrafları görüp indirebilir (tek/thumbnail/ZIP). Fotoğraflar cihazdan dışarı gönderilmez.
- **Kamera kontrolleri:** Dijital zoom, mevcut lens seçimi, en-boy oranı, 3/10 sn zamanlayıcı, flaş (Otomatik / Açık / Kapalı / El feneri) ve küçük çekim ayarları (JPEG kalitesi, ızgara, deklanşör sesi); manuel EV yok.
- **Canlı film önizlemesi:** Vizörde seçili film/LUT'un ton ve renk görünümü düşük çözünürlükte gerçek zamanlı gösterilir; çekim sırasında gizlenir.
- **Temiz görüntü:** Hafif luma/kroma denoise, daha muhafazakâr beyaz denge ve azaltılmış gren/keskinlik/fade ile stock kameraya yaklaşan, film karakterini koruyan çıktı.
- **Akıcı galeri:** Google Photos tarzı açık tema, kesintisiz kaydırma, animasyonlu gün/ay/yıl kapsamı ve dahili fotoğraf görüntüleyici.
- **Hızlı çekim:** Önceden hesaplanmış ton/vignette eğrileri, gren tablaları, yerinde bant işleme ve WB kazanç lookup'u ile deklanşörden kayda kadar süre minimize edilir.
- **Aranabilir film seçici:** 515 tarif tam ekran ekranda aranır; marka, kaynak, ton ve efekt türü filtreleri AND mantığıyla birleşir. Seçilen tarif sonraki kareye uygulanır.
- **Tam ekran vizör ve sade arayüz:** Yarı saydam yuvarlatılmış üst bilgi çubuğu, büyük dairesel deklanşör, ayrı **Film** ve **Galeri** düğmeleri; koyu kahve, krem ve amber tema.
- **Dahili galeri ve görüntüleyici:** Fotoğraflar uygulama içinde gün/ay/yıl kapsamında gruplanır, pinch ile yakınlaştırılır, **Orijinal / Hepsi / Film** slider'ı ile süzülür ve dahili tam ekran görüntüleyicide açılır; dosyalar ayrıca `Pictures/Lofi` altına kaydedilir.
- **Cihazda ve çevrimdışı:** Hesap, bulut ve yükleme yoktur; fotoğraflar sunucuya gönderilmez ve internet olmadan çekim yapılabilir.

## 06 Out of Scope (for now)
- EV (pozlama) manuel kontrolü. (Flaş kapsama alındı: otomatik/açık/kapalı + el feneri modu.)
- Kalıcı ayarlar (`SharedPreferences`) ve `camera2` tabanlı çoklu kare denoise/HDR. (Camera2 tek kare Aşama 1'de ayar arkasında eklendi; çoklu kare Aşama 3a'da varsayılan kapalı olarak eklendi; varsayılan legacy.)
- Kendi `.cube` dosyasını içe aktarma arayüzü.
- Cihaza göre kamera yönlendirme ince ayarı.
- Wi-Fi paylaşım sunucusu kapsama alındı; bkz. Core Features.
- Düzenleme ve arkadan işleme kuyruğu.
- Sosyal özellikler ve kullanıcı hesabı.

## 07 Success Metrics
- Deklanşörden `ORIG_…` ve `LOFI_…` dosyalarının galeriye yazılmasına kadar geçen süre < 2 sn.
- Çekim başına kaydedilen görsel sayısı = 2; eksik veya tek kayıt oranı < %1.
- Film seçicide erişilebilen tarif sayısı = 515 (451 XMP + 64 `.cube`).
- Sunucuya gönderilen fotoğraf sayısı = 0; hesap ve bulut yükleme yok.
- Uçak modunda vizör, film seçimi, çekim, çift kayıt ve uygulama içi galeri çalışır.
