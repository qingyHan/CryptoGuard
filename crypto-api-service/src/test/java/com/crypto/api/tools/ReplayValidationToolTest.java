package com.crypto.api.tools;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static com.crypto.api.tools.ReplayValidationTool.CheckStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class ReplayValidationToolTest {
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 12, 0, 0);

    @Test
    void reconciliationCountsBusinessIdentitiesAndDoesNotDoubleCountBothPaths() {
        var result = new ReplayValidationTool.Reconciliation(20, 0, 0, 0, 3, 2, 1, 1, 0);
        assertEquals(1, result.ratio());
        assertEquals(PASS, result.status(0.98));
        var missing = new ReplayValidationTool.Reconciliation(20, 0, 0, 0, 4, 2, 1, 1, 1);
        assertEquals(FAIL, missing.status(0.98));
        assertEquals(PASS, missing.status(0.75));
    }

    @Test
    void emptyOrUnidentifiedEventsCannotPassReconciliation() {
        var empty = new ReplayValidationTool.Reconciliation(0, 0, 0, 0, 0, 0, 0, 0, 0);
        assertTrue(Double.isNaN(empty.ratio()));
        assertEquals(NO_DATA, empty.status(0));
        for (var unknown : List.of(
                new ReplayValidationTool.Reconciliation(1, 1, 0, 0, 0, 0, 0, 0, 0),
                new ReplayValidationTool.Reconciliation(1, 0, 1, 0, 1, 1, 0, 0, 0),
                new ReplayValidationTool.Reconciliation(1, 0, 0, 1, 1, 1, 0, 0, 0))) {
            assertEquals(UNVERIFIABLE, unknown.status(0));
        }
    }

    @Test
    void thresholdsAndWindowsComeFromValidatedOptions() {
        var options = ReplayValidationTool.Options.from(Map.of(
                "windowMinutes", "30", "settleSeconds", "300", "confirmWindowMinutes", "3",
                "confirmThreshold", "0.01", "minReconciledRatio", "1", "maxFusionCv", "0.1",
                "maxFusionGapSeconds", "8", "minAlertConfirmation", "0.8"));
        assertEquals(new ReplayValidationTool.Options(30, 300, 3, 0.01, 1, 0.1, 8, 0.8), options);
        for (var invalid : List.of(Map.of("windowMinutes", "0"), Map.of("settleSeconds", "-1"),
                Map.of("confirmWindowMinutes", "bad"), Map.of("minReconciledRatio", "1.1"),
                Map.of("maxFusionCv", "NaN"), Map.of("confirmThreshold", "Infinity"),
                Map.of("maxFusionGapSeconds", "0"), Map.of("minAlertConfirmation", "-0.1"))) {
            assertThrows(IllegalArgumentException.class, () -> ReplayValidationTool.Options.from(invalid));
        }
    }

    @Test
    void optionTyposMissingValuesAndDuplicatesAreRejectedBeforeDatabaseAccess() {
        assertEquals(Map.of("settleSeconds", "300", "symbol", "SOL-USDT"), ReplayValidationTool.parseArgs(
                new String[]{"--settleSeconds", "300", "--symbol", "SOL-USDT"}));
        for (String[] invalid : List.of(new String[]{"--minReconciledRate", "1"},
                new String[]{"--settleSeconds"}, new String[]{"--settleSeconds", ""},
                new String[]{"--symbol", "SOL-USDT", "--symbol", "BTC-USDT"})) {
            assertThrows(IllegalArgumentException.class, () -> ReplayValidationTool.parseArgs(invalid));
        }
    }

    @Test
    void fusionNeedsUsableSamplesAndChecksWindowBoundaryGaps() {
        assertEquals(NO_DATA, ReplayValidationTool.FusionStability.compute(List.of(), START, START.plusSeconds(10)).status(1, 5));
        assertEquals(NO_DATA, ReplayValidationTool.FusionStability.compute(
                List.of(point(5, 100)), START, START.plusSeconds(10)).status(1, 5));
        var sparse = ReplayValidationTool.FusionStability.compute(
                List.of(point(10, 100), point(11, 100)), START, START.plusSeconds(12));
        assertEquals(10, sparse.maxGapSeconds());
        assertEquals(FAIL, sparse.status(1, 5));
        assertEquals(PASS, sparse.status(1, 10));
        var invalid = ReplayValidationTool.FusionStability.compute(
                List.of(point(0, 100), point(1, 0)), START, START.plusSeconds(2));
        assertEquals(UNVERIFIABLE, invalid.status(1, 5));
    }

    @Test
    void fusionPriceVariationRespectsConfiguredThreshold() {
        var stability = ReplayValidationTool.FusionStability.compute(
                List.of(point(0, 100), point(1, 200)), START, START.plusSeconds(2));
        assertEquals(1.0 / 3, stability.coefficientOfVariation(), 0.000001);
        assertEquals(FAIL, stability.status(0.1, 5));
        assertEquals(PASS, stability.status(0.4, 5));
    }

    @Test
    void missingOrPendingAlertWindowsCannotClaimAccuracy() throws Exception {
        assertEquals(NO_DATA, new ReplayValidationTool.AlertAccuracy(0, 0, 0, 0, 0).status(0));
        assertEquals(UNVERIFIABLE, new ReplayValidationTool.AlertAccuracy(1, 0, 0, 1, 0).status(0));
        assertEquals(UNVERIFIABLE, new ReplayValidationTool.AlertAccuracy(1, 0, 0, 0, 1).status(0));
        assertEquals(ReplayValidationTool.Confirmation.PENDING, ReplayValidationTool.AlertAccuracy.confirm(
                null, "BTC-USDT", "PRICE_SPIKE", START.plusSeconds(30), BigDecimal.TEN, 2, 0.01, START.plusMinutes(2)));
        var evaluated = new ReplayValidationTool.AlertAccuracy(2, 2, 1, 0, 0);
        assertEquals(0.5, evaluated.accuracy());
        assertEquals(PASS, evaluated.status(0.5));
        assertEquals(FAIL, evaluated.status(0.6));
    }

    @Test
    void processOnlyReturnsSuccessWhenAllChecksPassed() {
        assertEquals(0, ReplayValidationTool.exitCode(PASS, PASS, PASS));
        assertEquals(1, ReplayValidationTool.exitCode(PASS, FAIL, NO_DATA));
        assertEquals(2, ReplayValidationTool.exitCode(PASS, NO_DATA, PASS));
        assertEquals(2, ReplayValidationTool.exitCode(UNVERIFIABLE, PASS, PASS));
    }

    private ReplayValidationTool.PricePoint point(int second, int price) {
        return new ReplayValidationTool.PricePoint(START.plusSeconds(second), BigDecimal.valueOf(price));
    }
}
