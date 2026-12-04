package com.crypto.api.service.kpi;

import com.crypto.cognition.logging.DecisionQualityHorizonKpi;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.sql.ResultSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DecisionQualityHorizonKpiQueryTest {

    @Test
    void shouldReturnCostAdjustedDistributionConfidenceAndDrift() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AtomicReference<String> capturedSql = new AtomicReference<>();
        when(jdbcTemplate.query(
                anyString(),
                org.mockito.ArgumentMatchers
                        .<ResultSetExtractor<List<DecisionQualityHorizonKpi>>>any(), eq(7L))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            capturedSql.set(sql);
            ResultSetExtractor<List<DecisionQualityHorizonKpi>> extractor = invocation.getArgument(1);
            ResultSet rs = mock(ResultSet.class);
            when(rs.next()).thenReturn(true, false);
            when(rs.getString("decision_source")).thenReturn("MODEL_SIGNAL");
            when(rs.getInt("outcome_horizon_minutes")).thenReturn(30);
            when(rs.getLong("sample_count")).thenReturn(100L);
            when(rs.getLong("hit_count")).thenReturn(60L);
            when(rs.getDouble("hit_rate")).thenReturn(0.6d);
            when(rs.getDouble("avg_gross_aligned_return_bps")).thenReturn(25.0d);
            when(rs.getDouble("avg_net_aligned_return_bps")).thenReturn(15.0d);
            when(rs.getDouble("avg_buy_hold_net_return_bps")).thenReturn(8.0d);
            when(rs.getDouble("net_return_stddev_bps")).thenReturn(20.0d);
            when(rs.getDouble("p10_net_return_bps")).thenReturn(-12.0d);
            when(rs.getDouble("p50_net_return_bps")).thenReturn(14.0d);
            when(rs.getDouble("p90_net_return_bps")).thenReturn(43.0d);
            when(rs.getDouble("avg_mae_bps")).thenReturn(18.0d);
            when(rs.getDouble("p95_mae_bps")).thenReturn(55.0d);
            when(rs.getLong("excluded_synthetic_count")).thenReturn(4L);
            when(rs.getLong("previous_sample_count")).thenReturn(90L);
            when(rs.getDouble("previous_avg_net_aligned_return_bps")).thenReturn(-10.0d);
            return extractor.extractData(rs);
        });

        List<DecisionQualityHorizonKpi> result = new DecisionQualityHorizonKpiQuery(jdbcTemplate).query(
                7L,
                "symbol = 'BTC-USDT' AND outcome_horizon_minutes = 30",
                "decision_trigger_ts_ms >= 1000",
                "decision_trigger_ts_ms >= 0 AND decision_trigger_ts_ms < 1000",
                true,
                10.0d,
                30L,
                20.0d);

        assertEquals(1, result.size());
        DecisionQualityHorizonKpi row = result.get(0);
        assertEquals("MODEL_SIGNAL", row.getDecisionSource());
        assertEquals(30, row.getOutcomeHorizonMinutes());
        assertEquals(100L, row.getSampleCount());
        assertEquals(0.6d, row.getHitRate(), 0.0001d);
        assertTrue(row.getHitRateCiLower() < row.getHitRate());
        assertTrue(row.getHitRateCiUpper() > row.getHitRate());
        assertEquals(15.0d, row.getAvgNetAlignedReturnBps(), 0.0001d);
        assertEquals(7.0d, row.getExcessNetReturnVsBuyHoldBps(), 0.0001d);
        assertEquals(11.0801d, row.getMeanNetReturnCiLowerBps(), 0.001d);
        assertEquals(18.9199d, row.getMeanNetReturnCiUpperBps(), 0.001d);
        assertEquals(25.0d, row.getAvgNetReturnDriftBps(), 0.0001d);
        assertEquals("WARNING", row.getDriftStatus());
        assertEquals("READY", row.getStatisticalStatus());
        assertEquals(4L, row.getExcludedSyntheticCount());

        String sql = capturedSql.get();
        assertTrue(sql.contains("FROM ads_decision_quality_horizon_fact"));
        assertTrue(sql.contains("outcome_provenance != 'SYNTHETIC'"));
        assertTrue(sql.contains("outcome_aligned_return_bps - if(signal = 'HOLD', 0.0, 10.000000)"));
        assertTrue(sql.contains("outcome_return_bps - 10.000000"));
        assertTrue(sql.contains("stddevSampIf"));
        assertTrue(sql.contains("quantileExactIf(0.1)"));
        assertTrue(sql.contains("symbol = 'BTC-USDT' AND outcome_horizon_minutes = 30"));
    }

    @Test
    void confidenceIntervalsShouldRemainBoundedAndHonestForSmallSamples() {
        double[] hitRateCi = DecisionQualityHorizonKpiQuery.wilsonInterval(1L, 1L);
        assertTrue(hitRateCi[0] >= 0.0d);
        assertTrue(hitRateCi[1] <= 1.0d);
        assertTrue(hitRateCi[0] < hitRateCi[1]);

        double[] noSample = DecisionQualityHorizonKpiQuery.wilsonInterval(0L, 0L);
        assertEquals(0.0d, noSample[0]);
        assertEquals(0.0d, noSample[1]);

        double[] oneReturn = DecisionQualityHorizonKpiQuery.meanConfidenceInterval(12.0d, 0.0d, 1L);
        assertEquals(12.0d, oneReturn[0]);
        assertEquals(12.0d, oneReturn[1]);
    }
}
