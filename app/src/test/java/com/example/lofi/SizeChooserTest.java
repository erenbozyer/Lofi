package com.example.lofi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

/**
 * {@link SizeChooser} saf boyut/oran seçimi testleri. Android, kamera ve UI
 * kullanılmaz; oranlar uzun/kısa ({@code >= 1}) değerlerdir.
 */
public class SizeChooserTest {

    private static final double RATIO_4_3 = 4.0 / 3.0;
    private static final double RATIO_16_9 = 16.0 / 9.0;
    private static final double RATIO_1_1 = 1.0;
    private static final double RATIO_3_2 = 3.0 / 2.0;

    private static CameraController.SizeWH size(int width, int height) {
        return new CameraController.SizeWH(width, height);
    }

    private static List<CameraController.SizeWH> list(
            CameraController.SizeWH... sizes) {
        return new ArrayList<>(Arrays.asList(sizes));
    }

    // ------------------------------------------------------------------
    // Fotoğraf: oran seçimi ve 12 MP kabı
    // ------------------------------------------------------------------

    @Test
    public void pictureSizeForPicksLargestWithinCapForEachRatio() {
        CameraController.SizeWH size4x3Small = size(800, 600);
        CameraController.SizeWH size4x3Large = size(4000, 3000);   // tam 12 MP
        CameraController.SizeWH size4x3Over = size(6000, 4500);    // 27 MP
        CameraController.SizeWH size16x9Small = size(1280, 720);
        CameraController.SizeWH size16x9Large = size(3840, 2160);  // ~8,3 MP
        CameraController.SizeWH size1x1Small = size(1000, 1000);
        CameraController.SizeWH size1x1Large = size(3000, 3000);   // 9 MP
        CameraController.SizeWH size1x1Over = size(4000, 4000);    // 16 MP
        CameraController.SizeWH size3x2Small = size(1500, 1000);
        CameraController.SizeWH size3x2Large = size(3000, 2000);

        List<CameraController.SizeWH> sizes = list(
                size4x3Small, size4x3Over, size16x9Small, size1x1Over,
                size3x2Small, size4x3Large, size16x9Large, size1x1Small,
                size3x2Large, size1x1Large);

        assertSame(size4x3Large, SizeChooser.pictureSizeFor(sizes, RATIO_4_3));
        assertSame(size16x9Large, SizeChooser.pictureSizeFor(sizes, RATIO_16_9));
        assertSame(size1x1Large, SizeChooser.pictureSizeFor(sizes, RATIO_1_1));
        assertSame(size3x2Large, SizeChooser.pictureSizeFor(sizes, RATIO_3_2));
    }

    @Test
    public void pictureSizeForFallsBackToSmallestOverCapWhenNoneWithinCap() {
        CameraController.SizeWH overLarge = size(8000, 6000);   // 48 MP, 4:3
        CameraController.SizeWH overSmall = size(6000, 4500);   // 27 MP, 4:3

        // İkisi de 12 MP üstünde: aynı orandaki en küçük boyut döner.
        assertSame(overSmall,
                SizeChooser.pictureSizeFor(list(overLarge, overSmall), RATIO_4_3));
    }

    @Test
    public void pictureSizeForNoMatchingRatioReturnsNull() {
        List<CameraController.SizeWH> sizes = list(size(1920, 1080), size(1280, 720));

        assertNull(SizeChooser.pictureSizeFor(sizes, RATIO_4_3));
        assertNull(SizeChooser.pictureSizeFor(sizes, RATIO_4_3, 90));
    }

    @Test
    public void choosePictureSizePicksLargestWithinCapIncludingExactly12Mp() {
        assertEquals(12000000L, SizeChooser.MAX_PICTURE_PIXELS);

        CameraController.SizeWH exactly12Mp = size(4000, 3000);
        CameraController.SizeWH over = size(5000, 3000);        // 15 MP
        CameraController.SizeWH small = size(1920, 1080);

        // 15 MP'lik boyut daha çok piksel taşısa da 12 MP kabı içindekiler tercih edilir.
        assertSame(exactly12Mp,
                SizeChooser.choosePictureSize(list(over, small, exactly12Mp)));
    }

