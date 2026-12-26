package io.github.yudigaga.taplusbridge.hook;

import android.app.ActivityOptions;
import android.content.Intent;
import android.graphics.Rect;

final class ResultWindowLaunch {
    private final Intent approved;
    private final Intent identity;
    private final Rect bounds;
    private ActivityOptions configuring;
    private boolean begun, modeSet, serialized;

    ResultWindowLaunch(Intent approved) {
        this(approved, null);
    }

    ResultWindowLaunch(Intent approved, Rect bounds) {
        this.approved = approved;
        identity = new Intent(approved);
        this.bounds = bounds == null ? null : new Rect(bounds);
    }

    boolean begin(Intent intent) {
        if (begun || approved != intent || !identity.filterEquals(intent)) return false;
        begun = true;
        return true;
    }

    void prepareMode(ActivityOptions options) {
        if (!begun || configuring != null || !identity.filterEquals(approved))
            throw new IllegalStateException("result_window_not_current");
        if (bounds != null) options.setLaunchBounds(new Rect(bounds));
        configuring = options;
    }

    void modeSet(ActivityOptions options) {
        if (configuring != options) throw new IllegalStateException("unexpected_result_window_options");
        modeSet = true;
    }

    void beforeSerialize(ActivityOptions options) {
        if (!modeSet || configuring != options || serialized
                || (bounds != null && !bounds.equals(options.getLaunchBounds()))
                || !identity.filterEquals(approved)) throw new IllegalStateException("result_window_options_unavailable");
    }

    String requestedBounds() { return bounds == null ? "system_default" : bounds.toShortString(); }

    void serialized() { serialized = true; }
    boolean hasBegun() { return begun; }
    boolean hasSerialized() { return serialized; }
}
