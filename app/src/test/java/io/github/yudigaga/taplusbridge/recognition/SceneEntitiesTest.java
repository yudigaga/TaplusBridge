package io.github.yudigaga.taplusbridge.recognition;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.Test;
import static io.github.yudigaga.taplusbridge.recognition.SceneEntities.*;
import static io.github.yudigaga.taplusbridge.recognition.SceneEntities.Kind.*;
import static org.junit.Assert.*;

public class SceneEntitiesTest {
    private static final String PAN = "https://pan.baidu.com/s/1Example";
    private static final String QUARK = "https://pan.quark.cn/s/example";

    private static Entry only(String input, Kind kind) {
        assertTrue(input, mayContain(input));
        List<Entry> found = extract(input);
        assertEquals(input, 1, found.size());
        assertEquals(input, kind, found.get(0).kind());
        return found.get(0);
    }

    @Test public void shareContractsRequireOriginalHostAndSharePath() {
        for (String url : List.of(PAN, QUARK, "https://www.alipan.com/s/ex", "https://www.aliyundrive.com/s/ex",
                "https://www.123pan.com/s/one-two.html", "https://share.123pan.cn/123pan/two",
                "https://123456.share.123pan.cn/ps/sample",
                "https://115.com/s/sw123", "https://share.115.com/sw123", "https://pan.xunlei.com/s/ex",
                "https://demo.lanzouj.com/iABC", "https://cloud.189.cn/t/ex")) {
            Entry result = only(url + " 提取码：aB29", CLOUD);
            assertEquals(url, result.url());
            assertEquals("aB29", result.cloud().code());
            assertEquals(url + "\n提取码：aB29", result.combined());
        }
        for (String url : List.of("https://pan.baidu.com.example/s/demo", "https://fakepan.baidu.com/s/demo",
                "https://pan.baidu.com/login", "https://pan.baidu.com/s/", "https://demo.example/path",
                "https://user@pan.baidu.com/s/demo", "https://pan.quark.cn/s/…",
                "https://www.lanzouxyz.com/iABC", "https://demo.lanzouz.net/iABC",
                "https://notshare.123pan.cn/ps/demo")) assertTrue(url, extract(url + " 提取码 aB29").isEmpty());
    }

    @Test public void oneShareKeepsLabelledFieldsSeparateAndVerbatim() {
        Entry result = only("文件名：资料 01.zip\n大小：1.5 GB\n" + PAN
                + "?pwd=A%32b3\n解压密码：T@p!_34 有效期：2029-12-31", CLOUD);
        assertEquals("A2b3", result.cloud().code());
        assertEquals("资料 01.zip", result.cloud().fileName());
        assertEquals("1.5 GB", result.cloud().size());
        assertEquals("T@p!_34", result.cloud().password());
        assertEquals("2029-12-31", result.cloud().expires());
        assertTrue(result.combined().contains("解压密码：T@p!_34"));
        assertEquals(PAN + "?pwd=A%32b3", result.url());
        assertEquals("", only(PAN + " 解压密码：z123", CLOUD).cloud().code());
        assertEquals("", only(PAN + " 验证码 1234", CLOUD).cloud().code());
        assertEquals("Q123", only("https://115.com/s/demo?password=Q123", CLOUD).cloud().code());
        Cloud file = only("文件名：样本 01.zip（12.5 MB）\n" + QUARK, CLOUD).cloud();
        assertEquals("样本 01.zip", file.fileName());
        assertEquals("12.5 MB", file.size());
        assertEquals("样本.zip", only("我用夸克网盘分享了「样本.zip」\n链接：" + QUARK, CLOUD).cloud().fileName());
    }

    @Test public void codesNeverCrossParagraphsCompetingUrlsOrConflictingFields() {
        for (String gap : List.of("\n\n", "\r\n \t\r\n", "\n\u3000\n", "\u2029")) {
            Entry result = only(PAN + gap + "提取码：aB29 解压密码：test", CLOUD);
            assertEquals("", result.cloud().code());
            assertEquals("", result.cloud().password());
        }
        List<Entry> many = extract(PAN + " 提取码 aa12\n" + QUARK + " 提取码 bb34");
        assertEquals(2, many.size());
        assertEquals("aa12", many.get(0).cloud().code());
        assertEquals("bb34", many.get(1).cloud().code());
        assertEquals("", extract(PAN + "\n" + QUARK + " 提取码：bb34").get(0).cloud().code());
        assertEquals("", only(PAN + "\nhttps://example.org/ref 提取码：xx44", CLOUD).cloud().code());
        for (String tail : List.of("?pwd=aaaa&pwd=bbbb", "?pwd=aaaa 提取码 bbbb",
                " 提取码：aaaa 提取码：bbbb", " 提取码：1234-ABCD")) {
            assertEquals(tail, "", only(PAN + tail, CLOUD).cloud().code());
        }
    }

