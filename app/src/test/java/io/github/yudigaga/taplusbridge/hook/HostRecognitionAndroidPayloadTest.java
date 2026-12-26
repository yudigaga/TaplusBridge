package io.github.yudigaga.taplusbridge.hook;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.URLSpan;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class HostRecognitionAndroidPayloadTest {
    public record CanonicalCatcher(Object pickMode, String otherJobUrl) {
        public Object getParams(String job) {
            return "text_pick".equals(job) ? Map.of("pick_mode", pickMode) : null;
        }
        public Object getPropertyMap() { return Map.of(); }
        public Object getResults() { return Map.of("another_job", Map.of("url", otherJobUrl)); }
    }

    private HostRecognitionEnhancer enhancer() throws Exception {
        return new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
    }

    @Test public void invisibleLinkSpanKeepsTheActualDestination() throws Exception {
        HostRecognitionEnhancer enhancer = enhancer();
        SpannableString title = new SpannableString("哔哩哔哩视频卡片");
        title.setSpan(new URLSpan("https://www.bilibili.com/video/BV123"), 0, title.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        enhancer.capturePayload(title);
        assertEquals(List.of("https://www.bilibili.com/video/BV123"), enhancer.capturedLinks());
    }

    @Test public void diagnosticReportsOnlyTheSelectedTextAndItsOwnLinkEvidence() throws Exception {
        String label = "Synthetic folded item";
        String selectedUrl = "https://example.invalid/canonical?fixture=alpha";
        String otherJobUrl = "https://example.invalid/other-job?fixture=beta";
        String prefix = "recognition pick_evidence source=host_text_pick acquired_chars=";
        String measured = prefix + label.length() + " visible_chars=unknown full_chars=unknown input_url=";
        HostRecognitionEnhancer enhancer = enhancer();
        List<String> events = new ArrayList<>();
        enhancer.setReporter(events::add);
        SpannableString linked = new SpannableString(label);
        linked.setSpan(new URLSpan(selectedUrl), 0, linked.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        enhancer.capture(new CanonicalCatcher(linked, otherJobUrl));
        assertEquals(List.of(selectedUrl, otherJobUrl), enhancer.capturedLinks());

        enhancer.clear();
        Bundle unlinked = new Bundle();
        unlinked.putCharSequence("viewContent", label);
        enhancer.capture(new CanonicalCatcher(unlinked, otherJobUrl));
        assertEquals(List.of(otherJobUrl), enhancer.capturedLinks());

        enhancer.clear();
        enhancer.capture(new CanonicalCatcher(Map.of("title", label), otherJobUrl));
        assertEquals(List.of(measured + "true", measured + "false",
                prefix + "unknown visible_chars=unknown full_chars=unknown input_url=unknown"),
                events.stream().filter(event -> event.startsWith(prefix)).toList());
        String diagnostics = String.join("\n", events);
        assertFalse(diagnostics.contains(label));
        assertFalse(diagnostics.contains(selectedUrl));
        assertFalse(diagnostics.contains(otherJobUrl));
    }

    @Test public void uriMetadataIsRecognizedWithoutWalkingApplicationObjects() throws Exception {
        HostRecognitionEnhancer enhancer = enhancer();
        Bundle metadata = new Bundle();
        metadata.putParcelable("targetUrl", Uri.parse("https://example.com/shared"));
        metadata.putString("thumburl", "https://images.example/preview.png");
        enhancer.capturePayload(metadata);
        assertEquals(List.of("https://example.com/shared"), enhancer.capturedLinks());
    }

    @Test public void documentedIntentDataAndRichTextExtrasAreBothCaptured() throws Exception {
        HostRecognitionEnhancer enhancer = enhancer();
        Intent payload = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/landing"));
        payload.putExtra(Intent.EXTRA_TEXT, "完整内容 https://example.org/detail");
        enhancer.capturePayload(payload);
        assertEquals(List.of("https://example.com/landing", "https://example.org/detail"), enhancer.capturedLinks());
    }

    @Test public void unexposedTitleAndArbitraryObjectDoNotInventUrls() throws Exception {
        HostRecognitionEnhancer enhancer = enhancer();
        Object applicationObject = new Object() {
            @Override public String toString() { return "https://example.com/unexposed"; }
        };
        enhancer.capturePayload(applicationObject);
        enhancer.captureText("没有暴露链接的分享卡片标题");
        assertTrue(enhancer.capturedLinks().isEmpty());
    }
}
