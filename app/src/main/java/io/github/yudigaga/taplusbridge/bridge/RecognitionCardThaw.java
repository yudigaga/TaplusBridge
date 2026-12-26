package io.github.yudigaga.taplusbridge.bridge;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Bundle;
import android.os.ResultReceiver;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import io.github.yudigaga.taplusbridge.thaw.ThawEngine;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

final class RecognitionCardThaw {
    static final String RECEIVER = "recognition_card_receiver";
    static final String UNAVAILABLE = "card_thaw_unavailable";

    @FunctionalInterface interface Enable {
        boolean run(Context context, String target, ThawEngine.Mode mode, BooleanSupplier current, long attempt);
    }

    private record Handler(ComponentName component, int uid) {}
    private record Job(Context context, Bundle request, String targetPackage, Intent target,
                       Handler handler, ResultReceiver receiver, int hostUid, long attempt) {}

    private final Executor executor;
    private final Enable enable;
    private volatile Job latest;
    private Thread runner;
    private boolean scheduled;
    private long requestNumber;

    RecognitionCardThaw() {
        this(Executors.newSingleThreadExecutor(work -> {
            Thread thread = new Thread(work, "TaplusBridge-card-thaw");
            thread.setDaemon(true);
            return thread;
        }), ThawEngine::thawRecognitionCard);
    }

    RecognitionCardThaw(Executor executor, Enable enable) {
        this.executor = executor;
        this.enable = enable;
    }

    synchronized long begin() {
        latest = null;
        if (runner != null && runner != Thread.currentThread()) runner.interrupt();
        return ++requestNumber;
    }

    static String policyDenial(Context context, String source) {
        ConfigStore config = new ConfigStore(context);
        if (!config.recognitionEnabled()) return "recognition_disabled";
        var scope = config.sourceScope();
        return (source == null ? !scope.managed : scope.allows(source)) ? null : "source_denied";
    }

    Bundle prepare(Context context, Bundle request, LaunchPlanner.Plan plan, ResultReceiver receiver, int hostUid, long number) {
        String pkg = plan.targetPackage();
        long attempt = request.getLong(CardThawTrace.ATTEMPT);
        boolean eligible = ThawEngine.isRecognitionCardUserDisabled(context, pkg);
        CardThawTrace.reportState(attempt, "eligibility", eligible ? "accepted" : "rejected", context, pkg);
        if (!eligible) return unavailable();
        Handler handler = resolve(context, plan, true);
        if (handler == null) {
            CardThawTrace.report(attempt, "prepare", "handler_unavailable");
            return unavailable();
        }
        Bundle snapshot = new Bundle(request);
        snapshot.remove(RECEIVER);
        Intent target = new Intent(plan.target());
        Job job = new Job(context, snapshot, pkg, target, handler, receiver, hostUid, attempt);
        Bundle pending = new Bundle();
        pending.putBoolean("card_thaw_pending", true);
        pending.putParcelable("card_target", new Intent(target).setComponent(handler.component()));
        if (enqueue(job, number)) return pending;
        CardThawTrace.report(attempt, "prepare", "not_queued");
        return unavailable();
    }

    private synchronized boolean enqueue(Job job, long number) {
        if (number != requestNumber) return false;
        latest = job;
        if (scheduled) return true;
        scheduled = true;
        var lease = ModuleProcessLifecycle.acquire();
        try {
            executor.execute(() -> drain(lease));
            return true;
        } catch (RuntimeException unavailable) {
            latest = null;
            scheduled = false;
            lease.close();
            return false;
        }
    }

    private void drain(ModuleProcessLifecycle.Lease lease) {
        try (lease) {
            while (true) {
                Job job;
                synchronized (this) {
                    Thread.interrupted();
                    job = latest;
                    if (job == null) {
                        runner = null;
                        scheduled = false;
                        return;
                    }
                    runner = Thread.currentThread();
                }
                Intent target = complete(job);
                synchronized (this) {
                    if (latest != job) {
                        CardThawTrace.report(job.attempt(), "worker", "superseded");
                        continue;
                    }
                    latest = null;
                    Bundle data = new Bundle();
                    if (target != null) data.putParcelable("target", target);
                    try { job.receiver().send(target == null ? 0 : 1, data); }
                    catch (RuntimeException receiverUnavailable) {
                        CardThawTrace.report(job.attempt(), "worker", "receiver_unavailable");
                    }
                }
            }
        }
    }

