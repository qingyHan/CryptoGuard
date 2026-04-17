package com.crypto.api.repository;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorageStatsRepositoryTest {

    @Test
    void queryMaxTimeShouldUseCanonicalAdsTimeColumn() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);
        LocalDateTime expected = LocalDateTime.of(2026, 4, 16, 12, 30);

        when(jdbcTemplate.queryForObject(
                "SELECT max(ts) FROM ads_feature_snapshot_1m",
                LocalDateTime.class)).thenReturn(expected);

        LocalDateTime actual = repository.queryMaxTime("ads_feature_snapshot_1m", "ts");

        assertEquals(expected, actual);
        verify(jdbcTemplate).queryForObject("SELECT max(ts) FROM ads_feature_snapshot_1m", LocalDateTime.class);
    }

    @Test
    void queryMaxTimeShouldRejectLegacyTimeColumns() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        StorageStatsRepository repository = new StorageStatsRepository(jdbcTemplate);

        assertNull(repository.queryMaxTime("ads_feature_snapshot_1m", "snapshot_time"));
        assertNull(repository.queryMaxTime("dws_kline_1m", "window_end"));

        verify(jdbcTemplate, never()).queryForObject(org.mockito.ArgumentMatchers.anyString(), eq(LocalDateTime.class));
    }
}
