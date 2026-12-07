package io.github.yudigaga.taplusbridge.config;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Build;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import androidx.annotation.RequiresApi;

public final class ResultWindowGeometry {
    private ResultWindowGeometry() {}

    public static Rect usableBounds(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return new Rect();
        WindowManager windows = context.getSystemService(WindowManager.class);
        return windows == null ? new Rect() : usableBounds(windows.getMaximumWindowMetrics());
    }

    @RequiresApi(Build.VERSION_CODES.R)
    public static Rect usableBounds(WindowMetrics metrics) {
        Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        Rect screen = metrics.getBounds();
        return new Rect(screen.left + insets.left, screen.top + insets.top,
                screen.right - insets.right, screen.bottom - insets.bottom);
    }
}