    @Test
    public void choosePictureSizeAllOverCapPicksLargestOverall() {
        CameraController.SizeWH smallerOver = size(6000, 4500);  // 27 MP
        CameraController.SizeWH largerOver = size(8000, 6000);   // 48 MP

        assertSame(largerOver,
                SizeChooser.choosePictureSize(list(smallerOver, largerOver)));
    }

    // ------------------------------------------------------------------
    // Vizör: 1080p kabı ve tolerans katmanları
    // ------------------------------------------------------------------

    @Test
    public void previewSizeForRespects1080pCap() {
        CameraController.SizeWH overCap = size(3840, 2160);      // ~8,3 MP
        CameraController.SizeWH exactly1080p = size(1920, 1080); // tam kap
        CameraController.SizeWH small = size(1280, 720);

        assertSame(exactly1080p, SizeChooser.previewSizeFor(
                list(overCap, small, exactly1080p), RATIO_16_9));
    }

    @Test
    public void previewSizeForReturnsNullWhenOnlyOverCapOrFarFromRatio() {
        // 16:9 oranına uyuyor ama 1080p kabının üstünde; vizör için uygun aday yok.
        assertNull(SizeChooser.previewSizeFor(
                list(size(3840, 2160)), RATIO_16_9));
        // Oran farkı 0.10 toleransının da dışında.
        assertNull(SizeChooser.previewSizeFor(
                list(size(1280, 720)), RATIO_4_3));
    }

    @Test
    public void pictureTolerance002AcceptsInsideAndRejectsOutside() {
        // 1.35 - 4/3 = 0.0167 <= 0.02
        CameraController.SizeWH inside = size(1350, 1000);
        assertSame(inside, SizeChooser.pictureSizeFor(list(inside), RATIO_4_3));

        // 1.36 - 4/3 = 0.0267 > 0.02
        assertNull(SizeChooser.pictureSizeFor(list(size(1360, 1000)), RATIO_4_3));
    }

    @Test
    public void previewToleranceFallsBackFrom002To010() {
        // 1.40 - 4/3 = 0.0667: 0.02'ye uymaz, 0.10'a uyar.
        CameraController.SizeWH loose = size(1400, 1000);
        assertSame(loose, SizeChooser.previewSizeFor(list(loose), RATIO_4_3));

        // Tam toleranslı (0.02) aday varken daha büyük ama gevşek aday seçilmez:
        // ilk (0.02) geçişte bulunan boyut döner.
        CameraController.SizeWH exact = size(1350, 1000);
        assertSame(exact, SizeChooser.previewSizeFor(
                list(loose, exact), RATIO_4_3));

        // 1.50 - 4/3 = 0.1667 > 0.10: hiçbir geçişte bulunamaz.
        assertNull(SizeChooser.previewSizeFor(
                list(size(1500, 1000)), RATIO_4_3));
    }

    @Test
    public void matchesAspectHonorsExplicitToleranceBoundary() {
        // 175/100 = 1.75; 1.75 - 1.5 = 0.25 (ikili gösterimde tam).
        assertTrue(SizeChooser.matchesAspect(175, 100, 1.5, 0.25));
        assertFalse(SizeChooser.matchesAspect(175, 100, 1.5, 0.24));
        assertTrue(SizeChooser.matchesAspect(4000, 3000, RATIO_4_3, 0.0));
        assertFalse(SizeChooser.matchesAspect(0, 100, 1.5, 1.0));
        assertFalse(SizeChooser.matchesAspect(100, -1, 1.5, 1.0));
    }

    @Test
    public void choosePreviewSizePicksClosestRatioWithinCap() {
        CameraController.SizeWH wide = size(1920, 1080);
        CameraController.SizeWH exact4x3Large = size(1440, 1080);
        CameraController.SizeWH exact4x3Small = size(1280, 960);

        assertSame(exact4x3Large, SizeChooser.choosePreviewSize(
                list(wide, exact4x3Small, exact4x3Large), RATIO_4_3));
    }

    @Test
    public void choosePreviewSizeTieBreaksByMorePixels() {
        CameraController.SizeWH small = size(1280, 720);
        CameraController.SizeWH large = size(1920, 1080);

        // Oran farkları eşit: daha çok pikselli boyut, sıradan bağımsız kazanır.
        assertSame(large, SizeChooser.choosePreviewSize(
                list(small, large), RATIO_16_9));
        assertSame(large, SizeChooser.choosePreviewSize(
                list(large, small), RATIO_16_9));
    }

