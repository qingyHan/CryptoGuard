package com.crypto.api.cognition.sidecar;

import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@SuppressWarnings("deprecation") // Test covers the legacy Java replay fallback exposed to the Python sidecar.
class InternalDataControllerTest {

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    @Mock
    private JdbcTemplate pgJdbcTemplate;

    @Mock
    private AlertService alertService;

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @Mock
    private CounterfactualReplayService counterfactualReplayService;

    @Test
    void getModelOutcomeHitRateShouldAggregateOutcomeAndAlignedReturnBps() {
        InternalDataController controller = newController();
        when(clickHouseJdbcTemplate.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of(
                "sample_count", 2L,
                "hit_count", 1L,
                "avg_aligned_return_bps", 80.0d)));

        Map<String, Object> response = controller.getModelOutcomeHitRate("BTC-USDT", "BUY", 30);

        Map<?, ?> hitRate = (Map<?, ?>) response.get("historicalHitRate");
        assertEquals(2L, hitRate.get("sampleCount"));
        assertEquals(0.5d, (Double) hitRate.get("winRate"), 1e-9);
        assertEquals(0.008d, (Double) hitRate.get("avgReturn30m"), 1e-9);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).queryForList(sqlCaptor.capture(), any(Object[].class));
        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("countIf(outcome = 'HIT')"));
        assertTrue(sql.contains("avg(aligned_return_bps)"));
        assertFalse(sql.contains("post_return"));
    }

    @Test
    void getModelOutcomeHitRateShouldReturnNullWhenDirectionSignalIsUnknown() {
        InternalDataController controller = newController();

        Map<String, Object> response = controller.getModelOutcomeHitRate("BTC-USDT", "PRICE_SPIKE", 30);

        assertNull(response.get("historicalHitRate"));
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    private InternalDataController newController() {
        return new InternalDataController(
                clickHouseJdbcTemplate,
                pgJdbcTemplate,
                alertService,
                alertRecordMapper,
                counterfactualReplayService);
    }
}
