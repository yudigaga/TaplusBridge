package io.github.yudigaga.taplusbridge.probe;

import android.app.assist.AssistStructure;
import android.content.ComponentName;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.URLSpan;
import android.view.Display;
import android.view.MotionEvent;
import android.view.ViewStructure;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.hook.ScopeCapturePayload;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE, shadows = MotionEventDisplayShadow.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class SystemScopeSelectedLinkAndroidTest {
    private static final int WIDTH = 400;
    private static final int HEIGHT = 800;
    private static final String HOST_SERVICE = HostPolicy.HOST_PACKAGE + ".services.TextContentExtensionService";
    private enum Content { STRUCTURED, PLAIN_LINK, TEXT_ONLY }

    @Test public void longPressOnAnArticleFindsTheSelectedBodyAndAddress() throws Exception {
        assertDelivery("com.example.articles", "ArticleActivity", "Post body",
                new Scene(24, 150, 0, 0), Content.STRUCTURED);
    }

    @Test public void assistOnlyFeedTitleKeepsItsOwnUrlSpan() throws Exception {
        assertDelivery("com.example.timeline", "FeedActivity", "External preview",
                new Scene(140, 290, 0, 0), Content.STRUCTURED);
    }

    @Test public void longPressOnScrolledCommentsFindsTheSelectedReply() throws Exception {
        assertDelivery("com.example.discussion", "CommentsActivity", "Selected reply",
                new Scene(60, 470, 100, 110), Content.STRUCTURED);
    }

    @Test public void assistOnlyRecognizesThePlainAddressBeforeUnicodeSpace() throws Exception {
        assertDelivery("org.example.reader", "PlainActivity", "Plain comment",
                new Scene(110, 740, 0, 0), Content.PLAIN_LINK);
    }

    @Test public void assistOnlyPlainTitleDoesNotBorrowLinksFromOtherComments() throws Exception {
        assertDelivery("org.example.reader", "PlainActivity", "No link here",
                new Scene(20, 300, 0, 286), Content.TEXT_ONLY);
    }

    private static void assertDelivery(String source, String activity, String caption, Scene scene,
                                       Content content) throws Exception {
        ComponentName sourceActivity = new ComponentName(source, source + "." + activity);
        ComponentName service = new ComponentName(HostPolicy.HOST_PACKAGE, HOST_SERVICE);
        String original = "https://example.test/" + activity + "/%2F?a=%2B&b=2";
        boolean structured = content == Content.STRUCTURED;
        String body = content == Content.PLAIN_LINK ? caption + " " + original + "\u00a0continued" : caption;

        try (var fixture = SystemMenuQueueFixture.scopeProbe(false, false)) {
            fixture.main.mAttrs.packageName = source;
            fixture.main.mActivityRecord.mActivityComponent = sourceActivity;
            var application = RuntimeEnvironment.getApplication();
            var settings = new ConfigStore(application);
            for (Channel channel : Channel.values()) {
                settings.setRecognitionChannel(channel, channel == Channel.ASSIST);
            }
            assertTrue(application.getSharedPreferences("menu_queue_test", 0).edit()
                    .putString(RuntimeSnapshot.KEY, RuntimeSnapshot.from(application)).commit());
            for (Channel channel : Channel.values()) {
                assertEquals(channel == Channel.ASSIST, fixture.configuration().channels.enabled(channel));
            }
            ShadowPackageManager packages = Shadow.extract(application.getPackageManager());
            packages.addServiceIfNotPresent(service).exported = true;
            ShadowApplication services = Shadow.extract(application);
            Display display = application.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            ShadowDisplay shadowDisplay = Shadow.extract(display);
            shadowDisplay.setRealWidth(WIDTH);
            shadowDisplay.setRealHeight(HEIGHT);

            Handler worker = ReflectionHelpers.getField(fixture, "worker");
            ScopeCaptureWindow windows = ReflectionHelpers.getField(fixture, "windows");
            AtomicReference<Consumer<Bundle>> receiver = new AtomicReference<>();
            fixture.capture.setAssistContent(new SystemAssistContent(worker, fixture::configuration,
                    picked -> windows.validate(fixture.atms, picked), (picked, callback) -> {
                        assertEquals(source, picked.source);
                        assertEquals(sourceActivity.getClassName(), picked.activity);
                        assertEquals(scene.x(), picked.x, 0f);
                        assertEquals(scene.y(), picked.y, 0f);
                        assertTrue(receiver.compareAndSet(null, callback));
                        return true;
                    }, AssistContentExtractor::extract, Runnable::run, ignored -> {}, fixture.physical));

            fixture.downUptime = SystemClock.uptimeMillis();
            fixture.beganElapsed = SystemClock.elapsedRealtime();
            fixture.queueAt(MotionEvent.ACTION_DOWN, 0, scene.x(), scene.y());
            fixture.drainInput();
            fixture.drainWorker();
            fixture.advanceTo(300);
            fixture.drainWorker();
            assertNotNull("The input hook must arm Assist for the touched source", receiver.get());

            Bundle data = new Bundle();
            data.putParcelable("structure", structure(sourceActivity, scene, body, structured ? original : null));
            receiver.get().accept(data);
            fixture.drainWorker();
            assertNull("Selection must wait for the physical release", services.getNextStartedService());

            fixture.queueAt(MotionEvent.ACTION_UP, 300, scene.x(), scene.y());
            fixture.drainInput();
            fixture.drainWorker();
            fixture.advanceTo(650);
            fixture.drainWorker();

            Intent start = services.getNextStartedService();
            assertNotNull("The authenticated host must receive the selected content", start);
            assertEquals(SystemScopeCapture.ACTION, start.getAction());
            assertEquals(service, start.getComponent());
            Bundle request = new Bundle();
            request.putString("nonce", start.getStringExtra("scope_nonce"));
            int host = SystemMenuQueueFixture.HOST_UID;
            assertEquals("unauthorized", fixture.callRuntime(host + 1, "scope_capture_take", request).getString("reason"));
            Bundle delivered = fixture.callRuntime(host, "scope_capture_take", request);
            assertEquals("content", ScopeCapturePayload.validate(delivered, SystemClock.elapsedRealtime()).kind());
            assertEquals(source, delivered.getString("source"));
            assertEquals(body, delivered.getString("text"));
            assertFalse(delivered.containsKey("url"));
            if (structured) {
                assertArrayEquals(new String[]{original}, delivered.getStringArray(ScopeCapturePayload.STRUCTURED_URLS_KEY));
            } else {
                assertFalse(delivered.containsKey(ScopeCapturePayload.STRUCTURED_URLS_KEY));
                var selected = new SystemAssistContent.Result(delivered.getString("text"), List.of());
                assertEquals(content == Content.PLAIN_LINK ? List.of(original) : List.of(), selected.links());
            }
            assertTrue(fixture.callRuntime(host, "scope_capture_take", request).isEmpty());
            assertNull(services.getNextStartedService());
            assertEquals(0, fixture.captureCalls.get());
            assertEquals(0, fixture.linkTaps.get());
        }
    }

    private static AssistStructure structure(ComponentName activity, Scene scene, String body, String original)
            throws Exception {
        AssistStructure structure = new AssistStructure();
        ReflectionHelpers.setField(structure, "mActivityComponent", activity);
        var builderClass = Class.forName("android.app.assist.AssistStructure$ViewNodeBuilder");
        var constructor = builderClass.getDeclaredConstructor(AssistStructure.class, AssistStructure.ViewNode.class, boolean.class);
        constructor.setAccessible(true);
        var nodeConstructor = AssistStructure.ViewNode.class.getDeclaredConstructor();
        nodeConstructor.setAccessible(true);
        AssistStructure.ViewNode rootNode = nodeConstructor.newInstance();
        ViewStructure root = (ViewStructure) constructor.newInstance(structure, rootNode, false);
        root.setClassName("android.widget.FrameLayout");
        root.setDimens(0, 0, 0, 0, WIDTH, HEIGHT);
        root.setChildCount(1);
        ViewStructure page = root.newChild(0);
        page.setClassName("android.widget.FrameLayout");
        page.setDimens(0, scene.pageTop(), 0, scene.scroll(), WIDTH, HEIGHT - scene.pageTop());
        page.setChildCount(3);
        put(page.newChild(0), scene.left(), scene.top() - 110, "Previous item",
                "https://other.example.test/previous");
        put(page.newChild(1), scene.left(), scene.top(), body, original);
        put(page.newChild(2), scene.left(), scene.top() + 65, "Next item",
                "https://other.example.test/next");

        AssistStructure.WindowNode window = ReflectionHelpers.newInstance(AssistStructure.WindowNode.class);
        ReflectionHelpers.setField(window, "mWidth", WIDTH);
        ReflectionHelpers.setField(window, "mHeight", HEIGHT);
        ReflectionHelpers.setField(window, "mRoot", rootNode);
        ReflectionHelpers.setField(structure, "mWindowNodes", new ArrayList<>(List.of(window)));
        return structure;
    }

    private static void put(ViewStructure node, int x, int y, String body, String link) {
        node.setClassName("android.widget.TextView");
        node.setDimens(x, y, 0, 0, 180, 44);
        SpannableString text = new SpannableString(body);
        if (link != null) text.setSpan(new URLSpan(link), 0, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        node.setText(text);
    }

    private record Scene(int left, int top, int pageTop, int scroll) {
        int x() { return left + 18; }
        int y() { return pageTop + top - scroll + 15; }
    }
}
