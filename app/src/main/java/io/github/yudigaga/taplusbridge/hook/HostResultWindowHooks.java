package io.github.yudigaga.taplusbridge.hook;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.Display;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Toast;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.yudigaga.taplusbridge.bridge.CardThawTrace;
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings;
import io.github.yudigaga.taplusbridge.runtime.BridgeTransport;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Uses the two inspected hosts' own ActivityOptions and launch path. */
final class HostResultWindowHooks {
    private static final String ROOT = "com.miui.contentextension.";
    private static final int FREEFORM = 5;
    private static final int FULLSCREEN = 1;
    private static final ThreadLocal<CardRequest> REQUEST = new ThreadLocal<>();
    private static final AtomicLong THAW_ATTEMPTS = new AtomicLong(SystemClock.elapsedRealtimeNanos());
    private static CardRequest pending; // Main thread, latest card only.
    private static final String THAW_UNAVAILABLE = "未能确认原目标已解冻，请重新点击识别卡片。";
    private static final String UNAVAILABLE = "此卡片暂不能以系统小窗打开，请使用普通打开手势。";

    private HostResultWindowHooks() {}

    private static final class Owner {
        boolean cancelled;
    }

    private record Binding(Owner owner, Object splash, ResultWindowSettings settings) {}

    private static final class CardRequest {
        final Object info;
        final Context context;
        final View view;
        final View.OnClickListener stock;
        final BooleanSupplier active;
        final boolean freeform;
        final Consumer<String> diagnostic;
        ResultWindowSettings.Placement placement;
        ResultWindowLaunch launch;
        CardThawContinuation thaw;
        long thawAttempt;
        Intent continued;
        boolean insideStart, declined;

        CardRequest(Object info, View view, View.OnClickListener stock, BooleanSupplier active,
                    boolean freeform, Consumer<String> diagnostic) {
            this.info = info;
            this.view = view;
            this.context = view.getContext();
            this.stock = stock;
            this.active = active;
            this.freeform = freeform;
            this.diagnostic = diagnostic;
        }
    }

