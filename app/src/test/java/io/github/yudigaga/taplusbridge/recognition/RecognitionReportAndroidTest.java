package io.github.yudigaga.taplusbridge.recognition;

import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import java.time.Duration;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public class RecognitionReportAndroidTest {
    private final Context context = RuntimeEnvironment.getApplication();

    @Test public void onlyTheNewestSessionIsDisplayedAndItExpires() {
        long first = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofMillis(50));
        long second = SystemClock.elapsedRealtime();
        ShadowSystemClock.advanceBy(Duration.ofMillis(80));
        Bundle status = RecognitionReport.event(second, RecognitionReport.ASSIST | RecognitionReport.OCR,
                2, RecognitionReport.UNMATCHED);
        assertEquals(Set.of("began", "sampled", "channels", "links", "stage"), status.keySet());
        RecognitionReport.save(context, status);
        String current = RecognitionReport.describe(context);
        assertTrue(current, current.contains("规则未命中"));
        assertTrue(current, current.contains("页面结构") && current.contains("OCR"));
        assertTrue(current, current.contains("2 条") && current.contains("80 毫秒"));
        RecognitionReport.save(context, RecognitionReport.event(first, RecognitionReport.NATIVE, 1, RecognitionReport.CARDS));
        assertEquals(current, RecognitionReport.describe(context));
        ShadowSystemClock.advanceBy(Duration.ofMinutes(6));
        assertEquals(RecognitionReport.NONE, RecognitionReport.describe(context));
    }

    @Test public void emptyReasonsRemainDistinctAndArbitraryPayloadsAreRejected() {
        for (int reason : new int[]{RecognitionReport.NO_STRUCTURE, RecognitionReport.NO_SELECTION, RecognitionReport.GAP}) {
            Bundle report = RecognitionReport.event(SystemClock.elapsedRealtime(), RecognitionReport.ASSIST, 0, reason);
            report.putString("text", "private");
            RecognitionReport.save(context, report);
            assertFalse(RecognitionReport.describe(context).contains("private"));
            report.remove("text");
            RecognitionReport.save(context, report);
            String label = reason == RecognitionReport.NO_STRUCTURE ? "未获得页面结构"
                    : reason == RecognitionReport.GAP ? "相邻卡片" : "未命中可用内容";
            assertTrue(RecognitionReport.describe(context).contains(label));
            ShadowSystemClock.advanceBy(Duration.ofMillis(2));
        }
    }
}
