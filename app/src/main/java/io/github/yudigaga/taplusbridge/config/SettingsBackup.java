package io.github.yudigaga.taplusbridge.config;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import com.google.gson.JsonParser;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.capture.CaptureBroker;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.rules.LinkRuleEntry;
import io.github.yudigaga.taplusbridge.rules.RuleJsonCodec;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.runtime.RuntimePublisher;
import io.github.yudigaga.taplusbridge.translation.TranslationSettings;
import io.github.yudigaga.taplusbridge.translation.TranslationStore;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A versioned, explicit subset of settings. Online snapshots and device credentials stay local. */
public final class SettingsBackup {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final String FORMAT = "taplus-bridge-settings";
    private static final Map<String, String> SWITCHES = Map.of(
            "enabled", "应用流转", "native", "原生目标兜底", "recognition", "识别增强",
            ConfigStore.LINK_TOOLS_KEY, "链接工具",
            "capture", "聊天卡片", "google_lens", "识图", ConfigStore.CLOUD_LINK_HANDOFF_KEY, "网盘链接适配",
            ConfigStore.SCOPE_CAPTURE_KEY, "截图兜底", ConfigStore.SCOPE_LINK_PROBE_KEY, "补点");
    private final Context context;
    private final ConfigStore config;
    private final RuleRepository rules;
    private final BrowserStore browser;
    private final TranslationStore translation;

    public SettingsBackup(Context context) {
        this.context = context;
        config = new ConfigStore(context);
        rules = new RuleRepository(context);
        browser = new BrowserStore(context);
        translation = new TranslationStore(context);
    }

