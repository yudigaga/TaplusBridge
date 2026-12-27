package io.github.yudigaga.taplusbridge.recognition;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.BitSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import io.github.yudigaga.taplusbridge.routing.RouteRule;
import static io.github.yudigaga.taplusbridge.recognition.SceneEntities.*;
import static io.github.yudigaga.taplusbridge.recognition.SceneEntities.Kind.*;

/** Higher-specificity spans own their text, so URL parameters and file names cannot turn into contacts. */
final class SceneText {
    private static final Pattern PARAGRAPH = Pattern.compile("\\n\\h*\\n|\\u2029");
    private static final Pattern LINK = Pattern.compile("(?i)(?:\\[([^\\[\\]\\n]{1,160})]\\()?"
            + "(?<![a-z0-9_])((?:[a-z][a-z0-9.+-]{0,24}://|www\\.|magnet:\\?)"
            + "[^\\s\\p{Z}\\p{Cc}<>\"'，。！？、；：“”《》【】]+)");
    private static final Pattern VIDEO_TEXT = Pattern.compile(
            "复制.{0,32}(?:抖音|快手|西瓜视频|哔哩哔哩)|(?:抖音|快手|西瓜视频|哔哩哔哩).{0,32}(?:视频|分享|作品)|分享视频");
    private static final Pattern BASE64_TEXT = Pattern.compile(
            "(?i)(?<![\\w])base64(?:\\h*(?:url|链接|网址))?(?:\\h*[：:=]\\h*|\\h+)([^\\s\\p{Z}，。；]+)");
    private static final Pattern PATH = Pattern.compile(
            "(?<![\\w./\\\\])((?:[A-Za-z]:\\\\|/(?:sdcard|storage|data|mnt|system|tmp|home|Users|var|usr|etc|opt|Download)/)"
                    + "[^\\p{Cc}\\s\\p{Z}<>\"'，。！？、；]{1,1024})(?=$|[\\s\\p{Z}，。！？、；])");
    private static final Pattern EMAIL_TEXT = Pattern.compile(
            "(?i)(?<![a-z0-9._%+@-])([a-z0-9._%+-]{1,64}@[a-z0-9.-]{1,249}\\.[a-z]{2,63})(?![a-z0-9_@-]|\\.[a-z0-9])");
    private static final Pattern APP = Pattern.compile(
            "(?i)(?<![\\w@./-])(?:(?:应用包名|包名|package)\\h*+[：:=]?\\h*+([a-z0-9_.]{3,255})"
                    + "|((?:com|cn|org|net|io|me|dev|app|top|xyz)\\.[a-z][a-z0-9_]{0,62}\\.[a-z0-9_.]{1,188}))"
                    + "(?![\\w./@-])");
    private static final Pattern PRODUCT_TEXT = Pattern.compile(
            "(?:([￥¥€$₳₤])([A-Za-z0-9]{8,24})\\1|(?:淘口令|商品口令)\\h*[：:]\\h*([A-Za-z0-9]{8,24})(?!\\w))");
    private static final Pattern TRACKING_TEXT = Pattern.compile(
            "(?i)(?<![\\w.-])(?:(?:快递单号|快递号|物流单号|运单号)\\h*+[：:]?\\h*+([a-z0-9]{8,32})"
                    + "|((?:sf|yt|jd|zto)\\d{10,20}))(?![\\w.-])");
    private static final Pattern PHONE_TEXT = Pattern.compile(
            "(?i)(?<![\\w.+-])((?:订单号|订单编号|编号|QQ号?|账号|序列号)\\h*+[：:]?\\h*+)?"
                    + "((?:\\+?86[- ]?)?1[3-9]\\d[- ]?\\d{4}[- ]?\\d{4}|0[1-9]\\d{1,2}[- ]?\\d{7,8})(?![\\w.-])");
    private static final Pattern ADDRESS_TEXT = Pattern.compile(
            "(?:((?:收货|联系|详细)?地址)\\h*+[：:]?\\h*+|(?<![\\u3400-\\u9fff])(?=[\\u3400-\\u9fff]{2,9}[省市区县]))"
                    + "([\\u3400-\\u9fff0-9A-Za-z-]{2,65}?(?:路|街|巷|大道|胡同|弄|村|小区)"
                    + "[\\u3400-\\u9fff0-9A-Za-z-]{1,50}?)(?=电话|联系人|手机|[\\s\\p{Z}，。；、,;]|$)");
    private static final Pattern BUILDING = Pattern.compile("[0-9一二三四五六七八九十]+(?:号|栋|单元|幢|楼|室)");
    private static final Pattern IP_TEXT = Pattern.compile(
            "(?i)(?<![\\w.:])(?:ip(?:v[46]|地址)?\\h*+[:：]\\h*+)?"
                    + "((?:[0-9]{1,3}\\.){3}[0-9]{1,3}|[a-f0-9:]{1,39}:[a-f0-9:]{0,36})(?![\\w.:])");
    private static final Pattern DATE = Pattern.compile(
            "(?<![\\w.-])((\\d{4})([-/.年])(\\d{1,2})([-/.月])(\\d{1,2})(日?)"
                    + "(?:(?:\\h+|T|(?<=日))(\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?)(?![\\w:.-]|\\h+\\d{1,2}:)");
    private static final String DECIMAL = "(-?[0-9]{1,3}\\.[0-9]{3,9})";
    private static final Pattern LOCATION = Pattern.compile("(?<![\\w.-])(?:纬度\\h*+[：:]?\\h*+)?" + DECIMAL
            + "\\h*[,，]\\h*(?:经度\\h*+[：:]?\\h*+)?" + DECIMAL + "(?![\\w.])");
    private static final Pattern LONGITUDE_FIRST = Pattern.compile("(?:经度|经纬度)\\h*+[：:]?\\h*+" + DECIMAL
            + "\\h*[,，]\\h*(?:纬度\\h*+[：:]?\\h*+)?" + DECIMAL + "(?![\\w.])");

