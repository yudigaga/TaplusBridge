package io.github.yudigaga.taplusbridge.hook;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Surface;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings;
import io.github.yudigaga.taplusbridge.runtime.RuntimeClientAndroidTest.FrameworkResultReceiverShadow;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivityManager;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.shadows.ShadowUserManager;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ResultCardGesturesAndroidTest {
    private final List<String> opens = new ArrayList<>();
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final View.OnClickListener normal = view -> opens.add("normal");
    private ActivityController<Activity> activity;
    private View card;

    @Before public void attachCard() {
        activity = Robolectric.buildActivity(Activity.class).setup().visible();
        card = new View(activity.get());
        activity.get().setContentView(card);
        card.setOnClickListener(normal);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
        card.layout(0, 0, 240, 160);
        assertTrue(card.isAttachedToWindow());
    }

    @After public void closeActivity() {
        activity.pause().stop().destroy();
    }

    @Test public void defaultTapAndLongPressOpenExactlyOnceEach() {
        bind(false);
        touch(false, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal"), opens);
        touch(true, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal", "window"), opens);
    }

    @Test public void swappingOnlyChangesWhichGestureOpensEachMode() {
        bind(true);
        touch(false, MotionEvent.ACTION_UP);
        assertEquals(List.of("window"), opens);
        touch(true, MotionEvent.ACTION_UP);
        assertEquals(List.of("window", "normal"), opens);
    }

    @Test public void cancellationNeverOpensEitherAction() {
        bind(true);
        touch(false, MotionEvent.ACTION_CANCEL);
        assertTrue(opens.isEmpty());
    }

    @Test public void parentMoveThatWithholdsTouchEventsStillVetoesLongPress() {
        for (boolean swapped : new boolean[]{false, true}) {
            active.set(true);
            bind(swapped);
            long down = SystemClock.uptimeMillis();
            dispatch(down, MotionEvent.ACTION_DOWN);
            active.set(false);
            waitForLongPress();
            dispatch(down, MotionEvent.ACTION_UP);
            Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
            assertTrue(opens.isEmpty());
            card.setOnLongClickListener(null);
            card.setLongClickable(false);
        }
    }

    @Test public void missingNativeActionLeavesTheExistingTapInPlace() {
        assertFalse(ResultCardGestures.bind(card, normal, null, settings(true), active::get));
        assertFalse(card.isLongClickable());
        touch(false, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal"), opens);
    }

    @Test public void anExistingHostLongClickIsNotReplaced() {
        card.setOnLongClickListener(view -> {
            opens.add("host");
            return true;
        });
        assertFalse(ResultCardGestures.bind(card, normal, view -> opens.add("window"),
                settings(false), active::get));
        touch(true, MotionEvent.ACTION_UP);
        assertEquals(List.of("host"), opens);
    }

    @Test @Config(sdk = 30)
    public void android11NormalTapKeepsTheLegacyThawTicket() {
        assertLegacyThawTicketOpens(false);
    }

    @Test @Config(sdk = 30)
    public void android11SwappedNormalLongPressKeepsTheLegacyThawTicket() {
        assertLegacyThawTicketOpens(true);
    }

    @Test @Config(sdk = 30)
    public void android11UnsupportedWindowGestureDoesNotOpenTheCardNormally() {
        var packages = Shadow.<ShadowPackageManager>extract(activity.get().getPackageManager());
        packages.setSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT, false);
        HostResultWindowHooks.bindCard(card, normal, new Object(), settings(false), active::get, ignored -> {});

        touch(true, MotionEvent.ACTION_UP);

        assertTrue(opens.isEmpty());
        assertEquals("此卡片暂不能以系统小窗打开，请使用普通打开手势。", ShadowToast.getTextOfLatestToast());
    }

    private void assertLegacyThawTicketOpens(boolean swapped) {
        Object model = new Object();
        Intent ticket = new Intent().setComponent(new ComponentName(HostPolicy.MODULE_PACKAGE,
                HostPolicy.MODULE_PACKAGE + ".ui.TransitActivity")).putExtra("token", "thaw-ticket");
        List<Intent> routed = new ArrayList<>();
        HostResultWindowHooks.bindCard(card, clicked -> {
            assertFalse(HostResultWindowHooks.addThawReceiver(card.getContext(), new Bundle()));
            routed.add(HostResultWindowHooks.finalResult(card.getContext(), model, ticket));
        }, model, settings(swapped), active::get, ignored -> {});

        touch(swapped, MotionEvent.ACTION_UP);

        assertEquals(List.of(ticket), routed);
    }

    @Test public void longPressRequestsThePortraitScriptBounds() {
        assertScriptWindowGesture(false, Surface.ROTATION_0, new Rect(200, 400, 1700, 2900));
    }

    @Test public void swappedTapRequestsTheLandscapeScriptBounds() {
        assertScriptWindowGesture(true, Surface.ROTATION_270, new Rect(150, 80, 1450, 2247));
    }

    private void assertScriptWindowGesture(boolean swapped, int rotation, Rect expected) {
        Shadow.<ShadowDisplay>extract(card.getDisplay()).setRotation(rotation);
        WindowSettingsProvider provider = enableFreeform();
        ComponentName component = registerLinkHandler();

        Object model = new Object();
        List<Bundle> submitted = new ArrayList<>();
        List<String> diagnostics = new ArrayList<>();
        HostResultWindowHooks.bindCard(card, clicked -> {
            Intent routed = HostResultWindowHooks.finalResult(clicked.getContext(), model,
                    targetIntent(component, "https://example.org/card"));
            assertNotNull(routed);
            if (!recordWindowOptions(routed, submitted)) normal.onClick(clicked);
        }, model, settings(swapped), active::get, diagnostics::add);

        provider.committed.setResultWindowSettings(settings(!swapped));
        touch(swapped, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal"), opens);
        assertEquals(0, provider.reads);
        touch(!swapped, MotionEvent.ACTION_UP);

        assertEquals(1, submitted.size());
        assertEquals(1, provider.reads);
        assertEquals(List.of("normal"), opens);
        assertEquals(1, diagnostics.size());
        assertEquals(expected, submitted.get(0).getParcelable("android:activity.launchBounds"));
    }

    @Test
    public void recordedWechatForegroundDoesNotReplaceTheRecognizedZhihuLink() {
        ActivityManager.RunningTaskInfo foreground = new ActivityManager.RunningTaskInfo();
        foreground.topActivity = new ComponentName("com.tencent.mm", "com.tencent.mm.ui.LauncherUI");
        Shadow.<ShadowActivityManager>extract(activity.get().getSystemService(ActivityManager.class))
                .setTasks(List.of(foreground));
        WindowSettingsProvider provider = enableFreeform();
        ComponentName component = registerLinkHandler(
                new ComponentName("com.zhihu.android", "com.zhihu.android.LinkActivity"));
        String url = "https://www.zhihu.com/question/100?source=card";
        Object model = new Object();
        List<Bundle> submitted = new ArrayList<>();
        HostResultWindowHooks.bindCard(card, clicked -> {
            Intent routed = HostResultWindowHooks.finalResult(clicked.getContext(), model,
                    targetIntent(component, url));
            assertNotNull(routed);
            assertEquals(component, routed.getComponent());
            assertEquals(Intent.ACTION_VIEW, routed.getAction());
            assertEquals(url, routed.getDataString());
            if (!recordWindowOptions(routed, submitted)) normal.onClick(clicked);
        }, model, settings(false), active::get, ignored -> {});

        savePreset(provider, 1540, 2416, 245, 180);
        touch(false, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal"), opens);
        assertTrue(submitted.isEmpty());

        touch(true, MotionEvent.ACTION_UP);
        savePreset(provider, 720, 1812, 0, 1388);
        touch(true, MotionEvent.ACTION_UP);
        assertEquals(List.of("normal"), opens);

        assertEquals(2, submitted.size());
        Rect large = submitted.get(0).getParcelable("android:activity.launchBounds");
        Rect small = submitted.get(1).getParcelable("android:activity.launchBounds");
        assertEquals(new Rect(245, 180, 1785, 2596), large);
        assertEquals(new Rect(0, 1388, 720, 3200), small);
    }

    private static void savePreset(WindowSettingsProvider provider, int width, int height, int x, int y) {
        provider.committed.setResultWindowSettings(new ResultWindowSettings(false,
                new ResultWindowSettings.Placement(width, height, x, y)));
    }

    private static boolean recordWindowOptions(Intent routed, List<Bundle> submitted) {
        ThreadLocal<?> current = ReflectionHelpers.getStaticField(HostResultWindowHooks.class, "REQUEST");
        ResultWindowLaunch launch = ReflectionHelpers.getField(current.get(), "launch");
        if (launch == null) return false;
        assertTrue(launch.begin(routed));
        ActivityOptions options = ActivityOptions.makeBasic();
        launch.prepareMode(options);
        ResultWindowLaunchAndroidTest.confirmFreeformMode(launch, options);
        launch.beforeSerialize(options);
        Bundle bundle = options.toBundle();
        assertEquals(5, bundle.getInt("android.activity.windowingMode"));
        submitted.add(bundle);
        launch.serialized();
        return true;
    }

    private WindowSettingsProvider enableFreeform() {
        WindowSettingsProvider provider = Robolectric.buildContentProvider(WindowSettingsProvider.class)
                .create(BridgeContract.AUTHORITY).get();
        ShadowContentResolver.registerProviderInternal(BridgeContract.AUTHORITY, provider);
        Shadow.<ShadowPackageManager>extract(activity.get().getPackageManager())
                .setSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT, true);
        return provider;
    }

    public static final class WindowSettingsProvider extends ContentProvider {
        ConfigStore committed;
        int reads;
        public boolean onCreate() { committed = new ConfigStore(getContext()); return true; }
        public Bundle call(String method, String arg, Bundle input) {
            assertEquals("result_window_settings", method);
            assertNull(arg);
            assertTrue(input.isEmpty());
            reads++;
            Bundle reply = new Bundle();
            reply.putString("settings", committed.getResultWindowSettings().toJson());
            return reply;
        }
        public Cursor query(Uri uri, String[] p, String s, String[] a, String o) { return null; }
        public String getType(Uri uri) { return null; }
        public Uri insert(Uri uri, ContentValues values) { return null; }
        public int delete(Uri uri, String s, String[] a) { return 0; }
        public int update(Uri uri, ContentValues values, String s, String[] a) { return 0; }
    }

    @Test @Config(shadows = FrameworkResultReceiverShadow.class)
    public void aNewCardTapSupersedesAnEarlierThawAndOpensTheLatestBrowserTargetOnce() {
        Shadow.<ShadowUserManager>extract(activity.get().getSystemService(UserManager.class)).setUserForeground(true);
        ComponentName component = registerLinkHandler();
        Object model = new Object();
        List<ResultReceiver> replies = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        HostResultWindowHooks.bindCard(card, clicked -> {
            Intent continued = HostResultWindowHooks.continuedTarget(card.getContext(), model);
            if (continued != null) {
                targets.add(continued.getDataString());
                return;
            }
            Bundle outbound = new Bundle();
            assertTrue(HostResultWindowHooks.addThawReceiver(card.getContext(), outbound));
            replies.add((ResultReceiver) outbound.get("recognition_card_receiver"));
            assertTrue(HostResultWindowHooks.takeThawReply(card.getContext(),
                    pendingThaw(component, "https://example.org/card" + replies.size())));
            assertNull(HostResultWindowHooks.finalResult(card.getContext(), model, null));
        }, model, settings(false), active::get, ignored -> {});

        touch(false, MotionEvent.ACTION_UP);
        touch(false, MotionEvent.ACTION_UP);
        assertTrue(targets.isEmpty());
        assertEquals(2, replies.size());

        reply(replies.get(0), component, "https://example.org/card1");
        reply(replies.get(1), component, "https://example.org/card2");
        reply(replies.get(1), component, "https://example.org/card2");
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
        assertEquals(List.of("https://example.org/card2"), targets);
    }

    @Test @Config(shadows = FrameworkResultReceiverShadow.class)
    public void thawContinuesTheFreeformGestureOnceWithThePresetFromThatGesture() {
        Shadow.<ShadowUserManager>extract(activity.get().getSystemService(UserManager.class)).setUserForeground(true);
        WindowSettingsProvider provider = enableFreeform();
        ComponentName component = registerLinkHandler();
        String url = "https://example.org/frozen";
        Object model = new Object();
        List<ResultReceiver> replies = new ArrayList<>();
        List<Bundle> submitted = new ArrayList<>();
        HostResultWindowHooks.bindCard(card, clicked -> {
            Intent continued = HostResultWindowHooks.continuedTarget(clicked.getContext(), model);
            if (continued != null) {
                assertTrue(targetIntent(component, url).filterEquals(continued));
                assertTrue(recordWindowOptions(continued, submitted));
                return;
            }
            Bundle outbound = new Bundle();
            assertTrue(HostResultWindowHooks.addThawReceiver(clicked.getContext(), outbound));
            replies.add((ResultReceiver) outbound.get("recognition_card_receiver"));
            assertTrue(HostResultWindowHooks.takeThawReply(clicked.getContext(), pendingThaw(component, url)));
            assertNull(HostResultWindowHooks.finalResult(clicked.getContext(), model, null));
        }, model, settings(false), active::get, ignored -> {});

        savePreset(provider, 1540, 2416, 245, 180);
        touch(true, MotionEvent.ACTION_UP);
        assertTrue(submitted.isEmpty());
        assertEquals(1, replies.size());
        assertEquals(1, provider.reads);

        savePreset(provider, 720, 1812, 0, 1388);
        reply(replies.get(0), component, url);
        reply(replies.get(0), component, url);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
        assertEquals(1, submitted.size());
        assertEquals(1, provider.reads);
        Rect original = submitted.get(0).getParcelable("android:activity.launchBounds");
        assertEquals(new Rect(245, 180, 1785, 2596), original);

        touch(true, MotionEvent.ACTION_UP);
        reply(replies.get(1), component, url);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
        assertEquals(2, submitted.size());
        assertEquals(2, provider.reads);
        Rect latest = submitted.get(1).getParcelable("android:activity.launchBounds");
        assertEquals(new Rect(0, 1388, 720, 3200), latest);
    }

    private ComponentName registerLinkHandler() {
        return registerLinkHandler(new ComponentName("org.mozilla.firefox", "org.mozilla.firefox.Open"));
    }

    private ComponentName registerLinkHandler(ComponentName component) {
        var packages = Shadow.<ShadowPackageManager>extract(activity.get().getPackageManager());
        var info = packages.addActivityIfNotPresent(component);
        info.exported = true;
        info.enabled = true;
        IntentFilter filter = new IntentFilter(Intent.ACTION_VIEW);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        filter.addDataScheme("https");
        packages.addIntentFilterForActivity(component, filter);
        return component;
    }

    private static Intent targetIntent(ComponentName component, String url) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setComponent(component).setPackage(component.getPackageName());
    }

    private static Bundle pendingThaw(ComponentName component, String url) {
        Bundle pending = new Bundle();
        pending.putBoolean("card_thaw_pending", true);
        pending.putParcelable("card_target", targetIntent(component, url));
        return pending;
    }

    private static void reply(ResultReceiver receiver, ComponentName component, String url) {
        Bundle data = new Bundle();
        data.putParcelable("target", targetIntent(component, url));
        receiver.send(1, data);
    }

    private void bind(boolean swapped) {
        assertTrue(ResultCardGestures.bind(card, normal, view -> opens.add("window"),
                settings(swapped), active::get));
    }

    private static ResultWindowSettings settings(boolean swapped) {
        return new ResultWindowSettings(swapped);
    }

    private void touch(boolean hold, int terminal) {
        long down = SystemClock.uptimeMillis();
        dispatch(down, MotionEvent.ACTION_DOWN);
        if (hold) waitForLongPress();
        dispatch(down, terminal);
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idle();
    }

    private static void waitForLongPress() {
        Shadow.<ShadowLooper>extract(Looper.getMainLooper()).idleFor(Duration.ofMillis(ViewConfiguration.getLongPressTimeout() + 1));
    }

    private void dispatch(long down, int action) {
        MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 60, 60, 0);
        try {
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue(card.dispatchTouchEvent(event));
        } finally { event.recycle(); }
    }
}
