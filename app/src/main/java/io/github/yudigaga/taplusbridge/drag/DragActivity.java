package io.github.yudigaga.taplusbridge.drag;

import androidx.activity.ComponentActivity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.DragAndDropPermissions;
import android.view.DragEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;
import android.widget.FrameLayout;
import io.github.yudigaga.taplusbridge.R;
import io.github.yudigaga.taplusbridge.bridge.BridgeProvider;
import io.github.yudigaga.taplusbridge.bridge.LaunchPlanner;
import io.github.yudigaga.taplusbridge.browser.BrowserApps;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.DragSettings;
import io.github.yudigaga.taplusbridge.config.QueryCleanup;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.runtime.RuntimeClient;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import io.github.yudigaga.taplusbridge.ui.TransitActivity;
import io.github.yudigaga.taplusbridge.ui.DragMenuUi;
import io.github.yudigaga.taplusbridge.links.DownloadBatches;
import io.github.yudigaga.taplusbridge.links.LinkToolsActivity;
import io.github.yudigaga.taplusbridge.recognition.BatchLinks;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** A transient target for an already active global drag, launched only by system_server. */
public final class DragActivity extends ComponentActivity {
    private static final String TAG = "TaplusBridge-Drag";
    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CancellationSignal cancelled = new CancellationSignal();
    private DragSettings settings;
    private DragPayload payload;
    private DragAndDropPermissions permissions;
    private Future<?> readTask;
    private ModuleProcessLifecycle.Lease readLease;
    private Future<?> shareTask;
    private ModuleProcessLifecycle.Lease shareLease;
    private DropView target;
    private boolean dropped, destroyed, reading;
    private int generation;
    private String source;
    private DownloadSession downloads;
    private final Runnable expireDownloads = () -> fail("等待超时，请重新拖拽");

    private static final class DownloadSession {
        final String source, action;
        List<String> links;
        boolean[] checks;
        final long deadline = SystemClock.elapsedRealtime() + 5 * 60_000L;
        final LinkedHashMap<String, List<String>> groups = new LinkedHashMap<>();
        DownloadBatches batches;

        DownloadSession(String source, String action, List<String> links) {
            this.source = source;
            this.action = action;
            resetSelection(links);
        }

        void resetSelection(List<String> links) {
            this.links = links;
            checks = new boolean[links.size()];
            java.util.Arrays.fill(checks, true);
        }
    }

    @SuppressWarnings("deprecation")
    @Override public void onCreate(Bundle state) {
        setTheme(R.style.DragTheme); super.onCreate(state);
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        getWindow().setDimAmount(0); getWindow().addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        overridePendingTransition(0, 0);
        String resultToken = getIntent().getStringExtra("result_token");
        settings = new ConfigStore(this).getDragSettings();
        downloads = (DownloadSession) getLastCustomNonConfigurationInstance();
        if (downloads != null) {
            source = downloads.source;
            dropped = true;
            if (!allowed()) { finish(); return; }
            main.postDelayed(expireDownloads, downloads.deadline - SystemClock.elapsedRealtime());
            if (downloads.batches != null) confirmBatch();
            else if (downloads.groups.size() > 1) showGroups();
            else selectDownloads();
            return;
        }
        if (resultToken != null) {
            if (state != null || !new ConfigStore(this).enabled() || !settings.enabled) {
                DragActionStore.cancel(resultToken); finish(); return;
            }
            DragActionStore.Choice choice = DragActionStore.takeChoice(resultToken);
            if (choice == null) { fail("本轮识别结果已过期，请重新拖拽"); return; }
            payload = choice.payload(); source = payload.source; dropped = true;
            Log.i(TAG, "stage=choice_ready action=" + choice.action() + " links=" + payload.links().size()
                    + " text_chars=" + choice.originalText().length() + " recognized_chars=" + choice.recognizedText().length()
                    + " image=" + (payload.image != null));
            if (!allowed()) { finish(); return; }
            showContentChoice(choice); return;
        }
        source = getIntent().getStringExtra("source");
        long began = getIntent().getLongExtra("started_elapsed", -1), now = SystemClock.elapsedRealtime();
        if (state != null || !new ConfigStore(this).enabled() || !settings.enabled || !HostPolicy.validPackage(source)
                || !allowed() || began < 0 || began > now || now - began > 30_000 || getIntent().getIntExtra("display", -1) != 0
                || DragSettings.DIRECTIONS.stream().allMatch(direction -> "none".equals(settings.action(direction)))) {
            finish(); return;
        }
        target = new DropView(this); target.setOnDragListener(this::drag); setContentView(target);
        RuntimeClient.connect(getApplicationContext(), null);
        main.postDelayed(() -> { if (!dropped && !isFinishing()) finish(); }, 30_000);
    }