    private final String text;
    private final BitSet occupied = new BitSet();
    private final TreeMap<Integer, Entry> hits = new TreeMap<>();

    private SceneText(String text) { this.text = text; }

    static List<Entry> extract(String input) {
        if (input.startsWith("aHR0c")) {
            Entry standalone = decoded(input);
            if (standalone != null) return List.of(standalone);
        }
        LinkedHashSet<Entry> result = new LinkedHashSet<>();
        String normalized = input.replace("\r\n", "\n").replace('\r', '\n');
        for (String paragraph : PARAGRAPH.split(normalized)) {
            if (!SceneEntities.mayContain(paragraph)) continue;
            SceneText scan = new SceneText(paragraph);
            scan.links();
            if (scan.occupied.nextClearBit(0) < paragraph.length()) scan.plainText();
            for (Entry entry : scan.hits.values()) {
                result.add(entry);
                if (result.size() == LinkExtractor.MAX_RESULTS) return List.copyOf(result);
            }
        }
        return List.copyOf(result);
    }

    private record Link(int start, int end, String title, String token) { }

    private void links() {
        Matcher matcher = LINK.matcher(text);
        List<Link> links = new ArrayList<>();
        while (matcher.find()) {
            occupied.set(matcher.start(), matcher.end());
            links.add(new Link(matcher.start(), matcher.end(), matcher.group(1), matcher.group(2)));
        }
        for (int i = 0; i < links.size() && hits.size() < LinkExtractor.MAX_RESULTS; i++) {
            Link link = links.get(i);
            if (link.token.length() > LinkExtractor.MAX_URL_LENGTH + 1) continue;
            String url = link.token;
            if (link.title != null || url.contains("&amp;") || ".,;!)]}）".indexOf(url.charAt(url.length() - 1)) >= 0) {
                List<String> candidates = LinkExtractor.extract(url);
                if (candidates.size() != 1) continue;
                url = candidates.get(0);
            }
            if (url.contains("…") || !RouteLink.validHttp(url)) continue;
            URI uri = URI.create(url);
            int limit = i + 1 < links.size() ? links.get(i + 1).start : text.length();
            Entry cloud = SceneCloud.read(uri, text, link.start, link.end, links.size() == 1, limit, occupied);
            if (cloud != null) hits.put(link.start, cloud);
            else if (link.title != null && link.token.endsWith(")") && !link.title.isBlank()) {
                hits.put(link.start, new Entry(MARKDOWN, "Markdown 链接", link.title, url, null));
            } else if (videoHost(uri)) {
                int left = link.start, right = link.end;
                while (left > 0 && text.charAt(left - 1) != '\n' && right - left <= 2048) left--;
                while (right < text.length() && text.charAt(right) != '\n' && right - left <= 2048) right++;
                if (right - left > 2048 || (i > 0 && links.get(i - 1).end > left) || limit < right) continue;
                String line = text.substring(left, right).trim();
                if (VIDEO_TEXT.matcher(line).find()) hits.put(link.start, new Entry(VIDEO, "视频分享", line, url, null));
            }
        }
    }

    private static boolean videoHost(URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return switch (host) {
            case "v.douyin.com", "www.douyin.com", "v.kuaishou.com", "www.kuaishou.com",
                    "www.ixigua.com", "v.ixigua.com", "b23.tv", "www.bilibili.com" -> true;
            default -> false;
        };
    }

    private void find(Pattern pattern, Function<Matcher, Entry> parse) {
        Matcher match = pattern.matcher(text);
        while (hits.size() < LinkExtractor.MAX_RESULTS && match.find()) {
            int overlap = occupied.nextSetBit(match.start());
            if (overlap >= 0 && overlap < match.end()) continue;
            Entry entry = parse.apply(match);
            if (entry != null) {
                occupied.set(match.start(), match.end());
                hits.put(match.start(), entry);
            }
        }
    }

