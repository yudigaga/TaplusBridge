package io.github.yudigaga.taplusbridge.recognition;

import java.net.URI;
import java.util.BitSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static io.github.yudigaga.taplusbridge.recognition.SceneEntities.*;

/** Only explicit share routes and labelled fields within the supplied message are eligible. */
final class SceneCloud {
    private static final Pattern SHARE = Pattern.compile("/s/[A-Za-z0-9_-]{1,128}/?");
    private static final Pattern PAN123 = Pattern.compile("/(?:s|ps|123pan)/[A-Za-z0-9_-]{1,128}(?:\\.html)?/?");
    private static final Pattern LANZOU = Pattern.compile("(?:[a-z0-9-]+\\.)?lanzou[a-z]?\\.com");
    private static final String SEP = "\\h*+[：:=]?\\h*+";
    private static final Pattern FIELD_LINE = Pattern.compile(
            "\\h*+(?:提取码|访问码|取件码|分享密码|密码|解压|文件|大小|有效|链接|过期时间|[^\\n]{0,36}分享了?[「《])");
    private static final Pattern CODE = Pattern.compile(
            "(?:提取码|访问码|取件码|分享密码|(?<!解压)(?<!解压缩)(?<![\\p{L}\\p{N}])密码)" + SEP
                    + "([A-Za-z0-9]{4,8})(?![A-Za-z0-9_-])");
    private static final Pattern PASSWORD = Pattern.compile(
            "(?:解压(?:缩)?(?:密码|码|口令))" + SEP + "([^\\s\\p{Z}，。；、,;]{1,128})(?=$|[\\s\\p{Z}，。；、,;])");
    private static final String SIZE_TEXT = "(?i:\\d{1,8}(?:\\.\\d{1,4})?\\h*+(?:[KMGTPE]i?B|B|字节))";
    private static final Pattern FILE = Pattern.compile(
            "(?:文件(?:名(?:称)?)?[\\p{Zs}]*[：:]|分享了?[「《])\\h*+"
                    + "([^\\r\\n，。；、,;」》]{1,160}?)(?=$|[\\r\\n，。；、,;」》]|\\h++(?:大小|提取码|解压|有效期|链接|https?://)"
                    + "|[\\h（(]\\h*+" + SIZE_TEXT + ")");
    private static final Pattern SIZE = Pattern.compile("(?<![\\w.])(" + SIZE_TEXT + ")(?![\\w.])");
    private static final Pattern EXPIRES = Pattern.compile("(?:链接有效期|有效期(?:至)?|有效至|过期时间)" + SEP
            + "(永久(?:有效)?|长期(?:有效)?|\\d{1,4}\\h*(?:天|小时|日|分钟|个月)|"
            + "\\d{4}[-年/.]\\d{1,2}[-月/.]\\d{1,2}日?(?:\\h+\\d{1,2}:\\d{2}(?::\\d{2})?)?)(?!\\d)");
    private static final Set<String> QUERY_CODES = Set.of("pwd", "password", "passcode", "sharepwd", "receive_code", "accesscode");

    private SceneCloud() { }

    static String provider(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".share.123pan.cn")) host = "share.123pan.cn";
        String path = uri.getRawPath();
        boolean simple = SHARE.matcher(path).matches();
        return switch (host) {
            case "pan.baidu.com", "yun.baidu.com" -> simple ? "百度网盘" : null;
            case "pan.quark.cn" -> simple ? "夸克网盘" : null;
            case "alipan.com", "www.alipan.com", "aliyundrive.com", "www.aliyundrive.com" ->
                    simple && !Set.of("/s/bottle", "/s/iqiyi", "/s/album").contains(path) ? "阿里云盘" : null;
            case "123pan.com", "www.123pan.com", "123pan.cn", "www.123pan.cn", "share.123pan.cn",
                    "www.123865.com", "www.123684.com" -> PAN123.matcher(path).matches() ? "123云盘" : null;
            case "115.com", "115cdn.com", "anxia.com" -> simple ? "115网盘" : null;
            case "share.115.com" -> simple || path.matches("/[A-Za-z0-9_-]{1,128}/?") ? "115网盘" : null;
            case "pan.xunlei.com" -> simple ? "迅雷云盘" : null;
            case "cloud.189.cn", "m.cloud.189.cn" -> path.matches("/t/[A-Za-z0-9_-]{1,128}/?")
                    || path.equals("/web/share") && uri.getRawQuery() != null
                    && uri.getRawQuery().matches("(?:.*&)?code=[A-Za-z0-9_-]{1,128}(?:&.*)?") ? "天翼云盘" : null;
            default -> LANZOU.matcher(host).matches() && path.matches("/(?:[ib][A-Za-z0-9_-]{2,127}|s/[A-Za-z0-9_-]{1,128})/?")
                    ? "蓝奏云" : null;
        };
    }

    static Entry read(URI uri, String paragraph, int start, int end, boolean onlyLink, int limit, BitSet consumed) {
        String label = provider(uri);
        if (label == null) return null;
        int from = onlyLink ? paragraph.lastIndexOf('\n', start) + 1 : end;
        Matcher fieldLine = FIELD_LINE.matcher(paragraph);
        while (onlyLink && from > 0) {
            int previous = paragraph.lastIndexOf('\n', from - 2) + 1;
            if (!fieldLine.region(previous, from - 1).lookingAt()) break;
            from = previous;
        }
        int to = end;
        while (to < limit) {
            if (paragraph.charAt(to) == '\n' && !fieldLine.region(to + 1, limit).lookingAt()) break;
            to++;
        }
        Fields fields = new Fields(paragraph, from, to, consumed);
        String code = fields.get(CODE, queryCode(uri));
        Cloud details = new Cloud(code, fields.get(FILE, ""), fields.get(SIZE, ""),
                fields.get(PASSWORD, ""), fields.get(EXPIRES, ""));
        return new Entry(Kind.CLOUD, label, uri.toString(), uri.toString(), details);
    }

    private static String queryCode(URI uri) {
        if (uri.getRawQuery() == null) return "";
        String code = "";
        try {
            for (String field : uri.getRawQuery().split("&")) {
                int eq = field.indexOf('=');
                if (eq < 0 || !QUERY_CODES.contains(RouteLink.decode(field.substring(0, eq)).toLowerCase(Locale.ROOT))) continue;
                String raw = RouteLink.decode(field.substring(eq + 1));
                if (!code.isEmpty() || !raw.matches("[A-Za-z0-9]{4,8}")) return null;
                code = raw;
            }
        } catch (IllegalArgumentException invalidEncoding) {
            return null;
        }
        return code;
    }

    private record Fields(String paragraph, int from, int to, BitSet consumed) {
        String get(Pattern pattern, String value) {
            Matcher matcher = pattern.matcher(paragraph).region(from, to);
            while (matcher.find()) {
                int overlap = consumed.nextSetBit(matcher.start(1));
                if (overlap >= 0 && overlap < matcher.end(1)) continue;
                consumed.set(matcher.start(1), matcher.end(1));
                String next = matcher.group(1).trim();
                if (value != null && (value.isEmpty() || next.equals(value))) value = next;
                else value = null;
            }
            return value == null ? "" : value;
        }
    }
}
