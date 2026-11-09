package com.crypto.api.controller;

import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.service.MarketDataService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = MarketDataController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class })
@SuppressWarnings("null")
class MarketDataControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private MarketDataService marketDataService;

    @MockitoBean
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @MockitoBean
    private AuditLogPersistService auditLogPersistService;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void passThroughJwtFilter() throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(jwtAuthenticationFilter).doFilter(any(ServletRequest.class), any(ServletResponse.class), any(FilterChain.class));
    }

    @Test
    void getRealtimePriceShouldReturnCanonicalSymbolFromService() throws Exception {
        when(marketDataService.getRealtimePrice("btcusdt")).thenReturn(MarketDataDTO.PriceData.builder()
                .symbol("BTC-USDT")
                .price(new BigDecimal("63000"))
                .changePercent(new BigDecimal("5.000000"))
                .updateTime(Instant.parse("2026-04-16T20:00:00Z"))
                .build());

        mockMvc.perform(get("/api/market/price/btcusdt"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.price").value(63000))
                .andExpect(jsonPath("$.data.updateTime").value("2026-04-16T20:00:00Z"));

        verify(marketDataService).getRealtimePrice("btcusdt");
    }

    @Test
    void getRealtimePriceShouldUseCanonicalSymbolInNotFoundMessage() throws Exception {
        when(marketDataService.getRealtimePrice("btcusdt")).thenReturn(null);

        mockMvc.perform(get("/api/market/price/btcusdt"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001))
                .andExpect(jsonPath("$.message").value("Price data not found for symbol: BTC-USDT"));
    }

    @Test
    void get24hMarketDataShouldUseCanonicalSymbolInNotFoundMessage() throws Exception {
        when(marketDataService.get24hMarketData("ethusdt")).thenReturn(null);

        mockMvc.perform(get("/api/market/24h/ethusdt"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(30001))
                .andExpect(jsonPath("$.message").value("Market data not found for symbol: ETH-USDT"));
    }

    @Test
    void getKlineDataShouldReturnCanonicalSymbolFromServiceResponse() throws Exception {
        when(marketDataService.getKlineData(any())).thenReturn(MarketDataDTO.KlineResponse.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .count(1)
                .data(List.of(MarketDataDTO.KlineData.builder()
                        .openTime(Instant.parse("2026-04-16T20:00:00Z"))
                        .open("60000")
                        .high("60500")
                        .low("59900")
                        .close("60200")
                        .volume("120")
                        .quoteVolume("7224000")
                        .trades(20)
                        .build()))
                .build());

        mockMvc.perform(get("/api/market/kline/BTCUSDT")
                        .param("interval", "1m")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.symbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.count").value(1))
                .andExpect(jsonPath("$.data.data[0].openTime").value("2026-04-16T20:00:00Z"));

        verify(marketDataService).getKlineData(any());
    }

    @Test
    void getKlineDataShouldAcceptExplicitUtcInstantQueryParams() throws Exception {
        when(marketDataService.getKlineData(any())).thenReturn(MarketDataDTO.KlineResponse.builder()
                .symbol("BTC-USDT")
                .interval("1m")
                .count(0)
                .data(List.of())
                .build());

        mockMvc.perform(get("/api/market/kline/BTCUSDT")
                        .param("interval", "1m")
                        .param("startTime", "2026-04-16T20:00:00Z")
                        .param("endTime", "2026-04-16T21:00:00Z")
                        .param("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));

        verify(marketDataService).getKlineData(org.mockito.ArgumentMatchers.argThat(request ->
                LocalDateTime.of(2026, 4, 16, 20, 0).equals(request.getStartTime())
                        && LocalDateTime.of(2026, 4, 16, 21, 0).equals(request.getEndTime())));
    }

    @Test
    void getKlineDataShouldReturnBadRequestForInvalidUtcQueryParams() throws Exception {
        mockMvc.perform(get("/api/market/kline/BTCUSDT")
                        .param("interval", "1m")
                        .param("startTime", "not-a-time")
                        .param("limit", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(10001))
                .andExpect(jsonPath("$.message").value(
                        "Invalid startTime format, expected UTC yyyy-MM-dd HH:mm:ss or ISO-8601 instant"));
    }

    @Test
    void getSymbolsShouldDelegateEnabledFlag() throws Exception {
        when(marketDataService.getEnabledSymbols()).thenReturn(List.of(MarketDataDTO.SymbolInfo.builder()
                .symbol("BTC-USDT")
                .enabled(true)
                .build()));

        mockMvc.perform(get("/api/market/symbols").param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].symbol").value("BTC-USDT"));

        verify(marketDataService).getEnabledSymbols();
    }

    // ─── N-11：手动刷新行情会触发外部拉取，只给 ADMIN / OPS ─────────────────────

    @Test
    @org.springframework.security.test.context.support.WithMockUser
    void refreshIsForbiddenToRegularUsers() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/market/refresh/BTC-USDT"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
    }

    @Test
    void refreshIsRejectedForAnonymousCallers() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/market/refresh/BTC-USDT"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
    }
}
