package io.github.yudigaga.taplusbridge.config;

import android.net.Uri;
import io.github.yudigaga.taplusbridge.recognition.RedirectLink;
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
import java.util.function.Consumer;
import java.util.function.Predicate;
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
            new SiteRules(List.of("youtube.com", "youtu.be"), List.of("si")),
            new SiteRules(List.of("douyin.com", "iesdouyin.com"), List.of("share_iid", "share_app_id",
                    "share_link_id", "share_source", "share_channel", "share_platform")),
            new SiteRules(List.of("xiaohongshu.com", "xhslink.com"), List.of("share_from_user_hidden",
                    "share_id", "share_channel", "xhsshare", "xsec_source")),
            new SiteRules(List.of("weibo.com", "weibo.cn"), List.of("wm", "luicode", "lfid")),
            new SiteRules(List.of("zhihu.com"), List.of("utm_psn", "utm_oi", "utm_division", "utm_chl")),
            new SiteRules(List.of("mp.weixin.qq.com"), List.of("scene", "subscene", "from", "isappinstalled",
                    "clicktime", "enterid", "ascene", "sharer_shareinfo", "sharer_shareinfo_first")));
    private static final QueryCleanup DEFAULTS = new QueryCleanup(true, Map.of(), Set.of());
    private static final int MAX_REDIRECTS = 4;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_.~-]{1,128}");
    private static final Pattern SIGNED = Pattern.compile(
            "(?i)(?:.*(?:signature|credential|token|accesskey|authkey|auth_key|api_key|hmac|nonce).*"
            + "|(?:.*[-_])?(?:sig|sign|signed|auth|authorization|expires?|expiry|timestamp|policy|key|hash|hmac|md5)"
            + "|key-pair-id|w_rid|wts|wssecret|wstime|x-amz-.*|x-goog-.*|x-oss-.*|q-sign-.*|hdnts|hdnea)");
    private static final Set<String> PASSWORDS = Set.of("pwd", "password", "passcode");
    private static final Set<String> PROTECTED = Set.of("code", "state", "client_id", "redirect_uri", "response_type",
            "access_code", "extract_code", "sharepwd", "share_pwd", "pass_code", "surl", "sharekey",
            "__biz", "mid", "idx", "sn", "chksm");
    private final boolean enabled;
    private final Map<String, Set<String>> domains;
    private final Set<String> exceptions;

    private QueryCleanup(boolean enabled, Map<String, Set<String>> domains, Set<String> exceptions) {
        this.enabled = enabled;
        this.domains = domains;
        this.exceptions = exceptions;
    }

    public static QueryCleanup defaults() { return DEFAULTS; }
    public static QueryCleanup disabled() { return new QueryCleanup(false, Map.of(), Set.of()); }
    public boolean enabled() { return enabled; }

    public static QueryCleanup fromEditor(boolean enabled, String text) {
        return fromEditor(enabled, text, "");
    }

    public static QueryCleanup fromEditor(boolean enabled, String text, String excluded) {
        if (text == null || excluded == null) throw invalid();
        if (text.length() + excluded.length() > 16384)
            throw new IllegalArgumentException("手动规则和例外域名合计不能超过 16384 个字符");
        Map<String, Set<String>> domains = new LinkedHashMap<>();
        int number = 0;
        for (String line : text.split("\\r\\n|[\\r\\n]")) {
            number++;
            if (line.trim().isEmpty()) continue;
            String[] fields = line.trim().split("\\s+");
            String domain = fields[0].toLowerCase(Locale.ROOT);
            if (fields.length < 2 || !validDomain(domain))
                throw new IllegalArgumentException("手动规则第 " + number + " 行请填写完整域名和参数名，用空格分隔");
            Set<String> names = domains.computeIfAbsent(domain, ignored -> new LinkedHashSet<>());
            for (int i = 1; i < fields.length; i++) {
                if (!NAME.matcher(fields[i]).matches() || SIGNED.matcher(fields[i]).matches()
                        || PASSWORDS.contains(fields[i].toLowerCase(Locale.ROOT)))
                    throw new IllegalArgumentException("手动规则第 " + number + " 行参数名无效，不能清理签名、授权参数或提取码");
                names.add(fields[i]);
            }
        }
        Set<String> exceptions = new LinkedHashSet<>();
        number = 0;
        for (String line : excluded.split("\\r\\n|[\\r\\n]")) {
            number++;
            String domain = line.trim().toLowerCase(Locale.ROOT);
            if (domain.isEmpty()) continue;
            if (!validDomain(domain))
                throw new IllegalArgumentException("例外域名第 " + number + " 行请只填写一个域名");
            exceptions.add(domain);
        }
        return new QueryCleanup(enabled, domains, exceptions);
    }

    private static boolean validDomain(String domain) {
        return domain.equals(RuleSchema.normalizeHostOrUrl(domain)) && RouteLink.validHttp("https://" + domain + "/");
    }

    public String exceptionsText() { return String.join("\n", exceptions); }
    public void forEachException(Consumer<String> visitor) { exceptions.forEach(visitor); }
    public boolean excludes(String url) {
        return !exceptions.isEmpty() && RouteLink.validHttp(url)
                && isExcluded(URI.create(url).getHost().toLowerCase(Locale.ROOT), null);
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
            return new JSONObject().put("schema", 2).put("enabled", enabled).put("rules", editorText())
                    .put("exceptions", exceptionsText()).toString();
        } catch (JSONException impossible) { throw invalid(); }
    }

    public static QueryCleanup parse(String raw) {
        if (raw == null || raw.length() > 32768) throw invalid();
        try {
            JSONObject data = new JSONObject(raw);
            if (!(data.get("schema") instanceof Integer schema) || !(data.get("enabled") instanceof Boolean enabled)
                    || !(data.get("rules") instanceof String rules))
                throw invalid();
            if (schema == 1 && data.length() == 3) return fromEditor(enabled, rules);
            if (schema == 2 && data.length() == 4 && data.get("exceptions") instanceof String excluded)
                return fromEditor(enabled, rules, excluded);
            throw invalid();
        } catch (JSONException malformed) { throw invalid(); }
    }

    public record Result(String url, boolean signed) {}
    public record Preview(String url, boolean signed, List<String> removed, String reason, int redirects) {}

    private static List<String> siteNames(String host, String path) {
        for (SiteRules site : SITES)
            for (String domain : site.domains())
                if (host.equals(domain) || host.endsWith("." + domain)) {
                    if ("mp.weixin.qq.com".equals(domain) && !("/s".equals(path) || path.startsWith("/s/"))) return List.of();
                    return site.names();
                }
        return List.of();
    }

    public String clean(String url) { return clean(url, null); }
    public String clean(String url, BiPredicate<String, String> customMatch) {
        return clean(url, customMatch, null);
    }
    public String clean(String url, BiPredicate<String, String> customMatch, Predicate<String> excluded) {
        return evaluate(url, false, customMatch, excluded).url();
    }
    public Result forRouting(String url) {
        Preview preview = evaluate(url, false, null, null);
        return new Result(preview.url(), preview.signed());
    }

    /** Explicit preview, copy and share may unwrap a target. Routing must retain the matched host. */
    public Preview preview(String url) { return evaluate(url, true, null, null); }

    private Preview evaluate(String original, boolean expand, BiPredicate<String, String> customMatch,
                             Predicate<String> excluded) {
        if (!enabled) return unchanged(original, "链接清理已关闭");
        if (!expand && (original == null || original.indexOf('?') < 0)) return unchanged(original, "没有查询参数");
        if (!RouteLink.validHttp(original)) return unchanged(original,
                RouteLink.valid(original) ? "磁力和 ed2k 链接保留原文" : "请输入完整有效的网页链接");
        List<String> removed = new ArrayList<>();
        String url = original;
        for (int depth = 0; ; depth++) {
            URI uri = URI.create(url);
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            if (isExcluded(host, excluded)) return unchanged(original, "命中例外域名，保留原链接");
            String query = uri.getRawQuery();
            if (query == null || query.isEmpty())
                return new Preview(url, false, List.copyOf(removed), "没有查询参数", depth);
            List<String> site = siteNames(host, uri.getRawPath());
            Set<String> manual = domains.getOrDefault(host, Set.of());
            List<String> retained = new ArrayList<>();
            int previous = removed.size();
            for (String field : query.split("&", -1)) {
                int equals = field.indexOf('=');
                String key = Uri.decode(equals < 0 ? field : field.substring(0, equals));
                if (SIGNED.matcher(key).matches())
                    return new Preview(original, true, List.of(), "含签名或授权参数，保留原链接", 0);
                String lower = key.toLowerCase(Locale.ROOT);
                if (!PASSWORDS.contains(lower) && !PROTECTED.contains(lower)
                        && (COMMON_NAMES.contains(key) || site.contains(key) || manual.contains(key)
                        || customMatch != null && customMatch.test(host, key))) removed.add(key);
                else retained.add(field);
            }
            if (expand) {
                RedirectLink.Target target = RedirectLink.inspect(uri);
                switch (target.status()) {
                    case AMBIGUOUS -> { return unchanged(original, "跳转目标不唯一，保留原链接"); }
                    case INVALID -> { return unchanged(original, "跳转目标无效，保留原链接"); }
                    case VALID -> {
                        if (depth >= MAX_REDIRECTS) return unchanged(original, "跳转超过 4 层，保留原链接");
                        if (retained.size() != 1 || !retained.get(0).equals(target.field()) || uri.getRawFragment() != null)
                            return unchanged(original, "跳转地址含其他参数或片段，保留原链接");
                        url = target.url();
                        continue;
                    }
                    case DIRECT -> { }
                }
            }
            if (previous == removed.size())
                return new Preview(url, false, List.copyOf(removed), "未匹配追踪参数", depth);
            int start = url.indexOf('?');
            String cleaned = url.substring(0, start) + (retained.isEmpty() ? "" : "?" + String.join("&", retained))
                    + url.substring(start + query.length() + 1);
            return new Preview(cleaned, false, List.copyOf(removed), "", depth);
        }
    }

    private boolean isExcluded(String host, Predicate<String> projected) {
        if (exceptions.isEmpty() && projected == null) return false;
        for (int first = 0; ; ) {
            String suffix = host.substring(first);
            if (exceptions.contains(suffix) || projected != null && projected.test(suffix)) return true;
            first = host.indexOf('.', first) + 1;
            if (first == 0) return false;
        }
    }

    private static Preview unchanged(String url, String reason) {
        return new Preview(url, false, List.of(), reason, 0);
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("链接清理规则文件格式不正确");
    }
}
