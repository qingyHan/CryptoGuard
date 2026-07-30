package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateHistoryResponse;
import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.api.repository.FundingRateRepository;
import com.crypto.common.entity.AlertRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FundingRateHistoryServiceTest {

    private static final LocalDateTime FIXED_NOW = LocalDateTime.of(2026, 7, 30, 8, 2);

    private FundingRateRepository repository;
    private FundingRateSource source;
    private FundingRateAlertEvaluator evaluator;
    private FundingRateAlertPublisher publisher;
    private FundingRateHistoryService service;

    @BeforeEach
    void setUp() {
        repository = mock(FundingRateRepository.class);
        source = mock(FundingRateSource.class);
        evaluator = mock(FundingRateAlertEvaluator.class);
        publisher = mock(FundingRateAlertPublisher.class);
        service = new FundingRateHistoryService(
                new FundingRateProperties(), source, repository, evaluator, publisher,
                Clock.fixed(FIXED_NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    }

    @Test
    void 已存在当前小时桶时不应访问外部数据源() {
        when(repository.existsBucket(eq("binance"), eq("BTC-USDT"), any())).thenReturn(true);

        assertThat(service.collect("BTC-USDT")).isFalse();

        verify(source, never()).fetch(any());
        verify(repository, never()).insert(any());
    }

    @Test
    void 新小时桶应先取历史再落库并发布判定结果() {
        FundingRateSnapshot previous = FundingRateAlertEvaluatorTest.snapshot("-0.0002", "0.001");
        FundingRateSnapshot current = FundingRateAlertEvaluatorTest.snapshot("0.0006", "0.006");
        when(repository.existsBucket(eq("binance"), eq("BTC-USDT"), any()))
                .thenReturn(false, false);
        when(repository.findLatest("binance", "BTC-USDT")).thenReturn(previous);
        when(source.fetch("BTC-USDT")).thenReturn(current);
        AlertRecord alert = AlertRecord.builder().alertId("funding-test").build();
        when(evaluator.evaluate(previous, current)).thenReturn(List.of(alert));

        assertThat(service.collect("BTC-USDT")).isTrue();

        verify(repository).insert(current);
        verify(publisher).publish(List.of(alert));
    }

    @Test
    void 历史查询应返回倒序结果的最新值和观测来源() {
        FundingRateSnapshot latest = FundingRateAlertEvaluatorTest.snapshot("0.0006", "0.006");
        when(repository.findHistory(eq("binance"), eq("BTC-USDT"), any(LocalDateTime.class), eq(24)))
                .thenReturn(List.of(latest));

        FundingRateHistoryResponse response = service.history("BTCUSDT", 24, 24);

        assertThat(response.latest()).isEqualTo(latest);
        assertThat(response.count()).isEqualTo(1);
        assertThat(response.provenance()).isEqualTo("OBSERVED");
    }

    @Test
    void 空历史不得伪装成已观测事实() {
        FundingRateHistoryResponse response = service.history("BTC-USDT", 24, 24);

        assertThat(response.latest()).isNull();
        assertThat(response.provenance()).isEqualTo("NO_SAMPLE");
    }

    @Test
    void 超出允许偏差的快照不得落库() {
        FundingRateSnapshot stale = FundingRateAlertEvaluatorTest.snapshot("0.0006", "0.006");
        FundingRateSnapshot shifted = new FundingRateSnapshot(
                stale.exchange(), stale.stdSymbol(), stale.exchangeSymbol(),
                stale.bucketTime().minusHours(1), stale.observedAt().minusHours(1),
                stale.fundingIntervalHours(), stale.fundingRate(), stale.annualizedRate(),
                stale.markPrice(), stale.indexPrice(), stale.basis(), stale.basisRate(),
                stale.nextFundingTime(), stale.source(), stale.processedAt());
        when(repository.existsBucket(eq("binance"), eq("BTC-USDT"), any())).thenReturn(false);
        when(source.fetch("BTC-USDT")).thenReturn(shifted);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.collect("BTC-USDT"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("偏差");
        verify(repository, never()).insert(any());
        verify(publisher, never()).publish(any());
    }
}