    @Test
    public void choosePreviewSizeAllOverCapPicksClosestRatioNotFirst() {
        CameraController.SizeWH first = size(2560, 1440);    // 16:9, kap üstü
        CameraController.SizeWH closest = size(4000, 3000);  // 4:3, kap üstü
        CameraController.SizeWH middle = size(3000, 2000);   // 3:2, kap üstü

        // Hiçbiri 1080p altında değil: listenin ilki yerine orana en yakın döner.
        assertSame(closest, SizeChooser.choosePreviewSize(
                list(first, closest, middle), RATIO_4_3));
    }

    @Test
    public void choosePreviewSizePrefersWithinCapOverCloserOverCap() {
        CameraController.SizeWH overExact = size(4000, 3000);    // 4:3, kap üstü
        CameraController.SizeWH withinApprox = size(1280, 720);  // 16:9, kap içi

        assertSame(withinApprox, SizeChooser.choosePreviewSize(
                list(overExact, withinApprox), RATIO_4_3));
    }

    // ------------------------------------------------------------------
    // Yön (90/270): takaslı karşılaştırma, orijinal nesne dönüşü
    // ------------------------------------------------------------------

    @Test
    public void isRotatedOrientationOnlyFor90And270() {
        assertTrue(SizeChooser.isRotatedOrientation(90));
        assertTrue(SizeChooser.isRotatedOrientation(270));
        assertFalse(SizeChooser.isRotatedOrientation(0));
        assertFalse(SizeChooser.isRotatedOrientation(180));
        assertFalse(SizeChooser.isRotatedOrientation(45));
        assertFalse(SizeChooser.isRotatedOrientation(-90));
    }

    @Test
    public void displaySizeSwapsOnlyForRotatedOrientations() {
        CameraController.SizeWH landscape = size(4000, 3000);

        assertSame(landscape, SizeChooser.displaySize(landscape, 0));
        assertSame(landscape, SizeChooser.displaySize(landscape, 180));

        CameraController.SizeWH swapped90 = SizeChooser.displaySize(landscape, 90);
        assertEquals(size(3000, 4000), swapped90);
        assertEquals(size(3000, 4000), SizeChooser.displaySize(landscape, 270));

        assertNull(SizeChooser.displaySize(null, 90));
        assertNull(SizeChooser.displaySize(null, 0));
    }

    @Test
    public void orientedPictureSizeReturnsOriginalObjectFor90And270() {
        CameraController.SizeWH small = size(2000, 1500);
        CameraController.SizeWH large = size(4000, 3000);   // 12 MP, yatay
        CameraController.SizeWH over = size(6000, 4500);
        List<CameraController.SizeWH> sizes = list(small, over, large);

        CameraController.SizeWH picked90 =
                SizeChooser.pictureSizeFor(sizes, RATIO_4_3, 90);
        assertSame(large, picked90);
        // Dönen boyut takaslı kopya değildir; genişlik/yükseklik aynen durur.
        assertEquals(4000, picked90.width);
        assertEquals(3000, picked90.height);

        assertSame(large, SizeChooser.pictureSizeFor(sizes, RATIO_4_3, 270));
        assertSame(large, SizeChooser.pictureSizeFor(sizes, RATIO_4_3, 0));
    }

    @Test
    public void orientedPreviewSizeReturnsOriginalObjectFor90() {
        CameraController.SizeWH overCap = size(3840, 2160);
        CameraController.SizeWH withinCap = size(1920, 1080);
        CameraController.SizeWH small = size(1280, 720);
        List<CameraController.SizeWH> sizes = list(overCap, small, withinCap);

        CameraController.SizeWH picked =
                SizeChooser.previewSizeFor(sizes, RATIO_16_9, 90);
        assertSame(withinCap, picked);
        assertEquals(1920, picked.width);
        assertEquals(1080, picked.height);

        assertSame(withinCap,
                SizeChooser.previewSizeFor(sizes, RATIO_16_9, 270));
        assertSame(withinCap,
                SizeChooser.choosePreviewSize(sizes, RATIO_16_9, 90));
    }