    private Intent complete(Job job) {
        try {
            LaunchPlanner.Plan before = currentPlan(job);
            if (before == null || !job.handler().equals(resolve(job.context(), before, true))) {
                CardThawTrace.report(job.attempt(), "target", "changed_before_enable");
                return null;
            }
            ConfigStore config = new ConfigStore(job.context());
            ThawEngine.Mode mode = config.mode();
            if (!enable.run(job.context(), job.targetPackage(), mode, () -> {
                LaunchPlanner.Plan current = currentPlan(job);
                return current != null && mode == config.mode() && job.handler().equals(resolve(job.context(), current, true));
            }, job.attempt())) return null;
            LaunchPlanner.Plan after = currentPlan(job);
            boolean ready = after != null && job.handler().equals(resolve(job.context(), after, false));
            CardThawTrace.reportState(job.attempt(), "target", ready ? "ready" : "changed_after_enable",
                    job.context(), job.targetPackage());
            if (!ready) return null;
            return new Intent(job.target()).setComponent(job.handler().component())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        } catch (RuntimeException unavailable) {
            CardThawTrace.report(job.attempt(), "worker", "error");
            return null;
        }
    }

    private LaunchPlanner.Plan currentPlan(Job job) {
        if (latest != job || Thread.currentThread().isInterrupted()) return null;
        Context context = job.context();
        if (policyDenial(context, job.request().getString("source")) != null) return null;
        try {
            PackageInfo host = context.getPackageManager().getPackageInfo(BridgeContract.HOST_PACKAGE, 0);
            if (host.applicationInfo == null || host.applicationInfo.uid != job.hostUid()
                    || !HostPolicy.supportedVersion(host.versionName, host.getLongVersionCode())) return null;
        } catch (PackageManager.NameNotFoundException missing) { return null; }
        LaunchPlanner.Plan plan = LaunchPlanner.plan(context, job.request());
        return plan != null && job.targetPackage().equals(plan.targetPackage()) && job.target().filterEquals(plan.target())
                ? plan : null;
    }

    private static Handler resolve(Context context, LaunchPlanner.Plan plan, boolean includeDisabled) {
        PackageManager pm = context.getPackageManager();
        String pkg = plan.targetPackage();
        int flags = includeDisabled ? PackageManager.MATCH_DISABLED_COMPONENTS : 0;
        try {
            ApplicationInfo app = pm.getApplicationInfo(pkg, flags);
            if (app.uid / 100000 != 0 || (app.flags & ApplicationInfo.FLAG_INSTALLED) == 0
                    || (app.flags & ApplicationInfo.FLAG_SUSPENDED) != 0 || !includeDisabled && !app.enabled) return null;
            Intent target = plan.target();
            if (Intent.ACTION_MAIN.equals(target.getAction())) {
                for (ResolveInfo candidate : pm.queryIntentActivities(target, flags)) {
                    Handler handler = handler(pm, pkg, app.uid, candidate);
                    if (handler != null) return handler;
                }
                return null;
            }
            return handler(pm, pkg, app.uid, pm.resolveActivity(target, flags | PackageManager.MATCH_DEFAULT_ONLY));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return null; }
    }

    private static Handler handler(PackageManager pm, String pkg, int uid, ResolveInfo candidate) {
        ActivityInfo activity = candidate == null ? null : candidate.activityInfo;
        if (activity == null || !pkg.equals(activity.packageName) || activity.name == null || !activity.exported
                || activity.applicationInfo == null || activity.applicationInfo.uid != uid
                || activity.permission != null && pm.checkPermission(activity.permission, BridgeContract.HOST_PACKAGE)
                    != PackageManager.PERMISSION_GRANTED) return null;
        ComponentName component = new ComponentName(pkg, activity.name);
        int state = pm.getComponentEnabledSetting(component);
        return state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                || state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && activity.enabled ? new Handler(component, uid) : null;
    }

    private static Bundle unavailable() {
        Bundle result = new Bundle();
        result.putString("reason", UNAVAILABLE);
        return result;
    }
}
