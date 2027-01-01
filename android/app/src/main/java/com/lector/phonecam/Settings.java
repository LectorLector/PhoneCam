package com.lector.phonecam;

import org.json.JSONException;
import org.json.JSONObject;

/** What the computer wants to see. The computer owns these; every reply carries them. */
final class Settings {
    long version;
    String facing = "environment", device = "";
    int height = 720, fps = 30, quality = 80, rotate;
    double zoom = 1;
    boolean mirror, fill, torch, paused;

    static Settings parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        Settings s = new Settings();
        s.version = o.getLong("version");
        s.facing = o.optString("facing", s.facing);
        s.device = o.optString("device", "");
        s.height = o.optInt("height", 720) == 1080 ? 1080 : 720;
        s.fps = Math.max(5, Math.min(60, o.optInt("fps", 30)));
        s.quality = Math.max(30, Math.min(95, o.optInt("quality", 80)));
        s.rotate = ((o.optInt("rotate") / 90) % 4 + 4) % 4 * 90;
        s.zoom = o.optDouble("zoom", 1);
        s.mirror = o.optBoolean("mirror");
        s.fill = o.optBoolean("fill");
        s.torch = o.optBoolean("torch");
        s.paused = o.optBoolean("paused");
        return s;
    }

    int width() { return height * 16 / 9; }
    /** Changes to these need the camera to be opened again. */
    String camera() { return facing + "|" + device + "|" + height + "|" + fps; }
}
