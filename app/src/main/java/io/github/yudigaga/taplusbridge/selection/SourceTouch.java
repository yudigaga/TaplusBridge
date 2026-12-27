package io.github.yudigaga.taplusbridge.selection;

import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewStructure;
import android.webkit.WebView;
import android.widget.TextView;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** The source retains only the current pointer and weak view identities until a qualified request. */
public final class SourceTouch {
    public static final String KEY = "io.github.yudigaga.taplusbridge.POINT";
    private static final long MAX_AGE = 3500;
    private static SourceTouch active;
    final float x, y;
    private final float rawX, rawY;
    private final long down;
    private final int device, width, height, scrollX, scrollY;
    private final String source;
    private final WeakReference<View> owner;
    private final WeakReference<Object> layout, value;
    private final int[] origin = new int[2];
    private boolean released;

    private SourceTouch(View view, MotionEvent event, String source) {
        this.source = source;
        owner = new WeakReference<>(view);
        layout = new WeakReference<>(view instanceof TextView text ? text.getLayout() : null);
        value = new WeakReference<>(view instanceof TextView text ? text.getText() : null);
        x = event.getX(); y = event.getY(); rawX = event.getRawX(); rawY = event.getRawY();
        down = event.getDownTime(); device = event.getDeviceId();
        width = view.getWidth(); height = view.getHeight();
        scrollX = view.getScrollX(); scrollY = view.getScrollY();
        view.getLocationOnScreen(origin);
    }

