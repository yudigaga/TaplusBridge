package io.github.yudigaga.taplusbridge.imaging;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import java.util.LinkedHashMap;
import java.util.UUID;

final class ImageTickets {
    private static final long TTL = 30_000;
    private static final LinkedHashMap<String, Pending> TICKETS = new LinkedHashMap<>();
    record Image(Bitmap bitmap, float x, float y, String source) {}
    private record Pending(Image image, long issued, ModuleProcessLifecycle.Lease lease) {}
    private ImageTickets() {}

    static boolean allowed(Context context, String source) {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        if (lock == null || lock.isDeviceLocked() || lock.isKeyguardLocked()) return false;
        ConfigStore config = new ConfigStore(context);
        return config.enabled() && config.recognitionEnabled()
                && (source == null || config.sourceScope().allows(source));
    }

    static synchronized String issue(Image image) {
        String token = UUID.randomUUID().toString();
        if (TICKETS.size() >= 2) remove(TICKETS.keySet().iterator().next());
        TICKETS.put(token, new Pending(image, SystemClock.elapsedRealtime(), ModuleProcessLifecycle.acquire(TTL)));
        new Handler(Looper.getMainLooper()).postDelayed(() -> remove(token), TTL);
        return token;
    }

    private static synchronized Pending remove(String token) {
        var pending = TICKETS.remove(token);
        if (pending != null) pending.lease.close();
        return pending;
    }

    static Image take(Context context, String token) {
        var pending = remove(token);
        if (pending == null || SystemClock.elapsedRealtime() - pending.issued >= TTL) return null;
        Image image = pending.image;
        Bitmap bitmap = image.bitmap;
        return bitmap != null && !bitmap.isRecycled() && (long) bitmap.getWidth() * bitmap.getHeight() <= SceneImageInput.MAX_PIXELS
                && allowed(context, image.source) ? image : null;
    }
}
