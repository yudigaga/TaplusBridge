package io.github.yudigaga.taplusbridge.recognition;

import org.junit.Test;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static org.junit.Assert.*;

public class LinkExtractorTest {
    @Test public void pastedFilesSplitOnlyAfterACompleteTerminator() {
        String a = "ed2k://|file|a，b、c.zip|123|0123456789ABCDEF0123456789ABCDEF|/";
        String b = "ed2k://|file|d.bin|234|FEDCBA9876543210FEDCBA9876543210|/";
        for (String sep : List.of("，", "、", ",", "；", "\u3000", "\u00a0", "\n")) {
            assertEquals(List.of(a, b), LinkExtractor.extract("下载 " + a + sep + b));
            assertEquals(List.of(a, b), LinkExtractor.sharedText(a + sep + b));
        }
    }

    @Test public void standaloneLinesKeepLiteralTerminalPunctuationAcrossEntries() {
        String a = "https://a.example/p?sig=x!", b = "https://b.example/p?x=Z;";
        assertEquals(List.of(a,b), LinkExtractor.extract(a + "\r\n" + b));
        assertEquals(List.of(a,b), LinkExtractor.sharedText(a + "\r\n" + b));
        assertEquals(List.of("https://a.example/p"), LinkExtractor.extract("see https://a.example/p!"));
    }

    @Test public void pastedEd2kFileNamesCanContainSpacesAndEscapedDots() {
        String first = "ed2k://|file|www.example.org@【中文%20示例】第1部.zip|12172173747|0123456789ABCDEF0123456789ABCDEF|/";
        String second = "ed2k://|file|www.example.org@【中文%20示例】第2部.zip|13380544210|FEDCBA9876543210FEDCBA9876543210|/";
        String pasted = (first + "\\\r\n" + second).replace("www.", "www\\.").replace("%20", " ");
        for (String text : List.of(pasted, pasted.replace("\r\n", "\n"), pasted.replace("\\", ""),
                "下载 " + pasted + " 结束", pasted + "\n" + first)) {
            assertEquals(List.of(first, second), LinkExtractor.extract(text));
            assertEquals(List.of(first, second), LinkExtractor.sharedText(text));
        }
        assertEquals(List.of(first), LinkExtractor.extract("<a href='" + first.replace("%20", " ") + "'>下载</a>"));
        assertEquals(List.of(first), LinkExtractor.extract(first + "\\"));
    }

    @Test public void ed2kRepairIsConfinedToTheFileNameAndLineTerminator() {
        String link = "ed2k://|file|two words.zip|123|0123456789abcdef0123456789abcdef|/";
        for (String bad : List.of(link.replace("two words", "dir\\file"), link.replace("two words", "dir%5Cfile"),
                link.replace("two words", "../file"), link.replace("123|", "1 23|"), link.replace("abc", "ab c"),
                link.replace("abc", "ab\\.c"), link + "\\extra", link.substring(0, link.length()-1)))
            assertTrue(bad, LinkExtractor.extract(bad).isEmpty());
        String metadata = "|sources,192.0.2.1:4662|/";
        assertEquals(List.of(link.replace(" ", "%20") + metadata), LinkExtractor.extract(link + metadata));
    }

    @Test public void completeSharedLinesRetainAddressPunctuationAndRejectAnOversizeSibling() {
        String first = "https://a.example/x?sig=a%2fb!", second = "https://b.example/y?token=b;";
        assertEquals(List.of(first, second), LinkExtractor.sharedText("  " + first + "\r\n" + second));
        assertEquals(List.of(first, "https://b.example/y"), LinkExtractor.sharedText(first + "\nsee https://b.example/y!"));
        assertThrows(IllegalArgumentException.class,
                () -> LinkExtractor.sharedText(first + "\nhttps://b.example/" + "x".repeat(8192)));
        assertThrows(IllegalArgumentException.class, () -> LinkExtractor.sharedText(
                "<a href='" + first + "'>read</a>\nhttps://b.example/" + "x".repeat(8192)));
    }

