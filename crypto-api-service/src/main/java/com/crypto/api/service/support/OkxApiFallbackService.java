package com.crypto.api.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.concurrent.TimeUnit;

/**
 * OKX API 降级兜底服务
 * <p>
 * 当 ClickHouse / Redis 均无数据时，直接调用 OKX REST API 获取最新行情。
 * 返回的数据会缓存到 Redis 30 秒以减少外部请求频率。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
@SuppressWarnings("null")
public class OkxApiFallbackService {

    private final StringRedisTemplate redisTemplate;
    private final RestTemplate restTemplate;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public OkxApiFallbackService(StringRedisTemplate redisTemplate,
                                  RestTemplate restTemplate) {
        this.redisTemplate = redisTemplate;
        this.restTemplate = restTemplate;
    }

    /**
     * 从 OKX API 获取实时行情数据（作为 fallback）
     *
     * @param symbol 交易对，如 BTC-USDT 或 BTCUSDT
     * @return 行情 DTO，获取失败返回 null
     */
    public MarketDataDTO fetchTicker(String symbol) {
        try {
            String instId = symbol.contains("-") ? symbol : symbol.replace("USDT", "-USDT");

            // 优先读 Redis 缓存
            String cacheKey = RedisKeys.buildOkxTickerKey(instId);
            try {
                String cached = redisTemplate.opsForValue().get(cacheKey);
                if (cached != null) {
                    MarketDataDTO cachedData = JsonUtil.fromJson(cached, MarketDataDTO.class);
                    if (cachedData != null && cachedData.getPrice() != null
                            && cachedData.getPrice().compareTo(BigDecimal.ZERO) > 0) {
                        return cachedData;
                    }
                }
            } catch (Exception e) {
                log.warn("Redis缓存读取失败: key={}, err={}", cacheKey, e.getMessage());
            }

            String url = "https://www.okx.com/api/v5/market/ticker?instId=" + instId;
            String response = restTemplate.getForObject(url, String.class);
            if (response == null || response.isEmpty()) {
                return null;
            }

            JsonNode jsonResponse = MAPPER.readTree(response);
            if (jsonResponse == null || !"0".equals(jsonResponse.path("code").asText(""))) {
                return null;
            }

            JsonNode dataArray = jsonResponse.path("data");
            if (!dataArray.isArray() || dataArray.isEmpty()) {
                return null;
            }

            JsonNode ticker = dataArray.get(0);
            if (ticker == null || ticker.isNull()) {
                return null;
            }

            BigDecimal lastPrice = new BigDecimal(ticker.path("last").asText());
            BigDecimal open24h = new BigDecimal(ticker.path("open24h").asText());
            BigDecimal high24h = new BigDecimal(ticker.path("high24h").asText());
            BigDecimal low24h = new BigDecimal(ticker.path("low24h").asText());
            BigDecimal vol24h = new BigDecimal(ticker.path("vol24h").asText());
            BigDecimal volCcy24h = new BigDecimal(ticker.path("volCcy24h").asText());

            BigDecimal change24h = BigDecimal.ZERO;
            if (open24h.compareTo(BigDecimal.ZERO) > 0) {
                change24h = lastPrice.subtract(open24h)
                        .divide(open24h, 4, RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100"));
            }

            MarketDataDTO marketData = MarketDataDTO.builder()
                    .symbol(symbol)
                    .price(lastPrice)
                    .change24h(change24h)
                    .high24h(high24h)
                    .low24h(low24h)
                    .volume24h(vol24h)
                    .quoteVolume24h(volCcy24h)
                    .timestamp(DateTimeUtil.nowUtcInstant())
                    .build();

            try {
                String cacheJson = JsonUtil.toJson(marketData);
                if (cacheJson != null) {
                    redisTemplate.opsForValue().set(cacheKey, cacheJson, 30, TimeUnit.SECONDS);
                }
            } catch (Exception e) {
                log.warn("Redis缓存写入失败: key={}, err={}", cacheKey, e.getMessage());
            }

            return marketData;
        } catch (Exception e) {
            log.warn("从OKX API获取数据失败：交易对={}，错误={}", symbol, e.getMessage());
            return null;
        }
    }
}
