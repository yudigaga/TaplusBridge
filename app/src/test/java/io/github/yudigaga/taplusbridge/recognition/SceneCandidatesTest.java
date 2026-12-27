package io.github.yudigaga.taplusbridge.recognition;

import java.util.List;
import org.junit.Test;
import static io.github.yudigaga.taplusbridge.recognition.SceneCandidates.Origin.*;
import static org.junit.Assert.*;

public class SceneCandidatesTest {
    @Test public void ranksEvidenceButRetainsAllReasonsAndStableOrderWithinOneSource() {
        var found = new SceneCandidates();
        String first="https://a.example/one", second="https://b.example/two", third="https://c.example/three";
        found.add(first,OCR); found.add(second,NATIVE); found.add(third,NATIVE);
        found.add(first,TOUCH); found.add(first,TOUCH);
        assertEquals(List.of(first,second,third),found.urls());
        assertEquals(List.of(TOUCH,OCR),found.ordered().get(0).origins());
        assertFalse(found.ordered().get(0).needsReview());
        found.clear();
        found.add(first,REPAIRED); found.add("javascript:show()",TOUCH);
        assertTrue(found.ordered().get(0).needsReview());
        assertEquals(List.of(first),found.urls());
    }

    @Test public void suppliedLabelsCannotOverrideRanking() {
        var item = new SceneCandidates();
        item.add("https://reader.example",ASSIST);
        int[] codes = item.masks();
        assertEquals("页面正文",SceneCandidates.describe(codes[0]));
        assertThrows(IllegalArgumentException.class,()->SceneCandidates.describe(0));
        assertThrows(IllegalArgumentException.class,()->SceneCandidates.describe(-1));
    }
}
