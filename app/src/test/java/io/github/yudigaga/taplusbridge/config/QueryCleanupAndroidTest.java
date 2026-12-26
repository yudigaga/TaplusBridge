package io.github.yudigaga.taplusbridge.config;

import static org.junit.Assert.*;

import android.content.Context;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class QueryCleanupAndroidTest {
    private static final String INPUT = "HTTPS://A.example:8080/p%2F?x=1+2&utm_source=feed&x=%2f&%73pm=9&spm=8&flag#top?spm=3";
    private static final String CLEAN = "HTTPS://A.example:8080/p%2F?x=1+2&x=%2f&flag#top?spm=3";
    private static final String RULES = "A.example utm_source spm\nb.example fbclid";

    @Test public void absentPreferenceCleansKnownTrackingFieldsWithoutWritingManualRules() {
        Context context = RuntimeEnvironment.getApplication();
        var preferences = context.getSharedPreferences("config", Context.MODE_PRIVATE);
        preferences.edit().remove(QueryCleanup.KEY).commit();
        QueryCleanup defaults = new ConfigStore(context).queryCleanup();
        assertTrue(defaults.enabled());
        assertFalse(preferences.contains(QueryCleanup.KEY));
        assertEquals("", defaults.editorText());
        assertEquals(defaults.toJson(), QueryCleanup.fromEditor(true, "").toJson());
        String expected = "HTTPS://A.example:8080/p%2F?x=1+2&x=%2f&flag&ref=abc&id=77&from=feed"
                + "&source=share&pwd=A%2Bb&passcode=z&code=x&spm=9&si=2&utm_custom=a#top?utm_source=3";
        String original = expected.replace("x=1+2", "x=1+2&%75tm_source=feed&utm_source=again")
                .replace("flag", "utm_medium=a&utm_campaign=b&utm_term=c&utm_content=d&utm_id=e"
                        + "&fbclid=f&gclid=g&msclkid=h&flag");
        assertEquals(expected, defaults.clean(original));
        assertEquals("http://a.example/#top", defaults.clean("http://a.example/?fbclid=x#top"));
        for (String unchanged : List.of("https://a.example/?gclid=1&s%69gn=keep",
                "https://a.example/?X-Amz-Credential=keep&fbclid=1",
                "magnet:?xt=urn:btih:0123456789012345678901234567890123456789&utm_source=feed",
                "ed2k://|file|a?utm_source=feed|1|0123456789abcdef0123456789abcdef|/"))
            assertEquals(unchanged, defaults.clean(unchanged));
    }

    @Test public void builtInSiteRulesStayWithinTheirDomainsAndRetainFunctionalParameters() {
        QueryCleanup cleanup = QueryCleanup.fromEditor(true, "");
        for (String[] sample : List.of(
                new String[]{"https://WWW.BILIBILI.COM/video/BV1?p=2&t=99", "spm_id_from=1&vd_source=2"},
                new String[]{"https://b23.tv/abc?from=share", "spm_id_from=1"},
                new String[]{"https://item.taobao.com/item.htm?id=123&skuId=4", "spm=1"},
                new String[]{"https://detail.tmall.com/item.htm?id=123", "spm=1"},
                new String[]{"https://item.jd.com/123.html?ref=item", "pvid=1"},
                new String[]{"https://www.instagram.com/p/abc/?img_index=2", "igsh=1&igshid=2"},
                new String[]{"https://m.youtube.com/watch?v=x&list=y&t=10", "si=1"},
                new String[]{"https://youtu.be/x?t=20", "si=1"})) {
            assertEquals(sample[0], cleanup.clean(sample[0] + "&" + sample[1] + "&gclid=click"));
        }
        for (String host : List.of("notyoutube.com", "youtube.com.example", "nottaobao.com",
                "instagram.com.example", "notjd.com", "notbilibili.com")) {
            String unrelated = "https://" + host + "/?si=1&spm=2&igsh=3&pvid=4&vd_source=5";
            assertEquals(unrelated, cleanup.clean(unrelated));
        }
    }

    @Test public void savedRulesSupplementDefaultsAndAnExplicitOptOutDisablesBoth() {
        Context context = RuntimeEnvironment.getApplication();
        var preferences = context.getSharedPreferences("config", Context.MODE_PRIVATE);
        String oldRules = "{\"schema\":1,\"enabled\":true,\"rules\":\"www.youtube.com extra\"}";
        preferences.edit().putString(QueryCleanup.KEY, oldRules).commit();
        QueryCleanup enabled = new ConfigStore(context).queryCleanup();
        String link = "https://www.youtube.com/watch?v=1&si=2&extra=3&utm_source=feed";
        assertEquals("www.youtube.com extra", enabled.editorText());
        assertEquals("https://www.youtube.com/watch?v=1", enabled.clean(link));
        assertEquals("https://m.youtube.com/watch?v=1&extra=3", enabled.clean(link.replace("www.", "m.")));
        preferences.edit().putString(QueryCleanup.KEY, oldRules.replace("true", "false")).commit();
        QueryCleanup disabled = new ConfigStore(context).queryCleanup();
        assertFalse(disabled.enabled());
        assertEquals(enabled.editorText(), disabled.editorText());
        assertEquals(link, disabled.clean(link));
    }

    @Test public void suppliedManualMatcherUsesTheSameHostAndDecodedNameAsTheLocalRules() {
        QueryCleanup local = QueryCleanup.fromEditor(true, RULES);
        var fields = new java.util.ArrayList<String>();
        local.forEachCustomRule((host, name) -> fields.add(host + " " + name));
        assertEquals(List.of("a.example utm_source", "a.example spm", "b.example fbclid"), fields);
        var defaults = QueryCleanup.defaults();
        assertEquals(CLEAN, defaults.clean(INPUT, (host, name) -> fields.contains(host + " " + name)));
        String signed = INPUT.replace("&flag", "&sig=keep");
        assertEquals(signed, defaults.clean(signed, (host, name) -> true));
        assertEquals(INPUT, QueryCleanup.disabled().clean(INPUT, (host, name) -> true));
    }

    @Test public void deletesOnlySelectedFieldsAndKeepsTheRestByteForByte() {
        assertEquals(INPUT, QueryCleanup.disabled().clean(INPUT));
        assertEquals(INPUT, QueryCleanup.fromEditor(false, RULES).clean(INPUT));
        QueryCleanup config = QueryCleanup.parse(QueryCleanup.fromEditor(true, RULES).toJson());
        assertEquals(CLEAN, config.clean(INPUT));
        assertEquals("https://a.example/#x", config.clean("https://a.example/?spm=9#x"));
        assertEquals("https://a.example/?pwd=z%2B", config.clean("https://a.example/?spm=9&pwd=z%2B"));
        assertEquals("https://b.example/?spm=1", config.clean("https://b.example/?fbclid=9&spm=1"));
        for (String untouched : List.of("https://sub.a.example/?spm=9", "https://a.example.other/?spm=9",
                "https://a.example/?SPM=9", "https://a.example/#?spm=9",
                "magnet:?xt=urn:btih:0123456789012345678901234567890123456789&spm=9",
                "ed2k://|file|a|1|0123456789abcdef0123456789abcdef|/"))
            assertEquals(untouched, config.clean(untouched));
        for (String key : List.of("sig", "X-Amz-Signature", "X-Goog-Credential", "s%69gn", "Expires",
                "access_token", "auth_key", "w_rid", "Policy", "OSSAccessKeyId", "Key-Pair-Id")) {
            String signed = "https://a.example/?spm=9&" + key + "=1";
            assertEquals(signed, config.clean(signed));
        }
        for (String bad : List.of("*.example spm", "a.example", "a.example spm=9", "a.example token", "a.example pwd"))
            assertThrows(IllegalArgumentException.class, () -> QueryCleanup.fromEditor(true, bad));
    }
}
