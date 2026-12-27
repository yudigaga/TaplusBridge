package io.github.yudigaga.taplusbridge.links;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import io.github.yudigaga.taplusbridge.R;
import io.github.yudigaga.taplusbridge.bridge.BridgeProvider;
import io.github.yudigaga.taplusbridge.bridge.LaunchPlanner;
import io.github.yudigaga.taplusbridge.browser.BrowserApps;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.QueryCleanup;
import io.github.yudigaga.taplusbridge.recognition.BatchLinks;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.ui.DragMenuUi;
import io.github.yudigaga.taplusbridge.ui.TransitActivity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Link choices use recognition policy directly and never require the long-press drag switch. */
public final class LinkChoiceActivity extends ComponentActivity {
    private static final long SESSION_TTL = 5 * 60_000L;
    private enum Step { ROOT, WEBSITES, GROUPS, SELECT, BATCHES, COPY }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expire = () -> failure("等待超时，请重新识别。");
    private Session session;

    /** No Activity references survive recreation. Delivery revalidates the session identity after planning. */
    private record Routing(boolean enabled, boolean nativeLinks, boolean handoff,
                           List<LinkRuleEntry> rules, QueryCleanup cleanup) {
        static Routing read(Context context) {
            ConfigStore config = new ConfigStore(context);
            return ConfigStore.readCommitted(() -> new Routing(config.enabled(), config.nativeEnabled(),
                    config.cloudLinkHandoffEnabled(), List.copyOf(new RuleRepository(context).effectiveRules()),
                    config.queryCleanup()));
        }
        LaunchPlanner.PlanningResult plan(Context context, Bundle request) {
            return LaunchPlanner.planWithRules(context, request, enabled, nativeLinks, handoff, rules, cleanup);
        }
    }
    private static final class Session {
        final List<String> links; final String source, identity; final boolean clipboard, shared; final long began;
        final List<String> websites = new ArrayList<>(), downloads = new ArrayList<>();
        final Map<String, List<String>> groups = new LinkedHashMap<>();
        final Map<String, boolean[]> checks = new LinkedHashMap<>();
        final List<String> webLabels = new ArrayList<>(), webTargets = new ArrayList<>();
        Step step = Step.ROOT;
        Routing routing;
        List<String> selected = List.of();
        String target, copyTitle;
        DownloadBatches batches;
        boolean closed, offerOriginal, keepOriginal;
        Session(Bundle request) {
            links = LinkChoiceRequests.normalize(request.get("links")); source = request.getString("source");
            shared = request.getBoolean("shared");
            identity = request.getString("identity"); clipboard = request.getBoolean("clipboard"); began = SystemClock.elapsedRealtime();
            for (String link : links) (RouteLink.validHttp(link) ? websites : downloads).add(link);
        }
    }

