package io.github.yudigaga.taplusbridge.recognition;

import java.net.URI;
import java.time.LocalDateTime;
import java.util.List;

/** Offline, message-local enhancements. Plain links remain the responsibility of LinkExtractor. */
public final class SceneEntities {
    public enum Kind {
        CLOUD, PHONE, ADDRESS, EMAIL, TRACKING, IP, DATETIME, COORDINATES, PACKAGE, FILE_PATH,
        PRODUCT, VIDEO, MARKDOWN, BASE64
    }

    public record Cloud(String code, String fileName, String size, String password, String expires) {
        public String description() {
            StringBuilder result = new StringBuilder();
            append(result, "文件名", fileName);
            append(result, "大小", size);
            append(result, "提取码", code);
            append(result, "解压密码", password);
            append(result, "有效期", expires);
            return result.toString();
        }

        private static void append(StringBuilder result, String label, String value) {
            if (value.isEmpty()) return;
            if (result.length() > 0) result.append('\n');
            result.append(label).append('：').append(value);
        }
    }

    public record Entry(Kind kind, String label, String value, String url, Cloud cloud) {
        public String combined() {
            if (cloud == null) return value;
            String details = cloud.description();
            return details.isEmpty() ? url : url + "\n" + details;
        }

        public LocalDateTime calendarTime() {
            return kind == Kind.DATETIME ? SceneText.dateTime(value) : null;
        }
    }

    public record Sample(String title, String text) { }

    private SceneEntities() { }

    public static boolean isCloudShare(String url) {
        return RouteLink.validHttp(url) && SceneCloud.provider(URI.create(url)) != null;
    }

    /** Cheap hint for deciding whether to offer an entry point. No parsing on the host thread. */
    public static boolean mayContain(String text) {
        if (text == null || text.length() < 3 || text.length() > LinkExtractor.MAX_INPUT_LENGTH) return false;
        if (text.startsWith("aHR0c")) return true;
        int digits = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= '0' && c <= '9' && ++digits >= 7) return true;
            if (".:：/\\@￥¥€$₳₤口址路街巷道村年".indexOf(c) >= 0) return true;
        }
        return false;
    }

    /** Call separately for each source message so metadata never borrows context from other messages. */
    public static List<Entry> extract(String text) {
        if (!mayContain(text)) return List.of();
        return SceneText.extract(text);
    }

    public static List<Sample> samples() {
        return List.of(
                new Sample("网盘与密码", "文件名：春季样本.zip\n大小：12.5 MB\nhttps://pan.baidu.com/s/1DemoOnly\n"
                        + "提取码：aB23 解压密码：Demo-Only! 有效期：7天\n\nhttps://pan.quark.cn/s/DemoOnly?pwd=X7p9"),
                new Sample("联系与日程", "电话 138 0000 0000\n邮箱 demo@example.org\n地址：北京市海淀区示例路1号\n"
                        + "集合 2028年2月29日 09:30\n坐标 31.2304,121.4737"),
                new Sample("物流与设备", "快递单号：SF1234567891234\nIP 192.0.2.5\n包名 io.example.preview\n"
                        + "路径 /storage/emulated/0/Download/demo.zip"),
                new Sample("口令与链接", "复制淘口令 ￥abcDEF12345￥ 打开淘宝\n复制打开抖音，看看示例 https://v.douyin.com/DemoOnly/\n"
                        + "[示例页面](https://example.org/guide)\nBase64 URL：aHR0cHM6Ly9leGFtcGxlLm9yZy8="));
    }
}
