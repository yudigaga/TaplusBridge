package io.github.yudigaga.taplusbridge.links;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ShortLinksTest {
    @Test public void onlyExplicitShortHostsAreContactedAndFinalAddressIsNotFetched() throws Exception {
        var seen = new ArrayList<String>();
        String link = "https://b23.tv/demo", end = "https://www.bilibili.com/video/ABC?x=%2F#part";
        assertEquals(end, ShortLinks.resolve(link, url -> {seen.add(url);return end;}));
        assertEquals(List.of(link), seen);
        for (String url : List.of("http://b23.tv/demo", "https://b23.tv.example/demo","https://b23.tv:8080/test",
                "https://example.net/path", "https://127.0.0.1/path", "https://user@b23.tv/demo")) {
            assertFalse(ShortLinks.supports(url));
            assertThrows(java.io.IOException.class, () -> ShortLinks.resolve(url, next -> { fail();return end; }));
        }
        assertThrows(java.io.IOException.class, () -> ShortLinks.resolve(link, next -> "file:///test"));
        assertThrows(java.io.IOException.class, () -> ShortLinks.resolve(link, next -> link));
        assertThrows(java.io.IOException.class, () -> ShortLinks.resolve(link, next -> next + "x"));
    }
}
