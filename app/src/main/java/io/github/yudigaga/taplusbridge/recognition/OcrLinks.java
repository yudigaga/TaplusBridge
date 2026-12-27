package io.github.yudigaga.taplusbridge.recognition;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** OCR repairs are review candidates only. Never invent missing characters or cross paragraphs. */
public final class OcrLinks {
    private static final Pattern HASH = Pattern.compile("(?i)(magnet:\\?xt=urn:btih:)([a-z2-7\\d\\s]{32,100})(?![a-z0-9])");
    private static final Pattern FILE = Pattern.compile("(?i)ed2k://\\|file\\|([^|\\r\\n]{1,2048})\\|(\\d{1,20})\\|([a-f0-9\\s]{32,96})\\|/");
    private static final Pattern WEB = Pattern.compile("(?i)https?\\s*:\\s*/\\s*/");
    private static final Pattern WEB_GAP = Pattern.compile("(?<=[./?&=#%_-])\\s+|\\s+(?=[./?&=#%_-])");
    private OcrLinks() {}

    public record Reading(List<String> literal, List<String> repaired) {}

    public static Reading read(String text, boolean strict) {
        List<String> supplied = strict ? LinkExtractor.sharedText(text) : LinkExtractor.extract(text);
        List<String> verified = recover(text, supplied);
        if (verified.equals(supplied)) return new Reading(supplied,List.of());
        var literal = new LinkedHashSet<>(supplied);
        literal.retainAll(verified);
        var repaired = new LinkedHashSet<>(verified);
        repaired.removeAll(supplied);
        return new Reading(List.copyOf(literal), List.copyOf(repaired));
    }

    public static List<String> extract(String text) {
        return recover(text,LinkExtractor.extract(text));
    }

    private static List<String> recover(String text, List<String> supplied) {
        if (text == null || text.isBlank() || text.length() > LinkExtractor.MAX_INPUT_LENGTH) return List.of();
        var links = new LinkedHashSet<>(supplied);
        for (String paragraph : text.split("\\R\\h*\\R")) {
            if (links.size() >= LinkExtractor.MAX_RESULTS) break;
            Matcher files = FILE.matcher(paragraph);
            while (files.find()) {
                String candidate = "ed2k://|file|" + files.group(1) + "|" + files.group(2)
                        + "|" + files.group(3).replaceAll("\\s+","") + "|/";
                add(links, RouteLink.normalizePastedEd2k(candidate));
            }
            Matcher magnets = HASH.matcher(paragraph);
            while (magnets.find()) {
                String value = magnets.group(2);
                if (!value.matches("(?s).*\\s+.*") || magnets.end() < paragraph.length() && paragraph.charAt(magnets.end()) == '&') continue;
                add(links, magnets.group(1) + value.replaceAll("\\s+",""));
            }
            Matcher starts = WEB.matcher(paragraph);
            while (starts.find() && links.size() < LinkExtractor.MAX_RESULTS) {
                int end = Math.min(paragraph.length(), starts.start() + LinkExtractor.MAX_URL_LENGTH);
                String tail = paragraph.substring(starts.start(),end);
                int next = tail.indexOf("://", starts.end()-starts.start());
                if (next >= 0) {
                    int boundary = Math.max(tail.lastIndexOf('\n',next),tail.lastIndexOf(' ',next));
                    if (boundary > 0) tail = tail.substring(0,boundary);
                }
                if (tail.contains("…") || tail.contains("...")) continue;
                String joined = WEB_GAP.matcher(tail.replaceFirst("(?i)^(https?)\\s*:\\s*/\\s*/","$1://")).replaceAll("");
                if (joined.equals(tail)) continue;
                String candidate = joined.split("\\s+",2)[0];
                if (!RouteLink.validHttp(candidate)) continue;
                String prefix = tail.split("\\s+",2)[0];
                if (candidate.startsWith(prefix) && !candidate.equals(prefix)) links.remove(prefix);
                add(links,candidate);
            }
        }
        return List.copyOf(links);
    }

    private static void add(LinkedHashSet<String> links, String link) {
        if (links.size() < LinkExtractor.MAX_RESULTS && RouteLink.valid(link)) links.add(link);
    }
}