    static void install(XposedModule module, ClassLoader loader, Class<?> apps, Class<?> info)
            throws ReflectiveOperationException {
        if (Build.VERSION.SDK_INT < 30) return;
        Class<?> splash = loader.loadClass(ROOT + "text.floatview.TaplusSplashFloatView");
        Class<?> base = loader.loadClass(ROOT + "text.floatview.BaseFloatView");
        Class<?> card = loader.loadClass(ROOT + "text.cardview.TaplusRecommendShrinkCard");
        Class<?> listener = loader.loadClass(splash.getName() + "$6");
        Class<?> reflect = loader.loadClass(ROOT + "utils.ReflectUtil");
        Method start = apps.getDeclaredMethod("startActivity", Context.class, Intent.class);
        Method init = splash.getDeclaredMethod("initRecommendCards");
        Method touch = splash.getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
        Method nativeClick = listener.getDeclaredMethod("onClick", View.class);
        Method parentDispatch = loader.loadClass(ROOT + "view.SessionRelativeLayout")
                .getDeclaredMethod("dispatchTouchEvent", MotionEvent.class);
        Method nativeReflection = reflect.getDeclaredMethod("callObjectMethod", Object.class, String.class,
                Class[].class, Object[].class);
        Method toBundle = ActivityOptions.class.getDeclaredMethod("toBundle");
        Method click = View.class.getDeclaredMethod("setOnClickListener", View.OnClickListener.class);
        Method category = info.getMethod("getCategory");
        Method isNativeTranslation = loader.loadClass(ROOT + "utils.AiWindowUtilsKt")
                .getDeclaredMethod("isTranslateCard", String.class);
        Field clipboard = splash.getDeclaredField("mIsClipboardView");
        Field finishing = base.getDeclaredField("mIsFinishing");
        Field sourceContext = base.getDeclaredField("mContext");
        Field model = recommendationField(listener, info);
        if (!Modifier.isStatic(start.getModifiers()) || start.getReturnType() != void.class
                || touch.getReturnType() != boolean.class || init.getReturnType() != void.class
                || !Modifier.isStatic(nativeReflection.getModifiers()) || toBundle.getReturnType() != Bundle.class
                || clipboard.getType() != boolean.class || finishing.getType() != boolean.class
                || sourceContext.getType() != Context.class)
            throw new NoSuchMethodException("result_window_host_contract");
        clipboard.setAccessible(true);
        finishing.setAccessible(true);
        sourceContext.setAccessible(true);
        model.setAccessible(true);
        // These callers must enter the hooks before a card can be offered a different open action.
        for (Method caller : new Method[]{nativeClick, init, start, parentDispatch}) {
            if (!module.deoptimize(caller)) throw new IllegalStateException("result_window_deoptimize");
        }

        module.hook(start).setId("taplusbridge:result-window-start")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    CardRequest request = REQUEST.get();
                    if (request == null || (!request.freeform && request.continued == null)) return chain.proceed();
                    if (request.insideStart || request.context != chain.getArg(0) || request.launch == null
                            || !request.launch.begin((Intent) chain.getArg(1))) return null;
                    if (!request.freeform) return chain.proceed();
                    request.insideStart = true;
                    try { return chain.proceed(); }
                    finally { request.insideStart = false; }
                });

        // The stock caller owns reflection and its failure handling. Other mode calls stay untouched.
        module.hook(nativeReflection).setId("taplusbridge:result-window-mode")
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH).intercept(chain -> {
                    CardRequest request = REQUEST.get();
                    if (request == null || !request.insideStart || !(chain.getArg(0) instanceof ActivityOptions options)
                            || !"setLaunchWindowingMode".equals(chain.getArg(1))
                            || !(chain.getArg(2) instanceof Class<?>[] signature)
                            || signature.length != 1 || signature[0] != int.class
                            || !(chain.getArg(3) instanceof Object[] values)
                            || values.length != 1 || !Integer.valueOf(FULLSCREEN).equals(values[0])) return chain.proceed();
                    request.launch.prepareMode(options);
                    Object result = chain.proceed(new Object[]{options, chain.getArg(1), signature, new Object[]{FREEFORM}});
                    request.launch.modeSet(options);
                    return result;
                });

        module.hook(toBundle).setId("taplusbridge:result-window-options")
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH).intercept(chain -> {
                    CardRequest request = REQUEST.get();
                    if (request == null || !request.insideStart) return chain.proceed();
                    request.launch.beforeSerialize((ActivityOptions) chain.getThisObject());
                    Object options = chain.proceed();
                    request.launch.serialized();
                    return options;
                });

        // The parent can swallow MOVE before Android View cancels its pending long click.
        WeakHashMap<Object, Owner> owners = new WeakHashMap<>();
        ThreadLocal<Binding> binding = new ThreadLocal<>();
        module.hook(touch).setId("taplusbridge:result-window-touch")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Owner owner = onMainThread() ? owners.get(chain.getThisObject()) : null;
                    if (owner == null || !(chain.getArg(0) instanceof MotionEvent event)) return chain.proceed();
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) owner.cancelled = false;
                    else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_OUTSIDE)
                        owner.cancelled = true;
                    Object result = chain.proceed();
                    if (action == MotionEvent.ACTION_MOVE && Boolean.TRUE.equals(result)) owner.cancelled = true;
                    return result;
                });
        module.hook(init).setId("taplusbridge:result-window-card-init")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object instance = chain.getThisObject();
                    if (!onMainThread() || clipboard.getBoolean(instance) || binding.get() != null) return chain.proceed();
                    if (!(sourceContext.get(instance) instanceof Context context)) return chain.proceed();
                    ResultWindowSettings settings = readSettings(context);
                    if (settings == null) return chain.proceed();
                    binding.set(new Binding(owners.computeIfAbsent(instance, ignored -> new Owner()), instance, settings));
                    try { return chain.proceed(); }
                    finally { binding.remove(); }
                });
        module.hook(click).setId("taplusbridge:result-window-card-bind")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Binding current = binding.get();
                    if (current == null || !(chain.getThisObject() instanceof View view)
                            || !card.isInstance(view) || chain.getArg(0) == null
                            || chain.getArg(0).getClass() != listener) return chain.proceed();
                    View.OnClickListener normal = (View.OnClickListener) chain.getArg(0);
                    Object bound = model.get(normal);
                    if (bound == null) return chain.proceed();
                    String kind = (String) category.invoke(bound);
                    if (HostPolicy.isTranslation(kind)
                            || (kind != null && Boolean.TRUE.equals(isNativeTranslation.invoke(null, kind))))
                        return chain.proceed();
                    Object result = chain.proceed();
                    BooleanSupplier active = () -> view.isAttachedToWindow() && view.isShown()
                            && !current.owner().cancelled && !isFinishing(finishing, current.splash());
                    bindCard(view, normal, bound, current.settings(), active, message -> module.log(4, "TaplusBridge", message));
                    return result;
                });
        module.log(4, "TaplusBridge", "Result card window hooks installed");
    }

    static void bindCard(View view, View.OnClickListener normal, Object model, ResultWindowSettings settings,
                         BooleanSupplier active, Consumer<String> diagnostic) {
        HostRecognitionEnhancer.LinkCard card = HostRecognitionEnhancer.linkCard(model);
        if (card != null && card.tools()) {
            // This opens a chooser inside the module. It has no external freeform target.
            ResultCardGestures.bind(view, normal, normal, settings, active);
            return;
        }
        ResultCardGestures.bind(view,
                selected -> requestCard(new CardRequest(model, selected, normal, active, false, diagnostic)),
                selected -> requestCard(new CardRequest(model, selected, normal, active, true, diagnostic)),
                settings, active);
    }

    static boolean isCardRequest(Context context, Object model) {
        CardRequest request = REQUEST.get();
        return request != null && request.info == model && request.context == context;
    }

    static Intent finalResult(Context context, Object model, Intent routed) {
        if (!isCardRequest(context, model)) return routed;
        CardRequest request = REQUEST.get();
        if (request.thaw != null) return null;
        if (!request.freeform) {
            // Android 11 uses the original transit ticket for normal opens because it cannot register the continuation.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || !isTransit(routed)) return routed;
            declinedThaw(context);
            return null;
        }
        if (request.launch != null || request.declined) return null;
        Intent target = directTarget(context, routed);
        if (target != null) request.launch = prepareLaunch(request, target);
        if (request.launch != null) return target;
        request.declined = true;
        unavailable(context);
        return null;
    }

    static Intent continuedTarget(Context context, Object model) {
        return isCardRequest(context, model) ? REQUEST.get().continued : null;
    }

    private static boolean isTransit(Intent intent) {
        return intent != null && intent.getComponent() != null
                && HostPolicy.MODULE_PACKAGE.equals(intent.getComponent().getPackageName())
                && (HostPolicy.MODULE_PACKAGE + ".ui.TransitActivity").equals(intent.getComponent().getClassName());
    }

    static boolean addThawReceiver(Context context, Bundle extras) {
        CardRequest request = REQUEST.get();
        if (request == null || request.context != context || request.continued != null || !sameForegroundUser(context))
            return false;
        ResultReceiver receiver = new ResultReceiver(new Handler(Looper.getMainLooper())) {
            @Override protected void onReceiveResult(int code, Bundle data) { afterThaw(request, code, data); }
        };
        Parcel parcel = Parcel.obtain();
        try {
            receiver.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            extras.putParcelable("recognition_card_receiver", ResultReceiver.CREATOR.createFromParcel(parcel));
        } finally { parcel.recycle(); }
        if (request.thawAttempt == 0) request.thawAttempt = THAW_ATTEMPTS.incrementAndGet();
        extras.putLong(CardThawTrace.ATTEMPT, request.thawAttempt);
        reportThaw(request, "prepare", "requested");
        return true;
    }

    static void thawTransportFailed(Context context) {
        CardRequest request = REQUEST.get();
        if (request != null && request.context == context) reportThaw(request, "prepare", "transport_error");
    }

    @SuppressWarnings("deprecation")
    static boolean takeThawReply(Context context, Bundle reply) {
        CardRequest request = REQUEST.get();
        if (request == null || request.context != context) return false;
        if (reply == null) {
            reportThaw(request, "prepare", "no_reply");
            return false;
        }
        if (reply.getBoolean("card_thaw_pending") && reply.get("card_target") instanceof Intent target) {
            reportThaw(request, "prepare", "pending");
            request.thaw = new CardThawContinuation(target);
            pending = request;
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (pending != request) return;
                pending = null;
                reportThaw(request, "callback", "timeout");
                if (request.active.getAsBoolean()) thawUnavailable(context);
            }, 23_000);
            return true;
        }
        if ("card_thaw_unavailable".equals(reply.getString("reason"))) {
            reportThaw(request, "prepare", "unavailable");
            request.declined = true;
            thawUnavailable(context);
            return true;
        }
        String reason = reply.getString("reason", "");
        reportThaw(request, "prepare", reply.get("direct") instanceof Intent ? "direct" : switch (reason) {
            case "no_match", "source_denied", "recognition_disabled", "invalid_request", "browser_unavailable" ->
                    reason;
            default -> "declined";
        });
        return false;
    }

    static void declinedThaw(Context context) {
        CardRequest request = REQUEST.get();
        if (request == null || request.context != context) return;
        request.declined = true;
        thawUnavailable(context);
    }

    static void alreadyReported(Context context) {
        CardRequest request = REQUEST.get();
        if (request != null && request.context == context) request.declined = true;
    }

    private static void afterThaw(CardRequest request, int code, Bundle result) {
        if (pending != request || request.thaw == null) return;
        pending = null;
        if (!request.active.getAsBoolean() || !sameForegroundUser(request.context)) {
            reportThaw(request, "callback", "inactive");
            return;
        }
        reportThaw(request, "callback", code == 1 ? "ready" : "not_ready");
        Intent target = recheckThawTarget(request, code, result);
        if (target == null) {
            reportThaw(request, "launch", "target_unavailable");
            thawUnavailable(request.context);
            return;
        }
        if (request.freeform && !canOpenFreeform(request)) {
            reportThaw(request, "launch", "window_unavailable");
            unavailable(request.context);
            return;
        }
        request.launch = prepareLaunch(request, target);
        if (request.launch == null) {
            reportThaw(request, "launch", "window_unavailable");
            unavailable(request.context);
            return;
        }
        request.continued = target;
        try { runStock(request); }
        finally { reportThaw(request, "launch", request.launch.hasBegun() ? "delegated" : "not_delegated"); }
        if (request.freeform && !request.launch.hasSerialized()) unavailable(request.context);
    }

    private static void reportThaw(CardRequest request, String stage, String outcome) {
        if (request.thawAttempt > 0) request.diagnostic.accept(CardThawTrace.event(request.thawAttempt, stage, outcome));
    }

    private static Intent recheckThawTarget(CardRequest request, int code, Bundle result) {
        Intent verified;
        try { verified = request.thaw.consume(code, result); }
        catch (RuntimeException unavailable) { return rejectTarget(request, "continuation_exception"); }
        if (verified == null) return rejectTarget(request, "continuation_rejected");
        try { return directTarget(request.context, verified, request); }
        catch (RuntimeException unavailable) { return rejectTarget(request, "host_resolve_exception"); }
    }

    private static Intent directTarget(Context context, Intent target) {
        return directTarget(context, target, null);
    }

    private static Intent directTarget(Context context, Intent target, CardRequest thawRequest) {
        if (target == null || !HostPolicy.supportsHandoffAction(target.getAction())
                || target.getSelector() != null || target.getClipData() != null)
            return rejectTarget(thawRequest, "host_intent_rejected");
        PackageManager packages = context.getPackageManager();
        ResolveInfo resolved = packages.resolveActivity(target, PackageManager.MATCH_DEFAULT_ONLY);
        if (resolved == null || resolved.activityInfo == null) return rejectTarget(thawRequest, "host_resolve_missing");
        ActivityInfo activity = resolved.activityInfo;
        if (thawRequest == null && !activity.enabled) return null;
        if (!activity.exported || activity.name == null || !HostPolicy.validTarget(activity.packageName))
            return rejectTarget(thawRequest, "host_activity_rejected");
        ComponentName component = new ComponentName(activity.packageName, activity.name);
        if (target.getComponent() == null && !isListedHandler(component,
                packages.queryIntentActivities(target, PackageManager.MATCH_DEFAULT_ONLY))) return null;
        Intent pinned = pinTarget(target, component);
        if (pinned == null) return rejectTarget(thawRequest, "host_component_mismatch");
        if (thawRequest != null) {
            // ActivityInfo.enabled does not include the user's runtime component override.
            int state = packages.getComponentEnabledSetting(component);
            if (state != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    && (state != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || !activity.enabled))
                return rejectTarget(thawRequest, "host_activity_disabled");
        }
        return pinned;
    }

    private static Intent rejectTarget(CardRequest request, String reason) {
        if (request != null) reportThaw(request, "target_check", reason);
        return null;
    }

    static boolean isListedHandler(ComponentName component, List<ResolveInfo> candidates) {
        for (ResolveInfo candidate : candidates) {
            if (candidate.activityInfo != null && component.getPackageName().equals(candidate.activityInfo.packageName)
                    && component.getClassName().equals(candidate.activityInfo.name)) return true;
        }
        return false;
    }

    static Intent pinTarget(Intent target, ComponentName resolved) {
        if (!HostPolicy.validTarget(resolved.getPackageName())
                || (target.getPackage() != null && !target.getPackage().equals(resolved.getPackageName()))
                || (target.getComponent() != null && !target.getComponent().equals(resolved))) return null;
        return new Intent(target).setComponent(resolved);
    }

    private static boolean canOpenFreeform(CardRequest request) {
        Display display = request.view.getDisplay();
        return display != null && display.getDisplayId() == Display.DEFAULT_DISPLAY
                && android.os.Process.myUid() / 100000 == 0
                && request.context.getPackageManager().hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT);
    }

    private static ResultWindowLaunch prepareLaunch(CardRequest request, Intent target) {
        if (!request.freeform) return new ResultWindowLaunch(target);
        Display display = request.view.getDisplay();
        if (display == null || display.getDisplayId() != Display.DEFAULT_DISPLAY) return null;
        ResultWindowSettings.Placement placement = request.placement == null
                ? ResultWindowSettings.Placement.scriptDefault(display.getRotation()) : request.placement;
        return new ResultWindowLaunch(target, placement.bounds());
    }

    private static boolean sameForegroundUser(Context context) {
        if (Build.VERSION.SDK_INT < 31 || android.os.Process.myUid() / 100000 != 0) return false;
        UserManager users = context.getSystemService(UserManager.class);
        return users != null && users.isUserForeground();
    }

    private static void requestCard(CardRequest request) {
        if (REQUEST.get() != null) return;
        pending = null;
        if (request.freeform) {
            ResultWindowSettings settings = canOpenFreeform(request) ? readSettings(request.context) : null;
            if (settings == null) { unavailable(request.context); return; }
            request.placement = settings.placement();
        }
        runStock(request);
        if (request.freeform && request.thaw == null && !request.declined
                && (request.launch == null || !request.launch.hasSerialized())) unavailable(request.context);
    }

    private static void runStock(CardRequest request) {
        REQUEST.set(request);
        try {
            request.stock.onClick(request.view);
        } finally {
            REQUEST.remove();
        }
        if (request.freeform && request.launch != null && request.launch.hasSerialized()) {
            request.diagnostic.accept("result_window options_serialized requested_mode=" + FREEFORM
                    + " bounds=" + request.launch.requestedBounds());
        }
    }

    private static ResultWindowSettings readSettings(Context context) {
        try {
            Bundle reply = BridgeTransport.call(context, "result_window_settings", Bundle.EMPTY);
            String json = reply == null ? null : reply.getString("settings");
            return json == null ? null : ResultWindowSettings.parse(json);
        } catch (RuntimeException unavailable) { return null; }
    }

    private static Field recommendationField(Class<?> listener, Class<?> info) throws NoSuchFieldException {
        Field match = null;
        for (Field candidate : listener.getDeclaredFields()) {
            if (Modifier.isStatic(candidate.getModifiers()) || candidate.getType() != info) continue;
            if (match != null) throw new NoSuchFieldException("ambiguous_result_card_model");
            match = candidate;
        }
        if (match == null) throw new NoSuchFieldException("result_card_model");
        return match;
    }

    private static boolean isFinishing(Field field, Object instance) {
        try { return field.getBoolean(instance); }
        catch (IllegalAccessException unavailable) { return true; }
    }

    private static boolean onMainThread() { return Looper.myLooper() == Looper.getMainLooper(); }
    private static void unavailable(Context context) { Toast.makeText(context, UNAVAILABLE, Toast.LENGTH_SHORT).show(); }
    private static void thawUnavailable(Context context) { Toast.makeText(context, THAW_UNAVAILABLE, Toast.LENGTH_SHORT).show(); }
}
