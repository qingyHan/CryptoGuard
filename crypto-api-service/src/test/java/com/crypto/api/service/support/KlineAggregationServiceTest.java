package com.crypto.api.service.support;

import com.crypto.common.entity.KlineData;
import com.crypto.api.repository.ClickHouseMonitoringTrends;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.exception.ClickHouseQueryException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KlineAggregationService}.
 *
 * <p>Pure-calculation methods ({@code aggregateGroup} and {@code getMinutesPerBar})
 * have package-private visibility and do not require a real {@link com.crypto.api.repository.ClickHouseRepository},
 * so no Spring context is needed.
 */
@ExtendWith(MockitoExtension.class)
class KlineAggregationServiceTest {

    private KlineAggregationService service;

    @Mock
    private ClickHouseRepository repository;

    @BeforeEach
    void setUp() {
        // aggregateGroup() and getMinutesPerBar() don't touch the repository
        service = new KlineAggregationService(repository);
    }

    // ── getMinutesPerBar ──────────────────────────────────────────────────────

    @ParameterizedTest(name = "interval={0} → {1}min")
    @CsvSource({
            "1m,  1",
            "5m,  5",
            "15m, 15",
            "30m, 30",
            "1h,  60",
            "4h,  240",
            "1d,  1440"
    })
    void getMinutesPerBar_knownIntervals(String interval, int expected) {
        assertThat(service.getMinutesPerBar(interval.trim())).isEqualTo(expected);
    }

    @Test
    void getMinutesPerBar_unknownInterval_returnsZero() {
        assertThat(service.getMinutesPerBar("3m")).isZero();
        assertThat(service.getMinutesPerBar("2h")).isZero();
        assertThat(service.getMinutesPerBar("")).isZero();
        assertThat(service.getMinutesPerBar("invalid")).isZero();
        assertThat(service.getMinutesPerBar(null)).isZero();
    }

    @Test
    void getMinutesPerBar_normalizesCaseAndWhitespace() {
        assertThat(service.getMinutesPerBar("  1H ")).isEqualTo(60);
    }

    @Test
    void aggregate_usesTimeBucketsInsteadOfArrivalOrder() {
        KlineData first = buildBar("BTC-USDT", "1m", BigDecimal.ONE, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, 1);
        first.setOpenTime(LocalDateTime.of(2025, 1, 1, 10, 0));
        KlineData laterBucket = buildBar("BTC-USDT", "1m", BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, 1);
        laterBucket.setOpenTime(LocalDateTime.of(2025, 1, 1, 10, 6));
        when(repository.queryCanonicalKlineData(any(), any(), any(), any(), any()))
                .thenReturn(List.of(laterBucket, first));

        List<KlineData> result = service.aggregate("BTC-USDT", "5m", null, null, 10);

        assertThat(result).extracting(KlineData::getOpenTime)
                .containsExactly(LocalDateTime.of(2025, 1, 1, 10, 5),
                        LocalDateTime.of(2025, 1, 1, 10, 0));
        assertThat(result.get(0).getVolume()).isEqualByComparingTo("1");
        assertThat(result.get(1).getVolume()).isEqualByComparingTo("1");
    }

    @Test
    void aggregate_pagesMinutesWithoutDroppingEarlierBucketsOrSplittingTheirPrices() {
        var start = LocalDateTime.of(2026, 1, 1, 0, 0);
        int bars = 500;
        int minutes = bars * service.getMinutesPerBar("4h");
        serveMinutes(start, minutes, false);

        var result = service.aggregate("BTC-USDT", "4h", start, start.plusMinutes(minutes).minusSeconds(1), bars);

        assertThat(result.size()).isEqualTo(bars);
        assertThat(result.getFirst().getOpenTime()).isEqualTo(start.plusHours((bars - 1L) * 4));
        assertThat(result.getLast().getOpenTime()).isEqualTo(start);
        assertThat(result).allSatisfy(bar -> {
            long minute = ChronoUnit.MINUTES.between(start, bar.getOpenTime());
            assertThat(bar.getOpen()).isEqualByComparingTo(BigDecimal.valueOf(minute + 1));
            assertThat(bar.getClose()).isEqualByComparingTo(BigDecimal.valueOf(minute + 241));
            assertThat(bar.getVolume()).isEqualByComparingTo("240");
        });
    }