    @Test public void naturalTextKeepsOrderAndSkipsIdentifiersWithinLinksAndPaths() {
        String text = "地址：北京市海淀区示例路1号\n联系电话 138 0000 0000\n邮件 demo+lab@example.org\n"
                + "快递单号：13800000000\nIP 192.0.2.5\n应用包名 io.example.taplus\n"
                + "路径 /storage/emulated/0/Android/data/io.example.taplus/13800000000.jpg\n"
                + "https://www.example.org/?q=192.0.2.1&tel=13812340000";
        assertEquals(List.of(ADDRESS, PHONE, EMAIL, TRACKING, IP, PACKAGE, FILE_PATH),
                extract(text).stream().map(Entry::kind).toList());
        only("010-88886666", PHONE);
        only("tel:+8613800000000", PHONE);
        only("mailto:demo@example.org", EMAIL);
        only("SF1234567891234", TRACKING);
        only("2001:db8::1", IP);
        only("::1", IP);
        only("IP:192.0.2.1", IP);
        only("com.example.demo", PACKAGE);
        only("D:\\Samples\\Demo.zip", FILE_PATH);
        only("复制淘口令 ￥abcDEF12345￥ 打开淘宝", PRODUCT);
    }

    @Test public void datesAndCoordinatesAreValidatedBeforeAnActionIsOffered() {
        only("安排在 2028-02-29 09:15", DATETIME);
        only("2028年2月29日", DATETIME);
        only("2028年2月9日", DATETIME);
        only("坐标 31.2304, 121.4737", COORDINATES);
        only("纬度：31.2304，经度：121.4737", COORDINATES);
        assertEquals("31.2304,121.4737", only("经度：121.4737，纬度：31.2304", COORDINATES).value());
        assertEquals("31.2304,121.4737", only("经纬度：121.4737,31.2304", COORDINATES).value());
        for (String input : List.of("2027-02-29", "2027-12-31 25:99", "2027-13-01",
                "99.1234,181.1234", "12,34", "999.1.2.3", "1.2.3.400", "12345678901234",
                "包名 9.bad.name", "foo@bar..org", "www.example.com", "地址：未知", "￥12345￥")) {
            assertTrue(input, extract(input).isEmpty());
        }
    }

    @Test public void localContextRejectsNonContactIdentifiersAndOrdinaryProse() {
        only("北京市海淀区示例路1号", ADDRESS);
        for (String input : List.of("QQ号：13800000000", "订单号：13800000000", "北京市今天心情很好想去走路回家",
                "版本 v1.2.3.4", "价格 ￥123456789￥", "https://demo.example/13800000000")) {
            assertTrue(input, extract(input).isEmpty());
        }
    }

    @Test public void consecutiveSharesCanHaveTheirOwnNextLineCodes() {
        List<Entry> multiline = extract(PAN + "\n提取码 aa12\n" + QUARK + "\n提取码 bb34");
        assertEquals(2, multiline.size());
        assertEquals("aa12", multiline.get(0).cloud().code());
        assertEquals("bb34", multiline.get(1).cloud().code());
        assertEquals("", only(PAN + "\n一句其他内容\n提取码：aB29", CLOUD).cloud().code());
    }

    @Test public void linkEnhancementsCarryOnlyUserSuppliedWebDestinations() {
        String link = "https://example.org/a(b)?view=original";
        Entry md = only("[示例](" + link + ")", MARKDOWN);
        assertEquals("示例", md.value());
        assertEquals(link, md.url());
        String video = "复制打开抖音，看看示例 https://v.douyin.com/abc/";
        Entry shared = only(video, VIDEO);
        assertEquals(video, shared.value());
        assertEquals("https://v.douyin.com/abc/", shared.url());
        assertTrue(extract("复制打开抖音，看看示例").isEmpty());
        assertTrue(extract("[测试](javascript:alert(1))").isEmpty());
        assertTrue(extract("https://example.org/page").isEmpty());
    }

    @Test public void explicitBase64IsBoundedAndDecodedOnceToOneWebUrl() {
        String url = "https://example.org/p?q=1";
        String encoded = base64(url);
        assertEquals(url, only("Base64 URL：" + encoded, BASE64).url());
        assertEquals(url, only(encoded, BASE64).url());
        assertEquals(url, only(encoded.replace("=", ""), BASE64).url());
        for (String input : List.of("an unrelated token " + encoded, "Base64: %%%", "Base64: " + encoded + "!!!!",
                encoded + "\n\nother text", encoded + " " + encoded, "Base64: " + base64(url + "\u202e"),
                "Base64: " + base64("file:///storage/test"), "Base64: " + base64("javascript:alert(1)"),
                "Base64: " + base64("https://user@example.org"), "Base64: " + base64(url + "\n"),
                "Base64: " + base64(encoded), "Base64: " + base64(url + " " + url))) {
            assertTrue(input, extract(input).isEmpty());
        }
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test public void boundedDeterministicResultsAndOfflineSamples() {
        assertFalse(mayContain(null));
        assertFalse(mayContain("今天有空吗"));
        assertTrue(extract(null).isEmpty());
        assertTrue(extract(" ".repeat(LinkExtractor.MAX_INPUT_LENGTH) + PAN).isEmpty());
        assertEquals(1, extract("demo@example.org\n".repeat(200)).size());
        assertTrue(samples().size() >= 3);
        java.util.Set<Kind> covered = java.util.EnumSet.noneOf(Kind.class);
        for (Sample sample : samples()) {
            assertTrue(sample.title(), mayContain(sample.text()));
            assertTrue(sample.title(), extract(sample.text()).size() >= 2);
            for (Entry entry : extract(sample.text())) covered.add(entry.kind());
        }
        assertEquals(java.util.EnumSet.allOf(Kind.class), covered);
    }
}
