package com.example.lofi;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link CameraController} saf DTO testleri: {@code SizeWH}, {@code LensInfo},
 * {@code FlashMode} ve {@code Config}. Donanım gerektiren arayüz metotlarına
 * (örn. {@code open(Config, SurfaceHolder, Listener)}) dokunulmaz; bu
 * sınıfların hiçbiri kuruluşta Android tipine bağımlı değildir.
 */
public class CameraControllerDtoTest {

    // ------------------------------------------------------------------
    // FlashMode
    // ------------------------------------------------------------------

    @Test
    public void flashModeToSettingUsesStoredSettingStrings() {
        assertEquals("auto", CameraController.FlashMode.AUTO.toSetting());
        assertEquals("on", CameraController.FlashMode.ON.toSetting());
        assertEquals("off", CameraController.FlashMode.OFF.toSetting());
        assertEquals("torch", CameraController.FlashMode.TORCH.toSetting());
    }

    @Test
    public void flashModeFromSettingRoundTripsEveryMode() {
        for (CameraController.FlashMode mode : CameraController.FlashMode.values()) {
            assertEquals(mode, CameraController.FlashMode.fromSetting(mode.toSetting()));
        }
        assertEquals(4, CameraController.FlashMode.values().length);
    }

    @Test
    public void flashModeFromSettingFallsBackToAutoOnUnknownValues() {
        assertEquals(CameraController.FlashMode.AUTO,
                CameraController.FlashMode.fromSetting(null));
        assertEquals(CameraController.FlashMode.AUTO,
                CameraController.FlashMode.fromSetting(""));
        assertEquals(CameraController.FlashMode.AUTO,
                CameraController.FlashMode.fromSetting("AUTO"));
        assertEquals(CameraController.FlashMode.AUTO,
                CameraController.FlashMode.fromSetting(" auto"));
        assertEquals(CameraController.FlashMode.AUTO,
                CameraController.FlashMode.fromSetting("strobe"));
    }

    @Test
    public void settingsFlashConstantsMatchFlashModeSettings() {
        assertEquals(SettingsStore.FLASH_AUTO, CameraController.FlashMode.AUTO.toSetting());
        assertEquals(SettingsStore.FLASH_ON, CameraController.FlashMode.ON.toSetting());
        assertEquals(SettingsStore.FLASH_OFF, CameraController.FlashMode.OFF.toSetting());
        assertEquals(SettingsStore.FLASH_TORCH, CameraController.FlashMode.TORCH.toSetting());
    }

    // ------------------------------------------------------------------
    // Config: yön normalizasyonu ve alan varsayılanları
    // ------------------------------------------------------------------

    @Test
    public void configPreservesValidOrientations() {
        int[] valid = {0, 90, 180, 270};
        for (int degrees : valid) {
            CameraController.Config config = new CameraController.Config(
                    -1, 4, 3, 95, CameraController.FlashMode.AUTO, true, degrees);
            assertEquals("yön " + degrees, degrees, config.orientationDegrees);
        }
    }

    @Test
    public void configNormalizesInvalidOrientationsToDefault90() {
        int[] invalid = {45, 1, -90, 360, 999};
        for (int degrees : invalid) {
            CameraController.Config config = new CameraController.Config(
                    -1, 4, 3, 95, CameraController.FlashMode.AUTO, true, degrees);
            assertEquals("yön " + degrees, 90, config.orientationDegrees);
        }
        assertEquals(90, CameraController.DEFAULT_ORIENTATION_DEGREES);
        assertEquals(90, CameraController.normalizeOrientationDegrees(12345));
    }

    @Test
    public void configWithoutOrientationDefaultsTo90() {
        CameraController.Config config = new CameraController.Config(
                -1, 4, 3, 95, CameraController.FlashMode.ON, false);

        assertEquals(90, config.orientationDegrees);
    }

    @Test
    public void orientationValidityHelpersAcceptOnlyQuarterTurns() {
        assertTrue(CameraController.isValidOrientationDegrees(0));
        assertTrue(CameraController.isValidOrientationDegrees(90));
        assertTrue(CameraController.isValidOrientationDegrees(180));
        assertTrue(CameraController.isValidOrientationDegrees(270));
        assertFalse(CameraController.isValidOrientationDegrees(45));
        assertFalse(CameraController.isValidOrientationDegrees(-180));
        assertFalse(CameraController.isValidOrientationDegrees(360));
    }

    @Test
    public void configFallsBackForInvalidRatioAndNullFlash() {
        CameraController.Config config = new CameraController.Config(
                2, 0, -3, 85, null, false, 180);

        assertEquals(2, config.lensId);
        assertEquals(4, config.ratioWidth);
        assertEquals(3, config.ratioHeight);
        assertEquals(85, config.jpegQuality);
        assertEquals(CameraController.FlashMode.AUTO, config.flashMode);
        assertFalse(config.shutterSoundEnabled);
        assertEquals(180, config.orientationDegrees);
    }

