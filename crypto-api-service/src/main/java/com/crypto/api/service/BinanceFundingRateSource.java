package com.crypto.api.service;

import com.crypto.api.config.FundingRateProperties;
import com.crypto.api.dto.FundingRateSnapshot;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;

/** Binance USDⓈ-M {@code premiumIndex} 公共接口适配器。 */
@Component
public class BinanceFundingRateSource implements FundingRateSource {

    private static final BigDecimal HOURS_PER_YEAR = BigDecimal.valueOf(24L * 365L);
    private static final ParameterizedTypeReference<Map<String, Object>> RESPONSE_TYPE =
            new ParameterizedTypeReference<>() {
            };

    private final FundingRateProperties properties;
    private final RestTemplate restTemplate;

    @Autowired
    public BinanceFundingRateSource(FundingRateProperties properties, RestTemplateBuilder builder) {
        this(properties, builder
                .connectTimeout(Duration.ofMillis(Math.max(100, properties.getTimeoutMs())))
                .readTimeout(Duration.ofMillis(Math.max(100, properties.getTimeoutMs())))
                .build());
    }

    BinanceFundingRateSource(FundingRateProperties properties, RestTemplate restTemplate) {
        this.properties = properties;
        this.restTemplate = restTemplate;
    }

    @Override
    public FundingRateSnapshot fetch(String stdSymbol) {
        String normalized = SymbolUtils.normalizeSymbol(stdSymbol);
        if (normalized == null || normalized.isBlank()) {
            throw new IllegalArgumentException("资金费率交易对不能为空");
        }
        String exchangeSymbol = normalized.replace("-", "").replace("_", "");
        String url = UriComponentsBuilder.fromUriString(properties.getSourceBaseUrl())
                .path("/fapi/v1/premiumIndex")
                .queryParam("symbol", exchangeSymbol)
                .build()
                .encode()
                .toUriString();
        ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                url, HttpMethod.GET, null, RESPONSE_TYPE);
        Map<String, Object> body = response.getBody();
        if (!response.getStatusCode().is2xxSuccessful() || body == null) {
            throw new IllegalStateException("资金费率数据源返回空响应");
        }

        BigDecimal fundingRate = requiredDecimal(body, "lastFundingRate");
        BigDecimal markPrice = requiredPositiveDecimal(body, "markPrice");
        BigDecimal indexPrice = requiredPositiveDecimal(body, "indexPrice");
        requireMatchingSymbol(body, exchangeSymbol);
        BigDecimal basis = markPrice.subtract(indexPrice);
        BigDecimal basisRate = basis.divide(indexPrice, 12, RoundingMode.HALF_UP);
        LocalDateTime observedAt = requiredTimestamp(body, "time");
        LocalDateTime nextFundingTime = optionalTimestamp(body.get("nextFundingTime"));
        LocalDateTime bucketTime = observedAt.truncatedTo(ChronoUnit.HOURS);
        LocalDateTime processedAt = DateTimeUtil.nowUtc();
        int fundingIntervalHours = properties.getFundingIntervalHours();
        BigDecimal periodsPerYear = HOURS_PER_YEAR.divide(
                BigDecimal.valueOf(fundingIntervalHours), 12, RoundingMode.HALF_UP);

        return new FundingRateSnapshot(
                properties.getExchange().trim().toLowerCase(Locale.ROOT),
                normalized,
                exchangeSymbol,
                bucketTime,
                observedAt,
                fundingIntervalHours,
                fundingRate,
                fundingRate.multiply(periodsPerYear),
                markPrice,
                indexPrice,
                basis,
                basisRate,
                nextFundingTime,
                "binance-fapi/premiumIndex",
                processedAt);
    }

    private static BigDecimal requiredPositiveDecimal(Map<String, Object> body, String field) {
        BigDecimal value = requiredDecimal(body, field);
        if (value.signum() <= 0) {
            throw new IllegalStateException("资金费率数据源字段必须大于零: " + field);
        }
        return value;
    }

    private static void requireMatchingSymbol(Map<String, Object> body, String expectedSymbol) {
        Object raw = body.get("symbol");
        String actual = raw == null ? "" : raw.toString().trim().toUpperCase(Locale.ROOT);
        if (!expectedSymbol.equals(actual)) {
            throw new IllegalStateException("资金费率数据源返回的交易对与请求不一致");
        }
    }

    private static BigDecimal requiredDecimal(Map<String, Object> body, String field) {
        Object raw = body.get(field);
        if (raw == null || raw.toString().isBlank()) {
            throw new IllegalStateException("资金费率数据源缺少字段: " + field);
        }
        try {
            return new BigDecimal(raw.toString());
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("资金费率数据源字段不是合法数值: " + field, ex);
        }
    }

    private static LocalDateTime requiredTimestamp(Map<String, Object> body, String field) {
        Object raw = body.get(field);
        if (raw == null || raw.toString().isBlank()) {
            throw new IllegalStateException("资金费率数据源缺少时间字段: " + field);
        }
        try {
            long epochMillis = Long.parseLong(raw.toString());
            if (epochMillis <= 0L) {
                throw new IllegalStateException("资金费率数据源时间字段必须大于零: " + field);
            }
            return DateTimeUtil.timestampToUtcDateTime(epochMillis);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("资金费率数据源时间字段不是合法时间戳: " + field, ex);
        }
    }

    private static LocalDateTime optionalTimestamp(Object raw) {
        if (raw == null || raw.toString().isBlank()) {
            return null;
        }
        try {
            long epochMillis = Long.parseLong(raw.toString());
            if (epochMillis <= 0L) {
                throw new IllegalStateException("资金费率数据源可选时间字段必须大于零: nextFundingTime");
            }
            return DateTimeUtil.timestampToUtcDateTime(epochMillis);
        } catch (NumberFormatException ex) {
            throw new IllegalStateException("资金费率数据源可选时间字段不是合法时间戳: nextFundingTime", ex);
        }
    }
}
