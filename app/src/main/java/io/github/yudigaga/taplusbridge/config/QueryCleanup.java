package io.github.yudigaga.taplusbridge.config;

import android.net.Uri;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.rules.RuleSchema;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Built-ins cover site subdomains. Manual rules match only the exact host and decoded name. */
public final class QueryCleanup {
    public static final String KEY = "query_cleanup";
    public static final List<String> COMMON_NAMES = List.of(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id",
            "utm_source_platform", "utm_creative_format", "utm_marketing_tactic",
            "fbclid", "gclid", "dclid", "gbraid", "wbraid", "msclkid", "ttclid", "twclid");
    public record SiteRules(List<String> domains, List<String> names) {}
    public static final List<SiteRules> SITES = List.of(
            new SiteRules(List.of("bilibili.com", "b23.tv"), List.of("spm_id_from", "vd_source")),
            new SiteRules(List.of("taobao.com", "tmall.com"), List.of("spm")),
            new SiteRules(List.of("jd.com"), List.of("pvid")),
            new SiteRules(List.of("instagram.com"), List.of("igsh", "igshid")),
            new SiteRules(List.of("youtube.com", "youtu.be"), List.of("si")));
    private static final QueryCleanup DEFAULTS = new QueryCleanup(true, Map.of());
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.~-]{1,128}");
    private static final Pattern SIGNED = Pattern.compile(
            "(?i)(?:.*(?:signature|credential|token|accesskey|authkey|auth_key|api_key|hmac|nonce).*"
            + "|(?:.*[-_])?(?:sig|sign|signed|auth|authorization|expires?|expiry|timestamp|policy|key|hash|hmac|md5)"
            + "|key-pair-id|w_rid|wts|wssecret|wstime|x-amz-.*|x-goog-.*|x-oss-.*|q-sign-.*|hdnts|hdnea)");
    private static final Set<String> PASSWORDS = Set.of("pwd", "password", "passcode");
    private final boolean enabled;
    private final Map<String, Set<String>> domains;

    private QueryCleanup(boolean enabled, Map<String, Set<String>> domains) {
        this.enabled = enabled;
        this.domains = domains;
    }

    public static QueryCleanup defaults() { return DEFAULTS; }
    public static QueryCleanup disabled() { return new QueryCleanup(false, Map.of()); }
    public boolean enabled() { return enabled; }

    public static QueryCleanup fromEditor(boolean enabled, String text) {
        if (text == null || text.length() > 16384) throw invalid();
        Map<String, Set<String>> domains = new LinkedHashMap<>();
        for (String line : text.split("[\\r\\n]+")) {
            if (line.trim().isEmpty()) continue;
            String[] fields = line.trim().split("\\s+");
            String domain = fields[0].toLowerCase(Locale.ROOT);
            if (fields.length < 2 || !domain.equals(RuleSchema.normalizeHostOrUrl(domain))
                    || !RouteLink.validHttp("https://" + domain + "/")) throw invalid();
            Set<String> names = domains.computeIfAbsent(domain, ignored -> new LinkedHashSet<>());
            for (int i = 1; i < fields.length; i++) {
                if (!NAME.matcher(fields[i]).matches() || SIGNED.matcher(fields[i]).matches()
                        || PASSWORDS.contains(fields[i].toLowerCase(Locale.ROOT))) throw invalid();
                names.add(fields[i]);
            }
        }
        return new QueryCleanup(enabled, domains);
    }

    public void forEachCustomRule(BiConsumer<String, String> visitor) {
        domains.forEach((domain, names) -> names.forEach(name -> visitor.accept(domain, name)));
    }

    public String editorText() {
        List<String> lines = new ArrayList<>();
        domains.forEach((domain, names) -> lines.add(domain + " " + String.join(" ", names)));
        return String.join("\n", lines);
    }

    public String toJson() {
        try {
            return new JSONObject().put("schema", 1).put("enabled", enabled).put("rules", editorText()).toString();
        } catch (JSONException impossible) { throw invalid(); }
    }

    public static QueryCleanup parse(String raw) {
        if (raw == null || raw.length() > 32768) throw invalid();
        try {
            JSONObject data = new JSONObject(raw);
            if (data.length() != 3 || !Integer.valueOf(1).equals(data.get("schema"))
                    || !(data.get("enabled") instanceof Boolean enabled) || !(data.get("rules") instanceof String rules))
                throw invalid();
            return fromEditor(enabled, rules);
        } catch (JSONException malformed) { throw invalid(); }
    }

    public record Result(String url, boolean signed) {}

    private static List<String> siteNames(String host) {
        for (SiteRules site : SITES)
            for (String domain : site.domains())
                if (host.equals(domain) || host.endsWith("." + domain)) return site.names();
        return List.of();
    }

    public String clean(String url) { return forRouting(url).url(); }
    public String clean(String url, BiPredicate<String, String> customMatch) {
        return forRouting(url, customMatch).url();
    }
    public Result forRouting(String url) { return forRouting(url, null); }
    private Result forRouting(String url, BiPredicate<String, String> customMatch) {
        if (!enabled || url == null || url.indexOf('?') < 0 || !RouteLink.validHttp(url)) return new Result(url, false);
        URI uri = URI.create(url);
        String query = uri.getRawQuery();
        if (query == null || query.isEmpty()) return new Result(url, false);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        List<String> site = siteNames(host);
        Set<String> manual = domains.getOrDefault(host, Set.of());
        List<String> retained = new ArrayList<>();
        boolean changed = false;
        for (String field : query.split("&", -1)) {
            int equals = field.indexOf('=');
            String key = Uri.decode(equals < 0 ? field : field.substring(0, equals));
            if (SIGNED.matcher(key).matches()) return new Result(url, true);
            if (COMMON_NAMES.contains(key) || site.contains(key) || manual.contains(key)
                    || customMatch != null && !PASSWORDS.contains(key.toLowerCase(Locale.ROOT))
                    && customMatch.test(host, key)) changed = true;
            else retained.add(field);
        }
        if (!changed) return new Result(url, false);
        int start = url.indexOf('?');
        return new Result(url.substring(0, start) + (retained.isEmpty() ? "" : "?" + String.join("&", retained))
                + url.substring(start + query.length() + 1), false);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("请每行填写完整域名和要删除的参数名，用空格分隔。不能清理签名、授权参数或提取码。");
    }
}