    @Test public void punctuationBetweenSharedUrlsIsNotPartOfOneDestination() {
        assertEquals(List.of("https://a.example/path", "https://b.example/path"),
                LinkExtractor.sharedText("https://a.example/path，https://b.example/path"));
        assertEquals(List.of("https://a.example/path_(v2)"),
                LinkExtractor.sharedText("read https://a.example/path_(v2)" + ")".repeat(8192)));
    }

    @Test public void sharedTextReportsOverflowInsteadOfSubmittingAPartialSelection() {
        StringBuilder lines = new StringBuilder(), anchors = new StringBuilder();
        for (int i=0; i<256; i++) {
            String url = "https://example.org/" + i;
            lines.append(url).append("\r\n");
            anchors.append("<a href='").append(url).append("'>read</a>");
        }
        assertEquals(256, LinkExtractor.sharedText(lines + "https://example.org/1").size());
        assertEquals(256, LinkExtractor.sharedText(anchors.toString()).size());
        assertThrows(IllegalArgumentException.class, () -> LinkExtractor.sharedText(lines + "https://example.org/256"));
        assertThrows(IllegalArgumentException.class, () -> LinkExtractor.sharedText(anchors + "<a href='https://example.org/256'>read</a>"));
        assertThrows(IllegalArgumentException.class, () -> LinkExtractor.sharedText("x".repeat(131073)));
        assertEquals(List.of(), LinkExtractor.sharedText(""));
        assertEquals(List.of("https://example.org/path?sig=a%2fb!"), LinkExtractor.sharedText("https://example.org/path?sig=a%2fb!"));
    }

    @Test public void anchorUsesOnlyItsOwnHrefAndPreservesTerminalQueryPunctuation() {
        String uri = "https://example.org/share?t=A%2fb&v=hello!";
        for (String attributes : List.of(
                " data-href='https://other.example.org/' href='" + uri + "'",
                " HREF='" + uri + "' data-href='https://other.example.org/'",
                " title=\"an href='https://other.example.org/'\" href='" + uri + "'")) {
            assertEquals(List.of(uri), LinkExtractor.extract("<a" + attributes + ">read</a>"));
        }
        assertTrue(LinkExtractor.extract("<a data-href='https://other.example.org/'>title</a>").isEmpty());
        assertEquals(List.of("https://example.org/p;a;"), LinkExtractor.extract(
                "<appmsg><url>https://example.org/p;a;</url></appmsg>"));
        assertEquals(List.of("https://example.org/p"), LinkExtractor.extract("read https://example.org/p!"));
    }

    @Test public void protocolMarkupDecodesAttributeEntitiesAfterParsingAndKeepsCdataLiteral() {
        String base = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";
        assertEquals(List.of(base + "&dn=John's"), LinkExtractor.extract("<a href='" + base + "&dn=John&apos;s'>下载</a>"));
        assertEquals(List.of(base + "&dn=A&amp;B"), LinkExtractor.extract("<appmsg><url><![CDATA[" + base + "&dn=A&amp;B]]></url></appmsg>"));
        String dots = base + "&dn=name...";
        assertEquals(List.of(dots), LinkExtractor.extract("Download " + dots));
        assertEquals(List.of(dots), LinkExtractor.extract("<a href='" + dots + "'>下载</a>"));
    }

    @Test public void protocolTokensKeepFilenameQuotesAndLiteralEntitiesWithoutExtractingTheirTracker() {
        String magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=John's&amp;B&tr=https://tracker.example/announce";
        String ed2k = "ed2k://|file|John's，A&amp;B.iso|123456|0123456789abcdef0123456789abcdef|/";
        assertEquals(List.of(magnet), LinkExtractor.extract(magnet));
        assertEquals(List.of(ed2k), LinkExtractor.extract(ed2k));
        assertEquals(List.of(magnet, ed2k), LinkExtractor.extract("下载：" + magnet + "\n另一个：" + ed2k));
    }

    @Test public void validDownloadNamesAndTrackerPunctuationAreNotTrimmed() {
        for (String suffix : List.of("&dn=name.", "&dn=name;", "&tr=https://tracker.example/announce?key=abc!")) {
            String link = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567" + suffix;
            assertEquals(List.of(link), LinkExtractor.extract(link));
            assertEquals(List.of(link), LinkExtractor.extract("<a href='" + link + "'>下载</a>"));
        }
    }

