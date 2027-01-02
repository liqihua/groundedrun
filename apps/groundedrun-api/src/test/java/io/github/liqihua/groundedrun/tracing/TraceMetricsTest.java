package io.github.liqihua.groundedrun.tracing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TraceMetricsTest {
    @Test
    void pendingUsageIsNotAnError() {
        var pending = new TraceMetrics.Usage(1,0,1,0,0,0,0,"0",0,0,0);
        assertTrue(TraceMetrics.alerts(pending).isEmpty());
    }

    @Test
    void retainIndependentErrorsWithoutDuplicatingMissingUsage() {
        var usage = new TraceMetrics.Usage(3,2,0,2,1,7,1,"0.000031",1,0,1);
        assertEquals(List.of("BLOCKED","MODEL_ERROR","MISSING_USAGE"),TraceMetrics.alerts(usage));
        var local = new TraceMetrics.Usage(0,0,0,0,0,0,0,"0",1,0,1);
        assertEquals(List.of("MISSING_USAGE"),TraceMetrics.alerts(local));
    }

    @Test
    void rejectInvalidThresholdsAtStartup() {
        assertThrows(IllegalArgumentException.class, () -> new TraceMetrics(0,BigDecimal.ONE,5));
        assertThrows(IllegalArgumentException.class, () -> new TraceMetrics(1,BigDecimal.ZERO,5));
        assertThrows(IllegalArgumentException.class, () -> new TraceMetrics(1,BigDecimal.ONE,0));
        assertThrows(IllegalArgumentException.class, () -> new TraceMetrics(1,BigDecimal.ONE,101));
        assertEquals(100,new TraceMetrics(1,BigDecimal.ONE,100).limits().failurePercent());
    }
}
