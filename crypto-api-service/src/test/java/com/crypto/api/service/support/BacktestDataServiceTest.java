package com.crypto.api.service.support;

import com.crypto.api.config.BacktestLimitsProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BacktestDataServiceTest {

    @Mock
    private ClickHouseRepository clickHouseRepository;

    @Mock
    private JdbcTemplate clickHouseJdbcTemplate;

    private final BacktestLimitsProperties limits = new BacktestLimitsProperties();

    @Test
    void loadHistoricalKlinesShouldUseCanonicalQueryForKlineModeAndSortAscending() {
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        LocalDateTime middle = start.plusMinutes(1);
        LocalDateTime end = start.plusMinutes(2);

        BacktestParams params = BacktestParams.builder()
                .symbol("btcusdt")
                .interval("1m")
                .engineMode("BAR")
                .dataSource("KLINE")
                .startTime(DateTimeUtil.utcDateTimeToTimestamp(start))
                .endTime(DateTimeUtil.utcDateTimeToTimestamp(end))
                .build();
        BacktestDataMeta dataMeta = new BacktestDataMeta();

        when(clickHouseRepository.queryCanonicalKlineData(
                eq("btcusdt"),
                eq("1m"),
                eq(start),
                eq(end),
                eq(limits.getKlineMaxRows() + 1)))
                .thenReturn(List.of(
                        bar("BTC-USDT", "1m", middle, new BigDecimal("101")),
                        bar("BTC-USDT", "1m", start, new BigDecimal("100"))));

        List<KlineData> result = service.loadHistoricalKlines(params, dataMeta);

        assertEquals(2, result.size());
        assertEquals(start, result.get(0).getOpenTime());
        assertEquals(middle, result.get(1).getOpenTime());
        assertEquals("KLINE", dataMeta.dataSource);
        assertEquals("BAR", dataMeta.engineMode);
        assertEquals("1m", dataMeta.interval);
        verify(clickHouseRepository).queryCanonicalKlineData(
                "btcusdt", "1m", start, end, limits.getKlineMaxRows() + 1);
        verifyNoInteractions(clickHouseJdbcTemplate);
    }

    @Test
    void klineModeRejectsRangeAboveBudgetInsteadOfTruncating() {
        limits.setKlineMaxRows(2);
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT").interval("1m").engineMode("BAR").dataSource("KLINE")
                .startTime(DateTimeUtil.utcDateTimeToTimestamp(start))
                .endTime(DateTimeUtil.utcDateTimeToTimestamp(start.plusMinutes(3)))
                .build();
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), eq(3)))
                .thenReturn(List.of(
                        bar("BTC-USDT", "1m", start, BigDecimal.ONE),
                        bar("BTC-USDT", "1m", start.plusMinutes(1), BigDecimal.ONE),
                        bar("BTC-USDT", "1m", start.plusMinutes(2), BigDecimal.ONE)));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.loadHistoricalKlines(params, new BacktestDataMeta()));

        assertEquals(BizCode.BACKTEST_DATA_TOO_LARGE.getCode(), error.getBizCode());
    }

    @Test
    void tickModeChecksTradeCountBeforeLoadingAnyRows() {
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT").engineMode("TICK").dataSource("TRADE")
                .startTime(1_700_000_000_000L).endTime(1_700_086_400_000L)
                .build();
        when(clickHouseJdbcTemplate.queryForObject(contains("count()"), eq(Long.class), any(), any(), any()))
                .thenReturn((long) limits.getTickMaxRows() + 1);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.loadHistoricalKlines(params, new BacktestDataMeta()));

        assertEquals(BizCode.BACKTEST_DATA_TOO_LARGE.getCode(), error.getBizCode());
        assertTrue(error.getMessage().contains(String.valueOf(limits.getTickMaxRows())));
        verify(clickHouseJdbcTemplate, never()).query(contains("SELECT event_time"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                any(), any(), any());
    }

    @Test
    void tradeDataIsReadFromTheDeduplicatedDwdLayer() {
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT").engineMode("TICK").dataSource("TRADE")
                .startTime(1_700_000_000_000L).endTime(1_700_086_400_000L)
                .build();
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(), any(), any())).thenReturn(0L);

        service.loadHistoricalKlines(params, new BacktestDataMeta());

        // C-07：legacy trade_details 是普通 MergeTree，重放的重复行会让回测重复成交
        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).query(sql.capture(),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                any(), any(), any());
        assertTrue(sql.getValue().contains("FROM dwd_trade_norm FINAL"));
        assertTrue(sql.getValue().contains("ORDER BY event_time ASC, exchange ASC, event_id ASC"));
    }

    @Test
    void tradeBarModeUsesTheLargerAggregationBudget() {
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT").engineMode("BAR").dataSource("TRADE")
                .startTime(1_700_000_000_000L).endTime(1_700_086_400_000L)
                .build();
        when(clickHouseJdbcTemplate.queryForObject(contains("count()"), eq(Long.class), any(), any(), any()))
                .thenReturn((long) limits.getTradeMaxRows() + 1);

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.loadHistoricalKlines(params, new BacktestDataMeta()));

        assertTrue(error.getMessage().contains(String.valueOf(limits.getTradeMaxRows())));
    }

    private KlineData bar(String symbol, String interval, LocalDateTime openTime, BigDecimal close) {
        return KlineData.builder()
                .symbol(symbol)
                .interval(interval)
                .openTime(openTime)
                .closeTime(openTime.plusMinutes(1))
                .open(close)
                .high(close)
                .low(close)
                .close(close)
                .volume(BigDecimal.ONE)
                .quoteVolume(close)
                .trades(1)
                .insertTime(openTime.plusMinutes(1))
                .build();
    }
}