    @Test public void downloadLinksAreRecognizedInTextAnchorsAndCanonicalCardsWithoutRewriting() {
        String magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=one%2Btwo";
        String ed2k = "ed2k://|file|%E6%B5%8B%E8%AF%95.iso|123456|0123456789abcdef0123456789abcdef|/";
        assertEquals(List.of(magnet, ed2k), LinkExtractor.extract("磁力：" + magnet + "\n电驴：" + ed2k));
        assertEquals(List.of(magnet), LinkExtractor.extract("<a href='" + magnet + "'>查看链接</a>"));
        assertEquals(List.of(ed2k), LinkExtractor.extract("<appmsg><url>" + ed2k + "</url><title>标题</title></appmsg>"));
        assertTrue(LinkExtractor.extract("magnet:?dn=title-only ed2k://|server|127.0.0.1|4661|/").isEmpty());
    }

    @Test public void foldedFullTextRetainsHiddenLiteralLink() {
        String full = "这是一段很长的分享文字，折叠时只显示前面的介绍。\n展开后的原始全文：\nhttps://www.bilibili.com/video/BV1xx411c7mD?share_source=copy\n结束";
        assertEquals(Collections.singletonList("https://www.bilibili.com/video/BV1xx411c7mD?share_source=copy"), LinkExtractor.extract(full));
    }

    @Test public void visibleTitlesAndTruncationNeverInventDestinations() {
        assertTrue(LinkExtractor.extract("小米传送门增强教程…展开，网页链接").isEmpty());
        assertTrue(LinkExtractor.extract("https://www.example.com/very/long/…").isEmpty());
        assertTrue(LinkExtractor.extract("https://www.example.com/very/long/...").isEmpty());
    }

    @Test public void wechatAppmsgCanonicalUrlWinsOverThumbnailsAndTitle() {
        String xml = "<msg><appmsg appid=\"wx123\"><title>标题 https://title.example.com/</title>"
                + "<type>5</type><appattach><url>https://attachment.example.com/file</url></appattach>"
                + "<url>https://mp.weixin.qq.com/s?__biz=ABC&amp;mid=123&amp;idx=1</url>"
                + "<thumburl>https://thumb.example.com/a.jpg</thumburl></appmsg>"
                + "<url>https://status.example.com/</url></msg>";
        assertEquals(Collections.singletonList("https://mp.weixin.qq.com/s?__biz=ABC&mid=123&idx=1"), LinkExtractor.extract(xml));
    }

    @Test public void canonicalCdataUsesLiteralQuery() {
        String xml = "<msg><appmsg><url><![CDATA[https://example.com/share?a=1&b=two%2Bthree]]></url>"
                + "<thumburl>https://thumbnail.example.com/</thumburl></appmsg></msg>";
        assertEquals(Collections.singletonList("https://example.com/share?a=1&b=two%2Bthree"), LinkExtractor.extract(xml));
    }

    @Test public void escapedCardAndNumericAmpersandsDecodeOnce() {
        assertEquals(List.of("https://one.example/a", "https://two.example/b"),
                LinkExtractor.extract("https://one.example/a&nbsp;https://two.example/b"));
        String html = "<a href='https://example.com/path?a=1&#38;b=2&#x26;c=3&amp;d=4'>打开</a>";
        assertEquals(Collections.singletonList("https://example.com/path?a=1&b=2&c=3&d=4"), LinkExtractor.extract(html));
        assertEquals(Collections.singletonList("https://example.com/a"), LinkExtractor.extract("&lt;appmsg&gt;&lt;url&gt;https://example.com/a&lt;/url&gt;&lt;/appmsg&gt;"));
        assertEquals(Collections.singletonList("https://example.com/?a=%252F&amp;b=x"),
                LinkExtractor.extract("https://example.com/?a=%252F&amp;amp;b=x"));
    }

    @Test public void anchorsUseHrefRatherThanVisibleTitleOrJavascriptSubstrings() {
        assertEquals(Collections.singletonList("https://target.example.com/path"),
                LinkExtractor.extract("<a href=\"https://target.example.com/path\">https://title.example.com/</a>"));
        assertTrue(LinkExtractor.extract("<a href=\"javascript:open('https://evil.example.com/')\">打开</a>").isEmpty());
    }