    public static void observe(View view, MotionEvent event, String source) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            active = null;
            if (event.getPointerCount() == 1 && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                    && event.getDeviceId() >= 0 && source.equals(view.getContext().getPackageName())
                    && (event.getFlags() & (MotionEvent.FLAG_WINDOW_IS_OBSCURED
                            | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED)) == 0
                    && (view instanceof TextView || view instanceof WebView)
                    && SelectionActions.eligible(view, source))
                active = new SourceTouch(view, event, source);
            return;
        }
        SourceTouch point = active;
        if (point == null || point.owner.get() != view) return;
        if (event.getPointerCount() != 1 || event.getDownTime() != point.down || event.getDeviceId() != point.device
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL
                || Math.hypot(event.getX() - point.x, event.getY() - point.y)
                    > ViewConfiguration.get(view.getContext()).getScaledTouchSlop()) active = null;
        else if (event.getActionMasked() == MotionEvent.ACTION_UP) point.released = true;
    }

    static SourceTouch current(View view) {
        SourceTouch point = active;
        return point != null && point.owner.get() == view && point.matches(view) ? point : null;
    }

    private boolean matches(View view) {
        long age = SystemClock.uptimeMillis() - down;
        if (age < 0 || age > MAX_AGE || !view.isAttachedToWindow() || !view.hasWindowFocus()
                || !view.isShown() || view.getAlpha() <= 0
                || view.getDisplay() == null || view.getDisplay().getDisplayId() != 0
                || view.getWidth() != width || view.getHeight() != height
                || view.getScrollX() != scrollX || view.getScrollY() != scrollY
                || !Float.isFinite(rawX) || !Float.isFinite(rawY)
                || !(x >= 0 && x < width && y >= 0 && y < height)
                || Math.abs(origin[0] + x - rawX) > 1 || Math.abs(origin[1] + y - rawY) > 1
                || !SelectionActions.eligible(view, source)) return false;
        int[] location = new int[2]; view.getLocationOnScreen(location);
        return location[0] == origin[0] && location[1] == origin[1]
                && (!(view instanceof TextView text) || text.getText() == value.get() && text.getLayout() == layout.get());
    }

    /** The callback contains no selected text or destination. Every query is checked on the Binder thread. */
    public static void attach(View view, ViewStructure builder) {
        SourceTouch point = current(view);
        if (point == null || point.released || builder == null) return;
        builder.getExtras().putParcelable(KEY, frameworkReceiver(new PointReceiver(point)));
    }

    public static Bundle request(String source, long down, int device, float x, float y, ResultReceiver reply) {
        Bundle request = new Bundle();
        request.putString("source", source); request.putLong("down", down); request.putInt("device", device);
        request.putFloat("x", x); request.putFloat("y", y);
        request.putParcelable("reply", frameworkReceiver(reply));
        return request;
    }

    private static ResultReceiver frameworkReceiver(ResultReceiver receiver) {
        Parcel parcel = Parcel.obtain();
        try {
            receiver.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            return ResultReceiver.CREATOR.createFromParcel(parcel);
        } finally { parcel.recycle(); }
    }

    private static final class PointReceiver extends ResultReceiver {
        private final SourceTouch point;
        private final AtomicBoolean consumed = new AtomicBoolean();
        PointReceiver(SourceTouch point) { super(null); this.point = point; }
        @Override protected void onReceiveResult(int code, Bundle request) {
            if (code != 1 || Binder.getCallingUid() != 1000 || request == null || consumed.get()) return;
            if (!point.source.equals(request.getString("source")) || point.down != request.getLong("down", -1)
                    || point.device != request.getInt("device", -1)
                    || Float.compare(point.rawX, request.getFloat("x", Float.NaN)) != 0
                    || Float.compare(point.rawY, request.getFloat("y", Float.NaN)) != 0) return;
            ResultReceiver reply = request.getParcelable("reply");
            if (reply == null || !consumed.compareAndSet(false, true)) return;
            new Handler(Looper.getMainLooper()).post(() -> {
                View view = point.owner.get();
                try {
                    if (view == null || point.released || current(view) != point) { reply.send(0, null); return; }
                    if (view instanceof TextView text) respond(reply, TextLinkHit.at(text, point));
                    else if (view instanceof WebView web)
                        point.resolveWeb(web, found -> respond(reply, found == null || found.image ? null : found.url));
                } catch (RuntimeException unavailable) { reply.send(0, null); }
            });
        }

        private static void respond(ResultReceiver reply, String url) {
            if (url == null) { reply.send(0, null); return; }
            Bundle data = new Bundle(); data.putString("url", url);
            reply.send(1, data);
        }
    }

    record WebLink(String url, boolean image) { }

    void resolveWeb(WebView web, Consumer<WebLink> accept) {
        if (current(web) != this) { accept.accept(null); return; }
        WebView.HitTestResult result;
        try { result = web.getHitTestResult(); }
        catch (RuntimeException unavailable) { accept.accept(null); return; }
        int kind = result == null ? WebView.HitTestResult.UNKNOWN_TYPE : result.getType();
        String extra = result == null ? null : result.getExtra();
        if (!RouteLink.validHttp(extra)) { accept.accept(null); return; }
        if (kind == WebView.HitTestResult.SRC_ANCHOR_TYPE || kind == WebView.HitTestResult.IMAGE_TYPE) {
            accept.accept(new WebLink(extra, kind == WebView.HitTestResult.IMAGE_TYPE));
        } else if (kind == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
            long requested = SystemClock.uptimeMillis();
            AtomicBoolean completed = new AtomicBoolean();
            Handler handler = new Handler(Looper.getMainLooper(), message -> {
                if (!completed.compareAndSet(false, true)) return true;
                WebLink link = null;
                try {
                    WebView.HitTestResult now = current(web) == this ? web.getHitTestResult() : null;
                    Bundle fields = message.peekData();
                    String url = fields == null ? null : fields.getString("url");
                    boolean same = SystemClock.uptimeMillis() - requested <= 350 && now != null
                            && now.getType() == kind && extra.equals(now.getExtra())
                            && fields != null && extra.equals(fields.getString("src")) && RouteLink.validHttp(url);
                    if (same) link = new WebLink(url, false);
                } catch (RuntimeException unavailable) { link = null; }
                accept.accept(link);
                return true;
            });
            Runnable expire = () -> { if (completed.compareAndSet(false, true)) accept.accept(null); };
            handler.postDelayed(expire, 350);
            try { web.requestFocusNodeHref(Message.obtain(handler, 1)); }
            catch (RuntimeException unavailable) { expire.run(); }
        } else accept.accept(null);
    }
}
