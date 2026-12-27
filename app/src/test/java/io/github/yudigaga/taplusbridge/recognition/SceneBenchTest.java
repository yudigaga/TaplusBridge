package io.github.yudigaga.taplusbridge.recognition;

import org.junit.Test;
import static org.junit.Assert.*;

public class SceneBenchTest {
    @Test public void builtInExamplesExerciseActualExtractionWithoutNetwork() {
        var report=SceneBench.run();
        System.out.println("SceneBench " + report);
        assertTrue(report.total()>=200);
        assertEquals(0,report.missing());
        assertEquals(0,report.unexpected());
        assertEquals(report.total(),report.passed());
    }
}