    @Test
    void aggregate_preservesTheWholeWindowThroughTheRealCanonicalRepository() {
        var origin = LocalDateTime.of(2026, 1, 1, 0, 0);
        int minutes = 500 * service.getMinutesPerBar("4h");
        var jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(),
                any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            assertThat(sql).contains("FROM dws_kline_1m").doesNotContain("FROM kline_data");
            Object[] bindings = (Object[]) invocation.getRawArguments()[2];
            return minutePage(origin, minutes, LocalDateTime.parse(((String) bindings[1]).replace(' ', 'T')),
                    LocalDateTime.parse(((String) bindings[2]).replace(' ', 'T')), (Integer) bindings[3]);
        });

        var actual = new KlineAggregationService(new ClickHouseRepository(jdbc, mock(ClickHouseMonitoringTrends.class)));
        var result = actual.aggregate("BTC-USDT", "4h", origin, origin.plusMinutes(minutes).minusSeconds(1), 500);

        assertThat(result.size()).isEqualTo(500);
        assertThat(result.getLast().getOpenTime()).isEqualTo(origin);
        assertThat(result.getLast().getVolume()).isEqualByComparingTo("240");
    }

    @Test
    void aggregateDoesNotReadAnotherFactSourceAfterCanonicalFailure() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("synthetic canonical outage"));
        KlineAggregationService actual = new KlineAggregationService(
                new ClickHouseRepository(jdbc, mock(ClickHouseMonitoringTrends.class)));

        assertThatThrownBy(() -> actual.aggregate("BTC-USDT", "4h", null, null, 500))
                .isInstanceOf(ClickHouseQueryException.class);
        org.mockito.Mockito.verify(jdbc, org.mockito.Mockito.times(1)).query(
                org.mockito.ArgumentMatchers.contains("FROM dws_kline_1m"),
                org.mockito.ArgumentMatchers.<RowMapper<KlineData>>any(), any(Object[].class));
    }

    @Test
    void aggregate_keepsThePendingBucketWhenAnExactSourcePageExhaustsHistory() {
        var start = LocalDateTime.of(2026, 1, 1, 0, 0);
        int minutes = ClickHouseRepository.KLINE_PAGE_SIZE;
        serveMinutes(start, minutes, false);

        var result = service.aggregate("BTC-USDT", "4h", null, start.plusMinutes(minutes).minusSeconds(1), 500);

        assertThat(result.size()).isEqualTo(Math.ceilDiv(minutes, 240));
        assertThat(result.getLast().getOpenTime()).isEqualTo(start);
        assertThat(result.getLast().getOpen()).isEqualByComparingTo("1");
        assertThat(result.getLast().getVolume()).isEqualByComparingTo("240");
    }

    @Test
    void aggregate_aLaterReadFailureCannotReturnAnApparentlyCompletePartialWindow() {
        var start = LocalDateTime.of(2026, 1, 1, 0, 0);
        int minutes = 500 * service.getMinutesPerBar("4h");
        serveMinutes(start, minutes, true);

        assertThatThrownBy(() -> service.aggregate("BTC-USDT", "4h", start,
                start.plusMinutes(minutes).minusSeconds(1), 500)).isInstanceOf(ClickHouseQueryException.class);
    }

    private void serveMinutes(LocalDateTime origin, int count, boolean failAfterFirstPage) {
        var reads = new AtomicInteger();
        when(repository.queryCanonicalKlineData(any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            if (reads.incrementAndGet() > 1 && failAfterFirstPage) {
                throw new ClickHouseQueryException("synthetic-minute-page", new IllegalStateException("synthetic read failure"));
            }
            LocalDateTime from = invocation.getArgument(2);
            LocalDateTime through = invocation.getArgument(3);
            int limit = invocation.getArgument(4);
            return minutePage(origin, count, from, through, limit);
        });
    }

    private static List<KlineData> minutePage(LocalDateTime origin, int count, LocalDateTime from,
            LocalDateTime through, int limit) {
        int last = (int) Math.min(count - 1L, Math.floorDiv(ChronoUnit.SECONDS.between(origin, through), 60));
        long firstAvailable = from == null ? 0 : ChronoUnit.MINUTES.between(origin, from);
        int first = (int) Math.max(firstAvailable, last - limit + 1L);
        return IntStream.rangeClosed(0, last - first).map(offset -> last - offset).mapToObj(minute ->
                KlineData.builder().symbol("BTC-USDT").interval("1m")
                        .openTime(origin.plusMinutes(minute)).closeTime(origin.plusMinutes(minute + 1L))
                        .open(BigDecimal.valueOf(minute + 1L)).close(BigDecimal.valueOf(minute + 2L))
                        .high(BigDecimal.valueOf(minute + 3L)).low(BigDecimal.valueOf(minute))
                        .volume(BigDecimal.ONE).quoteVolume(BigDecimal.valueOf(minute + 2L)).trades(1).build()).toList();
    }

    // ── aggregateGroup – guard clauses ────────────────────────────────────────

    @Test
    void aggregateGroup_nullInput_returnsNull() {
        assertNull(service.aggregateGroup(null, "5m"));
    }

    @Test
    void aggregateGroup_emptyList_returnsNull() {
        assertNull(service.aggregateGroup(Collections.emptyList(), "5m"));
    }

    // ── aggregateGroup – single-bar identity ─────────────────────────────────

    @Test
    void aggregateGroup_singleBar_identityBehavior() {
        KlineData bar = buildBar("BTC-USDT", "1m",
                new BigDecimal("100"), new BigDecimal("110"),
                new BigDecimal("95"),  new BigDecimal("105"),
                new BigDecimal("1000"), new BigDecimal("100000"), 42);

        KlineData result = service.aggregateGroup(List.of(bar), "5m");

        assertNotNull(result);
        assertThat(result.getSymbol()).isEqualTo("BTC-USDT");
        assertThat(result.getInterval()).isEqualTo("5m");
        assertThat(result.getOpen()).isEqualByComparingTo("100");
        assertThat(result.getClose()).isEqualByComparingTo("105");
        assertThat(result.getHigh()).isEqualByComparingTo("110");
        assertThat(result.getLow()).isEqualByComparingTo("95");
        assertThat(result.getVolume()).isEqualByComparingTo("1000");
        assertThat(result.getQuoteVolume()).isEqualByComparingTo("100000");
        assertThat(result.getTrades()).isEqualTo(42);
    }

    // ── aggregateGroup – multi-bar OHLCV correctness ─────────────────────────

    @Test
    void aggregateGroup_multiBars_highLowVolumeAggregated() {
        List<KlineData> group = List.of(
                // bar 1: high=120, low=95
                buildBar("BTC-USDT", "1m",
                        new BigDecimal("100"), new BigDecimal("120"),
                        new BigDecimal("95"),  new BigDecimal("115"),
                        new BigDecimal("500"), new BigDecimal("50000"), 20),
                // bar 2: high=118, low=90 (lowest low)
                buildBar("BTC-USDT", "1m",
                        new BigDecimal("115"), new BigDecimal("118"),
                        new BigDecimal("90"),  new BigDecimal("108"),
                        new BigDecimal("300"), new BigDecimal("30000"), 15),
                // bar 3: high=130 (highest high), low=102
                buildBar("BTC-USDT", "1m",
                        new BigDecimal("108"), new BigDecimal("130"),
                        new BigDecimal("102"), new BigDecimal("125"),
                        new BigDecimal("700"), new BigDecimal("70000"), 30)
        );

        KlineData result = service.aggregateGroup(group, "5m");

        assertNotNull(result);
        // Open = first bar's open
        assertThat(result.getOpen()).isEqualByComparingTo("100");
        // Close = last bar's close
        assertThat(result.getClose()).isEqualByComparingTo("125");
        // High = maximum across all highs
        assertThat(result.getHigh()).isEqualByComparingTo("130");
        // Low = minimum across all lows
        assertThat(result.getLow()).isEqualByComparingTo("90");
        // Volume = sum
        assertThat(result.getVolume()).isEqualByComparingTo("1500");
        assertThat(result.getQuoteVolume()).isEqualByComparingTo("150000");
        // Trades = sum
        assertThat(result.getTrades()).isEqualTo(65);
    }

    @Test
    void aggregateGroup_openTimeFromFirst_closeTimeFromLast() {
        LocalDateTime t0 = LocalDateTime.of(2025, 1, 1, 10, 0);
        LocalDateTime t4 = LocalDateTime.of(2025, 1, 1, 10, 4);
        LocalDateTime t5 = LocalDateTime.of(2025, 1, 1, 10, 5);

        KlineData first = buildBar("ETH-USDT", "1m", BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, 1);
        first.setOpenTime(t0);

        KlineData last = buildBar("ETH-USDT", "1m", BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN, 1);
        last.setOpenTime(t4);
        last.setCloseTime(t5);

        KlineData result = service.aggregateGroup(List.of(first, last), "5m");

        assertNotNull(result);
        assertThat(result.getOpenTime()).isEqualTo(t0);
        assertThat(result.getCloseTime()).isEqualTo(t5);
    }

    @Test
    void aggregateGroup_intervalPreservedFromArgument() {
        KlineData bar = buildBar("SOL-USDT", "1m",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, 1);

        KlineData result = service.aggregateGroup(List.of(bar), "1h");

        assertNotNull(result);
        // The aggregated bar should carry the target interval, not "1m"
        assertThat(result.getInterval()).isEqualTo("1h");
    }

    @Test
    void aggregateGroup_zeroPrices_aggregatesWithoutException() {
        KlineData bar = buildBar("TEST-USDT", "1m",
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, 0);

        KlineData result = service.aggregateGroup(List.of(bar), "5m");

        assertNotNull(result);
        assertThat(result.getHigh()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result.getLow()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result.getVolume()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result.getTrades()).isZero();
    }

    @Test
    void aggregateGroup_ignoresIncompleteRowsInsteadOfInventingValues() {
        KlineData incomplete = buildBar("TEST-USDT", "1m",
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, 1);
        incomplete.setHigh(null);
        KlineData valid = buildBar("TEST-USDT", "1m",
                BigDecimal.ONE, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.TEN,
                BigDecimal.ONE, BigDecimal.ONE, 2);

        KlineData result = service.aggregateGroup(List.of(incomplete, valid), "5m");

        assertThat(result).isNotNull();
        assertThat(result.getOpen()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(result.getHigh()).isEqualByComparingTo(BigDecimal.TEN);
        assertThat(result.getTrades()).isEqualTo(2);
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private KlineData buildBar(String symbol, String interval,
                                BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                                BigDecimal volume, BigDecimal quoteVolume, int trades) {
        return KlineData.builder()
                .symbol(symbol)
                .interval(interval)
                .openTime(LocalDateTime.of(2025, 1, 1, 0, 0))
                .closeTime(LocalDateTime.of(2025, 1, 1, 0, 1))
                .open(open)
                .high(high)
                .low(low)
                .close(close)
                .volume(volume)
                .quoteVolume(quoteVolume)
                .trades(trades)
                .insertTime(LocalDateTime.now())
                .build();
    }
}
