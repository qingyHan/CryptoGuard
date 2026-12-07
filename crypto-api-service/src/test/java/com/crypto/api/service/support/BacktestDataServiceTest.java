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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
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

    @ParameterizedTest
    @CsvSource({"BAR,0,000", "BAR,1,001", "TICK,0,000", "TICK,1,001"})
    void tradeCountAndDataUseTheSameDeduplicatedDwdRange(String mode, long offsetMillis, String fraction) {
        BacktestDataService service = new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits);
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT").engineMode(mode).dataSource("TRADE")
                .startTime(1_700_000_000_000L + offsetMillis).endTime(1_700_000_001_000L + offsetMillis)
                .build();
        when(clickHouseJdbcTemplate.queryForObject(anyString(), eq(Long.class), any(), any(), any())).thenReturn(0L);

        service.loadHistoricalKlines(params, new BacktestDataMeta());

        // C-07：legacy trade_details 是普通 MergeTree，重放的重复行会让回测重复成交
        String range = "FROM dwd_trade_norm FINAL WHERE std_symbol = ? "
                + "AND event_time >= toDateTime64(?, 9, 'UTC') AND event_time <= toDateTime64(?, 9, 'UTC')";
        String start = "2023-11-14 22:13:20." + fraction + "000000";
        String end = "2023-11-14 22:13:21." + fraction + "000000";
        verify(clickHouseJdbcTemplate).queryForObject(
                contains("SELECT count() " + range), eq(Long.class), eq("BTC-USDT"), eq(start), eq(end));
        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(clickHouseJdbcTemplate).query(sql.capture(),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                eq("BTC-USDT"), eq(start), eq(end));
        assertTrue(sql.getValue().contains(range));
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

    @ParameterizedTest
    @MethodSource("inputRevisions")
    void dataVersionDetectsContentRevisionsWithUnchangedCountsAndBoundaries(Consumer<KlineData> revise) {
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        KlineData middle = bar("BTC-USDT", "1m", start.plusMinutes(1), new BigDecimal("100"));
        List<KlineData> bars = List.of(bar("BTC-USDT", "1m", start, BigDecimal.TEN), middle,
                bar("BTC-USDT", "1m", start.plusMinutes(2), BigDecimal.TEN));
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenReturn(bars);
        BacktestParams params = versionParams("KLINE", "BAR");
        String original = version(params);

        revise.accept(middle);

        assertThat(version(params)).isNotEqualTo(original);
    }

    private static Stream<Consumer<KlineData>> inputRevisions() {
        return Stream.of(
                bar -> bar.setOpen(new BigDecimal("99")),
                bar -> bar.setHigh(new BigDecimal("101")),
                bar -> bar.setLow(new BigDecimal("98")),
                bar -> bar.setClose(new BigDecimal("102")),
                bar -> bar.setVolume(new BigDecimal("2")),
                bar -> bar.setQuoteVolume(new BigDecimal("200")),
                bar -> bar.setTrades(2),
                bar -> bar.setOpenTime(bar.getOpenTime().plusNanos(1)),
                bar -> bar.setCloseTime(bar.getCloseTime().plusNanos(1)),
                bar -> bar.setQuoteVolume(null));
    }

    @Test
    void dataVersionIgnoresInsertionTimeDecimalScaleAndRepositoryRowOrder() {
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        KlineData first = bar("BTC-USDT", "1m", start, new BigDecimal("100"));
        KlineData last = bar("BTC-USDT", "1m", start.plusMinutes(1), new BigDecimal("101"));
        when(clickHouseRepository.queryCanonicalKlineData(anyString(), anyString(), any(), any(), any()))
                .thenReturn(List.of(last, first)).thenReturn(List.of(first, last));
        BacktestParams params = versionParams("KLINE", "BAR");
        String original = version(params);
        first.setInsertTime(start.plusDays(1));
        first.setOpen(new BigDecimal("100.000"));
        first.setVolume(new BigDecimal("1.000"));

        assertThat(version(params)).isEqualTo(original);
        // 按版本化字节协议独立构造的固定向量，防止编码变化却沿用 v1 身份。
        assertThat(original).isEqualTo(
                "bars-v1-sha256:9d8fb7a09483677980d2c54efa8e61761f4069fc29a7ee72419c26359025066b");
    }

    @ParameterizedTest
    @CsvSource({"BAR,100,1", "BAR,110,2", "TICK,100,1", "TICK,110,2"})
    void tradeConversionsFingerprintTheActualOrderedEngineInput(String mode, String price, String quantity) {
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        List<BacktestDataService.TradeTick> original = List.of(
                new BacktestDataService.TradeTick(start, new BigDecimal("100"), BigDecimal.ONE),
                new BacktestDataService.TradeTick(start.plusSeconds(10), new BigDecimal("110"), BigDecimal.ONE));
        List<BacktestDataService.TradeTick> revised = List.of(original.get(0),
                new BacktestDataService.TradeTick(start.plusSeconds(10),
                        new BigDecimal(price), new BigDecimal(quantity)));
        when(clickHouseJdbcTemplate.queryForObject(contains("count()"), eq(Long.class), any(), any(), any()))
                .thenReturn(2L);
        when(clickHouseJdbcTemplate.query(contains("SELECT event_time"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<BacktestDataService.TradeTick>>any(),
                any(), any(), any())).thenReturn(original).thenReturn(original).thenReturn(revised);
        BacktestParams params = versionParams("TRADE", mode);
        String first = version(params);

        assertThat(version(params)).isEqualTo(first);
        assertThat(version(params)).isNotEqualTo(first);
    }

    @Test
    void tickVersionPreservesExecutionOrderForSimultaneousTrades() {
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        var first = new BacktestDataService.TradeTick(start, BigDecimal.TEN, BigDecimal.ONE);
        var second = new BacktestDataService.TradeTick(start, BigDecimal.ONE, BigDecimal.TEN);
        when(clickHouseJdbcTemplate.queryForObject(contains("count()"), eq(Long.class), any(), any(), any()))
                .thenReturn(2L);
        when(clickHouseJdbcTemplate.query(contains("SELECT event_time"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<BacktestDataService.TradeTick>>any(),
                any(), any(), any())).thenReturn(List.of(first, second)).thenReturn(List.of(second, first));
        BacktestParams params = versionParams("TRADE", "TICK");
        String original = version(params);

        assertThat(version(params)).isNotEqualTo(original);
    }

    private BacktestParams versionParams(String source, String mode) {
        LocalDateTime start = LocalDateTime.of(2026, 4, 20, 10, 0);
        return BacktestParams.builder().symbol("BTC-USDT").interval("1m").dataSource(source).engineMode(mode)
                .startTime(DateTimeUtil.utcDateTimeToTimestamp(start))
                .endTime(DateTimeUtil.utcDateTimeToTimestamp(start.plusMinutes(3))).build();
    }

    private String version(BacktestParams params) {
        BacktestDataMeta meta = new BacktestDataMeta();
        new BacktestDataService(clickHouseRepository, clickHouseJdbcTemplate, limits)
                .loadHistoricalKlines(params, meta);
        return meta.dataVersion;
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
