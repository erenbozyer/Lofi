# Version History

Her push için tek satır: **tarih · commit · çok kısa değişiklik · döküman durumu.**
Yeni bir kayıt: en üste eklenir, commit mesajı `[skip ci]` içeriyorsa döküman işareti buna göre konur.

**İşaretler**
- ✅ — Bu push'ta sistem dökümanları güncellendi (parantezde hangisi).
- ⚠️ — Kod değişti, döküman aynı push'ta güncellenmedi; sonraki bir push'ta işlendi (hangisi olduğu yazılı).
- — — Saf bugfix / iskelet işi; döküman güncellemesi gerekmedi.

| Tarih | Commit | Değişiklik (kısa) | Döküman |
|---|---|---|---|
| 2026-12-19 | `ce794d4` | ON flaş precapture akışı + TORCH çekim süresi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-19 | `0e7eee6` | Ön kamera çökmesi ve flaş AE/precapture düzeltmesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-18 | `f00e56e` | Vizör YUV/geometri düzeltmesi + sabit debug imzası | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-18 | `7db58fa` | Galeri UX/koyu tema, Camera2-only, film değişimi vizör düzeltmesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `b4a40f5` | Canlı efekt overlay kaldırıldı (ghosting), vizör tek görüntü | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `d5574ff` | Canlı efekt: yarı saydam overlay, 1080 px, açık/kapalı ayarı | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `c302951` | Vizör yönü: NV21 filtre dönüşü + Legacy sabit yüzey boyutu | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `1cf64bc` | Dalga 2: WB LUT katlama, OS thumbnail, binary LUT (~1,65 MB) | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `e595fcb` | Build düzeltmesi: FilmPicker ileri referans | — bugfix |
| 2026-12-13 | `d9e6979` | Dalga 1: bellek/LUT/katalog/galeri/thread optimizasyonları | ⚠️ → bu turda `docs/*` güncellendi |
| 2026-12-13 | `bdd261f` | Aşama 4: deneysel RAW/DNG (kapalı) + JPEG-only fallback | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `3a288ab` | Aşama 3a: 3 kare medyan birleştirme (kapalı) + 11 test | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `fb822a4` | Kamera API ayarı (Legacy/Camera2) + 43 JVM testi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-13 | `55ea00b` | Camera2 TORCH parity + CI JVM test adımı | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-12 | `21357e5` | Camera2 API isimleri düzeltildi (derleme hatası) | — bugfix |
| 2026-12-12 | `d2841a7` | Camera2 Aşama 1: yan yana kontrolcü, varsayılan legacy | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-12 | `8713c56` | EXIF kopyalama, yön fallback, kuyruk replay, filtre 720px, Wi-Fi token | ⚠️ → bu turda `docs/*` + `README.md` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-11 | `d6df465` | Otomatik yön kaldırıldı; manuel 0/90/180/270 + pixelasyon düzeltmesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-11 | `f776ee7` | Camera2 Aşama 0 (kontrolcü arayüzü) + oryantasyon düzeltmesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-10 | `d912029` | Wi-Fi paylaşım sunucusu (8024, token, HTML/ZIP) | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-08 | `f767147` | Flaş kontrolü (4 mod) ve galeri yayın kuyruğu | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-08 | `0dcfc39` | Kalıcı ayarlar, testler, önizleme WB ve uyarlanır ORIG kalitesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-08 | `12626ea` | ORIG'e hafif denoise; vizörde canlı film/LUT önizlemesi | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-07 | `b3df0d7` | Google Photos galeri, kamera zoom/lens/menü, kumlanma azaltma | ⚠️ → bu turda `docs/*` + `VERSION_HISTORY.md` güncellendi |
| 2026-12-06 | `6153df9` | Dökümanlar yeni Activity/galeri/filtre/performansa göre güncellendi | ✅ `AGENTS.md` + `docs/*` |
| 2026-12-06 | `6c50db7` | Çekim hızlandı; dahili galeri + aranabilir film seçici | ⚠️ → `6153df9` |
| 2026-12-05 | `5c156f8` | AI brief altyapısı: PRD, Design System, Architecture, AGENTS | ✅ 4 dosya oluşturuldu |
| 2026-12-05 | `e81660f` | README mağaza sayfası; olmayan LUT vaadi kaldırıldı | ✅ `README.md` |
| 2026-12-05 | `c1773ca` | `TakePicture failed` düzeltmesi (preview kontrolü + retry) | — bugfix |
| 2026-12-05 | `a507c98` | README geri alma (kapsam dışı alt ajan değişikliği) | ✅ `README.md` |
| 2026-12-05 | `00bfedb` | Rulo kaldırıldı; anında ORIG + LOFI kaydı; yeni arayüz | ⚠️ → `e81660f`, `6153df9` |
| 2026-12-05 | `4b28999` | `Roll.toJson` — `JSONException` imzası | — bugfix |
| 2026-12-05 | `29259c9` | Kamera → rulo → lab → galeri akışı | ⚠️ → sonraki dökümanlar |
| 2026-12-05 | `581058e` | 515 film kataloğu + `.cube` LUT altyapısı | ⚠️ → `6153df9` |
| 2026-12-04 | `ede7d4c` | `LICENSE` eklendi | — telif README'de |
| 2026-12-04 | `97a443a` | `hueMix` matrisi düzeltildi (beyaza kırpma sorunu) | — bugfix |
| 2026-12-03 | `945158d` | Lambda için `final` yerel değişken düzeltmesi | — bugfix |
| 2026-12-03 | `2e58094` | Film motoru: Noise, WhiteBalance, FilmStock, FilmEngine, Developer | ⚠️ → `6153df9` |
| 2026-12-03 | `964353f` | Lofi adlandırması: paket, proje, artifact isimleri | ✅ `README.md` |
| 2026-12-02 | `dccd009` | İlk build iskeleti (Gradle wrapper, GitHub Actions) | ✅ `README.md` (sonradan mağaza sayfası) |
