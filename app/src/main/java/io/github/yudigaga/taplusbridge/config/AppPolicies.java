package io.github.yudigaga.taplusbridge.config;

import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.json.JSONException;
import org.json.JSONObject;

/** Only explicit choices are stored. Missing fields follow the current global values. */
public final class AppPolicies {
    public static final String KEY = "app_policies";
    public static final int MAX_BYTES = 64_000;
    private static final Overrides INHERIT = new Overrides(null, null, null, null);
    private final Map<String, Overrides> apps;

    public record Overrides(Boolean ocr, Boolean linkProbe, Integer recognitionDelay, Integer dragDelay) {
        public Overrides {
            checkDelay(recognitionDelay);
            checkDelay(dragDelay);
        }
        private static void checkDelay(Integer value) {
            if (value != null && (value < DragSettings.MIN_STAGE_DELAY || value > DragSettings.MAX_STAGE_DELAY))
                throw invalid();
        }
    }

    private AppPolicies(Map<String, Overrides> entries) {
        apps = Collections.unmodifiableMap(entries);
    }
    public static AppPolicies empty() { return new AppPolicies(Map.of()); }
    public Set<String> packages() { return apps.keySet(); }
    public Overrides get(String source) { return source == null ? INHERIT : apps.getOrDefault(source, INHERIT); }
    public AppPolicies with(String source, Overrides choices) {
        if (!HostPolicy.validTarget(source) || choices == null) throw invalid();
        Map<String, Overrides> changed = new TreeMap<>(apps);
        if (INHERIT.equals(choices)) changed.remove(source);
        else changed.put(source, choices);
        return new AppPolicies(changed);
    }
    public boolean linkProbeFor(String source, SourceScopePolicy scope, boolean global) {
        if (!scope.allows(source)) return false;
        Boolean override = get(source).linkProbe();
        return override == null ? global : override;
    }
    public int recognitionDelayFor(String source, SourceScopePolicy scope, int global) {
        Integer override = get(source).recognitionDelay();
        return override != null && scope.allows(source) ? override : global;
    }
    public int dragDelayFor(String source, SourceScopePolicy scope, int global) {
        Integer override = get(source).dragDelay();
        return override != null && scope.allows(source) ? override : global;
    }
    public String toJson() {
        try {
            JSONObject entries = new JSONObject();
            for (var entry : apps.entrySet()) {
                Overrides value = entry.getValue();
                entries.put(entry.getKey(), new JSONObject()
                        .put("ocr", value.ocr()).put("linkProbe", value.linkProbe())
                        .put("recognitionDelay", value.recognitionDelay()).put("dragDelay", value.dragDelay()));
            }
            String raw = new JSONObject().put("schema", 1).put("apps", entries).toString();
            if (raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
                throw new IllegalArgumentException("分应用策略过多，请减少单独设置的应用");
            return raw;
        } catch (JSONException failure) { throw invalid(); }
    }
    public static AppPolicies parse(String raw) {
        try {
            if (raw == null || raw.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw invalid();
            JSONObject data = new JSONObject(raw);
            if (data.length() != 2 || !Integer.valueOf(1).equals(data.get("schema"))) throw invalid();
            JSONObject entries = data.getJSONObject("apps");
            Map<String, Overrides> checked = new TreeMap<>();
            for (var keys = entries.keys(); keys.hasNext();) {
                String source = keys.next();
                if (!HostPolicy.validTarget(source)) throw invalid();
                JSONObject value = entries.getJSONObject(source);
                Overrides choices = new Overrides((Boolean) value.opt("ocr"), (Boolean) value.opt("linkProbe"),
                        (Integer) value.opt("recognitionDelay"), (Integer) value.opt("dragDelay"));
                int fields = (choices.ocr() == null ? 0 : 1) + (choices.linkProbe() == null ? 0 : 1)
                        + (choices.recognitionDelay() == null ? 0 : 1) + (choices.dragDelay() == null ? 0 : 1);
                if (fields == 0 || value.length() != fields) throw invalid();
                checked.put(source, choices);
            }
            return new AppPolicies(checked);
        } catch (JSONException | ClassCastException malformed) { throw invalid(); }
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("分应用策略无效，请重新设置"); }
}
