package io.github.yudigaga.taplusbridge.selection;

import static org.junit.Assert.*;
import android.app.Activity;
import android.app.assist.AssistStructure;
import android.content.ContextWrapper;
import android.os.Bundle;
import android.os.Message;
import android.os.Parcel;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.style.URLSpan;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewStructure;
import android.webkit.WebView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, shadows = ParcelReceiverShadow.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public final class SourceTouchAndroidTest {
    private static final String SOURCE = "com.example.source";
    private Activity activity;
    private ContextWrapper context;
    private long down;
    private float rawX, rawY;

    @Before public void setup() {
        activity = Robolectric.buildActivity(Activity.class).setup().windowFocusChanged(true).get();
        context = new ContextWrapper(activity) {
            @Override public String getPackageName() { return SOURCE; }
        };
    }
    @After public void reset() { ShadowBinder.setCallingUid(Process.myUid()); }

    private void attach(View view) {
        activity.setContentView(view, new android.widget.FrameLayout.LayoutParams(600, 160));
        ShadowLooper.idleMainLooper();
        view.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 600, 160);
        if (view instanceof FakeWeb web) web.applyFrame();
    }
    private void press(View view, float x, float y) {
        int[] pos = new int[2]; view.getLocationOnScreen(pos);
        rawX = pos[0] + x; rawY = pos[1] + y;
        down = SystemClock.uptimeMillis();
        MotionEvent event = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, rawX, rawY, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        event.offsetLocation(-pos[0], -pos[1]);
        SourceTouch.observe(view, event, SOURCE);
        event.recycle();
        assertNotNull("expected an attached, current gesture in a focused source", SourceTouch.current(view));
    }

    @Test public void assistParcelCarriesOnlyTheSingleUseFrameworkCallbackForTheActualPoint() throws Exception {
        TextView view = new TextView(context);
        SpannableString label = new SpannableString("left     right");
        label.setSpan(new URLSpan("https://left.example/"), 0, 4, 0);
        label.setSpan(new URLSpan("https://right.example/"), 9, 14, 0);
        view.setText(label); attach(view);
        press(view, view.getLayout().getPrimaryHorizontal(10) + 1, view.getLayout().getLineBottom(0) / 2f);
        AssistStructure structure = new AssistStructure();
        AssistStructure.ViewNode root = ReflectionHelpers.newInstance(AssistStructure.ViewNode.class);
        Class<?> type = Class.forName("android.app.assist.AssistStructure$ViewNodeBuilder");
        var constructor = type.getDeclaredConstructor(AssistStructure.class, AssistStructure.ViewNode.class, boolean.class);
        constructor.setAccessible(true);
        ViewStructure builder = (ViewStructure) constructor.newInstance(structure, root, false);
        builder.setDimens(0, 0, 0, 0, 600, 160);
        SourceTouch.attach(view, builder);
        assertEquals(1, builder.getExtras().size());
        AssistStructure.WindowNode window = ReflectionHelpers.newInstance(AssistStructure.WindowNode.class);
        ReflectionHelpers.setField(window, "mRoot", root);
        ReflectionHelpers.setField(window, "mWidth", 600);
        ReflectionHelpers.setField(window, "mHeight", 160);
        ReflectionHelpers.setField(structure, "mWindowNodes", new ArrayList<>(List.of(window)));
        Parcel parcel = Parcel.obtain();
        try {
            structure.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            var copy = AssistStructure.CREATOR.createFromParcel(parcel);
            var extras = copy.getWindowNodeAt(0).getRootViewNode().getExtras();
            ResultReceiver receiver = extras.getParcelable(SourceTouch.KEY);
            assertEquals(ResultReceiver.class, receiver.getClass());
            List<String> replies = new ArrayList<>();
            ResultReceiver reply = new ResultReceiver(null) {
                @Override protected void onReceiveResult(int code, Bundle data) {
                    if (data != null && data.containsKey("url")) replies.add(data.getString("url"));
                }
            };
            Bundle request = SourceTouch.request(SOURCE, down, 0, rawX, rawY, reply);
            ShadowBinder.setCallingUid(11001);
            receiver.send(1, request);
            ShadowBinder.setCallingUid(1000);
            receiver.send(1, SourceTouch.request(SOURCE, down + 1, 0, rawX, rawY, reply));
            receiver.send(1, SourceTouch.request(SOURCE, down, 1, rawX, rawY, reply));
            receiver.send(1, SourceTouch.request(SOURCE, down, 0, rawX + 10, rawY, reply));
            receiver.send(1, SourceTouch.request("com.other.app", down, 0, rawX, rawY, reply));
            ShadowLooper.idleMainLooper();
            assertTrue(replies.isEmpty());
            receiver.send(1, request);
            receiver.send(1, request);
            ShadowLooper.idleMainLooper();
            assertEquals(List.of("https://right.example/"), replies);
        } finally { parcel.recycle(); }
    }

    @Test public void aLinkedPhotoUsesOnlyTheHrefCorrespondingToItsOriginalImageSource() {
        FakeWeb view = new FakeWeb(context);
        attach(view);
        view.hit(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, "https://cdn.example/photo.jpg");
        press(view, 20, 30);
        AtomicReference<SourceTouch.WebLink> chosen = new AtomicReference<>();
        SourceTouch.current(view).resolveWeb(view, chosen::set);
        assertNull(chosen.get());
        view.reply("https://post.example/1", "https://cdn.example/photo.jpg");
        assertEquals(new SourceTouch.WebLink("https://post.example/1", false), chosen.get());
    }

    @Test public void movedMismatchedAndReplacedImagesCannotBorrowAnHref() {
        for (int variant = 0; variant < 3; variant++) {
            FakeWeb view = new FakeWeb(context); attach(view);
            view.hit(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, "https://cdn.example/photo.jpg");
            press(view, 20, 30);
            AtomicReference<SourceTouch.WebLink> chosen = new AtomicReference<>();
            SourceTouch.current(view).resolveWeb(view, chosen::set);
            if (variant == 0) view.offsetTopAndBottom(20);
            if (variant == 1) view.hit(WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE, "https://cdn.example/new.jpg");
            view.reply("https://other.example/wrong", variant == 2 ? "https://cdn.example/other.jpg" : "https://cdn.example/photo.jpg");
            assertNull(chosen.get());
        }
    }

    @Test public void imageAndAnchorHaveDifferentRolesAndEditableOrUnknownHitsHaveNoDestination() {
        FakeWeb view = new FakeWeb(context); attach(view);
        for (int kind : new int[]{WebView.HitTestResult.SRC_ANCHOR_TYPE, WebView.HitTestResult.IMAGE_TYPE,
                WebView.HitTestResult.EDIT_TEXT_TYPE, WebView.HitTestResult.UNKNOWN_TYPE}) {
            String url = "https://selected.example/literal";
            view.hit(kind, url); press(view, 20, 30);
            AtomicReference<SourceTouch.WebLink> chosen = new AtomicReference<>();
            SourceTouch.current(view).resolveWeb(view, chosen::set);
            if (kind == WebView.HitTestResult.SRC_ANCHOR_TYPE) assertEquals(new SourceTouch.WebLink(url, false), chosen.get());
            else if (kind == WebView.HitTestResult.IMAGE_TYPE) assertEquals(new SourceTouch.WebLink(url, true), chosen.get());
            else assertNull(chosen.get());
        }
    }

    static final class FakeWeb extends WebView {
        private HitTestResult hit;
        private Message pending;
        FakeWeb(ContextWrapper context) { super(context); }
        void applyFrame() {
            // Robolectric's provider does not implement WebView's delegated setFrame.
            setLeft(0); setTop(0); setRight(600); setBottom(160);
            assertEquals(600, getWidth()); assertEquals(160, getHeight());
            assertTrue(isAttachedToWindow()); assertTrue(hasWindowFocus()); assertTrue(isShown());
            assertTrue(SelectionActions.eligible(this, SOURCE));
        }
        void hit(int type, String extra) {
            hit = ReflectionHelpers.newInstance(HitTestResult.class);
            ReflectionHelpers.setField(hit, "mType", type);
            ReflectionHelpers.setField(hit, "mExtra", extra);
        }
        @Override public HitTestResult getHitTestResult() { return hit; }
        @Override public void requestFocusNodeHref(Message message) { pending = message; }
        void reply(String url, String src) {
            pending.getData().putString("url", url);
            pending.getData().putString("src", src);
            pending.getTarget().dispatchMessage(pending);
        }
    }
}
