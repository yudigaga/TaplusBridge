package io.github.yudigaga.taplusbridge.bridge;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import android.os.UserManager;
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.thaw.ThawEngine;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.shadows.ShadowUserManager;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class RecognitionCardThawAndroidTest extends BridgeRobolectricFixture {
    private static final String OTHER = "com.example.other";
    private final int hostUid = Process.myUid() + 1;
    private final ArrayDeque<Runnable> work = new ArrayDeque<>();

    @Before @SuppressWarnings("deprecation") public void installHost() {
        ShadowUserManager user = Shadow.extract(context.getSystemService(UserManager.class));
        user.setUserForeground(true);
        PackageInfo host = new PackageInfo();
        host.packageName = BridgeContract.HOST_PACKAGE;
        host.versionCode = 40013;
        host.versionName = "4.1.3";
        host.applicationInfo = new ApplicationInfo();
        host.applicationInfo.packageName = host.packageName;
        host.applicationInfo.flags = ApplicationInfo.FLAG_INSTALLED;
        host.applicationInfo.uid = hostUid;
        host.applicationInfo.enabled = true;
        shadowPm().installPackage(host);
    }

    @Test public void userDisabledReaderReturnsApprovedPlanThenOpensSameEnabledComponentOnce() {
        Bundle request = frozenLauncher(NATIVE);
        request.remove("source");
        Reply reply = new Reply();
        var thaw = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, attempt) -> {
            assertEquals(NATIVE, pkg);
            assertTrue(stillCurrent.getAsBoolean());
            enabledLauncher(pkg);
            return true;
        });
        LaunchPlanner.Plan original = LaunchPlanner.plan(context, request);
        Bundle pending = thaw.prepare(context, request, original, reply, hostUid, thaw.begin());
        assertTrue(pending.getBoolean("card_thaw_pending"));
        Intent approved = pending.getParcelable("card_target");
        assertEquals(entry(NATIVE), approved.getComponent());
        assertTrue(original.target().filterEquals(new Intent(approved).setComponent(null)));
        assertEquals(List.of(), reply.codes);
        work.remove().run();
        assertEquals(List.of(1), reply.codes);
        assertEquals(java.util.Set.of("target"), reply.result.keySet());
        Intent target = reply.result.getParcelable("target");
        assertEquals(NATIVE, target.getPackage());
        assertEquals(entry(NATIVE), target.getComponent());
        assertTrue(approved.filterEquals(target));
    }

    @Test public void failedThawFinishesOnceWithoutTargetOrAnotherJob() {
        Bundle request = frozenLauncher(NATIVE);
        Reply reply = new Reply();
        var thaw = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, attempt) -> false);
        assertTrue(thaw.prepare(context, request, LaunchPlanner.plan(context, request), reply, hostUid, thaw.begin())
                .getBoolean("card_thaw_pending"));
        work.remove().run();
        assertEquals(List.of(0), reply.codes);
        assertTrue(reply.result.isEmpty());
        assertTrue(work.isEmpty());
    }

    @Test public void missingShizukuServiceLeavesReaderDisabledAndReturnsNoTarget() throws Exception {
        config.setMode(ThawEngine.Mode.SHIZUKU);
        assertFalse(ThawEngine.shizukuGranted());
        Bundle request = frozenLauncher(NATIVE);
        long attempt = 78;
        request.putLong(CardThawTrace.ATTEMPT, attempt);
        Reply reply = new Reply();
        var thaw = new RecognitionCardThaw(work::add, ThawEngine::thawRecognitionCard);
        assertTrue(thaw.prepare(context, request, LaunchPlanner.plan(context, request), reply, hostUid, thaw.begin())
                .getBoolean("card_thaw_pending"));

        FutureTask<Void> worker = new FutureTask<>(work.remove(), null);
        new Thread(worker).start();
        worker.get(5, TimeUnit.SECONDS);

        assertEquals(List.of(0), reply.codes);
        assertTrue(reply.result.isEmpty());
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                context.getPackageManager().getApplicationEnabledSetting(NATIVE));
        assertTrue(ShadowLog.getLogsForTag("TaplusBridge").stream().anyMatch(entry -> entry.msg.equals(
                "card_thaw attempt=78 stage=command outcome=failed completed=false exit=-1")));
    }

    @Test public void changedRuleAfterEnableDoesNotReleaseTheOldTarget() {
        Bundle request = web("https://route.example/article");
        RuleRepository rules = new RuleRepository(context);
        rules.replaceManualRules(List.of(linkRule(NATIVE)));
        installFrozen(NATIVE);
        Intent route = LaunchPlanner.plan(context, request).target();
        registerEntry(route);
        install(OTHER, true, true);
        Reply reply = new Reply();
        var thaw = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, attempt) -> {
            install(pkg, true, true);
            registerEntry(route);
            rules.replaceManualRules(List.of(linkRule(OTHER)));
            assertEquals(OTHER, LaunchPlanner.plan(context, request).targetPackage());
            return true;
        });
        assertTrue(thaw.prepare(context, request, LaunchPlanner.plan(context, request), reply, hostUid, thaw.begin())
                .getBoolean("card_thaw_pending"));
        work.remove().run();
        assertEquals(List.of(0), reply.codes);
        assertTrue(reply.result.isEmpty());
    }

    @Test public void aNewCardSupersedesThePreviousTargetEvenDuringEnable() {
        Bundle first = frozenLauncher(NATIVE);
        Bundle second = frozenLauncher(OTHER);
        Reply old = new Reply();
        Reply current = new Reply();
        List<String> operations = new ArrayList<>();
        RecognitionCardThaw[] coordinator = new RecognitionCardThaw[1];
        coordinator[0] = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, attempt) -> {
            operations.add(pkg);
            if (NATIVE.equals(pkg)) {
                Bundle queued = coordinator[0].prepare(context, second, LaunchPlanner.plan(context, second), current, hostUid,
                        coordinator[0].begin());
                assertTrue(queued.getBoolean("card_thaw_pending"));
                assertFalse(stillCurrent.getAsBoolean());
            }
            enabledLauncher(pkg);
            return true;
        });
        coordinator[0].prepare(context, first, LaunchPlanner.plan(context, first), old, hostUid, coordinator[0].begin());
        work.remove().run();
        assertEquals(List.of(NATIVE, OTHER), operations);
        assertEquals(List.of(), old.codes);
        assertEquals(List.of(1), current.codes);
        assertEquals(entry(OTHER), ((Intent) current.result.getParcelable("target")).getComponent());
        assertTrue(work.isEmpty());
    }

    @Test public void devicePolicyRejectsFrozenCardBeforeQueuingWork() {
        Bundle request = frozenLauncher(NATIVE);
        ShadowUserManager user = Shadow.extract(context.getSystemService(UserManager.class));
        user.setUserRestriction(Process.myUserHandle(), UserManager.DISALLOW_APPS_CONTROL, true);
        var thaw = new RecognitionCardThaw(work::add, (ctx, pkg, mode, stillCurrent, attempt) -> {
            fail("device policy forbids app control");
            return false;
        });
        Bundle reply = thaw.prepare(context, request, LaunchPlanner.plan(context, request), new Reply(), hostUid, thaw.begin());
        assertEquals("card_thaw_unavailable", reply.getString("reason"));
        assertTrue(work.isEmpty());
    }

    private Bundle frozenLauncher(String pkg) {
        installFrozen(pkg);
        registerEntry(launcher(pkg));
        return nativeRequest(launcher(pkg));
    }

    private void installFrozen(String pkg) {
        install(pkg, true, false);
        context.getPackageManager().setApplicationEnabledSetting(pkg,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER, 0);
    }

    private void enabledLauncher(String pkg) {
        install(pkg, true, true);
        context.getPackageManager().setApplicationEnabledSetting(pkg, PackageManager.COMPONENT_ENABLED_STATE_ENABLED, 0);
        registerEntry(launcher(pkg));
    }

    private void registerEntry(Intent target) {
        String pkg = target.getPackage();
        ResolveInfo handler = new ResolveInfo();
        handler.isDefault = true;
        handler.activityInfo = new ActivityInfo();
        handler.activityInfo.packageName = pkg;
        handler.activityInfo.name = entry(pkg).getClassName();
        handler.activityInfo.enabled = true;
        handler.activityInfo.exported = true;
        try {
            handler.activityInfo.applicationInfo = context.getPackageManager().getApplicationInfo(pkg,
                    PackageManager.MATCH_DISABLED_COMPONENTS);
        } catch (PackageManager.NameNotFoundException e) { throw new AssertionError(e); }
        shadowPm().setResolveInfosForIntent(target, List.of(handler));
    }

    private static LinkRuleEntry linkRule(String target) {
        return new LinkRuleEntry("*", "route.example", target, LinkRuleEntry.SOURCE_MANUAL,
                LinkRuleEntry.CONVERSION_NONE, "");
    }

    private static Intent launcher(String pkg) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg);
    }

    private static ComponentName entry(String pkg) { return new ComponentName(pkg, pkg + ".Entry"); }
    private ShadowPackageManager shadowPm() { return Shadow.extract(context.getPackageManager()); }

    private static final class Reply extends ResultReceiver {
        final List<Integer> codes = new ArrayList<>();
        Bundle result;
        Reply() { super(null); }
        @Override protected void onReceiveResult(int code, Bundle data) { codes.add(code); result = data; }
    }
}
