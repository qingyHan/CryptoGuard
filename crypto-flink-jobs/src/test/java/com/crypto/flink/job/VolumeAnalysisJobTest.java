package com.crypto.flink.job;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VolumeAnalysisJobTest {

    @Test
    void evaluateAgainstHistoricalAverage_usesHistoricalBaselineBeforeUpdatingIt() {
        VolumeAnalysisJob.VolumeAnomalyEvaluation evaluation =
                VolumeAnalysisJob.evaluateAgainstHistoricalAverage(100.0, new BigDecimal("350"));

        assertEquals(100.0, evaluation.baselineHistoricalAvg());
        assertEquals(150.0, evaluation.updatedHistoricalAvg());
        assertEquals(3.5, evaluation.rawRatio(), 0.0001);
        assertTrue(evaluation.shouldAlert());
        assertEquals(0, new BigDecimal("3.50").compareTo(evaluation.ratioRounded()));
    }

    @Test
    void evaluateAgainstHistoricalAverage_doesNotAlertDuringWarmupOrLowBaseline() {
        VolumeAnalysisJob.VolumeAnomalyEvaluation evaluation =
                VolumeAnalysisJob.evaluateAgainstHistoricalAverage(0.0, new BigDecimal("350"));

        assertFalse(evaluation.shouldAlert());
        assertEquals(350.0, evaluation.updatedHistoricalAvg());
    }
}
