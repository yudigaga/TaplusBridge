package io.github.yudigaga.taplusbridge.probe;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public final class StructuredAssistEvidenceTest {
    @Test public void originalHrefDoesNotBecomePlainText() {
        var result = new SystemAssistContent.Result("Read https://example.org/visible",
                List.of("https://example.com/exact."));
        assertEquals(List.of("https://example.com/exact."), result.structuredLinks());
        assertEquals(List.of("https://example.com/exact.", "https://example.org/visible"), result.links());
    }

    @Test public void visibleLinkDoesNotAcquireStructuredProvenance() {
        var result = new SystemAssistContent.Result("Visit https://example.org/visible.", List.of());
        assertEquals(List.of(), result.structuredLinks());
        assertEquals(List.of("https://example.org/visible"), result.links());
    }

    @Test public void preservesExactDuplicateOnceAndRejectsNonLinks() {
        var result = new SystemAssistContent.Result("", List.of("https://example.com/quoted%22.",
                "not an address", "https://example.com/quoted%22."));
        assertEquals(List.of("https://example.com/quoted%22."), result.structuredLinks());
    }
}