    @Test public void weiboUrlTagWinsButTitleOnlyDoesNotGuess() {
        assertEquals(Collections.singletonList("https://weibo.com/123/ABC"), LinkExtractor.extract(
                "<card><title>微博文章 https://title.example.com/</title><url><![CDATA[https://weibo.com/123/ABC]]></url><thumb>https://img.example.com/x</thumb></card>"));
        assertTrue(LinkExtractor.extract("<card><title>微博文章 https://title.example.com/</title><thumburl>https://img.example.com/</thumburl></card>").isEmpty());
    }

    @Test public void miniappPathsAndBadCanonicalUrlsDoNotSelectUnrelatedFields() {
        assertTrue(LinkExtractor.extract("<appmsg><title>小程序</title><url>weixin://dl/business</url><weappinfo><pagepath>pages/index/index</pagepath></weappinfo><appattach><url>https://thumb.example.com/x</url></appattach></appmsg>").isEmpty());
        assertTrue(LinkExtractor.extract("<appmsg><weappinfo><pagepath>pages/index/index</pagepath></weappinfo></appmsg>").isEmpty());
    }

    @Test public void unsafeXmlDeclarationsAreRejectedWithoutFetchingEntities() {
        String xxe = "<!DOCTYPE msg [<!ENTITY xxe SYSTEM 'https://attacker.example.com/secret'>]><msg><appmsg><url>&xxe;</url></appmsg></msg>";
        assertTrue(LinkExtractor.extract(xxe).isEmpty());
        assertTrue(LinkExtractor.extract("&lt;!DOCTYPE msg SYSTEM 'https://attacker.example.com/'&gt;<url>https://example.com/</url>").isEmpty());
    }

    @Test public void surroundingPunctuationIsRemovedButBalancedUrlParenthesesRemain() {
        assertEquals(Arrays.asList("https://example.com/a_(b)", "https://example.org/path", "https://example.net/page"),
                LinkExtractor.extract("（https://example.com/a_(b)）。点击：https://example.org/path，另见 [https://example.net/page]。"));
        assertEquals(Collections.singletonList("https://example.com/a_(b)"), LinkExtractor.extract("https://example.com/a_(b))."));
    }

    @Test public void visibleWebLinksEndAtUnicodeSeparatorsWithoutChangingTheAddress() {
        String link = "https://example.com/说明?q=A%2fb%2B&count=1";
        for (String separator : List.of("\u00a0", "\u3000", "\u2028")) {
            assertEquals(List.of(link), LinkExtractor.extract("正文：" + link + separator + "下一条"));
        }
    }

    @Test public void wwwIsNormalizedAndResultsAreOrderedDistinctAndImmutable() {
        List<String> links = LinkExtractor.extract("www.example.com/a https://example.org/b www.example.com/a");
        assertEquals(Arrays.asList("https://www.example.com/a", "https://example.org/b"), links);
        assertThrows(UnsupportedOperationException.class, () -> links.add("https://example.net"));
    }

    @Test public void malformedUserinfoAndNonWebUrlsAreRejected() {
        assertTrue(LinkExtractor.extract("https://name:pass@example.com/a https://example.com:70000/a https://example.com/%xx ftp://example.com/a").isEmpty());
        assertTrue(LinkExtractor.extract("https://example.com\\@evil.org/").isEmpty());
    }

    @Test public void inputUrlAndResultCapsAreEnforced() {
        assertTrue(LinkExtractor.extract("x".repeat(LinkExtractor.MAX_INPUT_LENGTH + 1)).isEmpty());
        assertTrue(LinkExtractor.extract("https://example.com/" + "x".repeat(LinkExtractor.MAX_URL_LENGTH)).isEmpty());
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 300; i++) many.append("https://example.com/").append(i).append(' ');
        List<String> urls = LinkExtractor.extract(many.toString());
        assertEquals(256, urls.size());
        assertEquals("https://example.com/0", urls.get(0));
        assertEquals("https://example.com/255", urls.get(255));
        assertTrue(LinkExtractor.extract(null).isEmpty());
    }
}
