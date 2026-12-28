package io.github.yudigaga.taplusbridge.bridge;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.ResultReceiver;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.capture.CaptureBroker;
import io.github.yudigaga.taplusbridge.capture.CaptureLease;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.recognition.BatchLinks;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;

public final class BridgeProvider extends ContentProvider {
    private final RecognitionCardThaw cardThaw = new RecognitionCardThaw();
    @Override public boolean onCreate() {
        IceRuleRouting.registerPackageInvalidationReceiver(getContext(), null);
        return true;
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        try (var work = ModuleProcessLifecycle.acquire()) { return dispatch(method, arg, extras); }
    }
    private Bundle dispatch(String method, String arg, Bundle extras) {
        Context context = getContext();
        if ("selection_actions".equals(method)) {
            if (context == null || arg != null) return Bundle.EMPTY;
            int callerUid = Binder.getCallingUid();
            long identity = Binder.clearCallingIdentity();
            try { return SourceSelectionTargets.read(context, callerUid, extras); }
            catch (RuntimeException unavailable) { return Bundle.EMPTY; }
            finally { Binder.restoreCallingIdentity(identity); }
        }
        if (context != null && "lens_config".equals(method) && Binder.getCallingUid() == Process.myUid()) {
            Bundle result = new Bundle(); result.putBoolean("enabled", new ConfigStore(context).lensEnabled()); return result;
        }
        if (context != null && "assist_diagnostic".equals(method) && Binder.getCallingUid() == 1000) {
            io.github.yudigaga.taplusbridge.recognition.RecognitionReport.save(context, extras);
            return Bundle.EMPTY;
        }
        if (context != null && ("capture_take".equals(method) || "capture_report".equals(method) || "probe_valid".equals(method)
                || ("probe_status".equals(method) && Binder.getCallingUid() == 1000))) {
            if (Binder.getCallingUid() != 1000) return Bundle.EMPTY;
            long identity = Binder.clearCallingIdentity();
            try {
                if ("probe_valid".equals(method)) {
                    Bundle result = new Bundle(); result.putBoolean("enabled", extras != null
                            && CaptureBroker.probeValid(context, extras.getString("nonce"), extras.getInt("user", -1))); return result;
                }
                if ("capture_take".equals(method)) return CaptureBroker.take(context, extras == null ? null : extras.getString("nonce"));
                if ("probe_status".equals(method)) {
                    Bundle result = new Bundle(); result.putBoolean("saved", CaptureBroker.recordProbeStatus(context, extras)); return result;
                }
                Bundle result = new Bundle(); result.putBoolean("saved", CaptureBroker.report(context, extras)); return result;
            } catch (RuntimeException malformedPayload) { return Bundle.EMPTY; }
            finally { Binder.restoreCallingIdentity(identity); }
        }
        if (context == null || (!BridgeContract.PREPARE.equals(method) && !"resolve".equals(method)
                && !BridgeContract.RESOLVE_BATCH.equals(method)
                && !"recognition_status".equals(method) && !"capture_available".equals(method)
                && !"capture_arm".equals(method) && !"probe_arm".equals(method) && !"probe_status".equals(method) && !"capture_cancel".equals(method)
                && !"source_scope".equals(method) && !"lens_config".equals(method)
                && !"recognition_channels".equals(method) && !"result_window_settings".equals(method)
                && !"translation_prepare".equals(method)
                && !"action_target".equals(method)
                && !"link_choice_prepare".equals(method) && !"link_tools_prepare".equals(method)
                && !"scene_image".equals(method)
                && !"drag_take".equals(method) && !"drag_complete".equals(method) && !"drag_import".equals(method))) return Bundle.EMPTY;
        int uid = Binder.getCallingUid();
        if (uid / 100000 != Process.myUid() / 100000) return Bundle.EMPTY;
        String[] callers = context.getPackageManager().getPackagesForUid(uid);
        if (callers == null || !Arrays.asList(callers).contains(BridgeContract.HOST_PACKAGE)) return Bundle.EMPTY;
        long identity = Binder.clearCallingIdentity();
        try {
            PackageInfo host = context.getPackageManager().getPackageInfo(BridgeContract.HOST_PACKAGE, 0);
            if (!HostPolicy.supportedVersion(host.versionName, host.getLongVersionCode())) return declined("unsupported_host");
            if ("scene_image".equals(method)) {
                if (uid / 100000 != 0 || host.applicationInfo == null || host.applicationInfo.uid != uid
                        || arg != null || extras == null) return Bundle.EMPTY;
                return io.github.yudigaga.taplusbridge.imaging.HostImageActivity.prepare(context, extras);
            }
            if ("result_window_settings".equals(method)) {
                if (arg != null || extras == null || !extras.isEmpty()) return Bundle.EMPTY;
                ConfigStore config = new ConfigStore(context);
                return ConfigStore.readCommitted(() -> {
                    if (!config.enabled() || !config.recognitionEnabled()) return Bundle.EMPTY;
                    Bundle result = new Bundle();
                    result.putString("settings", config.getResultWindowSettings().toJson());
                    return result;
                });
            }
            if ("action_target".equals(method)) {
                if (arg != null || extras == null || !java.util.Set.of("kind", "source").containsAll(extras.keySet())
                        || !(extras.get("kind") instanceof String kind)
                        || !("browser".equals(kind) || "translate".equals(kind))
                        || extras.containsKey("source") && (!(extras.get("source") instanceof String source)
                                || !HostPolicy.validPackage(source))) return Bundle.EMPTY;
                return ActionTargets.presentation(context, kind, extras.getString("source"));
            }
            if ("link_choice_prepare".equals(method) || "link_tools_prepare".equals(method)) {
                if ("link_tools_prepare".equals(method) && !new ConfigStore(context).linkToolsEnabled())
                    return declined("link_tools_disabled");
                boolean scene = "link_tools_prepare".equals(method) && extras != null && extras.containsKey("evidence");
                if (extras == null || !(extras.get("links") instanceof List<?> raw)
                        || (!scene && raw.isEmpty()) || raw.size() > io.github.yudigaga.taplusbridge.links.LinkChoiceRequests.MAX_LINKS
                        || !(extras.get("clipboard") instanceof Boolean clipboard)
                        || extras.containsKey("source") && extras.get("source") != null && !(extras.get("source") instanceof String)
                        || !(scene ? java.util.Set.of("links", "source", "clipboard","evidence")
                            : java.util.Set.of("links","source","clipboard")).containsAll(extras.keySet())) return Bundle.EMPTY;
                List<String> links = new ArrayList<>();
                for (Object value : raw) { if (!(value instanceof String link)) return Bundle.EMPTY; links.add(link); }
                Intent direct = scene ? io.github.yudigaga.taplusbridge.links.LinkChoiceRequests.prepareScene(
                        context, links, extras.getString("source"), clipboard, extras.getBundle("evidence"))
                        : io.github.yudigaga.taplusbridge.links.LinkChoiceRequests.prepare(context, links, extras.getString("source"), clipboard);
                if (direct == null) return Bundle.EMPTY;
                if ("link_tools_prepare".equals(method))
                    direct.setClass(context, io.github.yudigaga.taplusbridge.links.LinkToolsActivity.class);
                Bundle response = new Bundle(); response.putParcelable("direct", direct); return response;
            }
            if ("translation_prepare".equals(method)) {
                if (extras == null || !(extras.get("text") instanceof String text)
                        || extras.containsKey("source") && !(extras.get("source") instanceof String)) return Bundle.EMPTY;
                Intent direct = io.github.yudigaga.taplusbridge.translation.TranslationRequests.prepare(context, text, extras.getString("source"));
                if (direct == null) return Bundle.EMPTY;
                Bundle response = new Bundle(); response.putParcelable("direct", direct); return response;
            }
            if ("drag_import".equals(method)) return io.github.yudigaga.taplusbridge.drag.DragNativeImport.receive(context, extras);
            if ("drag_complete".equals(method)) {
                ConfigStore config = new ConfigStore(context);
                if (!config.enabled() || !config.getDragSettings().enabled || extras == null
                        || !(extras.get("token") instanceof String token)
                        || !(extras.get("text") instanceof String text) || text.length() > 128 * 1024)
                    return declined("invalid_request");
                Object rawLinks = extras.containsKey("links") ? extras.get("links") : List.of();
                if (!io.github.yudigaga.taplusbridge.drag.DragPayload.validRecognizedLinks(rawLinks))
                    return declined("invalid_request");
                List<String> links = new ArrayList<>();
                for (Object link : (List<?>) rawLinks) links.add((String) link);
                String ready = io.github.yudigaga.taplusbridge.drag.DragActionStore.complete(context, token, text, links);
                if (ready == null) return declined("drag_expired");
                Bundle response = new Bundle(); response.putString("token", ready); return response;
            }
            if ("drag_take".equals(method)) {
                ConfigStore config = new ConfigStore(context);
                if (!config.enabled() || !config.getDragSettings().enabled) return declined("disabled");
                Bundle payload=io.github.yudigaga.taplusbridge.drag.DragActionStore.take(context,
                        extras == null ? null : extras.getString("token"));
                if (payload != null && !config.sourceScope().allows(payload.getString("source"))) {
                    if (payload.get("fd") instanceof android.os.ParcelFileDescriptor fd) fd.close();
                    return declined("source_denied");
                }
                return payload == null ? declined("drag_expired") : payload;
            }
            if ("lens_config".equals(method)) {
                Bundle result = new Bundle(); result.putBoolean("enabled", new ConfigStore(context).lensEnabled()); return result;
            }
            if ("source_scope".equals(method)) {
                Bundle result = new Bundle(); result.putString("policy", new ConfigStore(context).sourceScope().encode()); return result;
            }
            if ("recognition_channels".equals(method)) {
                String source = extras == null ? null : extras.getString("source");
                return ConfigStore.readCommitted(() -> {
                    RuntimeSnapshot config = RuntimeSnapshot.current(context);
                    Bundle result = new Bundle();
                    result.putString("channels", config.channelsFor(source).toJson());
                    result.putString("identity", config.identity);
                    result.putBoolean("active", config.enabled && config.recognition);
                    result.putBoolean(ConfigStore.LINK_TOOLS_KEY, new ConfigStore(context).linkToolsEnabled());
                    return result;
                });
            }
            if ("probe_status".equals(method)) {
                Bundle result = new Bundle(); result.putBoolean("saved", CaptureBroker.recordProbeStatus(context, extras)); return result;
            }
            if ("capture_available".equals(method)) {
                String source = extras == null ? null : extras.getString("source");
                ConfigStore config = new ConfigStore(context);
                return ConfigStore.readCommitted(() -> {
                    var policies = config.appPolicies();
                    var scope = config.sourceScope();
                    Bundle result = new Bundle();
                    result.putBoolean("enabled", android.os.Build.VERSION.SDK_INT >= 33
                            && config.enabled() && config.captureEnabled() && config.recognitionEnabled()
                            && CaptureLease.allowedSource(source) && policies.linkProbeFor(source, scope, config.scopeLinkProbeEnabled()));
                    result.putInt("recognition_delay", policies.recognitionDelayFor(source, scope,
                            config.getDragSettings().recognitionDelayMillis));
                    return result;
                });
            }
            if ("probe_arm".equals(method)) {
                ConfigStore config = new ConfigStore(context);
                if (!config.recognitionEnabled()) return declined("recognition_disabled");
                if (extras == null || !config.linkProbeFor(extras.getString("source"))) return declined("disabled");
                return android.os.Build.VERSION.SDK_INT >= 33
                        ? CaptureBroker.armProbe(context, extras.getString("source")) : declined("unsupported_system");
            }
            if ("capture_arm".equals(method)) return android.os.Build.VERSION.SDK_INT >= 33
                    ? CaptureBroker.arm(context, extras == null ? null : extras.getString("source")) : declined("unsupported_system");
            if ("capture_cancel".equals(method)) {
                Bundle result = new Bundle(); result.putBoolean("cancelled", CaptureBroker.cancel(context, extras == null ? null : extras.getString("nonce"))); return result;
            }
            if ("recognition_status".equals(method)) {
                if (extras == null) return Bundle.EMPTY;
                io.github.yudigaga.taplusbridge.recognition.RecognitionReport.save(context, extras);
                return Bundle.EMPTY;
            }
            if (BridgeContract.RESOLVE_BATCH.equals(method)) return resolveBatch(context, arg, extras);
            if (extras != null && extras.getBoolean("local_recognition")
                    && !new ConfigStore(context).recognitionEnabled()) return declined("recognition_disabled");
            if (extras != null && extras.getBoolean("clipboard") && (extras.getString("source") != null
                    || !new ConfigStore(context).recognitionChannels().enabled(
                            io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel.CLIPBOARD))) return declined("recognition_disabled");
            // A host IPC cannot impersonate an explicit choice made in our own foreground UI.
            if (extras != null && extras.containsKey("explicit_target")) return declined("invalid_request");
            ResultReceiver cardReceiver = null;
            long cardRequest = 0;
            if (extras != null && extras.containsKey(RecognitionCardThaw.RECEIVER)) {
                if (!BridgeContract.PREPARE.equals(method) || arg != null || uid / 100000 != 0
                        || host.applicationInfo == null || host.applicationInfo.uid != uid
                        || extras.containsKey(BatchLinks.LINKS_KEY)
                        || extras.get("source") != null && !(extras.get("source") instanceof String)
                        || extras.containsKey("clipboard") && !Boolean.FALSE.equals(extras.get("clipboard")))
                    return declined("invalid_request");
                cardReceiver = cardReceiver(extras);
                if (cardReceiver == null) return declined("invalid_request");
                cardRequest = cardThaw.begin();
            }
            boolean ephemeral = extras != null && extras.getBoolean("ephemeral");
            if (ephemeral) {
                // Captured HTTP must match current rules, never a global choice or stale launcher.
                extras = new Bundle(extras); extras.remove("original"); extras.remove("candidate");
            }
            LaunchPlanner.PlanningResult planned = LaunchPlanner.planWithReason(context, extras);
            LaunchPlanner.Plan plan = planned.plan();
            if (plan == null) {
                Bundle browser = ActionTargets.browserFallback(context, method, extras, planned.reason());
                if (browser == null) return declined(planned.reason());
                if (browser.containsKey("direct")) recordRequest(context);
                return browser;
            }
            if ("resolve".equals(method)) return preview(context, plan.targetPackage());
            Intent direct = LaunchPlanner.directIfReady(context, plan);
            if (direct != null) {
                Bundle result = new Bundle(); result.putParcelable("direct", direct);
                recordRequest(context); return result;
            }
            if (cardReceiver != null) {
                String policyDenial = RecognitionCardThaw.policyDenial(context, extras.getString("source"));
                if (policyDenial != null) return declined(policyDenial);
                Bundle result = cardThaw.prepare(context, extras, plan, cardReceiver, uid, cardRequest);
                if (result.getBoolean("card_thaw_pending")) recordRequest(context);
                return result;
            }
            String token = issueRoute(context, extras);
            Bundle result = new Bundle();
            if (token != null) {
                result.putString("token", token);
                recordRequest(context);
            }
            return result;
        } catch (Exception e) { return declined("exception"); }
        finally { Binder.restoreCallingIdentity(identity); }
    }
    @SuppressWarnings("deprecation")
    private static ResultReceiver cardReceiver(Bundle request) {
        if (Build.VERSION.SDK_INT >= 33) return request.getParcelable(RecognitionCardThaw.RECEIVER, ResultReceiver.class);
        return request.get(RecognitionCardThaw.RECEIVER) instanceof ResultReceiver receiver ? receiver : null;
    }
    private static Bundle declined(String reason) {
        Bundle response = new Bundle(); response.putString("reason", reason); return response;
    }
    private static void recordRequest(Context context) {
        context.getSharedPreferences("status", Context.MODE_PRIVATE).edit()
                .putLong("last_request", System.currentTimeMillis()).apply();
    }
    @SuppressWarnings("deprecation")
    private static Bundle resolveBatch(Context context, String arg, Bundle query) {
        if (arg != null || query == null || !java.util.Set.of("links", "source", "clipboard", "known_targets").containsAll(query.keySet())
                || !(query.get("links") instanceof List<?> links) || links.isEmpty() || links.size() > BridgeContract.PREVIEW_LINKS
                || query.get("source") != null && (!(query.get("source") instanceof String source) || !HostPolicy.validPackage(source))
                || query.containsKey("clipboard") && !(query.get("clipboard") instanceof Boolean)) return declined("invalid_request");
        int chars = 0;
        for (Object item : links) if (!(item instanceof String url) || (chars += url.length()) > BridgeContract.PREVIEW_CHARS)
            return declined("invalid_request");
        java.util.Set<String> known = new java.util.HashSet<>();
        if (query.containsKey("known_targets")) {
            if (!(query.get("known_targets") instanceof List<?> names) || names.size() > io.github.yudigaga.taplusbridge.recognition.LinkExtractor.MAX_RESULTS) return declined("invalid_request");
            for (Object name : names) {
                if (!(name instanceof String target) || !HostPolicy.validTarget(target)) return declined("invalid_request");
                known.add(target);
            }
        }
        ConfigStore config = new ConfigStore(context);
        String source = query.getString("source");
        if (!config.recognitionEnabled() || query.getBoolean("clipboard") && (source != null || !config.recognitionChannels().enabled(
                io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel.CLIPBOARD))) return declined("recognition_disabled");
        if (source != null && !config.sourceScope().allows(source)) return declined("source_denied");
        boolean enabled = config.enabled(), nativeLinks = config.nativeEnabled(), handoff = config.cloudLinkHandoffEnabled();
        var rules = new RuleRepository(context).effectiveRules();
        var cleanup = config.queryCleanup();
        var browsers = new ActionTargets.BrowserBatch(context, cleanup);
        ArrayList<Bundle> results = new ArrayList<>();
        Bundle targets = new Bundle();
        for (Object item : links) {
            Bundle request = new Bundle(); request.putString("source", source); request.putString("url", (String) item);
            var decision = LaunchPlanner.planWithRules(context, request, enabled, nativeLinks, handoff, rules, cleanup);
            Bundle row = new Bundle();
            String name;
            if (decision.plan() != null) name = decision.plan().targetPackage();
            else {
                Bundle browser = ActionTargets.browserFallback(context, BridgeContract.RESOLVE_BATCH, request, decision.reason(), browsers);
                if (browser == null) { results.add(declined(decision.reason())); continue; }
                Intent direct = browser.getParcelable("direct");
                if (direct == null) { results.add(declined("browser_unavailable")); continue; }
                name = direct.getPackage();
                row.putBoolean("browser_fallback", true);
            }
            if (!known.contains(name) && !targets.containsKey(name)) {
                try { targets.putBundle(name, preview(context, name)); }
                catch (PackageManager.NameNotFoundException | RuntimeException missing) {
                    results.add(declined("target_missing")); continue;
                }
            }
            row.putString("target", name); results.add(row);
        }
        Bundle response = new Bundle();
        response.putBundle("targets", targets); response.putParcelableArrayList("results", results);
        return response;
    }
    private static Bundle preview(Context context, String target) throws PackageManager.NameNotFoundException {
        PackageManager pm = context.getPackageManager();
        ApplicationInfo app = pm.getApplicationInfo(target,
                PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES);
        Bundle result = new Bundle();
        result.putString("target", target);
        result.putString("title", pm.getApplicationLabel(app).toString());
        try {
            Drawable icon = pm.getApplicationIcon(app);
            Bitmap bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
            icon.setBounds(0, 0, 64, 64); icon.draw(new Canvas(bitmap));
            result.putParcelable("icon", bitmap);
        } catch (RuntimeException ignored) { }
        return result;
    }
    private static String issueRoute(Context context, Bundle request) {
        Bundle copy = new Bundle(request);
        copy.putString("route_identity", RuntimeSnapshot.current(context).identity);
        return copy.getBoolean("ephemeral") ? EphemeralTicketStore.issue(copy) : new TicketStore(context).issue(copy);
    }

    public static Bundle consume(Context context, String token) {
        Bundle request = token != null && token.startsWith("p_")
                ? EphemeralTicketStore.consume(token) : new TicketStore(context).consume(token);
        if (request != null && request.containsKey("choice_identity")
                && !io.github.yudigaga.taplusbridge.links.LinkChoiceRequests.isCurrent(context,
                        request.getString("source"), request.getBoolean("clipboard"), request.getString("choice_identity"))) return null;
        return request;
    }

    /** The in-process chooser has already verified the plan against the selection and live configuration. */
    public static String issueChoice(Bundle request, String identity) {
        Bundle copy = new Bundle(request);
        copy.putString("choice_identity", identity);
        return EphemeralTicketStore.issue(copy);
    }
    /** Called only from the module's own foreground drop screen after local rule validation. */
    public static String issueDrag(Context context, Bundle request) {
        return LaunchPlanner.plan(context, request) == null ? null : issueRoute(context, request);
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