    @Test
    public void configPreservesGivenFields() {
        CameraController.Config config = new CameraController.Config(
                -1, 16, 9, 95, CameraController.FlashMode.TORCH, true, 270);

        assertEquals(-1, config.lensId);
        assertEquals(16, config.ratioWidth);
        assertEquals(9, config.ratioHeight);
        assertEquals(95, config.jpegQuality);
        assertEquals(CameraController.FlashMode.TORCH, config.flashMode);
        assertTrue(config.shutterSoundEnabled);
        assertEquals(270, config.orientationDegrees);
    }

    // ------------------------------------------------------------------
    // SizeWH: equals / hashCode / pixels / aspect tutarlılığı
    // ------------------------------------------------------------------

    @Test
    public void sizeWhEqualsAndHashCodeDependOnBothDimensions() {
        CameraController.SizeWH size = new CameraController.SizeWH(4000, 3000);
        CameraController.SizeWH same = new CameraController.SizeWH(4000, 3000);

        assertEquals(size, size);
        assertEquals(size, same);
        assertEquals(size.hashCode(), same.hashCode());

        assertNotEquals(size, null);
        assertNotEquals(size, "4000x3000");
        assertNotEquals(size, new CameraController.SizeWH(4000, 3001));
        assertNotEquals(size, new CameraController.SizeWH(4001, 3000));
        // Takaslı boyut eşit değildir; eşitlik yön duyarlıdır.
        assertNotEquals(size, new CameraController.SizeWH(3000, 4000));
    }

    @Test
    public void sizeWhPixelsUsesLongArithmetic() {
        assertEquals(12000000L, new CameraController.SizeWH(4000, 3000).pixels());
        // int çarpımına sığmayacak boyut: long sonuç beklenir.
        assertEquals(10000000000L, new CameraController.SizeWH(100000, 100000).pixels());
        assertEquals(0L, new CameraController.SizeWH(0, 3000).pixels());
    }

    @Test
    public void sizeWhAspectIsLongOverShortRegardlessOfOrientation() {
        double expected = 4.0 / 3.0;

        assertEquals(expected,
                new CameraController.SizeWH(4000, 3000).aspect(), 1e-9);
        assertEquals(expected,
                new CameraController.SizeWH(3000, 4000).aspect(), 1e-9);
        assertEquals(1.0, new CameraController.SizeWH(1000, 1000).aspect(), 0.0);
        assertEquals(0.0, new CameraController.SizeWH(0, 3000).aspect(), 0.0);
        assertEquals(0.0, new CameraController.SizeWH(3000, 0).aspect(), 0.0);
        assertEquals(0.0, CameraController.SizeWH.aspectOf(-1, 100), 0.0);
        assertEquals(expected, CameraController.SizeWH.aspectOf(4000, 3000), 1e-9);
    }

    @Test
    public void sizeWhSwappedDimensionsSharePixelsAndAspectButStayUnequal() {
        CameraController.SizeWH landscape = new CameraController.SizeWH(4000, 3000);
        CameraController.SizeWH portrait = new CameraController.SizeWH(3000, 4000);

        assertEquals(landscape.pixels(), portrait.pixels());
        assertEquals(landscape.aspect(), portrait.aspect(), 0.0);
        assertNotEquals(landscape, portrait);
    }

    @Test
    public void sizeWhFieldsAndToString() {
        CameraController.SizeWH size = new CameraController.SizeWH(1920, 1080);

        assertEquals(1920, size.width);
        assertEquals(1080, size.height);
        assertEquals("1920x1080", size.toString());
    }

    // ------------------------------------------------------------------
    // LensInfo
    // ------------------------------------------------------------------

    @Test
    public void lensInfoFacingConstantsMatchCameraInfoValues() {
        // Camera.CameraInfo.CAMERA_FACING_FRONT / _BACK ile aynı değerler;
        // Android sınıfına dokunmadan JVM'de doğrulanır.
        assertEquals(0, CameraController.LensInfo.FACING_FRONT);
        assertEquals(1, CameraController.LensInfo.FACING_BACK);
    }

    @Test
    public void lensInfoStoresIdAndFacingAndReportsFront() {
        CameraController.LensInfo front =
                new CameraController.LensInfo(1, CameraController.LensInfo.FACING_FRONT);
        CameraController.LensInfo back =
                new CameraController.LensInfo(0, CameraController.LensInfo.FACING_BACK);

        assertEquals(1, front.id);
        assertEquals(CameraController.LensInfo.FACING_FRONT, front.facing);
        assertTrue(front.isFront());

        assertEquals(0, back.id);
        assertEquals(CameraController.LensInfo.FACING_BACK, back.facing);
        assertFalse(back.isFront());
    }

    @Test
    public void lensInfoUnknownFacingIsNotFront() {
        assertFalse(new CameraController.LensInfo(3, 2).isFront());
        assertFalse(new CameraController.LensInfo(4, -1).isFront());
    }
}
