package io.github.yudigaga.taplusbridge.hook;

import static org.junit.Assert.*;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.AsyncTask;
import android.os.Bundle;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.ArrayDeque;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowContentResolver;
import org.robolectric.shadows.ShadowLooper;

/** Exercises the live drag boundary with the current policy, task owner, and exact native pick. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class RecognitionDragReadinessAndroidTest {
    private static final long EPOCH = 7;
    private static final String URL = "https://example.com/first";
    private static final String SECOND_URL = "https://example.org/second";
    private RecognitionHooks hooks;
    private HostRecognitionEnhancer enhancer;
    private RecognitionEpochs origins;
    private PolicyProvider provider;
    private final ArrayDeque<Runnable> checks = new ArrayDeque<>();
    private String source = "com.example.source";
    private final Object service = new Object(), result = new Object();

    @Before public void setup() throws Exception {
        FakeHost.context = RuntimeEnvironment.getApplication();
        provider = Robolectric.buildContentProvider(PolicyProvider.class).create(BridgeContract.AUTHORITY).get();
        ShadowContentResolver.registerProviderInternal(BridgeContract.AUTHORITY, provider);
        enhancer = new HostRecognitionEnhancer(Model.class);
        hooks = new RecognitionHooks(null, () -> source, enhancer,
                FakeHost.class.getDeclaredMethod("application"), FakeHost.class.getDeclaredMethod("publish", ArrayList.class),
                checks::add);
        field(RecognitionHooks.class, "active").setBoolean(hooks, true);
        field(RecognitionHooks.class, "epoch").setLong(hooks, EPOCH);
        field(RecognitionHooks.class, "dragPick").set(hooks, new RecognitionHooks.DragPick(EPOCH, service, result, 1000));
        field(RecognitionHooks.class, "recommendationTask").set(hooks, FakeHost.class.getDeclaredField("task"));
        origins = (RecognitionEpochs) field(RecognitionHooks.class, "origins").get(hooks);
        recommendationFrom(EPOCH);
    }

    @After public void resetHost() {
        FakeHost.context = null;
        FakeHost.task = null;
        FakeHost.publications = 0;
    }

    @Test public void multipleCurrentLinksAreReadyWhileTheOnlineRecommendationIsStillPending() {
        enhancer.captureText(URL + "\n" + SECOND_URL, "assist");
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertEquals(AsyncTask.Status.PENDING, FakeHost.task.getStatus());
        assertFalse("Captured current-pick URLs must be usable before unrelated online recommendations finish", snapshot.waiting());
        assertEquals(List.of(URL, SECOND_URL), snapshot.links());
        enhancer.clear();
        assertEquals(List.of(URL, SECOND_URL), snapshot.links());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.links().add("https://example.net/later"));
    }

    @Test public void onlyInvalidCapturedEntriesStillWaitForTheCurrentOnlineRecommendation() throws Exception {
        // Inject malformed capture data to exercise the final validation boundary rather than the extractor.
        capturedEntries().addAll(List.of("javascript:alert(1)", "https://example.com/%0Ahidden"));
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertTrue(snapshot.links().isEmpty());
        assertTrue("Rejected URLs cannot count as an actionable result", snapshot.waiting());
    }

    @Test public void noCapturedLinkStillWaitsForTheCurrentOnlineRecommendation() {
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertTrue(snapshot.links().isEmpty());
        assertTrue(snapshot.waiting());
    }

    @Test public void currentStructuredCardAlreadyHasALinkEvenWithoutVisibleAddressText() throws Exception {
        String[] links = {URL + "?ref=A%2FB"};
        assertTrue(ScopeStructuredEvidence.deliver(result, links, () ->
                enhancer.replaceStructuredPreview(ScopeStructuredEvidence.take(result))));
        assertFalse(hooks.nativeUrlAvailable(service, new Object()));
        assertTrue(hooks.nativeUrlAvailable(service, result));
        enhancer.clear();
        assertFalse(hooks.nativeUrlAvailable(service, result));
    }

    @Test public void anotherServiceResultEpochOrInactivePickCannotBorrowCapturedLinks() throws Exception {
        enhancer.captureText(URL, "assist");
        assertNull(hooks.dragSnapshot(new Object(), result, EPOCH));
        assertNull(hooks.dragSnapshot(service, new Object(), EPOCH));
        assertNull(hooks.dragSnapshot(service, result, EPOCH - 1));
        assertEquals(List.of(URL), hooks.dragSnapshot(service, result, -1).links());
        field(RecognitionHooks.class, "active").setBoolean(hooks, false);
        assertNull(hooks.dragSnapshot(service, result, EPOCH));
    }

    @Test public void anOldRecommendationTaskCannotHoldTheCurrentDrag() {
        recommendationFrom(EPOCH - 1);
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertTrue(snapshot.links().isEmpty());
        assertFalse(snapshot.waiting());
    }

    @Test public void disabledOnlineRecommendationsNeverHoldAnEmptyDrag() {
        provider.serverEnabled = false;
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertTrue(snapshot.links().isEmpty());
        assertFalse(snapshot.waiting());
    }

    @Test public void aFinishedOnlineRecommendationReleasesAnEmptyDrag() {
        FakeHost.task.executeOnExecutor(Runnable::run);
        ShadowLooper.idleMainLooper();
        assertEquals(AsyncTask.Status.FINISHED, FakeHost.task.getStatus());
        RecognitionHooks.DragSnapshot snapshot = hooks.dragSnapshot(service, result, EPOCH);
        assertNotNull(snapshot);
        assertTrue(snapshot.links().isEmpty());
        assertFalse(snapshot.waiting());
    }

    private AutoProbeReadiness nativePick(long at) throws Exception {
        source = "com.tencent.mm";
        field(RecognitionHooks.class, "pickService").set(hooks, service);
        field(RecognitionHooks.class, "probeGeometry").setBoolean(hooks, true);
        field(RecognitionHooks.class, "lastPickAt").setLong(hooks, at);
        field(RecognitionHooks.class, "dragPick").set(hooks, new RecognitionHooks.DragPick(EPOCH, service, result, at));
        field(RecognitionHooks.class, "supportedHost").set(hooks, Boolean.TRUE);
        AutoProbeReadiness state = (AutoProbeReadiness) field(RecognitionHooks.class, "autoProbe").get(hooks);
        state.reset(EPOCH);
        return state;
    }

    private void answerAvailability() throws Exception {
        assertEquals(1, checks.size());
        FutureTask<Void> task = new FutureTask<>(checks.remove(), null);
        new Thread(task).start();
        task.get(5, TimeUnit.SECONDS);
        assertFalse(provider.availableOnMain);
    }

    @Test public void repeatedSegmentCallbacksShareOneBackgroundCheckAndLateLinksPreventProbe() throws Exception {
        AutoProbeReadiness state = nativePick(1);
        for (int i = 0; i < 20; i++) hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertEquals(0, provider.availability);
        answerAvailability();
        assertEquals(1, provider.availability);
        enhancer.captureText(URL, "ocr");
        ShadowLooper.idleMainLooper();
        assertFalse(state.current(EPOCH));
        assertEquals(0, provider.arms);
        System.out.println("autoProbe callbacks=20 checks=" + provider.availability
                + " main=" + provider.availableOnMain + " arms=" + provider.arms);
    }

    @Test public void replacedNativeResultCannotUseAnEarlierAvailabilityResponse() throws Exception {
        AutoProbeReadiness state = nativePick(1);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        answerAvailability();
        field(RecognitionHooks.class, "dragPick").set(hooks, new RecognitionHooks.DragPick(EPOCH, service, new Object(), 1));
        ShadowLooper.idleMainLooper();
        assertTrue(state.ready(EPOCH));
        assertEquals(0, provider.arms);
    }

    @Test public void changedSourceCannotUseAnEarlierAvailabilityResponse() throws Exception {
        AutoProbeReadiness state = nativePick(1);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        answerAvailability();
        source = "com.tencent.mobileqq";
        ShadowLooper.idleMainLooper();
        assertTrue(state.ready(EPOCH));
        assertEquals(0, provider.arms);
    }

    @Test public void recognitionDelayKeepsOneWakeupAndRechecksPermissionBeforeClaim() throws Exception {
        long now = android.os.SystemClock.elapsedRealtime();
        AutoProbeReadiness state = nativePick(now);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        answerAvailability();
        ShadowLooper.idleMainLooper();
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper(499, TimeUnit.MILLISECONDS);
        assertTrue(checks.isEmpty());
        assertTrue(state.ready(EPOCH));
        assertEquals(0, provider.arms);
        provider.enabled = false;
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS);
        answerAvailability();
        ShadowLooper.idleMainLooper();
        assertTrue(state.ready(EPOCH));
        assertEquals(0, provider.arms);
    }

    @Test public void completedCheckClaimsOnlyOnMainWhenReadinessStillHolds() throws Exception {
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
        AutoProbeReadiness state = nativePick(1);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        answerAvailability();
        assertTrue(state.ready(EPOCH));
        ShadowLooper.idleMainLooper();
        assertTrue(state.current(EPOCH));
        assertEquals(1, provider.arms);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertTrue(checks.isEmpty());
        assertEquals(1, provider.arms);
    }

    @Test public void pendingRecommendationAndRecognitionOnlyPicksCannotQueueProbe() throws Exception {
        AutoProbeReadiness state = nativePick(1);
        long task = state.recommendationStarted(EPOCH);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertTrue(checks.isEmpty());
        assertTrue(state.recommendationFinished(EPOCH, task));
        field(RecognitionHooks.class, "recognitionOnlyEpoch").setLong(hooks, EPOCH);
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertTrue(checks.isEmpty());
        assertEquals(0, provider.availability);
    }

    @Test public void textCanPublishAtRecognitionDeadlineWhileRecommendationIsPendingAndOcrAddsLater() throws Exception {
        AutoProbeReadiness state = nativePick(android.os.SystemClock.elapsedRealtime());
        state.recommendationStarted(EPOCH);
        enhancer.captureText(URL, "native");
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertEquals(0, provider.availability);
        answerAvailability();
        ShadowLooper.idleMainLooper(499, TimeUnit.MILLISECONDS);
        assertEquals(0, FakeHost.publications);
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS);
        assertEquals(1, FakeHost.publications);
        assertEquals(List.of(URL), hooks.dragSnapshot(service, result, EPOCH).links());
        enhancer.captureText(SECOND_URL, "ocr");
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        assertEquals(2, FakeHost.publications);
        assertEquals(List.of(URL, SECOND_URL), hooks.dragSnapshot(service, result, EPOCH).links());
        assertEquals(1, provider.availability);
        assertEquals(0, provider.arms);
    }

    @Test public void delayedPublicationCannotCrossNativePicks() throws Exception {
        nativePick(1);
        enhancer.captureText(URL, "assist");
        hooks.segmentComplete(FakeHost.context);
        ShadowLooper.idleMainLooper();
        answerAvailability();
        field(RecognitionHooks.class, "dragPick").set(hooks, new RecognitionHooks.DragPick(EPOCH, service, new Object(), 1));
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
        assertEquals(0, FakeHost.publications);
        assertTrue(checks.isEmpty());
    }

    private void recommendationFrom(long taskEpoch) {
        FakeHost.task = new FakeTask();
        origins.reset(taskEpoch);
        assertTrue(origins.bind(FakeHost.task, taskEpoch));
        origins.reset(EPOCH);
    }

    @SuppressWarnings("unchecked") private Set<String> capturedEntries() throws Exception {
        return (Set<String>) field(HostRecognitionEnhancer.class, "links").get(enhancer);
    }

    private static Field field(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    public static final class FakeHost {
        static Context context;
        static int publications;
        public static FakeTask task;
        public static Context application() { return context; }
        public static void publish(ArrayList<?> cards) { publications++; }
    }

    @SuppressWarnings("deprecation") public static final class FakeTask extends AsyncTask<Void, Void, String> {
        @Override protected String doInBackground(Void... ignored) { return ""; }
    }

    public static final class Model { public String title, cat, detailUrl, packageName, intent, sourceIcon; }

    public static final class PolicyProvider extends ContentProvider {
        boolean serverEnabled = true;
        int availability, arms;
        boolean enabled = true, availableOnMain;
        public boolean onCreate() { return true; }
        public Bundle call(String method, String arg, Bundle input) {
            if ("capture_available".equals(method)) {
                availability++;
                availableOnMain |= android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
                Bundle response = new Bundle();
                response.putBoolean("enabled", enabled);
                response.putInt("recognition_delay", 500);
                return response;
            }
            if ("probe_arm".equals(method)) { arms++; return Bundle.EMPTY; }
            if (!RecognitionChannels.KEY.equals(method)) return null;
            Bundle response = new Bundle();
            response.putBoolean("active", true);
            response.putString("identity", "a".repeat(64));
            response.putString("channels", RecognitionChannels.defaults().with(Channel.SERVER, serverEnabled).toJson());
            return response;
        }
        public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
        public String getType(Uri u) { return null; }
        public Uri insert(Uri u, ContentValues v) { return null; }
        public int delete(Uri u, String s, String[] a) { return 0; }
        public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
    }
}
