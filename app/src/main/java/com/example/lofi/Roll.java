package com.example.lofi;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Bir film rulosi: çekilen kareler, yıkanma durumu ve baskılar. */
public final class Roll {

    public String id;
    public String recipeName;
    public String recipeSource;
    public String lutPath;
    public boolean lut;
    public long createdAt;
    public int total = 12;
    public int shots;
    public int developed;
    public String state = "loading"; // loading | in_lab | developed
    public final List<String> frames = new ArrayList<>();
    public final List<String> prints = new ArrayList<>();

    public static Roll create(String recipeName, String source, String lutPath, boolean lut) {
        Roll r = new Roll();
        r.id = String.valueOf(System.currentTimeMillis());
        r.recipeName = recipeName;
        r.recipeSource = source;
        r.lutPath = lutPath;
        r.lut = lut;
        r.createdAt = System.currentTimeMillis();
        return r;
    }

    public boolean isFull() { return shots >= total; }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("recipeName", recipeName);
        o.put("recipeSource", recipeSource);
        o.put("lutPath", lutPath);
        o.put("lut", lut);
        o.put("createdAt", createdAt);
        o.put("total", total);
        o.put("shots", shots);
        o.put("developed", developed);
        o.put("state", state);
        o.put("frames", new JSONArray(frames));
        o.put("prints", new JSONArray(prints));
        return o;
    }

    public static Roll fromJson(JSONObject o) {
        Roll r = new Roll();
        r.id = o.optString("id");
        r.recipeName = o.optString("recipeName", "Film");
        r.recipeSource = o.optString("recipeSource", "XMP");
        r.lutPath = o.optString("lutPath", "");
        r.lut = o.optBoolean("lut", false);
        r.createdAt = o.optLong("createdAt");
        r.total = o.optInt("total", 12);
        r.shots = o.optInt("shots", 0);
        r.developed = o.optInt("developed", 0);
        r.state = o.optString("state", "loading");
        JSONArray f = o.optJSONArray("frames");
        if (f != null) for (int i = 0; i < f.length(); i++) r.frames.add(f.optString(i));
        JSONArray p = o.optJSONArray("prints");
        if (p != null) for (int i = 0; i < p.length(); i++) r.prints.add(p.optString(i));
        return r;
    }
}
