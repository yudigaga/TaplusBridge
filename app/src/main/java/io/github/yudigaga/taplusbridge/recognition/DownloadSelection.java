package io.github.yudigaga.taplusbridge.recognition;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Display metadata for validated links. The original strings stay with the caller. */
public final class DownloadSelection {
    private record Item(String name, String protocol, BigInteger bytes, List<String> hashes) { }
    private final List<Item> items = new ArrayList<>();
    private final List<String> labels = new ArrayList<>();
    private final int[] lengths, sizes;

    private DownloadSelection(List<String> links) {
        lengths = new int[links.size()];
        sizes = new int[links.size()];
        Map<String, Integer> first = new HashMap<>();
        for (String link : links) {
            lengths[items.size()] = link.length();
            sizes[items.size()] = link.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            Item item = link.regionMatches(true, 0, "ed2k:", 0, 5) ? ed2k(link) : magnet(link);
            items.add(item);
            int number = items.size(), duplicate = number;
            for (String hash : item.hashes) {
                Integer seen = first.putIfAbsent(hash, number);
                if (seen != null) duplicate = Math.min(duplicate, seen);
            }
            String name = item.name.isBlank() ? item.hashes.get(0) : item.name;
            int end = name.offsetByCodePoints(0, Math.min(80, name.codePointCount(0, name.length())));
            labels.add(number + ". " + name.substring(0, end) + (end == name.length() ? "" : "…") + "\n"
                    + item.protocol + " · " + (item.bytes == null ? "大小未知" : size(item.bytes))
                    + (duplicate < number ? " · 与第 " + duplicate + " 条重复" : ""));
        }
    }

    public static DownloadSelection inspect(List<String> links) { return new DownloadSelection(links); }
    public List<String> labels() { return List.copyOf(labels); }

    public String summary(boolean[] checked) {
        int count = 0, unknown = 0;
        BatchLinks.Budget budget = new BatchLinks.Budget();
        BigInteger total = BigInteger.ZERO;
        for (int i = 0; i < items.size(); i++) if (checked[i]) {
            budget.append(lengths[i], sizes[i]);
            count++;
            BigInteger bytes = items.get(i).bytes;
            if (bytes == null) unknown++; else total = total.add(bytes);
        }
        String capacity = count == 0 ? "" : unknown == 0 ? " · " + size(total)
                : (unknown == count ? "" : " · 已知 " + size(total)) + " · " + unknown + " 条大小未知";
        String usage = count == 0 ? "" : "\n按 115 限额共 " + budget.groups + " 批，末批余 "
                + (BatchLinks.MAX_LINKS - budget.count) + " 条、" + (BatchLinks.MAX_CHARS - budget.chars)
                + " 字符、" + (BatchLinks.MAX_BYTES - budget.bytes) + " 字节";
        return "已选 " + count + " / " + items.size() + " 条" + capacity + usage;
    }

    public int duplicates(boolean[] checked) {
        boolean[] kept = withoutDuplicates(checked);
        int count = 0;
        for (int i = 0; i < checked.length; i++) if (checked[i] && !kept[i]) count++;
        return count;
    }

    public boolean[] withoutDuplicates(boolean[] checked) {
        boolean[] kept = checked.clone();
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < items.size(); i++) if (kept[i]) {
            List<String> hashes = items.get(i).hashes;
            if (hashes.stream().anyMatch(seen::contains)) kept[i] = false;
            else seen.addAll(hashes);
        }
        return kept;
    }

    private static Item ed2k(String link) {
        String[] fields = link.split("\\|");
        return new Item(RouteLink.decode(fields[2]), "ed2k", new BigInteger(fields[3]),
                List.of("ed2k:" + fields[4].toLowerCase(Locale.ROOT)));
    }

    private static Item magnet(String link) {
        String name = "";
        BigInteger bytes = null;
        List<String> hashes = new ArrayList<>();
        for (String field : link.substring(8).split("&")) {
            int equal = field.indexOf('=');
            if (equal < 0) continue;
            String value = RouteLink.decode(field.substring(equal + 1));
            switch (RouteLink.decode(field.substring(0, equal)).toLowerCase(Locale.ROOT)) {
                case "dn" -> { if (name.isBlank()) name = value; }
                case "xl" -> { if (bytes == null && value.matches("[0-9]{1,20}")) bytes = new BigInteger(value); }
                case "xt" -> hashes.add(topic(value));
            }
        }
        return new Item(name, "磁力", bytes, hashes);
    }

    // BTIH has two equivalent textual encodings for the same 20 bytes.
    private static String topic(String topic) {
        String key = topic.toLowerCase(Locale.ROOT);
        if (!key.startsWith("urn:btih:") || key.length() != 9 + 32) return key;
        StringBuilder hex = new StringBuilder("urn:btih:");
        int bits = 0, count = 0;
        for (int i = 9; i < key.length(); i++) {
            bits = (bits << 5) | "abcdefghijklmnopqrstuvwxyz234567".indexOf(key.charAt(i));
            count += 5;
            while (count >= 4) {
                count -= 4;
                hex.append(Character.forDigit((bits >>> count) & 15, 16));
            }
        }
        return hex.toString();
    }

    private static String size(BigInteger bytes) {
        String[] units = {"B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB"};
        int unit = Math.min(units.length - 1, Math.max(0, (bytes.bitLength() - 1) / 10));
        return new BigDecimal(bytes).divide(new BigDecimal(BigInteger.ONE.shiftLeft(unit * 10)), 2, RoundingMode.HALF_UP)
                .stripTrailingZeros().toPlainString() + " " + units[unit];
    }
}