    private record Data(Map<String, Boolean> switches, SourceScopePolicy scope, RecognitionChannels channels,
                        AppPolicies policies, DragSettings drag, ResultWindowSettings window, QueryCleanup cleanup,
                        List<LinkRuleEntry> manual, Set<String> disabled, String browser, TranslationSettings translation) {
        String encode() {
            try {
                JSONObject root = new JSONObject().put("format", FORMAT).put("version", 1);
                for (var entry : switches.entrySet()) root.put(entry.getKey(), entry.getValue());
                String json = root.put("scope", new JSONObject(scope.encode()))
                        .put("channels", new JSONObject(channels.toJson()))
                        .put("apps", new JSONObject(policies.toJson()))
                        .put("drag", new JSONObject(drag.toJson()))
                        .put("window", new JSONObject(window.toJson()))
                        .put("cleanup", new JSONObject(cleanup.toJson()))
                        .put("manual", new JSONArray(RuleJsonCodec.encode(manual)))
                        .put("disabledTargets", new JSONArray(disabled))
                        .put("browser", browser)
                        .put("translation", new JSONObject().put("mode", translation.mode.name())
                                .put("appComponent", translation.appComponent).put("appAction", translation.appAction)
                                .put("model", translation.model).put("targetLanguage", translation.targetLanguage)
                                .put("systemPrompt", translation.systemPrompt)).toString();
                if (json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
                    throw new IllegalArgumentException("设置备份超过 2 MiB");
                return json;
            } catch (JSONException malformed) { throw new IllegalArgumentException("设置备份无效", malformed); }
        }

        void write(SharedPreferences.Editor editor) {
            switches.forEach(editor::putBoolean);
            editor.putString(SourceScopePolicy.KEY, scope.encode())
                    .putString(RecognitionChannels.KEY, channels.toJson())
                    .putString(AppPolicies.KEY, policies.toJson())
                    .putString(DragSettings.KEY, drag.toJson())
                    .putString(ResultWindowSettings.KEY, window.toJson())
                    .putString(QueryCleanup.KEY, cleanup.toJson());
        }
    }

    private Data current() {
        Map<String, Boolean> switches = new LinkedHashMap<>();
        switches.put("enabled", config.enabled());
        switches.put("native", config.nativeEnabled());
        switches.put("recognition", config.recognitionEnabled());
        switches.put(ConfigStore.LINK_TOOLS_KEY, config.linkToolsEnabled());
        switches.put("capture", config.captureEnabled());
        switches.put("google_lens", config.lensEnabled());
        switches.put(ConfigStore.CLOUD_LINK_HANDOFF_KEY, config.cloudLinkHandoffEnabled());
        switches.put(ConfigStore.SCOPE_CAPTURE_KEY, config.scopeCaptureEnabled());
        switches.put(ConfigStore.SCOPE_LINK_PROBE_KEY, config.scopeLinkProbeEnabled());
        return new Data(switches, config.sourceScope(), config.recognitionChannels(), config.appPolicies(),
                config.getDragSettings(), config.getResultWindowSettings(), config.queryCleanup(),
                rules.manualRules(), new TreeSet<>(rules.disabledTargets()), browser.selectedPackage(), translation.load());
    }

    public String exportJson() { return ConfigStore.readCommitted(() -> current().encode()); }

    private Data parse(String json) {
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("请选择 2 MiB 以内的设置备份");
        try {
            RuleJsonCodec.requireSyntax(json, 40000);
            JSONObject root = new JSONObject(json);
            if (!FORMAT.equals(root.get("format")) || !Integer.valueOf(1).equals(root.get("version")))
                throw new IllegalArgumentException("备份格式或版本不支持");
            var checked = JsonParser.parseString(json).getAsJsonObject();
            if (!root.has(ConfigStore.LINK_TOOLS_KEY)) {
                root.put(ConfigStore.LINK_TOOLS_KEY, true);
                checked.addProperty(ConfigStore.LINK_TOOLS_KEY, true);
            }
            Map<String, Boolean> switches = new LinkedHashMap<>();
            for (String key : SWITCHES.keySet()) switches.put(key, (Boolean) root.get(key));
            Set<String> disabled = new TreeSet<>();
            JSONArray targets = root.getJSONArray("disabledTargets");
            for (int i = 0; i < targets.length(); i++) disabled.add((String) targets.get(i));
            String browser = (String) root.get("browser");
            if (!browser.isEmpty() && !HostPolicy.validTarget(browser)) throw new IllegalArgumentException();
            JSONObject tr = root.getJSONObject("translation");
            TranslationSettings portable = new TranslationSettings(TranslationSettings.Mode.valueOf(tr.getString("mode")),
                    tr.getString("appComponent"), tr.getString("appAction"), "", "",
                    tr.getString("model"), tr.getString("targetLanguage"), tr.getString("systemPrompt"));
            portable.validatePortable();
            Data data = new Data(switches, SourceScopePolicy.parse(root.getJSONObject("scope").toString()),
                    RecognitionChannels.parse(root.getJSONObject("channels").toString()),
                    AppPolicies.parse(root.getJSONObject("apps").toString()),
                    DragSettings.parse(root.getJSONObject("drag").toString()),
                    ResultWindowSettings.parse(root.getJSONObject("window").toString()),
                    QueryCleanup.parse(root.getJSONObject("cleanup").toString()),
                    RuleJsonCodec.decode(root.getJSONArray("manual").toString()), disabled, browser, portable);
            // Reject fields discarded or coerced by permissive platform JSON readers.
            if (root.getJSONObject("cleanup").getInt("schema") == 1) {
                var legacy = checked.getAsJsonObject("cleanup");
                legacy.addProperty("schema", 2);
                legacy.addProperty("exceptions", "");
            }
            if (!checked.equals(JsonParser.parseString(data.encode()))) throw new IllegalArgumentException();
            rules.validateRestore(data.manual, data.disabled);
            return data;
        } catch (JSONException | RuntimeException invalid) {
            throw new IllegalArgumentException("设置备份无效，请检查格式、版本及规则数量", invalid);
        }
    }

    public static final class Preview {
        private final String before, summary;
        private final Data after;
        private Preview(String before, Data after, String summary) {
            this.before = before;
            this.after = after;
            this.summary = summary;
        }
        public String summary() { return summary; }
    }

    public Preview preview(String json) {
        Data after = parse(json);
        Data before = ConfigStore.readCommitted(this::current);
        return new Preview(before.encode(), after, differences(before, after));
    }

    private String differences(Data before, Data after) {
        List<String> lines = new ArrayList<>();
        after.switches.forEach((key, value) -> {
            if (!value.equals(before.switches.get(key))) lines.add(SWITCHES.get(key) + (value ? " → 开启" : " → 关闭"));
        });
        if (!before.manual.equals(after.manual)) lines.add("替换手动规则 " + before.manual.size() + " → " + after.manual.size() + " 条");
        if (!before.disabled.equals(after.disabled)) lines.add("停用目标 " + before.disabled.size() + " → " + after.disabled.size() + " 个");
        if (!before.scope.encode().equals(after.scope.encode())) lines.add("生效范围 → " + (!after.scope.managed ? "沿用宿主"
                : (after.scope.mode == SourceScopePolicy.Mode.BLACKLIST ? "黑名单 " : "白名单 ") + after.scope.packages().size() + " 个"));
        if (!before.channels.toJson().equals(after.channels.toJson())) lines.add("更新识别通道");
        if (!before.policies.toJson().equals(after.policies.toJson())) lines.add("替换分应用策略，共 " + after.policies.packages().size() + " 个");
        if (!before.drag.toJson().equals(after.drag.toJson())) lines.add("更新手势、延迟及分享目标");
        if (!before.window.equals(after.window)) lines.add("更新小窗布局与手势");
        if (!before.cleanup.toJson().equals(after.cleanup.toJson())) lines.add("参数清理 → " + (after.cleanup.enabled() ? "开启" : "关闭"));
        if (!before.browser.equals(after.browser)) lines.add("默认浏览器 → " + (after.browser.isEmpty() ? "跟随系统" : after.browser));
        TranslationSettings old = before.translation, tr = after.translation;
        if (old.mode != tr.mode || !old.appComponent.equals(tr.appComponent) || !old.appAction.equals(tr.appAction)
                || !old.model.equals(tr.model) || !old.targetLanguage.equals(tr.targetLanguage) || !old.systemPrompt.equals(tr.systemPrompt))
            lines.add("更新翻译偏好，目标语言为" + tr.targetLanguage);
        if (lines.isEmpty()) lines.add("可迁移设置与本机一致");

        Set<String> missing = new TreeSet<>(after.disabled);
        missing.addAll(after.scope.blacklist);
        missing.addAll(after.scope.whitelist);
        missing.addAll(after.policies.packages());
        for (LinkRuleEntry entry : after.manual) {
            if (!"*".equals(entry.sourcePackage)) missing.add(entry.sourcePackage);
            missing.add(entry.targetPackage);
        }
        for (String component : after.drag.shareTargets) missing.add(ComponentName.unflattenFromString(component).getPackageName());
        if (!after.browser.isEmpty()) missing.add(after.browser);
        ComponentName translator = ComponentName.unflattenFromString(tr.appComponent);
        if (translator != null) missing.add(translator.getPackageName());
        for (var app : context.getPackageManager().getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS))
            missing.remove(app.packageName);
        if (!missing.isEmpty()) lines.add("\n未安装的应用，恢复后保留选择\n" + String.join("\n", missing));
        lines.add("\n解冻授权、翻译接口和密钥保留本机设置，换机后需重新配置。在线规则缓存保持不变。");
        return String.join("\n", lines);
    }

    public void restore(Preview preview) {
        if (android.os.Process.myUid() / 100000 != 0) throw new IllegalStateException("请在主用户中恢复设置");
        ConfigStore.readCommitted(() -> {
            if (!preview.before.equals(exportJson())) throw new IllegalStateException("设置已变化，请重新预览备份");
            Data next = preview.after;
            String oldBrowser = browser.selectedPackage();
            rules.restoreUserRules(next.manual, next.disabled, () -> {
                if (!browser.save(next.browser)) throw new IllegalStateException("浏览器设置保存失败");
                try {
                    translation.restorePortable(next.translation, () -> config.restorePreferences(next::write));
                } catch (RuntimeException failure) {
                    if (!browser.save(oldBrowser)) throw new IllegalStateException("浏览器设置恢复失败，请检查存储空间", failure);
                    throw failure;
                }
            });
            return null;
        });
        CaptureBroker.cancelCurrent(context);
        context.sendBroadcast(new Intent(ConfigStore.SOURCE_SCOPE_CHANGED).setPackage(HostPolicy.HOST_PACKAGE));
        RuntimePublisher.publishSavedSettings(context);
    }
}
