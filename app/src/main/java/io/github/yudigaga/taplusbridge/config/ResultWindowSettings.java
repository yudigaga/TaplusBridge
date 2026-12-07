package io.github.yudigaga.taplusbridge.config;

import android.graphics.Rect;
import android.view.Surface;
import org.json.JSONException;
import org.json.JSONObject;

public record ResultWindowSettings(boolean swapGestures, Placement placement) {
    static final String KEY = "recognition_result_window";

    public ResultWindowSettings(boolean swapGestures) {
        this(swapGestures, null);
    }

    public static ResultWindowSettings defaults() {
        return new ResultWindowSettings(false);
    }

    public record Placement(int widthPx, int heightPx, int leftPx, int topPx) {
        public Placement {
            if (widthPx < 1 || heightPx < 1 || leftPx < 0 || topPx < 0
                    || widthPx > Integer.MAX_VALUE - leftPx || heightPx > Integer.MAX_VALUE - topPx) {
                throw new IllegalArgumentException("Invalid result window placement");
            }
        }

        public static Placement scriptDefault(int rotation) {
            boolean portrait = rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180;
            int width = portrait ? 1500 : 1300;
            return new Placement(width, Math.round(width / 0.6f), portrait ? 200 : 150, portrait ? 400 : 80);
        }

        public Rect bounds() {
            return new Rect(leftPx, topPx, leftPx + widthPx, topPx + heightPx);
        }
    }

    public String toJson() {
        try {
            JSONObject json = new JSONObject().put("swapGestures", swapGestures);
            if (placement != null) {
                json.put("initialBoundsPx", new JSONObject()
                        .put("width", placement.widthPx()).put("height", placement.heightPx())
                        .put("left", placement.leftPx()).put("top", placement.topPx()));
            }
            return json.toString();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    public static ResultWindowSettings parse(String raw) {
        try {
            JSONObject json = new JSONObject(raw);
            JSONObject bounds = json.optJSONObject("initialBoundsPx");
            Placement placement = bounds == null ? null : new Placement(
                    bounds.getInt("width"), bounds.getInt("height"), bounds.getInt("left"), bounds.getInt("top"));
            return new ResultWindowSettings(json.getBoolean("swapGestures"), placement);
        } catch (JSONException malformed) { throw new IllegalArgumentException(malformed); }
    }
}
