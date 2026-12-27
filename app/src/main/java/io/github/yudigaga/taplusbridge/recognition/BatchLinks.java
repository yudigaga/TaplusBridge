package io.github.yudigaga.taplusbridge.recognition;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** A bounded, ordered snapshot of supplied download links; never silently truncates a batch. */
public final class BatchLinks {
    public static final String LINKS_KEY = "links";
    public static final int MAX_LINKS = 64, MAX_CHARS = 24 * 1024, MAX_BYTES = 32 * 1024;
    private BatchLinks() { }

    public static List<String> normalize(Object value) {
        if (!(value instanceof List<?> supplied) || supplied.isEmpty() || supplied.size() > MAX_LINKS)
            throw invalid();
        List<List<String>> batches = split(supplied);
        if (batches.size() != 1) throw invalid();
        return List.copyOf(new LinkedHashSet<>(batches.get(0)));
    }

    static final class Budget {
        int groups, count, chars, bytes;
        boolean append(int length, int size) {
            boolean next = count == MAX_LINKS || chars + 1 + length > MAX_CHARS || bytes + 1 + size > MAX_BYTES;
            if (next) count = chars = bytes = 0;
            if (count == 0) groups++;
            int separator = count++ == 0 ? 0 : 1;
            chars += separator + length;
            bytes += separator + size;
            return next;
        }
    }

    /** Budget the exact newline-joined string used for delivery. Hash duplicates remain user-selectable. */
    public static List<List<String>> split(List<?> supplied) {
        if (supplied.isEmpty() || supplied.size() > LinkExtractor.MAX_RESULTS) throw invalid();
        List<List<String>> batches = new ArrayList<>();
        List<String> batch = new ArrayList<>();
        Budget budget = new Budget();
        for (Object item : supplied) {
            if (!(item instanceof String link) || !RouteLink.protocolRule(RouteLink.ruleKey(link))) throw invalid();
            int size = link.getBytes(StandardCharsets.UTF_8).length;
            if (budget.append(link.length(), size)) {
                batches.add(List.copyOf(batch));
                batch.clear();
            }
            batch.add(link);
        }
        batches.add(List.copyOf(batch));
        return List.copyOf(batches);
    }

    /** The inspected 115 direct magnet/ed2k receiver preserves the whole multiline editor payload. */
    public static boolean supportedTarget(String packageName) {
        return "com.ylmf.androidclient".equals(packageName);
    }

    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid_batch_links"); }
}
