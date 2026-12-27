package io.github.yudigaga.taplusbridge.recognition;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sort only evidence for the selected content. Equal addresses retain all supporting channels. */
public final class SceneCandidates {
    public enum Origin {
        SELECTED("选中文字"), TOUCH("触点链接"), CARD("卡片地址"), PROBE("本次跳转"),
        CLIPBOARD("剪贴板"), SHARED("分享文本"), NATIVE("原生正文"), ASSIST("页面正文"),
        SERVER("宿主推荐"), QR("图片二维码"), OCR("图片文字"), REPAIRED("断行拼接");
        public final String label;
        Origin(String label) { this.label = label; }
    }
    public record Candidate(String url, List<Origin> origins) {
        public boolean needsReview() { return origins.get(0).ordinal() >= Origin.QR.ordinal(); }
        public int mask() {
            int result=0;
            for (Origin origin : origins) result |= 1 << origin.ordinal();
            return result;
        }
    }

    private final Map<String,EnumSet<Origin>> entries = new LinkedHashMap<>();
    public void add(String url, Origin origin) {
        if (origin == null || !RouteLink.valid(url)) return;
        var reasons = entries.get(url);
        if (reasons != null) reasons.add(origin);
        else if (entries.size() < LinkExtractor.MAX_RESULTS) entries.put(url, EnumSet.of(origin));
    }
    public void addAll(List<String> urls, Origin origin) {
        for (String url : urls) add(url, origin);
    }
    public boolean contains(String url) { return entries.containsKey(url); }
    public void clear() { entries.clear(); }
    public List<Candidate> ordered() {
        List<Candidate> results = new ArrayList<>();
        entries.forEach((url, reasons) -> results.add(new Candidate(url, List.copyOf(reasons))));
        results.sort(Comparator.comparingInt(item -> item.origins().get(0).ordinal()));
        return List.copyOf(results);
    }
    public List<String> urls() {
        List<String> result = new ArrayList<>();
        for (Candidate entry : ordered()) result.add(entry.url());
        return List.copyOf(result);
    }
    public int[] masks() { return ordered().stream().mapToInt(Candidate::mask).toArray(); }
    public static String describe(int mask) {
        if (mask < 1 || mask >= 1 << Origin.values().length) throw new IllegalArgumentException("unknown_origin");
        List<String> result = new ArrayList<>();
        for (Origin origin : Origin.values()) if ((mask & (1 << origin.ordinal())) != 0) result.add(origin.label);
        return String.join(" · ", result) + ((mask & ((1 << Origin.QR.ordinal()) - 1)) == 0 ? " · 请核对" : "");
    }
}