    private boolean drag(View view, DragEvent event) {
        if (destroyed || isFinishing()) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_STARTED:
                if (dropped || !DragPayload.supports(event.getClipDescription())) { finish(); return false; }
                return true;
            case DragEvent.ACTION_DRAG_ENTERED:
            case DragEvent.ACTION_DRAG_LOCATION:
                target.hover(event.getX(), event.getY()); return true;
            case DragEvent.ACTION_DROP:
                if (dropped) return false;
                String direction = target.direction(event.getX(), event.getY());
                DragSettings fresh = new ConfigStore(this).getDragSettings(source);
                String action = fresh.action(direction);
                if (!new ConfigStore(this).enabled() || !fresh.enabled || "none".equals(action) || direction == null) {
                    finish(); return false;
                }
                dropped = true; settings = fresh;
                ClipData data = event.getClipData();
                try { permissions = requestDragAndDropPermissions(event); }
                catch (RuntimeException unavailable) { fail("无法取得拖拽图片读取权限"); return false; }
                read(data, action); return true;
            case DragEvent.ACTION_DRAG_EXITED:
            case DragEvent.ACTION_DRAG_ENDED:
                if (!dropped) finish(); return true;
            default: return false;
        }
    }

    private void read(ClipData data, String action) {
        reading = true; target.busy = true; target.invalidate();
        int expected = ++generation;
        ModuleProcessLifecycle.Lease lease = ModuleProcessLifecycle.acquire(15_000); readLease = lease;
        try { readTask = IO.submit(() -> {
            DragPayload result = null; String error = null;
            try { result = DragPayload.read(getApplicationContext(), data, source, cancelled); }
            catch (IOException | RuntimeException unavailable) { error = unavailable.getMessage(); }
            DragPayload ready = result; String message = error;
            if (!main.post(() -> {
                try {
                    releasePermissions();
                    if (destroyed || isFinishing() || generation != expected) { if (ready != null) ready.close(); return; }
                    reading = false;
                    if (ready == null) { fail(message == null ? "无法读取拖拽内容" : message); return; }
                    payload = ready; target.busy = false;
                    if (!new ConfigStore(this).getDragSettings().enabled) { finish(); return; }
                    handoff(action, true);
                } finally { lease.close(); if (readLease == lease) readLease = null; }
            })) { if (ready != null) ready.close(); lease.close(); }
        }); } catch (RuntimeException unavailable) {
            lease.close(); readLease = null; releasePermissions(); fail("无法读取拖拽内容，请重试"); return;
        }
        main.postDelayed(() -> {
            if (!destroyed && generation == expected && reading && !isFinishing()) {
                ++generation; cancelled.cancel(); if (readTask != null) readTask.cancel(true);
                if (readLease != null) { readLease.close(); readLease = null; }
                releasePermissions(); fail("读取拖拽内容超时，请重试");
            }
        }, 12_000);
    }

    private void execute(String action) {
        if (!allowed()) { finish(); return; }
        Log.i(TAG, "stage=execute action=" + action + " links=" + payload.links().size()
                + " text_chars=" + payload.text.length() + " image=" + (payload.image != null));
        try {
            switch (action) {
                case "share" -> share();
                case "browser", "rules" -> selectLinks(action, payload.links());
                case "copy" -> {
                    if (payload.text.isEmpty()) { fail("当前拖入的是图片，没有可复制的文字"); return; }
                    getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("拖拽内容", payload.text));
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show(); finish();
                }
                case "translate" -> {
                    Intent translated = io.github.yudigaga.taplusbridge.translation.TranslationRequests.prepare(this, payload.text, source);
                    if (translated != null) { startActivity(translated); finish(); }
                    else handoff(action, false);
                }
                case "portal", "lens" -> handoff(action, false);
                default -> finish();
            }
        } catch (IOException unavailable) { fail(unavailable.getMessage() == null ? "无法读取完整分享内容" : unavailable.getMessage()); }
        catch (RuntimeException unavailable) { fail("无法完成拖拽操作，请检查目标应用或模块设置"); }
    }

    private void selectLinkAction(String action, List<String> links) {
        if (links.isEmpty()) { fail("本轮没有识别到可用的链接"); return; }
        if (links.size() == 1) { runLinkAction(action, links); return; }
        boolean multiple = !"open_other".equals(action);
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < links.size(); i++) labels.add(preview("链接 " + (i + 1), links.get(i)));
        DragMenuUi.showSelection(this, actionLabel(action), multiple ? "按原文顺序排列，每行一条链接" : "选择一个链接",
                labels, multiple, actionLabel(action), checked -> {
                    List<String> selected = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(links.get(i));
                    runLinkAction(action, selected);
                });
    }

    private void runLinkAction(String action, List<String> links) {
        if (destroyed || isFinishing() || !allowed()) { finish(); return; }
        if (links.isEmpty() || !links.stream().allMatch(RouteLink::valid)) { fail("请选择有效链接"); return; }
        try {
            if ("open_other".equals(action)) {
                String url = new ConfigStore(this).queryCleanup().clean(links.get(0));
                Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                if (RouteLink.validHttp(url)) view.addCategory(Intent.CATEGORY_BROWSABLE);
                startActivity(Intent.createChooser(view, actionLabel(action)));
                finish(); return;
            }
            if (!"copy_original".equals(action)) {
                QueryCleanup cleanup = new ConfigStore(this).queryCleanup();
                List<String> cleaned = new ArrayList<>();
                for (String link : links) cleaned.add(cleanup.preview(link).url());
                links = cleaned;
            }
            String text = String.join("\n", links);
            if (text.length() > DragPayload.MAX_TEXT) { fail("所选链接过长，请减少选择后重试"); return; }
            if ("share_clean".equals(action)) {
                showShareTargets(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, text), actionLabel(action));
            } else copySelectedLinks(links);
        } catch (RuntimeException unavailable) { fail("无法完成链接操作，请检查目标应用或模块设置"); }
    }

    private void selectLinks(String action, List<String> supplied) {
        if (!allowed()) { finish(); return; }
        List<String> links = List.copyOf(new LinkedHashSet<>(supplied));
        if (links.isEmpty()) {
            Log.w(TAG, "stage=link_selection outcome=no_links");
            fail("拖拽内容没有有效链接；卡片可使用原来的长按取链接"); return;
        }
        if (!DragPayload.validRecognizedLinks(links)) {
            fail("链接数量或长度超过限制，请分段拖拽"); return;
        }
        Log.i(TAG, "stage=link_selection outcome=available count=" + links.size());
        if (links.size() == 1) { openSelectedLinks(action, links); return; }
        List<String> downloadLinks = links.stream().filter(DragActivity::downloadLink).collect(java.util.stream.Collectors.toList());
        List<String> websites = links.stream().filter(RouteLink::validHttp).collect(java.util.stream.Collectors.toList());
        if (downloadLinks.size() + websites.size() != links.size()) { fail("本轮包含不受支持的链接，请重新识别"); return; }
        if (!downloadLinks.isEmpty() && !websites.isEmpty()) {
            DragMenuUi.showActions(this, "选择链接类型", List.of("磁力与 ed2k（" + downloadLinks.size() + " 条）\n可多选并按规则批量添加",
                    "网页链接（" + websites.size() + " 条）\n选择一个网址打开"), index -> selectLinks(action, index == 0 ? downloadLinks : websites));
            return;
        }
        if (websites.isEmpty()) {
            downloads = new DownloadSession(source, action, links);
            main.postDelayed(expireDownloads, downloads.deadline - SystemClock.elapsedRealtime());
            selectDownloads();
            return;
        }
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < links.size(); i++) labels.add(preview("链接 " + (i + 1), links.get(i)));
        DragMenuUi.showSelection(this, "选择用于" + actionLabel(action) + "的内容", "每次打开一个网页链接",
                labels, false, "执行" + actionLabel(action), checked -> {
                    for (int i = 0; i < checked.length; i++) if (checked[i]) {
                        openSelectedLinks(action, List.of(links.get(i))); return;
                    }
                });
    }

    private void selectDownloads() {
        downloads.batches = null;
        downloads.groups.clear();
        DragMenuUi.showLinkSelection(this, "按当前规则确定目标应用", downloads.links, downloads.checks, checked -> {
            ArrayList<String> selected = new ArrayList<>();
            for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(downloads.links.get(i));
            openSelectedLinks(downloads.action, selected);
        });
    }

    private static boolean downloadLink(String link) { return RouteLink.protocolRule(RouteLink.ruleKey(link)); }

    private void openSelectedLinks(String action, List<String> links) {
        if (!allowed()) { finish(); return; }
        if (links.isEmpty()) return;
        if (links.size() == 1) {
            String url = links.get(0);
            if ("browser".equals(action)) browser(new ConfigStore(this).queryCleanup().clean(url));
            else rules(url);
            return;
        }
        if (!links.stream().allMatch(DragActivity::downloadLink)) {
            unavailableBatch(links, "网页链接需要逐个打开，请重新选择"); return;
        }
        ConfigStore config = new ConfigStore(this);
        boolean enabled = config.enabled(), nativeLinks = config.nativeEnabled(), cloudLinkHandoff = config.cloudLinkHandoffEnabled();
        List<LinkRuleEntry> rules = new RuleRepository(this).effectiveRules();
        LinkedHashMap<String, List<String>> groups = downloads.groups;
        groups.clear();
        for (String link : links) {
            Bundle request = ruleRequest(List.of(link));
            LaunchPlanner.PlanningResult result = LaunchPlanner.planWithRules(this, request,
                    enabled, nativeLinks, cloudLinkHandoff, rules);
            if (result.plan() == null) {
                unavailableBatch(links, "所选链接含未匹配、冲突或不可用的规则，请先检查规则",
                        "no_match".equals(result.reason()) ? link : null); return;
            }
            groups.computeIfAbsent(result.plan().targetPackage(), ignored -> new ArrayList<>()).add(link);
        }
        if (groups.size() > 1) showGroups();
        else submitGroup(groups.keySet().iterator().next());
    }

    private void showGroups() {
        var groups = downloads.groups;
        List<String> targets = new ArrayList<>(groups.keySet()), labels = new ArrayList<>();
        for (String target : targets) labels.add(targetLabel(target) + "（" + groups.get(target).size() + " 条）\n仅处理选择的目标组");
        DragMenuUi.showActions(this, "按规则选择目标组", labels, index -> submitGroup(targets.get(index)));
    }

    private void submitGroup(String target) {
        List<String> links = downloads.groups.get(target);
        if (BatchLinks.supportedTarget(target)) {
            DownloadBatches batches = new DownloadBatches(links, target);
            if (batches.multiple()) {
                downloads.batches = batches;
                confirmBatch();
                return;
            }
        }
        rules(links, target);
    }

    private void confirmBatch() {
        DownloadBatches batches = downloads.batches;
        batches.confirm(this, () -> rules(batches.current(), batches.target), this::selectDownloads, this::copySelectedLinks);
    }

    private Bundle ruleRequest(List<String> links) {
        Bundle request = new Bundle(); request.putString("source", source); request.putBoolean("ephemeral", true);
        if (links.size() == 1) request.putString("url", links.get(0));
        else request.putStringArrayList("links", new ArrayList<>(links));
        return request;
    }

    private void rules(String url) {
        rules(List.of(url), null);
    }

    private void rules(List<String> links, String expectedTarget) {
        if (!allowed()) { finish(); return; }
        try {
            Bundle request = ruleRequest(links);
            LaunchPlanner.PlanningResult planned = LaunchPlanner.planWithReason(this, request);
            if (planned.plan() == null) {
                Log.w(TAG, "stage=rules_plan outcome=" + planned.reason());
                if (links.size() > 1 || downloads != null && downloads.batches != null) {
                    unavailableBatch(links, "batch_unsupported".equals(planned.reason()) ? "目标应用尚无已验证的批量入口"
                            : "batch_mixed_targets".equals(planned.reason()) ? "所选链接的目标规则已变化，请重新选择目标组"
                            : "所选链接的规则或接收入口不可用，请重新检查"); return;
                }
                if (expectedTarget == null && "no_match".equals(planned.reason())) {
                    LinkToolsActivity.open(this, links.get(0), source);
                    finish(); return;
                }
                fail("未找到可用且唯一的链接规则，请在模块内检查域名、协议和来源条件"); return;
            }
            if (expectedTarget != null && !expectedTarget.equals(planned.plan().targetPackage())) {
                unavailableBatch(links, "目标规则已变化，请重新选择并确认目标应用"); return;
            }
            Intent ready = LaunchPlanner.directIfReady(this, planned.plan());
            boolean transit = ready == null;
            if (transit) {
                String token = BridgeProvider.issueDrag(this, request);
                if (token == null) { Log.w(TAG, "stage=rules_launch outcome=ticket_rejected"); fail("无法创建流转请求，请重试"); return; }
                ready = new Intent(this, TransitActivity.class).putExtra("token", token);
            }
            if (downloads != null && downloads.batches != null) downloads.batches.launch(this, ready, transit, downloads.deadline);
            else { startActivity(ready); finish(); }
            Log.i(TAG, "stage=rules_launch outcome=" + (transit ? "transit" : "direct") + " target=" + planned.plan().targetPackage());
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "stage=rules_launch outcome=exception type=" + unavailable.getClass().getSimpleName());
            fail("目标应用无法处理该链接，请检查规则或解冻授权");
        }
    }

    private void unavailableBatch(List<String> links, String reason) {
        unavailableBatch(links, reason, null);
    }

    private void unavailableBatch(List<String> links, String reason, String unmatched) {
        List<String> remaining = downloads != null && downloads.batches != null ? downloads.batches.remaining() : links;
        List<String> actions = new ArrayList<>(List.of("复制已选链接\n" + reason + "；不会逐个启动或发送文本",
                "重新选择链接\n返回多选列表调整选择"));
        if (unmatched != null) actions.add("新建" + ("ed2k:".equals(RouteLink.ruleKey(unmatched)) ? " ed2k " : "磁力") + "规则");
        DragMenuUi.showActions(this, "无法批量添加", actions, index -> {
            if (!allowed()) { finish(); return; }
            if (index == 0) copySelectedLinks(remaining);
            else if (index == 1) {
                if (downloads.batches != null) downloads.resetSelection(remaining);
                selectDownloads();
            } else { LinkToolsActivity.open(this, unmatched, source); finish(); }
        });
    }

    private void copySelectedLinks(List<String> links) {
        if (!allowed()) { finish(); return; }
        getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("已选链接", String.join("\n", links)));
        Toast.makeText(this, "已复制 " + links.size() + " 条链接", Toast.LENGTH_SHORT).show(); finish();
    }

    private String targetLabel(String target) {
        try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(target, PackageManager.MATCH_DISABLED_COMPONENTS)).toString(); }
        catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return target; }
    }

    private void browser(String url) {
        if (io.github.yudigaga.taplusbridge.recognition.RouteLink.valid(url)
                && !io.github.yudigaga.taplusbridge.capture.IntentObservation.validHttpUrl(url)) { rules(url); return; }
        String selected = new BrowserStore(this).selectedPackage();
        if (!selected.isEmpty()) {
            Intent intent = BrowserApps.viewIntent(this, url, selected);
            if (intent == null) { fail("所选浏览器当前不可用，请在模块内重新选择"); return; }
            try { startActivity(intent); finish(); }
            catch (RuntimeException unavailable) { fail("所选浏览器当前不可用，请在模块内重新选择"); }
            return;
        }
        Intent generic = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
        List<BrowserApps.Target> browsers = BrowserApps.installed(this);
        if (browsers.isEmpty()) { fail("未找到可用的浏览器"); return; }
        Consumer<BrowserApps.Target> open = info -> {
            try {
                Intent intent = BrowserApps.viewIntent(this, url, info.packageName());
                if (intent == null) throw new IllegalStateException("browser_unavailable");
                startActivity(intent); finish();
            } catch (RuntimeException unavailable) { fail("浏览器无法打开该链接"); }
        };
        ResolveInfo preferred = getPackageManager().resolveActivity(generic, PackageManager.MATCH_DEFAULT_ONLY);
        if (preferred != null && preferred.activityInfo != null)
            for (BrowserApps.Target browser : browsers)
                if (browser.packageName().equals(preferred.activityInfo.packageName)) { open.accept(browser); return; }
        if (browsers.size() == 1) { open.accept(browsers.get(0)); return; }
        DragMenuUi.showActions(this, "选择浏览器", browsers.stream()
                .map(browser -> browser.label() + "\n" + browser.packageName()).collect(java.util.stream.Collectors.toList()),
                index -> open.accept(browsers.get(index)));
    }

    private void share() throws IOException {
        Intent send = new Intent(Intent.ACTION_SEND).setType(payload.mime);
        String text = payload.sharedText();
        if (!text.isEmpty()) send.putExtra(Intent.EXTRA_TEXT, text);
        if (payload.image != null) {
            Uri image = DragShareProvider.expose(this, payload);
            send.putExtra(Intent.EXTRA_STREAM, image); send.setClipData(ClipData.newRawUri("图片", image));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            payload = null;
        }
        showShareTargets(send, "分享拖拽内容");
    }

    private void showShareTargets(Intent send, String title) {
        if (!settings.shareOnlySelected && settings.shareTargets.isEmpty()) {
            startActivity(Intent.createChooser(send, title)); finish(); return;
        }
        List<String> configured = settings.shareTargets;
        boolean onlySelected = settings.shareOnlySelected;
        int expected = ++generation;
        if (shareTask != null) shareTask.cancel(true);
        if (shareLease != null) shareLease.close();
        ModuleProcessLifecycle.Lease lease = ModuleProcessLifecycle.acquire(15_000); shareLease = lease;
        try { shareTask = IO.submit(() -> {
            ArrayList<ShareTarget> choices = new ArrayList<>(); String error = null;
            try {
                LinkedHashMap<String, ShareTarget> compatible = new LinkedHashMap<>();
                PackageManager manager = getPackageManager();
                for (ResolveInfo info : manager.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)) {
                    if (Thread.currentThread().isInterrupted()) break;
                    if (info.activityInfo == null || !info.activityInfo.exported || !info.activityInfo.enabled) continue;
                    String component = new ComponentName(info.activityInfo.packageName, info.activityInfo.name).flattenToString();
                    compatible.put(component, new ShareTarget(info, info.loadLabel(manager).toString()));
                }
                for (String component : configured) {
                    ShareTarget selected = compatible.remove(component); if (selected != null) choices.add(selected);
                }
                if (!onlySelected) {
                    ArrayList<ShareTarget> remaining = new ArrayList<>(compatible.values());
                    remaining.sort(Comparator.comparing(ShareTarget::label)); choices.addAll(remaining);
                }
            } catch (RuntimeException unavailable) { error = "无法读取分享目标，请重试"; }
            String message = error;
            if (!main.post(() -> {
                try {
                    if (destroyed || isFinishing() || generation != expected) return;
                    if (!allowed()) { finish(); return; }
                    if (message != null) { fail(message); return; }
                    if (choices.isEmpty()) { fail("自定义分享菜单没有能接收当前内容的应用，请检查分享目标设置"); return; }
                    DragMenuUi.showActions(this, title, choices.stream()
                            .map(item -> item.label + "\n" + item.info.activityInfo.packageName)
                            .collect(java.util.stream.Collectors.toList()), index -> {
                        if (!allowed()) { finish(); return; }
                        ResolveInfo info = choices.get(index).info;
                        try {
                            startActivity(new Intent(send).setComponent(new ComponentName(info.activityInfo.packageName, info.activityInfo.name)));
                            finish();
                        } catch (RuntimeException unavailable) { fail("分享目标暂不可用"); }
                    });
                } finally { lease.close(); if (shareLease == lease) shareLease = null; }
            })) lease.close();
        }); } catch (RuntimeException unavailable) {
            lease.close(); shareLease = null; fail("无法读取分享目标，请重试");
        }
    }

    private record ShareTarget(ResolveInfo info, String label) { }

    private void handoff(String action, boolean recognize) {
        if (!allowed()) { finish(); return; }
        if (!recognize && "lens".equals(action) && payload.image == null) { fail("识图需要拖入一张可读取的图片"); return; }
        if (!recognize && "lens".equals(action) && !new ConfigStore(this).lensEnabled()) { fail("请先在模块内开启 Google Lens 识图"); return; }
        String token = recognize ? DragActionStore.issue(this, action, payload) : DragActionStore.issueExecute(this, action, payload);
        payload = null;
        Context app = getApplicationContext(); finish();
        main.postDelayed(() -> {
            AtomicBoolean attempted = new AtomicBoolean();
            Runnable request = () -> {
                if (!attempted.compareAndSet(false, true)) return;
                launchHost(app, token, source, false);
            };
            RuntimeClient.connect(app, request); main.postDelayed(request, 900);
        }, 180);
    }

    private record Content(String label, String text, String url, boolean image) { }

    private void showContentChoice(DragActionStore.Choice choice) {
        String action = choice.action();
        ArrayList<Content> contents = new ArrayList<>();
        if ("browser".equals(action) || "rules".equals(action)) { selectLinks(action, choice.payload().links()); return; }
        if ("copy_original".equals(action) || "copy_clean".equals(action)
                || "share_clean".equals(action) || "open_other".equals(action)) {
            selectLinkAction(action, choice.payload().links()); return;
        }
        boolean imageOnly = "lens".equals(action);
        boolean allKinds = "share".equals(action) || "portal".equals(action);
        if (!imageOnly) {
            if (!choice.originalText().isBlank()) contents.add(new Content(preview("原文", choice.originalText()), choice.originalText(), null, false));
            if (!choice.recognizedText().isBlank() && !choice.recognizedText().trim().equals(choice.originalText().trim()))
                contents.add(new Content(preview("图片识别文字", choice.recognizedText()), choice.recognizedText(), null, false));
        }
        if (choice.payload().image != null && (allKinds || imageOnly
                || ("translate".equals(action) && choice.recognizedText().isBlank())))
            contents.add(new Content("图片（" + choice.payload().width + " × " + choice.payload().height + "）", null, null, true));
        if (allKinds) {
            int index = 0;
            for (String url : choice.payload().links()) contents.add(new Content(preview("链接 " + (++index), url), null, url, false));
        }
        if (contents.isEmpty()) {
            Log.w(TAG, "stage=content_choice outcome=empty action=" + action + " links=" + choice.payload().links().size()
                    + " original_chars=" + choice.originalText().length() + " recognized_chars=" + choice.recognizedText().length());
            fail(imageOnly ? "本轮没有可供识图的图片" : "本轮未识别到可用于" + actionLabel(action) + "的文字"); return;
        }
        int textItems = 0, linkItems = 0, imageItems = 0;
        for (Content content : contents) {
            if (content.image) imageItems++;
            else if (content.url != null) linkItems++;
            else textItems++;
        }
        // 原文和识别文字分别计数；分享和传送门的多个链接仍算同一种。
        int kinds = textItems + imageItems + (linkItems > 0 ? 1 : 0);
        if (kinds == 1) {
            Log.i(TAG, "stage=content_choice outcome=single_kind action=" + action + " items=" + contents.size());
            boolean[] selected = new boolean[contents.size()];
            java.util.Arrays.fill(selected, true);
            if (!applyChoice(action, contents, selected, -1)) finish();
            return;
        }
        String title = "选择用于" + actionLabel(action) + "的内容";
        String summary = choice.payload().image != null && choice.recognizedText().isBlank()
                ? "未识别到图片文字，可选择已有内容" : "可同时选择多种内容";
        DragMenuUi.showSelection(this, title, summary, java.util.Arrays.asList(contents.stream().map(Content::label).toArray(String[]::new)),
                true, "执行" + actionLabel(action), checked -> applyChoice(action, contents, checked, -1));
    }

    private boolean applyChoice(String action, List<Content> contents, boolean[] checked, int single) {
        if (destroyed || isFinishing() || payload == null) return false;
        ArrayList<String> texts = new ArrayList<>(), links = new ArrayList<>(); boolean image = false;
        for (int i = 0; i < contents.size(); i++) {
            if (single >= 0 ? i != single : !checked[i]) continue;
            Content content = contents.get(i);
            if (content.text != null) texts.add(content.text);
            if (content.url != null) links.add(content.url);
            image |= content.image;
        }
        try {
            DragPayload selected = payload.select(texts, links, image);
            if (!image) payload.close(); payload = selected;
            Log.i(TAG, "stage=content_selected action=" + action + " links=" + payload.links().size()
                    + " text_chars=" + payload.text.length() + " image=" + (payload.image != null));
            execute(action); return true;
        } catch (IOException invalid) { Toast.makeText(this, invalid.getMessage(), Toast.LENGTH_LONG).show(); return false; }
    }

    private static String preview(String label, String value) {
        String line = value.replace('\n', ' ');
        return label + "\n" + (line.length() > 140 ? line.substring(0, 140) + "…" : line);
    }

    private boolean allowed() {
        try {
            ConfigStore config = new ConfigStore(this); settings = config.getDragSettings(source);
            return (downloads == null || SystemClock.elapsedRealtime() < downloads.deadline)
                    && config.enabled() && settings.enabled && config.sourceScope().allows(source);
        } catch (RuntimeException malformed) { return false; }
    }

    private static void launchHost(Context app, String token, String source, boolean retried) {
        Bundle request = new Bundle(); request.putString("token", token); request.putString("source", source);
        Bundle result = RuntimeClient.call(app, "drag_launch", request);
        if (result != null && (result.getBoolean("accepted") || result.getBoolean("started"))) return;
        if (result == null && !retried) {
            new Handler(Looper.getMainLooper()).postDelayed(() -> launchHost(app, token, source, true), 1000); return;
        }
        DragActionStore.cancel(token);
        Toast.makeText(app, "无法启动传送门拖拽操作，请确认模块和系统框架作用域已启用并重启", Toast.LENGTH_LONG).show();
    }

    private void fail(String message) { Toast.makeText(this, message, Toast.LENGTH_LONG).show(); finish(); }
    private void releasePermissions() { if (permissions != null) { permissions.release(); permissions = null; } }
    @Override public Object onRetainCustomNonConfigurationInstance() { return downloads; }
    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (downloads != null && downloads.batches != null) downloads.batches.result(requestCode, resultCode);
    }
    @Override protected void onResume() {
        super.onResume();
        if (downloads == null || isFinishing()) return;
        if (!allowed()) { finish(); return; }
        if (downloads.batches != null && downloads.batches.returned()) confirmBatch();
    }
    @Override protected void onStop() {
        super.onStop();
        if (downloads == null && !isFinishing()) finish();
    }
    @Override protected void onDestroy() {
        main.removeCallbacks(expireDownloads);
        if (!isChangingConfigurations() && downloads != null && downloads.batches != null) downloads.batches.close();
        destroyed = true; ++generation; cancelled.cancel();
        if (readTask != null) readTask.cancel(true);
        if (readLease != null) { readLease.close(); readLease = null; }
        if (shareTask != null) shareTask.cancel(true);
        if (shareLease != null) { shareLease.close(); shareLease = null; }
        if (target != null) target.dispose();
        releasePermissions(); if (payload != null) { payload.close(); payload = null; }
        super.onDestroy();
    }
    @SuppressWarnings("deprecation")
    @Override public void finish() { super.finish(); overridePendingTransition(0, 0); }

    private final class DropView extends FrameLayout {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private RainbowDragView rainbow;
        private boolean busy;
        DropView(Context context) {
            super(context); setContentDescription("拖向屏幕四边彩虹，接触震动后松手；回到中央取消");
        }
        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            dispose(); removeAllViews();
            if (width <= 0 || height <= 0) return;
            java.util.Map<String, String> actions = new java.util.HashMap<>();
            for (String side : DragSettings.DIRECTIONS) actions.put(side, settings.action(side));
            rainbow = new RainbowDragView(getContext(), width, height, getResources().getDisplayMetrics().density,
                    width / 2f, height / 2f, actions, null, null);
            // Android already draws the source's drag shadow for this path.
            rainbow.setShowPreview(false);
            addView(rainbow, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }
        String direction(float x, float y) {
            return EdgeDragTarget.at(x, y, getWidth() / 2f, getHeight() / 2f,
                    getWidth(), getHeight(), getResources().getDisplayMetrics().density).touching();
        }
        void hover(float x, float y) { if (!busy && rainbow != null) rainbow.update(x, y, true); }
        @Override protected void dispatchDraw(Canvas canvas) {
            super.dispatchDraw(canvas);
            if (busy) {
                canvas.drawColor(0x99080d19);
                label(canvas, "正在读取拖拽内容…", getWidth() / 2f, getHeight() / 2f, Color.WHITE, 19);
            }
        }
        private void label(Canvas canvas, String text, float x, float y, int color, int size) {
            paint.setColor(color); paint.setTextSize(size * getResources().getDisplayMetrics().scaledDensity);
            paint.setTextAlign(Paint.Align.CENTER); canvas.drawText(text, x, y, paint);
        }
        void dispose() { if (rainbow != null) { rainbow.dispose(); rainbow = null; } }
    }

    static String actionLabel(String action) {
        return switch (action) {
            case "portal" -> "传送门"; case "share" -> "分享"; case "browser" -> "浏览器打开"; case "rules" -> "按规则打开";
            case "lens" -> "识图"; case "translate" -> "翻译"; case "copy" -> "复制文字";
            case "copy_original" -> "复制原始链接"; case "copy_clean" -> "复制纯净链接";
            case "share_clean" -> "分享纯净链接"; case "open_other" -> "使用其他应用打开";
            default -> "不执行";
        };
    }
}
