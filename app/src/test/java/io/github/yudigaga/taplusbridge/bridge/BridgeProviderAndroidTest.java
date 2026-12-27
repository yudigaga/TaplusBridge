package io.github.yudigaga.taplusbridge.bridge;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.UserManager;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.QueryCleanup;
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings;
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.selection.SelectionTargets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowUserManager;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class BridgeProviderAndroidTest extends BridgeRobolectricFixture {
    private BridgeProvider provider;
    private int hostUid;

    @Before
    public void attachProvider() {
        provider = Robolectric.buildContentProvider(BridgeProvider.class).create(BridgeContract.AUTHORITY).get();
        hostUid = Process.myUid() + 1;
        install(BILI, true, true);
        installHost(40013, "4.1.3");
    }

    @SuppressWarnings("deprecation")
    private void installHost(int versionCode, String versionName) {
        PackageInfo info = new PackageInfo();
        info.packageName = BridgeContract.HOST_PACKAGE;
        info.versionCode = versionCode;
        info.versionName = versionName;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = BridgeContract.HOST_PACKAGE;
        info.applicationInfo.uid = hostUid;
        info.applicationInfo.enabled = true;
        info.applicationInfo.flags = ApplicationInfo.FLAG_INSTALLED;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager())).installPackage(info);
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager())).setPackagesForUid(hostUid, BridgeContract.HOST_PACKAGE);
    }

    @After
    public void resetBinderIdentity() {
        ShadowBinder.setCallingUid(Process.myUid());
    }

    @Test
    public void verifiedHostUidAndVersionCanPrepareSingleUseTicket() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle response = provider.call(BridgeContract.PREPARE, null, web("https://b23.tv/abc123"));
        String token = response.getString("token");
        assertNotNull(token);
        assertNotNull(BridgeProvider.consume(context, token));
        assertNull(BridgeProvider.consume(context, token));
    }

    @Test public void changedCleanupInvalidatesAlreadyIssuedHostAndDragRequests() {
        ShadowBinder.setCallingUid(hostUid);
        String url = "https://b23.tv/abc123?campaign=test";
        String token = provider.call(BridgeContract.PREPARE, null, web(url)).getString("token");
        assertNotNull(token);
        Bundle drag = web(url);
        drag.putBoolean("ephemeral", true);
        String transientToken = BridgeProvider.issueDrag(context, drag);
        assertNotNull(transientToken);
        new ConfigStore(context).setQueryCleanup(io.github.yudigaga.taplusbridge.config.QueryCleanup
                .fromEditor(true, "b23.tv campaign"));
        for (String issued : java.util.List.of(token, transientToken)) {
            Bundle previous = BridgeProvider.consume(context, issued);
            LaunchPlanner.PlanningResult rejected = LaunchPlanner.planWithReason(context, previous);
            assertNull(rejected.plan());
            assertEquals("configuration_changed", rejected.reason());
            assertNull(BridgeProvider.consume(context, issued));
        }
        String next = provider.call(BridgeContract.PREPARE, null, web(url)).getString("token");
        assertNotNull(LaunchPlanner.plan(context, BridgeProvider.consume(context, next)));
    }

    @Test public void allowedSourceReadsToolbarTargetsThroughItsOwnAuthenticatedEndpoint() {
        new ConfigStore(context).setEnabled(true);
        int sourceUid = hostUid + 1;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager()))
                .setPackagesForUid(sourceUid, "example.source");
        ShadowBinder.setCallingUid(sourceUid);
        Bundle request = new Bundle(); request.putString("source", "example.source");
        assertTrue(provider.call("selection_actions", null, request).getBoolean("enabled"));
        assertTrue(provider.call("selection_actions", "unexpected", request).isEmpty());
        Bundle extra = new Bundle(request); extra.putString("text", "private selected text");
        assertTrue(provider.call("selection_actions", null, extra).isEmpty());
        ShadowBinder.setCallingUid(sourceUid + 1);
        assertTrue(provider.call("selection_actions", null, request).isEmpty());
    }

    @Test public void toolbarUsesOnlyRuleDigestsAndHonorsCleanupSwitch() {
        ConfigStore config = new ConfigStore(context);
        config.setEnabled(true);
        selectBrowser();
        int sourceUid = hostUid + 1;
        ShadowPackageManager packages = Shadow.extract(context.getPackageManager());
        packages.setPackagesForUid(sourceUid, "example.source");
        ShadowBinder.setCallingUid(sourceUid);
        Bundle request = new Bundle(); request.putString("source", "example.source");
        config.setQueryCleanup(QueryCleanup.fromEditor(true, "private.example custom_id trace"));
        Bundle response = provider.call("selection_actions", null, request);
        assertEquals(Set.of("enabled", "browser_configured", "translation_configured",
                "browser_package", "browser_title", "browser_icon", "browser_cleanup"), response.keySet());
        assertEquals(64, response.getByteArray("browser_cleanup").length);
        SelectionTargets targets = SelectionTargets.parse(response);
        String url = "https://private.example/p?custom_id=1&keep=%2B&trace=2#f";
        assertEquals("https://private.example/p?keep=%2B#f", targets.browserIntent(url).getDataString());
        String signed = url.replace("#f", "&sig=abc#f");
        assertEquals(signed, targets.browserIntent(signed).getDataString());
        String other = url.replace("private.example", "other.example");
        assertEquals(other, targets.browserIntent(other).getDataString());
        config.setQueryCleanup(QueryCleanup.disabled());
        Bundle disabled = provider.call("selection_actions", null, request);
        assertFalse(disabled.containsKey("browser_cleanup"));
        assertEquals(url, SelectionTargets.parse(disabled).browserIntent(url).getDataString());
    }

    @Test public void updatedHostCanResolveAndPrepareSingleUseTicket() {
        installHost(50015, "5.1.5");
        ShadowBinder.setCallingUid(hostUid);
        Bundle request = web("https://b23.tv/abc123");
        assertEquals(BILI, provider.call("resolve", null, request).getString("target"));
        String token = provider.call(BridgeContract.PREPARE, null, request).getString("token");
        assertNotNull(token);
        assertNotNull(BridgeProvider.consume(context, token));
        assertNull(BridgeProvider.consume(context, token));
    }

    @Test public void mixedOrUninspectedUpdatedHostVersionsAreDeclined() {
        ShadowBinder.setCallingUid(hostUid);
        int[] codes = {40013, 50015, 50016, 50015};
        String[] names = {"5.1.5", "4.1.3", "5.1.5", "5.1.6"};
        for (int i = 0; i < codes.length; i++) {
            installHost(codes[i], names[i]);
            assertEquals("unsupported_host", provider.call(BridgeContract.PREPARE, null,
                    web("https://b23.tv/abc123")).getString("reason"));
        }
    }

    @Test public void onlyVerifiedHostCanReadSavedSourceScopeAndCannotReplaceIt() {
        var policy = io.github.yudigaga.taplusbridge.config.SourceScopePolicy.of(
                io.github.yudigaga.taplusbridge.config.SourceScopePolicy.Mode.WHITELIST,
                java.util.Set.of("com.example.blocked"), java.util.Set.of("com.example.allowed"));
        assertTrue(config.saveSourceScope(policy.mode, policy.blacklist, policy.whitelist));
        installHost(50015, "5.1.5"); ShadowBinder.setCallingUid(hostUid);
        Bundle forged = new Bundle(); forged.putString("policy", "untrusted");
        assertEquals(policy.encode(), provider.call("source_scope", null, forged).getString("policy"));
        assertEquals(policy.encode(), config.sourceScope().encode());
        ShadowBinder.setCallingUid(Process.myUid());
        assertNull(provider.call("source_scope", null, null).getString("policy"));
        ShadowBinder.setCallingUid(hostUid); installHost(50016, "5.1.6");
        assertEquals("unsupported_host", provider.call("source_scope", null, null).getString("reason"));
    }

    @Test public void recognitionChannelsAreHostOnlyAndReturnTheDurableChoiceWithoutAcceptingCallerOverrides()throws Exception {
        String channels="{\"native\":true,\"assist\":false,\"ocr\":false,\"server\":true,\"segment\":true,\"clipboard\":false}";
        context.getSharedPreferences("config",0).edit().putString("recognition_channels",channels).commit();
        ShadowBinder.setCallingUid(hostUid);
        Bundle forged=new Bundle();forged.putString("channels","{}");
        Bundle response=provider.call("recognition_channels",null,forged);
        assertNotNull(response.getString("channels"));
        assertFalse(new org.json.JSONObject(response.getString("channels")).getBoolean("assist"));
        assertTrue(response.getBoolean("active"));
        assertEquals(io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot.parse(
                io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot.from(context)).identity,response.getString("identity"));
        config.setRecognitionEnabled(false);
        assertFalse(provider.call("recognition_channels",null,null).getBoolean("active",true));
        ShadowBinder.setCallingUid(Process.myUid());
        assertNull(provider.call("recognition_channels",null,null).getString("channels"));
        ShadowBinder.setCallingUid(hostUid);installHost(50016,"5.1.6");
        assertEquals("unsupported_host",provider.call("recognition_channels",null,null).getString("reason"));
    }

    @Test
    public void unrelatedLocalAppCannotPrepareTicketEvenWithValidRequest() {
        int attackerUid = hostUid + 1;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager())).setPackagesForUid(attackerUid, "com.example.unrelated");
        ShadowBinder.setCallingUid(attackerUid);
        assertNull(provider.call(BridgeContract.PREPARE, null, web("https://b23.tv/abc123")).getString("token"));
    }

    @Test public void resultWindowSettingsReturnOnlyTheSavedGesture() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle initial = provider.call("result_window_settings", null, Bundle.EMPTY);
        assertEquals(java.util.Set.of("settings"), initial.keySet());
        assertEquals(ResultWindowSettings.defaults(), ResultWindowSettings.parse(initial.getString("settings")));

        ResultWindowSettings saved = new ResultWindowSettings(true);
        config.setResultWindowSettings(saved);
        Bundle current = provider.call("result_window_settings", null, new Bundle());
        assertEquals(java.util.Set.of("settings"), current.keySet());
        assertEquals("{\"swapGestures\":true}", current.getString("settings"));
    }

    @Test public void resultWindowSettingsAcceptOnlyAnEmptyRequestAndRespectRecognitionSwitches() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle forged = new Bundle();
        forged.putString("settings", "{\"swapGestures\":true}");
        assertTrue(provider.call("result_window_settings", null, forged).isEmpty());
        assertTrue(provider.call("result_window_settings", "unexpected", Bundle.EMPTY).isEmpty());
        assertTrue(provider.call("result_window_settings", null, null).isEmpty());
        assertEquals(ResultWindowSettings.defaults(), config.getResultWindowSettings());

        config.setRecognitionEnabled(false);
        assertTrue(provider.call("result_window_settings", null, Bundle.EMPTY).isEmpty());
        config.setRecognitionEnabled(true);
        config.setEnabled(false);
        assertTrue(provider.call("result_window_settings", null, Bundle.EMPTY).isEmpty());
    }

    @Test public void resultWindowSettingsRequireAHostInTheSameUserOnASupportedVersion() {
        ShadowBinder.setCallingUid(Process.myUid());
        assertTrue(provider.call("result_window_settings", null, Bundle.EMPTY).isEmpty());
        int foreign = hostUid + 100_000;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager())).setPackagesForUid(foreign, BridgeContract.HOST_PACKAGE);
        ShadowBinder.setCallingUid(foreign);
        assertTrue(provider.call("result_window_settings", null, Bundle.EMPTY).isEmpty());

        ShadowBinder.setCallingUid(hostUid);
        installHost(50016, "5.1.6");
        Bundle unsupported = provider.call("result_window_settings", null, Bundle.EMPTY);
        assertEquals("unsupported_host", unsupported.getString("reason"));
        assertFalse(unsupported.containsKey("settings"));
    }

    @Test public void lensConfigIsIndependentAndCanBeDisabledWithoutChangingLinkRouting() {
        ShadowBinder.setCallingUid(hostUid);
        assertTrue(provider.call("lens_config", null, null).getBoolean("enabled"));
        config.setEnabled(false); config.setRecognitionEnabled(false);
        assertTrue(provider.call("lens_config", null, null).getBoolean("enabled"));
        config.setLensEnabled(false);
        assertFalse(provider.call("lens_config", null, null).getBoolean("enabled", true));
        assertFalse(new ConfigStore(context).lensEnabled());
    }

    @Test public void lensWorkerCanReadCurrentPreferenceFromMainProcess() {
        ShadowBinder.setCallingUid(Process.myUid());
        config.setLensEnabled(false);
        assertFalse(provider.call("lens_config", null, null).getBoolean("enabled", true));
        config.setLensEnabled(true);
        assertTrue(provider.call("lens_config", null, null).getBoolean("enabled"));
    }

    @Test public void lensConfigRejectsForeignUserAndUnknownHostVersion() {
        ShadowBinder.setCallingUid(hostUid + 100_000);
        assertFalse(provider.call("lens_config", null, null).containsKey("enabled"));
        ShadowBinder.setCallingUid(hostUid);
        installHost(50016, "5.1.6");
        assertEquals("unsupported_host", provider.call("lens_config", null, null).getString("reason"));
    }

    @Test public void lensConfigRejectsUnrelatedLocalApplication() {
        int other = hostUid + 2;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager()))
                .setPackagesForUid(other, "com.example.other");
        ShadowBinder.setCallingUid(other);
        assertFalse(provider.call("lens_config", null, null).containsKey("enabled"));
    }

    @Test
    public void sameHostPackageInAnotherProfileCannotPrepareTicket() {
        int otherUserUid = hostUid + 100_000;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager())).setPackagesForUid(otherUserUid, BridgeContract.HOST_PACKAGE);
        ShadowBinder.setCallingUid(otherUserUid);
        assertNull(provider.call(BridgeContract.PREPARE, null, web("https://b23.tv/abc123")).getString("token"));
    }

    @Test
    public void unsupportedHostVersionIsDeclined() {
        installHost(40014, "4.1.4");
        ShadowBinder.setCallingUid(hostUid);
        assertNull(provider.call(BridgeContract.PREPARE, null, web("https://b23.tv/abc123")).getString("token"));
    }

    @Test
    public void invalidMethodOrNoPlanNeverIssuesTicket() {
        ShadowBinder.setCallingUid(hostUid);
        assertNull(provider.call("unrelated", null, web("https://b23.tv/abc123")).getString("token"));
        assertNull(provider.call(BridgeContract.PREPARE, null, null).getString("token"));
        config.setEnabled(false);
        assertNull(provider.call(BridgeContract.PREPARE, null, web("https://b23.tv/abc123")).getString("token"));
    }

    @Test public void onlyTheFrameworkCanReportAnEmptyAssistSelection() {
        var event = io.github.yudigaga.taplusbridge.recognition.RecognitionReport.event(
                android.os.SystemClock.elapsedRealtime(), io.github.yudigaga.taplusbridge.recognition.RecognitionReport.ASSIST,
                0, io.github.yudigaga.taplusbridge.recognition.RecognitionReport.GAP);
        ShadowBinder.setCallingUid(hostUid);
        provider.call("assist_diagnostic", null, event);
        assertFalse(io.github.yudigaga.taplusbridge.recognition.RecognitionReport.describe(context).contains("相邻卡片"));
        ShadowBinder.setCallingUid(1000);
        provider.call("assist_diagnostic", null, event);
        assertTrue(io.github.yudigaga.taplusbridge.recognition.RecognitionReport.describe(context).contains("相邻卡片"));
    }

    @Test public void previewReturnsActualTargetLabelWithoutIssuingLaunchTicket() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle preview = provider.call("resolve", null, web("https://b23.tv/abc123"));
        assertEquals(BILI, preview.getString("target"));
        assertNotNull(preview.getString("title"));
        assertFalse(preview.containsKey("token"));
        config.setRecognitionEnabled(false);
        Bundle local = web("https://b23.tv/abc123"); local.putBoolean("local_recognition", true);
        assertEquals("recognition_disabled", provider.call("resolve", null, local).getString("reason"));
        assertEquals(BILI, provider.call("resolve", null, web("https://b23.tv/abc123")).getString("target"));
    }

    @Test public void readyResolvableTargetReturnsDirectIntentAndFrozenOneKeepsTicket() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle request = web("https://b23.tv/abc123");
        Intent target = LaunchPlanner.plan(context, request).target();
        ResolveInfo handler = new ResolveInfo(); handler.activityInfo = new ActivityInfo();
        handler.activityInfo.packageName = BILI; handler.activityInfo.name = BILI + ".OpenActivity";
        handler.activityInfo.applicationInfo = new ApplicationInfo();
        handler.activityInfo.applicationInfo.enabled = true; handler.activityInfo.exported = true;
        org.robolectric.shadows.ShadowPackageManager pm = org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.addResolveInfoForIntent(target, handler);
        Bundle direct = provider.call(BridgeContract.PREPARE, null, request);
        Intent launch = direct.getParcelable("direct");
        assertNotNull(launch); assertEquals(BILI, launch.getPackage());
        assertFalse(direct.containsKey("token"));
        install(BILI, true, false);
        Bundle frozen = provider.call(BridgeContract.PREPARE, null, request);
        assertNull(frozen.getParcelable("direct")); assertNotNull(frozen.getString("token"));
    }

    @Test public void cardEndpointRejectsMismatchedHostUidClipboardBatchAndWrongCallbackType() {
        Bundle request = web("https://b23.tv/abc123");
        request.putParcelable("recognition_card_receiver", new ResultReceiver(null));
        int other = hostUid + 2;
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.setPackagesForUid(other, BridgeContract.HOST_PACKAGE);
        ShadowBinder.setCallingUid(other);
        assertEquals("invalid_request", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
        ShadowBinder.setCallingUid(hostUid);
        request.putBoolean("clipboard", true);
        assertEquals("recognition_disabled", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
        String source = request.getString("source");
        request.remove("source");
        assertEquals("invalid_request", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
        request.remove("clipboard");
        request.putString("source", source);
        request.putStringArrayList(io.github.yudigaga.taplusbridge.recognition.BatchLinks.LINKS_KEY,
                new java.util.ArrayList<>(java.util.List.of("https://b23.tv/abc123")));
        assertEquals("invalid_request", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
        request.remove(io.github.yudigaga.taplusbridge.recognition.BatchLinks.LINKS_KEY);
        request.putString("recognition_card_receiver", "wrong type");
        assertEquals("invalid_request", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
    }

    @Test public void readyCardStillReturnsDirectAndIneligibleFrozenCardNeverIssuesTicket() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle request = web("https://b23.tv/abc123");
        request.putParcelable("recognition_card_receiver", new ResultReceiver(null));
        ResolveInfo handler = actionHandler(BILI, "Reader");
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.addResolveInfoForIntent(LaunchPlanner.plan(context, request).target(), handler);
        assertNotNull(provider.call(BridgeContract.PREPARE, null, request).getParcelable("direct"));
        install(BILI, true, false);
        Bundle response = provider.call(BridgeContract.PREPARE, null, request);
        assertEquals("card_thaw_unavailable", response.getString("reason"));
        assertFalse(response.containsKey("direct"));
        assertFalse(response.containsKey("token"));
    }

    @Test public void userDisabledWebCardWaitsForEnableAndReturnsTheSamePinnedActivityOnce() {
        Shadow.<ShadowUserManager>extract(context.getSystemService(UserManager.class)).setUserForeground(true);
        ShadowBinder.setCallingUid(hostUid);
        String url = "https://reader.test/reel?key=fixture-private-value";
        new RuleRepository(context).replaceManualRules(List.of(new LinkRuleEntry("*", "reader.test", NATIVE,
                LinkRuleEntry.SOURCE_MANUAL, LinkRuleEntry.CONVERSION_NONE, "")));
        Intent route = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(NATIVE);
        ComponentName entry = new ComponentName(NATIVE, NATIVE + ".Entry");
        PackageManager packages = context.getPackageManager();
        ShadowPackageManager shadowPackages = Shadow.extract(packages);
        shadowPackages.setResolveInfosForIntent(route, List.of(actionHandler(NATIVE, "Reader")));
        var work = new ArrayDeque<Runnable>();
        long attempt = 724_104L;
        var thaw = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, traceAttempt) -> {
            assertEquals(NATIVE, pkg);
            assertEquals(attempt, traceAttempt);
            assertTrue(stillCurrent.getAsBoolean());
            assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, packages.getApplicationEnabledSetting(pkg));
            shadowPackages.setResolveInfosForIntent(route, List.of(actionHandler(pkg, "Reader")));
            packages.setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0);
            return true;
        });
        ReflectionHelpers.setField(provider, "cardThaw", thaw);

        List<Integer> codes = new ArrayList<>();
        List<Bundle> callbacks = new ArrayList<>();
        Bundle request = web(url);
        request.putBoolean("ephemeral", true);
        request.putBoolean("local_recognition", true);
        request.putParcelable("recognition_card_receiver", new ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                codes.add(code);
                callbacks.add(data);
            }
        });
        Bundle enabled = provider.call(BridgeContract.PREPARE, null, request);
        assertTrue(route.filterEquals(enabled.getParcelable("direct", Intent.class)));
        assertFalse(enabled.getBoolean("card_thaw_pending"));
        assertTrue(work.isEmpty());
        assertTrue(callbacks.isEmpty());

        install(NATIVE, true, false);
        packages.setApplicationEnabledSetting(NATIVE, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0);
        request.putLong("recognition_card_attempt", attempt);
        Bundle pending = provider.call(BridgeContract.PREPARE, null, request);
        assertTrue(pending.getBoolean("card_thaw_pending"));
        assertFalse(pending.containsKey("direct"));
        assertFalse(pending.containsKey("token"));
        Intent approved = pending.getParcelable("card_target", Intent.class);
        assertNotNull(approved);
        assertTrue(new Intent(route).setComponent(entry).filterEquals(approved));
        assertTrue(callbacks.isEmpty());
        assertEquals(1, work.size());

        work.remove().run();
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, packages.getApplicationEnabledSetting(NATIVE));
        assertEquals(List.of(1), codes);
        assertEquals(1, callbacks.size());
        assertEquals(Set.of("target"), callbacks.get(0).keySet());
        assertTrue(approved.filterEquals(callbacks.get(0).getParcelable("target", Intent.class)));
        assertTrue(work.isEmpty());

        String tracePrefix = "card_thaw attempt=" + attempt;
        List<String> trace = ShadowLog.getLogsForTag("TaplusBridge").stream().map(log -> log.msg)
                .filter(message -> message.startsWith(tracePrefix + " ")).toList();
        assertTrue(trace.contains(tracePrefix + " stage=eligibility outcome=accepted observed_setting=3"));
        assertTrue(trace.contains(tracePrefix + " stage=target outcome=ready observed_setting=1"));
        assertTrue(trace.stream().noneMatch(message -> message.contains("reader.test")
                || message.contains("fixture-private-value")));
    }

    @Test public void managedSourceScopeDeniesThawWithUnknownSourceWhileDirectKeepsExistingRouting() {
        ShadowBinder.setCallingUid(hostUid);
        assertTrue(config.saveSourceScope(io.github.yudigaga.taplusbridge.config.SourceScopePolicy.Mode.BLACKLIST,
                java.util.List.of(), java.util.List.of()));
        Bundle request = web("https://b23.tv/abc123");
        request.remove("source");
        request.putParcelable("recognition_card_receiver", new ResultReceiver(null));
        assertEquals("source_denied", provider.call(BridgeContract.PREPARE, null, request).getString("reason"));
        ResolveInfo handler = actionHandler(BILI, "Reader");
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.addResolveInfoForIntent(LaunchPlanner.plan(context, request).target(), handler);
        assertNotNull(provider.call(BridgeContract.PREPARE, null, request).getParcelable("direct"));
    }

    @Test public void actionTargetRequiresVerifiedHostAndExactPresentationOnlyInput() {
        ShadowBinder.setCallingUid(hostUid);
        Bundle request = actionTarget("translate");
        Bundle response = provider.call("action_target", null, request);
        assertEquals(java.util.Set.of("configured", "available"), response.keySet());
        assertFalse(response.getBoolean("configured"));
        assertFalse(response.getBoolean("available"));
        request.putString("text", "private original");
        assertTrue(provider.call("action_target", null, request).isEmpty());
        assertTrue(provider.call("action_target", "extra", actionTarget("translate")).isEmpty());
        assertTrue(provider.call("action_target", null, actionTarget("unknown")).isEmpty());
        ShadowBinder.setCallingUid(Process.myUid());
        assertTrue(provider.call("action_target", null, actionTarget("translate")).isEmpty());
        int foreign = hostUid + 100_000;
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager()))
                .setPackagesForUid(foreign, BridgeContract.HOST_PACKAGE);
        ShadowBinder.setCallingUid(foreign);
        assertTrue(provider.call("action_target", null, actionTarget("translate")).isEmpty());
        ShadowBinder.setCallingUid(hostUid); installHost(50016, "5.1.6");
        assertEquals("unsupported_host", provider.call("action_target", null, actionTarget("translate")).getString("reason"));
    }

    @Test public void aiActionTargetOnlyExposesModulePresentationAndNeverCredentials() {
        new io.github.yudigaga.taplusbridge.translation.TranslationStore(context).save(
                new io.github.yudigaga.taplusbridge.translation.TranslationSettings(
                        io.github.yudigaga.taplusbridge.translation.TranslationSettings.Mode.AI, "", "",
                        "https://private.example/v1/completions", "secret-key", "private-model", "中文", "private-prompt"));
        ShadowBinder.setCallingUid(hostUid);
        Bundle result = provider.call("action_target", null, actionTarget("translate"));
        assertTrue(result.getBoolean("configured")); assertTrue(result.getBoolean("available"));
        assertEquals(BridgeContract.APP_PACKAGE, result.getString("target"));
        assertEquals(java.util.Set.of("configured", "available", "target", "title", "icon"), result.keySet());
        android.graphics.Bitmap icon = result.getParcelable("icon");
        assertNotNull(icon); assertEquals(64, icon.getWidth()); assertEquals(64, icon.getHeight());
        assertFalse(result.toString().contains("secret-key"));
        assertFalse(result.toString().contains("private.example"));
        assertFalse(result.toString().contains("private-prompt"));
    }

    @Test public void selectedTranslationAppUsesItsPackageIconAndUnavailableTargetKeepsSelection() {
        ResolveInfo handler = actionHandler("com.example.translate", "Translate App");
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.addResolveInfoForIntent(new Intent(Intent.ACTION_SEND).setType("text/plain"), handler);
        pm.setApplicationIcon("com.example.translate", new android.graphics.drawable.ColorDrawable(android.graphics.Color.MAGENTA));
        pm.addActivityIcon(new android.content.ComponentName("com.example.translate", "com.example.translate.Entry"),
                new android.graphics.drawable.ColorDrawable(android.graphics.Color.GREEN));
        new io.github.yudigaga.taplusbridge.translation.TranslationStore(context).save(
                new io.github.yudigaga.taplusbridge.translation.TranslationSettings(
                        io.github.yudigaga.taplusbridge.translation.TranslationSettings.Mode.APP,
                        "com.example.translate/com.example.translate.Entry", Intent.ACTION_SEND, "", "", "", "中文", ""));
        ShadowBinder.setCallingUid(hostUid);
        Bundle result = provider.call("action_target", null, actionTarget("translate"));
        assertTrue(result.getBoolean("configured")); assertTrue(result.getBoolean("available"));
        assertEquals("com.example.translate", result.getString("target"));
        android.graphics.Bitmap icon = result.getParcelable("icon");
        assertNotNull(icon); assertEquals(64, icon.getWidth()); assertEquals(64, icon.getHeight());
        assertEquals("Use the actual app icon rather than the activity or stock translation icon", android.graphics.Color.MAGENTA, icon.getPixel(32, 32));
        context.getPackageManager().setComponentEnabledSetting(new android.content.ComponentName("com.example.translate", "com.example.translate.Entry"),
                android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED, 0);
        Bundle missing = provider.call("action_target", null, actionTarget("translate"));
        assertTrue(missing.getBoolean("configured")); assertFalse(missing.getBoolean("available"));
    }

    @Test public void translationPresentationUsesTheSameSourceScopeAsTheActualTranslationAction() {
        ResolveInfo handler = actionHandler("com.example.translate", "Translate App");
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        pm.addResolveInfoForIntent(new Intent(Intent.ACTION_SEND).setType("text/plain"), handler);
        new io.github.yudigaga.taplusbridge.translation.TranslationStore(context).save(
                new io.github.yudigaga.taplusbridge.translation.TranslationSettings(
                        io.github.yudigaga.taplusbridge.translation.TranslationSettings.Mode.APP,
                        "com.example.translate/com.example.translate.Entry", Intent.ACTION_SEND, "", "", "", "中文", ""));
        assertTrue(config.saveSourceScope(io.github.yudigaga.taplusbridge.config.SourceScopePolicy.Mode.WHITELIST,
                java.util.List.of(), java.util.List.of("com.example.allowed")));
        ShadowBinder.setCallingUid(hostUid);
        for (String source : new String[]{"com.example.allowed", "com.example.denied", null}) {
            Bundle presentationRequest = actionTarget("translate");
            Bundle translationRequest = new Bundle(); translationRequest.putString("text", "selected words");
            if (source != null) {
                presentationRequest.putString("source", source); translationRequest.putString("source", source);
            }
            Intent prepared = provider.call("translation_prepare", null, translationRequest).getParcelable("direct");
            Bundle presentation = provider.call("action_target", null, presentationRequest);
            boolean allowed = !"com.example.denied".equals(source);
            assertEquals("The saved APP selection must remain configured even for an excluded source", true, presentation.getBoolean("configured"));
            assertEquals(allowed, prepared != null);
            assertEquals("The icon must describe the same action that the click can prepare", prepared != null, presentation.getBoolean("available"));
            if (allowed) assertEquals("com.example.translate", presentation.getString("target"));
            else assertEquals(java.util.Set.of("configured", "available"), presentation.keySet());
        }
    }

    @Test public void actionTargetRejectsMalformedSourceAndUnknownFields() {
        ShadowBinder.setCallingUid(hostUid);
        for (Object source : new Object[]{"not a package", 7, null}) {
            Bundle request = actionTarget("translate");
            if (source instanceof String value) request.putString("source", value);
            else if (source instanceof Integer value) request.putInt("source", value);
            else request.putString("source", null);
            assertTrue(provider.call("action_target", null, request).isEmpty());
        }
        Bundle request = actionTarget("translate"); request.putString("source", "com.example.allowed");
        request.putString("endpoint", "https://private.example/api");
        assertTrue(provider.call("action_target", null, request).isEmpty());
    }

    @Test public void localPreviewSharesDisplayDataButKeepsDecisionsAndBrowserFallbackPerLink() {
        selectBrowser();
        Bundle query = new Bundle();
        query.putStringArrayList("links",new ArrayList<>(List.of("https://b23.tv/abc123", "https://ordinary.example/article",
                "https://b23.tv/xyz", "invalid", "https://b23.tv/abc123")));
        ShadowBinder.setCallingUid(hostUid);
        Bundle response = provider.call("resolve_batch", null, query);
        ArrayList<Bundle> rows = response.getParcelableArrayList("results");
        assertNotNull(rows); assertEquals(5, rows.size());
        assertEquals(BILI,rows.get(0).getString("target"));
        assertEquals("com.example.browser",rows.get(1).getString("target"));
        assertTrue(rows.get(1).getBoolean("browser_fallback"));
        assertFalse(rows.get(2).getBoolean("browser_fallback"));
        assertEquals("invalid_request",rows.get(3).getString("reason"));
        assertEquals(BILI,rows.get(4).getString("target"));
        assertEquals(Set.of(BILI,"com.example.browser"),response.getBundle("targets").keySet());
        assertNull(response.getString("token"));
        context.getSharedPreferences("taplus_bridge_browser",0).edit().clear().commit();
        query.putStringArrayList("known_targets", new ArrayList<>(List.of(BILI)));
        Bundle changed = provider.call("resolve_batch",null,query);
        rows = changed.getParcelableArrayList("results");
        assertEquals("no_match",rows.get(1).getString("reason"));
        assertEquals(BILI,rows.get(2).getString("target"));
        assertTrue(changed.getBundle("targets").isEmpty());
    }
    @org.robolectric.annotation.Implements(className = "android.app.ApplicationPackageManager")
    public static final class BrowserQueries extends org.robolectric.shadows.ShadowApplicationPackageManager {
        static int catalogs, icons;
        static final List<String> urls = new ArrayList<>();
        static ResolveInfo browser;

        @Override @org.robolectric.annotation.Implementation
        protected List<ResolveInfo> queryIntentActivities(Intent intent, int flags) {
            if (intent.getPackage() == null) catalogs++;
            return super.queryIntentActivities(intent, flags);
        }

        @Override @org.robolectric.annotation.Implementation
        protected ResolveInfo resolveActivity(Intent intent, int flags) {
            if (!"com.example.browser".equals(intent.getPackage())) return super.resolveActivity(intent, flags);
            urls.add(intent.getDataString());
            return intent.getDataString().endsWith("/blocked") ? null : browser;
        }

        @Override @org.robolectric.annotation.Implementation
        protected android.graphics.drawable.Drawable getApplicationIcon(ApplicationInfo app)
                throws PackageManager.NameNotFoundException {
            if ("com.example.browser".equals(app.packageName)) icons++;
            return super.getApplicationIcon(app);
        }
    }

    @Test @Config(shadows = BrowserQueries.class)
    public void browserPreviewEnumeratesOncePerPageAndChecksEveryUrl() {
        BrowserQueries.browser = actionHandler("com.example.browser", "My Browser");
        selectBrowser();
        ShadowBinder.setCallingUid(hostUid);
        BrowserQueries.urls.clear();
        BrowserQueries.catalogs = BrowserQueries.icons = 0;
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < 64; i++) urls.add("https://ordinary.example/" + i);
        Bundle request = new Bundle();
        ArrayList<String> known = new ArrayList<>();
        int pages = 0;
        for (int i = 0; i < urls.size(); i += BridgeContract.PREVIEW_LINKS) {
            request.putStringArrayList("links", new ArrayList<>(urls.subList(i, i + BridgeContract.PREVIEW_LINKS)));
            request.putStringArrayList("known_targets", known);
            Bundle result = provider.call(BridgeContract.RESOLVE_BATCH, null, request);
            ArrayList<Bundle> rows = result.getParcelableArrayList("results");
            assertNotNull(rows);
            assertEquals(BridgeContract.PREVIEW_LINKS, rows.size());
            for (Bundle row : rows) {
                assertTrue(row.getBoolean("browser_fallback"));
                assertEquals("com.example.browser", row.getString("target"));
            }
            Bundle display = result.getBundle("targets");
            assertNotNull(display);
            if (pages++ == 0) {
                assertNotNull(display.getBundle("com.example.browser").getParcelable("icon"));
                known.add("com.example.browser");
            } else assertTrue(display.isEmpty());
        }
        System.out.println("browserPreview pages=" + pages + " catalogs=" + BrowserQueries.catalogs
                + " resolutions=" + BrowserQueries.urls.size() + " icons=" + BrowserQueries.icons);
        assertEquals(urls, BrowserQueries.urls);
        assertEquals(1, BrowserQueries.icons);
        assertTrue("catalog queries=" + BrowserQueries.catalogs, BrowserQueries.catalogs <= 8);
        request.putStringArrayList("links", new ArrayList<>(List.of(urls.get(0), "https://ordinary.example/blocked")));
        ArrayList<Bundle> rows = provider.call(BridgeContract.RESOLVE_BATCH, null, request).getParcelableArrayList("results");
        assertEquals("com.example.browser", rows.get(0).getString("target"));
        assertEquals("browser_unavailable", rows.get(1).getString("reason"));
        assertTrue(new io.github.yudigaga.taplusbridge.browser.BrowserStore(context).save(""));
        rows = provider.call(BridgeContract.RESOLVE_BATCH, null, request).getParcelableArrayList("results");
        assertEquals("no_match", rows.get(0).getString("reason"));
    }

    @Test public void previewBatchRejectsExcessDataSpoofedRequestsAndUntrustedCallers() {
        Bundle query = new Bundle();
        query.putStringArrayList("links",new ArrayList<>(List.of("https://b23.tv/one","https://b23.tv/two")));
        ShadowBinder.setCallingUid(hostUid + 1);
        assertTrue(provider.call("resolve_batch",null,query).isEmpty());
        ShadowBinder.setCallingUid(hostUid);
        query.putString("explicit_target", BILI);
        assertEquals("invalid_request",provider.call("resolve_batch",null,query).getString("reason"));
        query.remove("explicit_target");
        query.putStringArrayList("links",new ArrayList<>(java.util.Collections.nCopies(17,"https://b23.tv/one")));
        assertEquals("invalid_request",provider.call("resolve_batch",null,query).getString("reason"));
        query.putStringArrayList("links",new ArrayList<>(java.util.Collections.nCopies(3,"https://b23.tv/" + "x".repeat(6000))));
        assertEquals("invalid_request",provider.call("resolve_batch",null,query).getString("reason"));
        query.putStringArrayList("links",new ArrayList<>(List.of("https://b23.tv/one","https://b23.tv/two")));
        new ConfigStore(context).setRecognitionEnabled(false);
        assertEquals("recognition_disabled",provider.call("resolve_batch",null,query).getString("reason"));
    }
    @Test public void selectedBrowserIsSharedByUnmatchedPreviewAndActualLaunchWhileRulesWin() {
        selectBrowser(); ShadowBinder.setCallingUid(hostUid);
        Bundle preview = provider.call("resolve", null, web("https://ordinary.example/article"));
        assertEquals("com.example.browser", preview.getString("target"));
        assertTrue(preview.getBoolean("browser_fallback"));
        Bundle prepared = provider.call(BridgeContract.PREPARE, null, web("https://ordinary.example/article"));
        Intent direct = prepared.getParcelable("direct"); assertNotNull(direct);
        assertEquals(preview.getString("target"), direct.getPackage());
        assertEquals("https://ordinary.example/article", direct.getDataString());
        Bundle presentation = provider.call("action_target", null, actionTarget("browser"));
        assertTrue(presentation.getBoolean("configured")); assertTrue(presentation.getBoolean("available"));
        assertEquals(preview.getString("target"), presentation.getString("target"));
        assertEquals(BILI, provider.call("resolve", null, web("https://b23.tv/abc123")).getString("target"));
    }

    @Test public void unavailableSelectedBrowserDeclinesWithoutSilentlyFallingBackToAnotherBrowser() {
        selectBrowser(); install("com.example.browser", true, false); ShadowBinder.setCallingUid(hostUid);
        Bundle result = provider.call(BridgeContract.PREPARE, null, web("https://ordinary.example/article"));
        assertEquals("browser_unavailable", result.getString("reason"));
        assertNull(result.getParcelable("direct")); assertNull(result.getString("token"));
        Bundle presentation = provider.call("action_target", null, actionTarget("browser"));
        assertTrue(presentation.getBoolean("configured")); assertFalse(presentation.getBoolean("available"));
    }

    @Test public void selectedBrowserDoesNotReplaceNativeLauncherOrNativeHttpAppRecommendation() {
        selectBrowser(); install(NATIVE, true, true); ShadowBinder.setCallingUid(hostUid);
        Bundle nativeLaunch = nativeRequest(new Intent(Intent.ACTION_MAIN).setPackage(NATIVE).addCategory(Intent.CATEGORY_LAUNCHER));
        assertEquals(NATIVE, provider.call("resolve", null, nativeLaunch).getString("target"));
        Bundle nativeHttp = web("https://ordinary.example/article");
        nativeHttp.putParcelable("candidate", new Intent(Intent.ACTION_VIEW, Uri.parse("https://ordinary.example/article")).setPackage(NATIVE));
        assertNull(provider.call("resolve", null, nativeHttp).getString("target"));
    }

    private Bundle actionTarget(String kind) { Bundle request = new Bundle(); request.putString("kind", kind); return request; }

    private ResolveInfo actionHandler(String target, String title) {
        install(target, true, true);
        ((org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager()))
                .setApplicationIcon(target, new android.graphics.drawable.ColorDrawable(android.graphics.Color.BLUE));
        ResolveInfo handler = new ResolveInfo(); handler.isDefault = true; handler.nonLocalizedLabel = title;
        handler.activityInfo = new ActivityInfo(); handler.activityInfo.packageName = target;
        handler.activityInfo.name = target + ".Entry"; handler.activityInfo.enabled = true; handler.activityInfo.exported = true;
        try { handler.activityInfo.applicationInfo = context.getPackageManager().getApplicationInfo(target, 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException impossible) { throw new AssertionError(impossible); }
        return handler;
    }

    private void selectBrowser() {
        ResolveInfo browser = actionHandler("com.example.browser", "My Browser");
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        browser.filter = new android.content.IntentFilter(Intent.ACTION_VIEW);
        browser.filter.addCategory(Intent.CATEGORY_DEFAULT); browser.filter.addCategory(Intent.CATEGORY_BROWSABLE);
        browser.filter.addDataScheme("https"); browser.filter.addDataScheme("http");
        for (String url : java.util.List.of("https://", "http://", "https://ordinary.example/article", "https://example.com", "https://example.com/")) {
            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            pm.addResolveInfoForIntent(probe, browser);
            pm.addResolveInfoForIntent(new Intent(probe).setPackage("com.example.browser"), browser);
            probe.addCategory(Intent.CATEGORY_BROWSABLE);
            pm.addResolveInfoForIntent(probe, browser);
            pm.addResolveInfoForIntent(new Intent(probe).setPackage("com.example.browser"), browser);
        }
        pm.addResolveInfoForIntent(Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_BROWSER), browser);
        context.getSharedPreferences("taplus_bridge_browser", android.content.Context.MODE_PRIVATE).edit()
                .putString("selected_package", "com.example.browser").commit();
    }
}