    @Test
    public void orientedSelectionFallsBackToLongShortAspect() {
        // Dikey boyutlar 90°'de görüntülenince yatay olur; dik hedefle
        // yönlü eşleşme bulunamaz ve uzun/kısa oran eşleşmesine düşülür.
        CameraController.SizeWH portraitPicture = size(3000, 4000);
        assertSame(portraitPicture, SizeChooser.pictureSizeFor(
                list(portraitPicture), RATIO_4_3, 90));

        CameraController.SizeWH portraitPreview = size(1200, 1600);
        assertSame(portraitPreview, SizeChooser.previewSizeFor(
                list(portraitPreview), RATIO_4_3, 90));
    }

    // ------------------------------------------------------------------
    // rankedPictureSizes: kova sırası
    // ------------------------------------------------------------------

    @Test
    public void rankedPictureSizesOrdersBucketsAsDocumented() {
        // Yön 90°, hedef 4:3. Yatay 4:3 -> yönlü uygun; dikey 4:3 -> yalnızca
        // uzun/kısa uygun; diğerleri kalan.
        CameraController.SizeWH orientedWithinLarge = size(4000, 3000);   // 12 MP
        CameraController.SizeWH orientedWithinSmall = size(2000, 1500);   // 3 MP
        CameraController.SizeWH orientedOverSmall = size(6000, 4500);     // 27 MP
        CameraController.SizeWH orientedOverLarge = size(8000, 6000);     // 48 MP
        CameraController.SizeWH aspectWithinLarge = size(3000, 4000);     // 12 MP dikey
        CameraController.SizeWH aspectWithinSmall = size(1500, 2000);     // 3 MP dikey
        CameraController.SizeWH aspectOverSmall = size(4500, 6000);       // 27 MP dikey
        CameraController.SizeWH aspectOverLarge = size(6000, 8000);       // 48 MP dikey
        CameraController.SizeWH restWithinLarge = size(3000, 2000);       // 6 MP, 3:2
        CameraController.SizeWH restWithinSmall = size(1920, 1080);       // 16:9
        CameraController.SizeWH restOverLarge = size(6000, 4000);         // 24 MP, 3:2
        CameraController.SizeWH restOverSmall = size(5000, 3000);         // 15 MP

        List<CameraController.SizeWH> input = list(
                restOverSmall, aspectWithinSmall, orientedWithinSmall,
                restWithinSmall, orientedOverLarge, aspectOverLarge,
                orientedWithinLarge, restWithinLarge, aspectOverSmall,
                orientedOverSmall, aspectWithinLarge, restOverLarge);

        // Beklenen: yönlü<=12MP büyükten küçüğe, yönlü>12MP küçükten büyüğe,
        // uzun/kısa<=12MP büyükten küçüğe, uzun/kısa>12MP küçükten büyüğe,
        // kalan<=12MP büyükten küçüğe, kalan>12MP büyükten küçüğe.
        List<CameraController.SizeWH> expected = list(
                orientedWithinLarge, orientedWithinSmall,
                orientedOverSmall, orientedOverLarge,
                aspectWithinLarge, aspectWithinSmall,
                aspectOverSmall, aspectOverLarge,
                restWithinLarge, restWithinSmall,
                restOverLarge, restOverSmall);

        List<CameraController.SizeWH> ranked =
                SizeChooser.rankedPictureSizes(input, RATIO_4_3, 90);

        assertEquals(expected, ranked);
        // Dönen liste listedeki orijinal nesneleri taşır; takaslı kopya yoktur.
        for (int i = 0; i < expected.size(); i++) {
            assertSame("konum " + i, expected.get(i), ranked.get(i));
        }
    }

    @Test
    public void rankedPictureSizesPreservesInputOrderOnPixelTies() {
        CameraController.SizeWH wide = size(2000, 1000);    // 2 MP
        CameraController.SizeWH tall = size(1000, 2000);    // 2 MP

        assertEquals(list(wide, tall),
                SizeChooser.rankedPictureSizes(list(wide, tall), RATIO_4_3, 0));
        assertEquals(list(tall, wide),
                SizeChooser.rankedPictureSizes(list(tall, wide), RATIO_4_3, 0));
    }

