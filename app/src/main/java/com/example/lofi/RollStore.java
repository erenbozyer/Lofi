package com.example.lofi;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Ruloları uygulama özel depolamasında JSON + JPEG olarak tutar. */
public final class RollStore {

    private final File root;

    public RollStore(Context context) {
        root = new File(context.getFilesDir(), "rolls");
        if (!root.exists()) root.mkdirs();
    }

    private File dir(Roll roll) { return new File(root, "roll_" + roll.id); }

    public File frameFile(Roll roll, int index) {
        File d = dir(roll);
        if (!d.exists()) d.mkdirs();
        return new File(d, "frame_" + index + ".jpg");
    }

    public File printFile(Roll roll, int index) {
        File d = dir(roll);
        if (!d.exists()) d.mkdirs();
        return new File(d, "print_" + index + ".jpg");
    }

    public void save(Roll roll) {
        try {
            File d = dir(roll);
            if (!d.exists()) d.mkdirs();
            FileOutputStream out = new FileOutputStream(new File(d, "roll.json"));
            out.write(roll.toJson().toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) { }
    }

    public List<Roll> list() {
        List<Roll> result = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return result;
        for (File d : dirs) {
            File f = new File(d, "roll.json");
            if (!f.isFile()) continue;
            try {
                FileInputStream in = new FileInputStream(f);
                byte[] data = new byte[(int) f.length()];
                in.read(data);
                in.close();
                result.add(Roll.fromJson(new JSONObject(new String(data, "UTF-8"))));
            } catch (Exception ignored) { }
        }
        Collections.sort(result, (a, b) -> Long.compare(b.createdAt, a.createdAt));
        return result;
    }

    /** Henüz dolmamış aktif rulo; yoksa yeni oluşturur. */
    public Roll loadOrCreate(String recipeName, String source, String lutPath, boolean lut) {
        for (Roll r : list()) {
            if ("loading".equals(r.state) && !r.isFull()
                    && recipeName.equals(r.recipeName)) return r;
        }
        Roll r = Roll.create(recipeName, source, lutPath, lut);
        save(r);
        return r;
    }
}