    @Override protected void onCreate(Bundle state) {
        setTheme(R.style.DragTheme); super.onCreate(state);
        session = (Session) getLastCustomNonConfigurationInstance();
        if (session == null && state == null) {
            Bundle request = LinkChoiceRequests.consume(this, getIntent().getStringExtra("token"));
            if (request != null) try { session = new Session(request); } catch (RuntimeException ignored) { }
        }
        if (!current()) { failure("链接选择已失效，请回到传送门重新识别。"); return; }
        main.postDelayed(expire, SESSION_TTL - (SystemClock.elapsedRealtime() - session.began));
        switch (session.step) {
            case ROOT -> root();
            case WEBSITES -> websites(session.websites);
            case GROUPS -> showGroups();
            case SELECT -> selectDownloads(session.groups.get(session.target), session.target);
            case BATCHES -> confirmBatch();
            case COPY -> showCopy();
        }
    }
    @Override protected void onDestroy() {
        main.removeCallbacks(expire);
        if (!isChangingConfigurations() && session != null && session.batches != null) session.batches.close();
        super.onDestroy();
    }
    @Override public Object onRetainCustomNonConfigurationInstance() { return session; }
    @Override protected void onResume() {
        super.onResume();
        if (session == null || session.closed) return;
        if (!current()) failure("配置已更改或等待超时，请重新识别。");
        else if (session.batches != null && session.batches.returned()) confirmBatch();
    }
    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (session != null && session.batches != null) session.batches.result(requestCode, resultCode);
    }
    @Override public void finish() { if (session != null) session.closed = true; super.finish(); }

    private boolean current() {
        long now = SystemClock.elapsedRealtime();
        return session != null && !session.closed && now >= session.began && now - session.began < SESSION_TTL
                && LinkChoiceRequests.isCurrent(this, session.source, session.clipboard, session.identity);
    }
    private boolean authorize() {
        if (current()) return true;
        failure("配置已更改或等待超时，请重新识别。"); return false;
    }
    private void root() {
        if (!authorize()) return;
        session.step = Step.ROOT;
        List<String> websites = session.websites, downloads = session.downloads;
        if (!websites.isEmpty() && !downloads.isEmpty()) {
            DragMenuUi.showActions(this, "选择链接类型", List.of("网页链接（" + websites.size() + " 条）", "磁力与 ed2k（" + downloads.size() + " 条）"),
                    index -> { if (index == 0) websites(websites); else chooseDownloads(); });
        } else if (!downloads.isEmpty()) chooseDownloads(); else websites(websites);
    }
    private void chooseDownloads() {
        if (session.groups.isEmpty()) downloads(session.downloads);
        else if (authorize()) showGroups();
    }
    private void websites(List<String> links) {
        if (!authorize()) return;
        session.step = Step.WEBSITES;
        if (session.webLabels.isEmpty()) {
            session.routing = Routing.read(this);
            String browser = session.shared ? new BrowserStore(this).selectedPackage() : "";
            BrowserApps browsers = new BrowserApps(this);
            Map<String, String> names = new LinkedHashMap<>();
            for (String link : links) {
                var result = session.routing.plan(this, singleRequest(link));
                String target = result.plan() == null ? "" : result.plan().targetPackage();
                String cleaned = session.routing.cleanup().clean(link);
                if ("no_match".equals(result.reason()) && !browser.isEmpty()
                        && browsers.viewIntent(cleaned, browser) != null) target = browser;
                session.webTargets.add(target);
                String missing = "no_match".equals(result.reason()) && browser.isEmpty() ? "未匹配规则，可新建规则" : "未匹配到唯一规则";
                session.webLabels.add(link + "\n" + (target.isEmpty() ? missing : names.computeIfAbsent(target, this::appLabel)));
                if (!link.equals(cleaned)) session.offerOriginal = true;
            }
        }
        DragMenuUi.showWebLinks(this, session.webLabels, session.keepOriginal,
                session.offerOriginal ? value -> session.keepOriginal = value : null,
                index -> openSingle(links.get(index), session.webTargets.get(index)));
    }
    private void downloads(List<String> links) {
        if (!authorize()) return;
        session.groups.clear();
        session.routing = Routing.read(this);
        Map<String, List<String>> groups = session.groups;
        for (String link : links) {
            LaunchPlanner.PlanningResult planned = session.routing.plan(this, singleRequest(link));
            String key = planned.plan() == null ? "" : planned.plan().targetPackage();
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(link);
        }
        showGroups();
    }
    private void showGroups() {
        session.step = Step.GROUPS;
        Map<String, List<String>> groups = session.groups;
        List<String> targets = new ArrayList<>(groups.keySet());
        if (targets.size() == 1) { selectDownloads(groups.get(targets.get(0)), targets.get(0)); return; }
        List<String> labels = new ArrayList<>();
        for (String target : targets) labels.add((target.isEmpty() ? "未匹配到唯一规则" : appLabel(target)) + "（" + groups.get(target).size() + " 条）");
        DragMenuUi.showActions(this, "按规则目标分组", labels,
                index -> { if (authorize() && index >= 0 && index < targets.size()) selectDownloads(groups.get(targets.get(index)), targets.get(index)); });
    }
    private void selectDownloads(List<String> links, String target) {
        if (!authorize()) return;
        session.step = Step.SELECT;
        session.batches = null;
        session.target = target;
        boolean[] checks = session.checks.computeIfAbsent(target, key -> {
            boolean[] initial = new boolean[links.size()];
            java.util.Arrays.fill(initial, true);
            return initial;
        });
        DragMenuUi.showLinkSelection(this, target.isEmpty() ? "未匹配到唯一规则" : "目标应用为“" + appLabel(target) + "”",
                links, checks, checked -> {
                    ArrayList<String> selected = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) selected.add(links.get(i));
                    if (selected.isEmpty()) return;
                    if (selected.size() == 1 && !target.isEmpty()) { openSingle(selected.get(0), target); return; }
                    session.selected = List.copyOf(selected);
                    batchReady();
                });
    }
    private void batchReady() {
        if (!BatchLinks.supportedTarget(session.target)) {
            if (!authorize()) return;
            session.copyTitle = "当前目标没有已验证的批量入口";
            showCopy();
            return;
        }
        DownloadBatches batches = new DownloadBatches(session.selected, session.target);
        if (!batches.multiple()) { openBatch(); return; }
        if (!authorize()) return;
        session.batches = batches;
        session.step = Step.BATCHES;
        confirmBatch();
    }
    private void confirmBatch() {
        session.batches.confirm(this, this::openBatch,
                () -> selectDownloads(session.groups.get(session.target), session.target),
                remaining -> { session.selected = remaining; copySelected(); });
    }
    private void showCopy() {
        session.step = Step.COPY;
        List<String> actions = new ArrayList<>(List.of("复制已选链接\n共 " + session.selected.size() + " 条，保留完整内容", "返回链接选择"));
        Map<String, String> unmatched = new LinkedHashMap<>();
        if (session.target.isEmpty()) for (String link : session.selected) {
            String key = RouteLink.ruleKey(link);
            if (!unmatched.containsKey(key) && "no_match".equals(session.routing.plan(this, singleRequest(link)).reason())) {
                unmatched.put(key, link);
                actions.add("新建" + ("ed2k:".equals(key) ? " ed2k " : "磁力") + "规则");
            }
        }
        List<String> examples = List.copyOf(unmatched.values());
        DragMenuUi.showActions(this, session.copyTitle, actions, index -> {
            if (index == 0) copySelected();
            else if (index == 1) root();
            else openTools(examples.get(index - 2));
        });
    }
    private void openBatch() {
        Bundle request = batchRequest();
        LaunchPlanner.Plan plan = session.routing.plan(this, request).plan();
        if (plan == null) {
            if (!authorize()) return;
            if (session.batches != null) {
                session.selected = session.batches.remaining();
                session.groups.put(session.target, session.selected);
                session.checks.remove(session.target);
                session.batches = null;
            }
            session.copyTitle = "本组链接暂时无法交付";
            showCopy();
            return;
        }
        if (!plan.targetPackage().equals(session.target)) { failure("规则已不可用，请重新识别。"); return; }
        open(request, plan);
    }
    private void openTools(String link) {
        if (!authorize()) return;
        LinkToolsActivity.open(this, link, session.source);
        finish();
    }
    private void openSingle(String link, String target) {
        Bundle request = singleRequest(link);
        LaunchPlanner.PlanningResult result = session.routing.plan(this, request);
        if ("no_match".equals(result.reason()) && RouteLink.validHttp(link)) {
            if (session.shared && (!target.isEmpty() || !new BrowserStore(this).selectedPackage().isEmpty()))
                openBrowser(link, target);
            else openTools(link);
            return;
        }
        LaunchPlanner.Plan plan = result.plan();
        if (plan == null || !plan.targetPackage().equals(target)) {
            failure("未找到可用且唯一的规则，请在模块内检查匹配条件。"); return;
        }
        open(request, plan);
    }
    private void openBrowser(String link, String target) {
        String url = session.keepOriginal ? link : session.routing.cleanup().clean(link);
        Intent direct = BrowserApps.viewIntent(this, url, target);
        if (!authorize()) return;
        if (direct == null || !target.equals(new BrowserStore(this).selectedPackage())) {
            failure("未找到可用的默认浏览器，请检查浏览器设置。"); return;
        }
        try {
            startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
            finish();
        } catch (RuntimeException unavailable) { failure("浏览器无法打开该链接。"); }
    }
    private void open(Bundle request, LaunchPlanner.Plan plan) {
        try {
            Intent ready = LaunchPlanner.directIfReady(this, plan);
            if (!authorize()) return;
            boolean transit = ready == null;
            if (transit) {
                String token = BridgeProvider.issueChoice(request, session.identity);
                if (token == null) { failure("无法创建流转请求，请重新识别。"); return; }
                ready = new Intent(this, TransitActivity.class).putExtra("token", token);
            }
            if (session.batches != null) session.batches.launch(this, ready, transit, session.began + SESSION_TTL);
            else { startActivity(ready); finish(); }
        } catch (RuntimeException unavailable) { failure("目标应用无法处理该链接，请检查应用和规则。"); }
    }
    private Bundle singleRequest(String link) {
        Bundle request = request();
        request.putString("url", link);
        return request;
    }
    private Bundle batchRequest() {
        Bundle request = request();
        request.putStringArrayList("links", new ArrayList<>(session.batches == null ? session.selected : session.batches.current()));
        return request;
    }
    private Bundle request() {
        Bundle request = new Bundle();
        request.putString("source", session.source);
        request.putBoolean("ephemeral", true);
        request.putBoolean("clipboard", session.clipboard);
        request.putBoolean(LaunchPlanner.KEEP_ORIGINAL, session.keepOriginal);
        return request;
    }
    private void copySelected() {
        if (!authorize()) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) { failure("剪贴板当前不可用。"); return; }
        clipboard.setPrimaryClip(ClipData.newPlainText("已选链接", String.join("\n", session.selected)));
        Toast.makeText(this, "已复制 " + session.selected.size() + " 条链接", Toast.LENGTH_SHORT).show(); finish();
    }
    private String appLabel(String target) {
        try { return getPackageManager().getApplicationLabel(getPackageManager().getApplicationInfo(target, 0)).toString(); }
        catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException ignored) { return target; }
    }
    private void failure(String message) {
        main.removeCallbacks(expire);
        if (session != null) {
            session.closed = true;
            if (session.batches != null) session.batches.close();
        }
        DragMenuUi.showActions(this, message, List.of("关闭"), ignored -> finish());
    }
}
