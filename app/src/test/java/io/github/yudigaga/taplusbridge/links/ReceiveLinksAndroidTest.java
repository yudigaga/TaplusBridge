package io.github.yudigaga.taplusbridge.links;

import android.content.Intent;
import android.os.Bundle;
import java.util.List;
import java.util.Set;
import org.robolectric.shadows.ShadowLooper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import org.robolectric.shadow.api.Shadow;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ReceiveLinksAndroidTest {
    @Test public void contentRequestsKeepTextOnlyInTheOneUseLocalSession() throws Exception {
        String pan = "https://pan.baidu.com/s/1Example";
        for (String raw : List.of(pan, pan + " 提取码：ab12", "demo@example.org",
                "[示例](https://example.org/guide)", "https://example.org/guide\n邮箱 demo@example.org")) {
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, raw).putExtra("source", "org.example.fake");
            try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, send).setup()) {
                var activity = controller.get();
                awaitFinish(activity);
                Intent next = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity();
                assertEquals(raw, LinkToolsActivity.class.getName(), next.getComponent().getClassName());
                assertEquals(Set.of("token"), next.getExtras().keySet());
                String token = next.getStringExtra("token");
                Bundle payload = LinkChoiceRequests.consume(activity, token);
                assertEquals(raw, payload.getString("scene_text"));
                assertNull(payload.getString("source"));
                assertEquals(payload.getStringArrayList("links").size(), payload.getIntArray("origins").length);
                assertNull(LinkChoiceRequests.consume(activity, token));
                assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity());
            }
        }
    }

    @Test public void mixedBatchesAndOrdinaryCaptionsKeepTheOriginalChooser() throws Exception {
        String pan = "https://pan.baidu.com/s/1Example";
        String url = "https://example.org/page";
        String magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";
        for (String raw : List.of(pan + " 提取码：ab12\n" + url, "普通说明 " + url, magnet + "\ndemo@example.org")) {
            Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, raw);
            try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, send).setup()) {
                var activity = controller.get();
                awaitFinish(activity);
                Intent next = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity();
                assertEquals(LinkChoiceActivity.class.getName(), next.getComponent().getClassName());
                Bundle payload = LinkChoiceRequests.consume(activity, next.getStringExtra("token"));
                assertTrue(payload.getBoolean("shared"));
                assertFalse(payload.containsKey("scene_text"));
                assertEquals(io.github.yudigaga.taplusbridge.recognition.LinkExtractor.sharedText(raw),
                        payload.getStringArrayList("links"));
            }
        }
    }

    private static void awaitFinish(ReceiveLinksActivity activity) throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!activity.isFinishing() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper();
            Thread.sleep(5);
        }
        assertTrue(activity.isFinishing());
    }

    @Test public void aSingleShareWaitsForAChoiceAndOverLimitSharesStayOutOfTheChooser() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain");
        String url = "https://example.org/item?q=a!";
        try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class,
                send.putExtra(Intent.EXTRA_TEXT, url)).create()) {
            var activity = controller.get();
            Intent next = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity();
            assertEquals(LinkChoiceActivity.class.getName(), next.getComponent().getClassName());
            assertEquals(List.of(url), LinkChoiceRequests.consume(activity, next.getStringExtra("token")).getStringArrayList("links"));
            assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity());
        }
        StringBuilder lines = new StringBuilder();
        for (int i=0; i<=LinkChoiceRequests.MAX_LINKS; i++) lines.append("https://example.org/").append(i).append('\n');
        for (String large : List.of(lines.toString(), "x".repeat(131073))) {
            try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class,
                    send.putExtra(Intent.EXTRA_TEXT, large)).create()) {
                assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(controller.get()).getNextStartedActivity());
                assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("分"));
            }
        }
    }

    @Test public void sharedDownloadsKeepAllLinksForExplicitBatchSelection() {
        var links = new java.util.ArrayList<String>();
        for (int i = 0; i < 126; i++) links.add("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=" + i);
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, String.join("\n", links));
        try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, send).create()) {
            var activity = controller.get();
            var shadow = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity);
            Intent next = shadow.getNextStartedActivity();
            assertEquals(LinkChoiceActivity.class.getName(), next.getComponent().getClassName());
            assertEquals(links, LinkChoiceRequests.consume(activity, next.getStringExtra("token")).getStringArrayList("links"));
            assertNull(shadow.getNextStartedActivity());
        }
    }

    @Test public void pastedFileNamesReachTheBatchReceiverAsTwoCompleteLinks() {
        String first = "ed2k://|file|www\\.example.org@【中文 示例】第1部.zip|12172173747|0123456789ABCDEF0123456789ABCDEF|/";
        String second = "ed2k://|file|www\\.example.org@【中文 示例】第2部.zip|13380544210|FEDCBA9876543210FEDCBA9876543210|/";
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, first + "\\\r\n" + second);
        try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, send).create()) {
            var activity = controller.get();
            Intent next = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity();
            Bundle payload = LinkChoiceRequests.consume(activity, next.getStringExtra("token"));
            var links = io.github.yudigaga.taplusbridge.recognition.BatchLinks.normalize(payload.getStringArrayList("links"));
            assertEquals(List.of(first.replace("\\.", ".").replace(" ", "%20"),
                    second.replace("\\.", ".").replace(" ", "%20")), links);
        }
    }

    @Test public void sharedTextOpensOnlyTheChooserWithFreshUnknownOrigin() {
        String url = "https://example.org/page?q=A%2fb";
        String magnet = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "read " + url + "\r\n" + magnet + "\n" + url)
                .putExtra("source", "org.example.fake").putExtra("token", "foreign")
                .putExtra("explicit_target", "org.example.fake");
        try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, send).create()) {
            var activity = controller.get();
            Intent next = Shadow.<org.robolectric.shadows.ShadowActivity>extract(activity).getNextStartedActivity();
            assertEquals(LinkChoiceActivity.class.getName(), next.getComponent().getClassName());
            assertEquals(java.util.Set.of("token"), next.getExtras().keySet());
            String token = next.getStringExtra("token");
            assertNotEquals("foreign", token);
            Bundle payload = LinkChoiceRequests.consume(activity, token);
            assertNull(payload.getString("source"));
            assertFalse(payload.getBoolean("clipboard"));
            assertEquals(List.of(url, magnet), payload.getStringArrayList("links"));
            assertNull(LinkChoiceRequests.consume(activity, token));
            assertTrue(activity.isFinishing());
        }
    }

    @Test public void otherActionsStreamsAndEmptySharesCannotOpenAnything() {
        for (Intent intent : List.of(new Intent(Intent.ACTION_SEND).setType("text/plain"),
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "a title"),
                new Intent(Intent.ACTION_VIEW).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"https://example.org"),
                new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_TEXT, "https://example.org"),
                new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, "content://test")
                        .putExtra(Intent.EXTRA_TEXT,"https://example.org"))) {
            try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class, intent).create()) {
                assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(controller.get()).getNextStartedActivity());
                assertTrue(controller.get().isFinishing());
            }
        }
    }
}
