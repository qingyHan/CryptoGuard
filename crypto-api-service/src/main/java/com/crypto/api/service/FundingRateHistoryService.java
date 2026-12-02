package com.crypto.api.service;

import com.crypto.api.exception.BusinessException;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateHistoryResponse;
import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.api.repository.FundingRateRepository;
import com.crypto.common.utils.SymbolUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/** 资金费率采集、小时桶幂等和历史查询用例层。 */
@Service
public class FundingRateHistoryService {

    private final FundingRateProperties properties;
    private final FundingRateSource source;
    private final FundingRateRepository repository;
    private final FundingRateAlertEvaluator alertEvaluator;
    private final FundingRateAlertPublisher alertPublisher;
    private final Clock clock;

    @Autowired
    public FundingRateHistoryService(
            FundingRateProperties properties,
            FundingRateSource source,
            FundingRateRepository repository,
            FundingRateAlertEvaluator alertEvaluator,
            FundingRateAlertPublisher alertPublisher) {
        this(properties, source, repository, alertEvaluator, alertPublisher, Clock.systemUTC());
    }

    FundingRateHistoryService(
            FundingRateProperties properties,
            FundingRateSource source,
            FundingRateRepository repository,
            FundingRateAlertEvaluator alertEvaluator,
            FundingRateAlertPublisher alertPublisher,
            Clock clock) {
        this.properties = properties;
        this.source = source;
        this.repository = repository;
        this.alertEvaluator = alertEvaluator;
        this.alertPublisher = alertPublisher;
        this.clock = clock;
    }

    /**
     * 采集单个标的。当前 UTC 小时桶已存在时不再访问外部接口，保证调度重放幂等。
     *
     * @return 本轮是否写入了新小时桶
     */
    public boolean collect(String symbol) {
        String normalized = requireSymbol(symbol);
        String exchange = normalizedExchange();
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime currentBucket = now.truncatedTo(ChronoUnit.HOURS);
        if (repository.existsBucket(exchange, normalized, currentBucket)) {
            return false;
        }

        FundingRateSnapshot previous = repository.findLatest(exchange, normalized);
        FundingRateSnapshot current = source.fetch(normalized);
        validateSnapshot(current, exchange, normalized, now);
        if (repository.existsBucket(exchange, normalized, current.bucketTime())) {
            return false;
        }
        repository.insert(current);
        alertPublisher.publish(alertEvaluator.evaluate(previous, current));
        return true;
    }

    public FundingRateHistoryResponse history(String symbol, int hours, int limit) {
        String normalized = requireSymbol(symbol);
        int safeHours = Math.max(1, Math.min(hours, 24 * 365 * 2));
        int safeLimit = Math.max(1, Math.min(limit, 2_000));
        List<FundingRateSnapshot> rows = repository.findHistory(
                normalizedExchange(),
                normalized,
                LocalDateTime.now(clock).minusHours(safeHours),
                safeLimit);
        FundingRateSnapshot latest = rows.isEmpty() ? null : rows.get(0);
        return new FundingRateHistoryResponse(
                normalized,
                latest,
                List.copyOf(rows),
                rows.size(),
                rows.isEmpty() ? "NO_SAMPLE" : "OBSERVED");
    }

    private void validateSnapshot(
            FundingRateSnapshot snapshot, String exchange, String normalizedSymbol, LocalDateTime now) {
        if (snapshot == null) {
            throw new IllegalStateException("资金费率数据源返回空快照");
        }
        if (!exchange.equalsIgnoreCase(snapshot.exchange()) || !normalizedSymbol.equals(snapshot.stdSymbol())) {
            throw new IllegalStateException("资金费率数据源返回的交易所或交易对与请求不一致");
        }
        if (snapshot.observedAt() == null || snapshot.bucketTime() == null
                || !snapshot.bucketTime().equals(snapshot.observedAt().truncatedTo(ChronoUnit.HOURS))) {
            throw new IllegalStateException("资金费率数据源返回的观测时间与小时桶不一致");
        }
        long observationSkewMs = Math.abs(Duration.between(now, snapshot.observedAt()).toMillis());
        if (observationSkewMs > properties.getMaxObservationSkewMs()) {
            throw new IllegalStateException("资金费率数据源观测时间超出允许偏差");
        }
        if (snapshot.fundingIntervalHours() != properties.getFundingIntervalHours()) {
            throw new IllegalStateException("资金费率数据源结算间隔与配置不一致");
        }
        if (snapshot.fundingRate() == null || snapshot.markPrice() == null || snapshot.indexPrice() == null
                || snapshot.basis() == null || snapshot.basisRate() == null || snapshot.annualizedRate() == null
                || snapshot.markPrice().signum() <= 0 || snapshot.indexPrice().signum() <= 0) {
            throw new IllegalStateException("资金费率数据源返回不完整或非法数值");
        }
    }

    private String requireSymbol(String symbol) {
        String normalized = SymbolUtils.normalizeSymbol(symbol);
        if (normalized == null || normalized.isBlank()) {
            throw BusinessException.badRequest("资金费率交易对不能为空");
        }
        return normalized;
    }

    private String normalizedExchange() {
        String exchange = properties.getExchange();
        return exchange == null || exchange.isBlank() ? "binance" : exchange.trim().toLowerCase(Locale.ROOT);
    }
}
