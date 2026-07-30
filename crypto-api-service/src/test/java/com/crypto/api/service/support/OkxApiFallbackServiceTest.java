package com.crypto.api.service.support;

import com.crypto.api.dto.MarketDataDTO;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.web.client.RestTemplate;

import java.math.BigDecimal;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OkxApiFallbackServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;
    @Mock
    private RestTemplate restTemplate;

    private OkxApiFallbackService service;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        service = new OkxApiFallbackService(redisTemplate, restTemplate);
    }

    @Test
    void fetchTickerShouldReadExplicitJsonCache() {
        String key = RedisKeys.buildOkxTickerKey("BTC-USDT");
        when(valueOperations.get(key)).thenReturn(JsonUtil.toJson(MarketDataDTO.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("63000.50"))
                .build()));

        MarketDataDTO result = service.fetchTicker("BTC-USDT");

        assertNotNull(result);
        assertEquals(0, new BigDecimal("63000.50").compareTo(result.getPrice()));
        verify(restTemplate, never()).getForObject(org.mockito.ArgumentMatchers.anyString(), eq(String.class));
    }

    @Test
    void fetchTickerShouldWritePortableJsonCacheAfterOkxSuccess() {
        String key = RedisKeys.buildOkxTickerKey("BTC-USDT");
        when(valueOperations.get(key)).thenReturn(null);
        when(restTemplate.getForObject(
                "https://www.okx.com/api/v5/market/ticker?instId=BTC-USDT", String.class))
                .thenReturn("""
                        {"code":"0","data":[{"last":"64000","open24h":"62000",
                        "high24h":"65000","low24h":"61000","vol24h":"120",
                        "volCcy24h":"7680000"}]}
                        """);

        MarketDataDTO result = service.fetchTicker("BTC-USDT");

        assertNotNull(result);
        ArgumentCaptor<String> jsonCaptor = ArgumentCaptor.forClass(String.class);
        verify(valueOperations).set(eq(key), jsonCaptor.capture(), eq(30L), eq(TimeUnit.SECONDS));
        MarketDataDTO cached = JsonUtil.fromJson(jsonCaptor.getValue(), MarketDataDTO.class);
        assertNotNull(cached);
        assertEquals(0, new BigDecimal("64000").compareTo(cached.getPrice()));
        assertEquals(0, new BigDecimal("3.2300").compareTo(cached.getChange24h()));
    }
}