    @Test
    public void rankedPictureSizesWithInvalidRatioFallsToRestBuckets() {
        CameraController.SizeWH small = size(1000, 1000);
        CameraController.SizeWH largeWithin = size(3000, 2000);
        CameraController.SizeWH over = size(6000, 4000);

        List<CameraController.SizeWH> ranked = SizeChooser.rankedPictureSizes(
                list(small, over, largeWithin), 0, 0);

        assertEquals(list(largeWithin, small, over), ranked);
    }

    // ------------------------------------------------------------------
    // Boş / null / geçersiz girdi güvenliği ve aspectOf
    // ------------------------------------------------------------------

    @Test
    public void nullEmptyAndInvalidRatioInputsAreSafe() {
        List<CameraController.SizeWH> empty = Collections.emptyList();
        List<CameraController.SizeWH> some = list(size(4000, 3000));

        assertNull(SizeChooser.pictureSizeFor(null, RATIO_4_3));
        assertNull(SizeChooser.pictureSizeFor(empty, RATIO_4_3));
        assertNull(SizeChooser.pictureSizeFor(some, 0));
        assertNull(SizeChooser.pictureSizeFor(some, -1));
        assertNull(SizeChooser.pictureSizeFor(null, RATIO_4_3, 90));
        assertNull(SizeChooser.pictureSizeFor(some, 0, 90));

        assertNull(SizeChooser.choosePictureSize(null));
        assertNull(SizeChooser.choosePictureSize(empty));

        assertNull(SizeChooser.previewSizeFor(null, RATIO_4_3));
        assertNull(SizeChooser.previewSizeFor(empty, RATIO_4_3));
        assertNull(SizeChooser.previewSizeFor(some, 0));
        assertNull(SizeChooser.previewSizeFor(null, RATIO_4_3, 90));
        assertNull(SizeChooser.previewSizeFor(some, 0, 90));

        assertNull(SizeChooser.choosePreviewSize(null, RATIO_4_3));
        assertNull(SizeChooser.choosePreviewSize(empty, RATIO_4_3));
        assertNull(SizeChooser.choosePreviewSize(null, RATIO_4_3, 90));
        assertNull(SizeChooser.choosePreviewSize(empty, RATIO_4_3, 90));

        List<CameraController.SizeWH> rankedNull =
                SizeChooser.rankedPictureSizes(null, RATIO_4_3, 90);
        assertNotNull(rankedNull);
        assertTrue(rankedNull.isEmpty());
        assertTrue(SizeChooser.rankedPictureSizes(empty, RATIO_4_3, 90).isEmpty());
    }

    @Test
    public void nullElementsInListAreSkipped() {
        CameraController.SizeWH only = size(4000, 3000);
        List<CameraController.SizeWH> sizes = new ArrayList<>();
        sizes.add(null);
        sizes.add(only);
        sizes.add(null);

        assertSame(only, SizeChooser.pictureSizeFor(sizes, RATIO_4_3));
        assertSame(only, SizeChooser.choosePictureSize(sizes));
        assertEquals(1, SizeChooser.rankedPictureSizes(sizes, RATIO_4_3, 0).size());

        List<CameraController.SizeWH> onlyNulls = new ArrayList<>();
        onlyNulls.add(null);
        assertNull(SizeChooser.pictureSizeFor(onlyNulls, RATIO_4_3));
        assertNull(SizeChooser.choosePictureSize(onlyNulls));
        assertNull(SizeChooser.choosePreviewSize(onlyNulls, RATIO_4_3));
    }

    @Test
    public void aspectOfUsesLongOverShortAndRejectsInvalidDimensions() {
        assertEquals(RATIO_4_3, SizeChooser.aspectOf(4000, 3000), 1e-9);
        assertEquals(RATIO_4_3, SizeChooser.aspectOf(3000, 4000), 1e-9);
        assertEquals(1.0, SizeChooser.aspectOf(1000, 1000), 0.0);
        assertEquals(0.0, SizeChooser.aspectOf(0, 100), 0.0);
        assertEquals(0.0, SizeChooser.aspectOf(100, 0), 0.0);
        assertEquals(0.0, SizeChooser.aspectOf(-5, 100), 0.0);
    }
}
