package io.github.yudigaga.taplusbridge.recognition;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class OcrLinksTest {
    @Test public void brokenHashFragmentsRequireAnExactCompleteFileOrMagnet() {
        String hash = "0123456789abcdef0123456789abcdef";
        String file = "ed2k://|file|示例%20文件.zip|128|" + hash + "|/";
        String magnet = "magnet:?xt=urn:btih:" + hash + "0123abcd";
        assertEquals(List.of(file), OcrLinks.extract(file.replace("89ab","89\nab")));
        assertEquals(List.of(magnet), OcrLinks.extract(magnet.replace("abcdef","abc def")));
        assertEquals(List.of(file,magnet),OcrLinks.extract(file+"\n"+magnet));
        assertTrue(OcrLinks.extract(magnet.substring(0,magnet.length()-1)).isEmpty());
        assertTrue(OcrLinks.extract("magnet:?xt=urn:btih:0123456789\n\n"+hash.substring(2)).isEmpty());
        assertTrue(OcrLinks.extract("magnet:?xt=urn:btih:0123456789\n"+hash.substring(2).replace('b','O')).isEmpty());
    }
    @Test public void onlyClearWebBoundariesAreJoined() {
        assertEquals(List.of("https://example.org/item?id=1"), OcrLinks.extract("https : // example . org / item ? id = 1"));
        assertEquals(List.of("https://example.org/path"), OcrLinks.extract("read https://example.org/\npath"));
        assertEquals(List.of("https://example.org/post", "https://other.example/test"), OcrLinks.extract(
                "https://example.org/post\nhttps://other.example/test"));
        assertTrue(OcrLinks.extract("新闻标题\n点此查看更多").isEmpty());
        assertFalse(OcrLinks.extract("https://example.org/article\nAuthor").contains("https://example.org/articleAuthor"));
        assertTrue(OcrLinks.extract("https : // example . org / truncated…").isEmpty());
    }
}