    private static Entry plain(Kind kind, String title, String value) {
        return new Entry(kind, title, value, "", null);
    }

    private void plainText() {
        find(BASE64_TEXT, m -> decoded(m.group(1)));
        find(PATH, m -> plain(FILE_PATH, "文件路径", m.group(1)));
        find(EMAIL_TEXT, m -> {
            String address = m.group(1);
            String user = address.substring(0, address.indexOf('@'));
            String host = address.substring(user.length() + 1);
            return !user.startsWith(".") && !user.endsWith(".") && !user.contains("..")
                    && RouteLink.validHttp("https://" + host) ? plain(EMAIL, "邮箱", address) : null;
        });
        find(APP, m -> {
            String pkg = m.group(1) != null ? m.group(1) : m.group(2);
            return RouteRule.validPackage(pkg) ? plain(PACKAGE, "应用包名", pkg) : null;
        });
        find(TRACKING_TEXT, m -> {
            String number = m.group(1) != null ? m.group(1) : m.group(2);
            return number.chars().filter(Character::isDigit).count() >= 6 ? plain(TRACKING, "快递单号", number) : null;
        });
        find(PRODUCT_TEXT, m -> {
            String token = m.group(3) != null ? m.group(3) : m.group();
            return token.chars().anyMatch(Character::isLetter) ? plain(PRODUCT, "商品口令", token) : null;
        });
        find(DATE, m -> dateTime(m.group(1)) == null ? null : plain(DATETIME, "日期时间", m.group(1)));
        find(LONGITUDE_FIRST, m -> location(m.group(2), m.group(1)));
        find(LOCATION, m -> location(m.group(1), m.group(2)));
        find(IP_TEXT, m -> ip(m.group(1)));
        find(PHONE_TEXT, m -> m.group(1) == null ? plain(PHONE, "电话", m.group(2)) : null);
        find(ADDRESS_TEXT, m -> m.group(1) != null || BUILDING.matcher(m.group(2)).find()
                ? plain(ADDRESS, "地址", m.group(2)) : null);
    }

    private static Entry decoded(String token) {
        if (token.length() < 12 || token.length() > (LinkExtractor.MAX_URL_LENGTH + 2) / 3 * 4) return null;
        try {
            boolean urlSafe = token.indexOf('-') >= 0 || token.indexOf('_') >= 0;
            byte[] bytes = (urlSafe ? Base64.getUrlDecoder() : Base64.getDecoder()).decode(token);
            Base64.Encoder encoder = urlSafe ? Base64.getUrlEncoder() : Base64.getEncoder();
            if (!token.endsWith("=")) encoder = encoder.withoutPadding();
            if (!token.equals(encoder.encodeToString(bytes))) return null;
            String url = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            if (!RouteLink.validHttp(url) || !LinkExtractor.extract(url).equals(List.of(url))
                    || url.codePoints().anyMatch(c -> Character.getType(c) == Character.FORMAT)) return null;
            return new Entry(BASE64, "Base64 链接", url, url, null);
        } catch (IllegalArgumentException | CharacterCodingException invalidInput) {
            return null;
        }
    }

    private static Entry location(String latitude, String longitude) {
        if (Math.abs(Double.parseDouble(latitude)) > 90 || Math.abs(Double.parseDouble(longitude)) > 180) return null;
        return plain(COORDINATES, "经纬度", latitude + "," + longitude);
    }

    private static Entry ip(String address) {
        if (address.contains(".")) {
            for (String octet : address.split("\\.")) {
                if (octet.length() > 1 && octet.startsWith("0") || Integer.parseInt(octet) > 255) return null;
            }
            return plain(IP, "IPv4 地址", address);
        }
        if (address.indexOf(':') == address.lastIndexOf(':')) return null;
        try {
            new URI("http://[" + address + "]/");
            return plain(IP, "IPv6 地址", address);
        } catch (URISyntaxException invalidAddress) {
            return null;
        }
    }

    static LocalDateTime dateTime(String value) {
        Matcher parts = DATE.matcher(value);
        if (!parts.matches()) return null;
        if (parts.group(3).equals("年")) {
            if (!parts.group(5).equals("月") || !parts.group(7).equals("日")) return null;
        } else if (!parts.group(3).equals(parts.group(5)) || !parts.group(7).isEmpty()) return null;
        try {
            return LocalDateTime.of(number(parts, 2), number(parts, 4), number(parts, 6),
                    number(parts, 8), number(parts, 9), number(parts, 10));
        } catch (DateTimeException invalidDate) {
            return null;
        }
    }

    private static int number(Matcher parts, int index) {
        return parts.group(index) == null ? 0 : Integer.parseInt(parts.group(index));
    }
}
