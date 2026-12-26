package io.github.yudigaga.taplusbridge.links;

import android.content.Intent;
import android.os.Bundle;
import java.util.List;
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
        for (int i=0; i<65; i++) lines.append("https://example.org/").append(i).append('\n');
        for (String large : List.of(lines.toString(), "x".repeat(131073))) {
            try (var controller = Robolectric.buildActivity(ReceiveLinksActivity.class,
                    send.putExtra(Intent.EXTRA_TEXT, large)).create()) {
                assertNull(Shadow.<org.robolectric.shadows.ShadowActivity>extract(controller.get()).getNextStartedActivity());
                assertTrue(org.robolectric.shadows.ShadowToast.getTextOfLatestToast().contains("分"));
            }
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
