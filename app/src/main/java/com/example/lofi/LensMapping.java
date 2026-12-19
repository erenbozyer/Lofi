package com.example.lofi;

import java.util.List;

/**
 * Camera2 String kamera kimlikleri ile kalıcı {@code int} lens endeksleri
 * arasındaki saf eşleme kuralları. Android sınıflarına bağlı değildir; JVM
 * üzerinde doğrudan doğrulanabilir.
 */
final class LensMapping {

    /** {@code CameraCharacteristics.LENS_FACING_FRONT} değeri. */
    static final int LENS_FACING_FRONT_VALUE = 0;
    /** {@code CameraCharacteristics.LENS_FACING_BACK} değeri. */
    static final int LENS_FACING_BACK_VALUE = 1;

    private LensMapping() {
    }

    /**
     * İstenen lens endeksini listeye göre çözer.
     *
     * @param requestedIndex geçerliyse (0..n-1) doğrudan kullanılır
     * @param frontFlags     her kamera için true = ön yüz
     * @return geçerli endeks; -1/aralık dışı istekte ilk arka kamera, o da
     *         yoksa ilk kamera (0); liste boş/null ise -1
     */
    static int resolveIndex(int requestedIndex, boolean[] frontFlags) {
        if (frontFlags == null || frontFlags.length == 0) return -1;
        if (requestedIndex >= 0 && requestedIndex < frontFlags.length) {
            return requestedIndex;
        }
        for (int i = 0; i < frontFlags.length; i++) {
            if (!frontFlags[i]) return i;
        }
        return 0;
    }

    /** Kamera kimliğinin listedeki endeksi; bulunamazsa -1. */
    static int indexOfId(List<String> ids, String cameraId) {
        if (ids == null || cameraId == null) return -1;
        return ids.indexOf(cameraId);
    }

    /**
     * Camera2 {@code LENS_FACING} değerini yön kararına çevirir.
     * Yalnızca açıkça FRONT (0) olan ön sayılır; BACK/EXTERNAL/null arka.
     */
    static boolean isFrontFacing(Integer lensFacing) {
        return lensFacing != null
                && lensFacing.intValue() == LENS_FACING_FRONT_VALUE;
    }
}
