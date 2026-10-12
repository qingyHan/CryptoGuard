package com.crypto.api.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.config.AuditLogPersistService;
import com.crypto.api.config.SecurityConfig;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import com.crypto.api.security.CustomUserDetailsService;
import com.crypto.api.security.JwtAuthenticationFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyPage;
import static com.crypto.api.testsupport.MockitoGenericSupport.anyQueryWrapper;
import static com.crypto.api.testsupport.MockitoGenericSupport.pageCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = SymbolMappingController.class)
@Import({ SecurityConfig.class, com.crypto.api.config.ClientIpResolver.class,
        com.crypto.api.service.SymbolMappingQueryService.class })
@SuppressWarnings("null")
class SymbolMappingControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InstrumentDimMapper instrumentDimMapper;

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
    void mappingsShouldRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/market/mappings"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @WithMockUser
    void mappingsShouldReturnPagedDtoAndClampRequestedPageSize() throws Exception {
        InstrumentDim dim = InstrumentDim.builder()
                .id(1L)
                .exchange("binance")
                .sourceSymbol("BTCUSDT")
                .stdSymbol("BTC-USDT")
                .baseCurrency("BTC")
                .quoteCurrency("USDT")
                .status(1)
                .createdAt(LocalDateTime.of(2026, 4, 23, 0, 0))
                .updatedAt(LocalDateTime.of(2026, 4, 23, 0, 5))
                .build();
        Page<InstrumentDim> page = new Page<>(1L, 200L);
        page.setTotal(1L);
        page.setRecords(List.of(dim));
        when(instrumentDimMapper.selectPage(anyPage(), anyQueryWrapper())).thenReturn(page);

        mockMvc.perform(get("/api/market/mappings")
                        .param("current", "0")
                        .param("size", "999")
                        .param("enabledOnly", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.current").value(1))
                .andExpect(jsonPath("$.data.size").value(200))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].exchange").value("binance"))
                .andExpect(jsonPath("$.data.records[0].sourceSymbol").value("BTCUSDT"))
                .andExpect(jsonPath("$.data.records[0].stdSymbol").value("BTC-USDT"))
                .andExpect(jsonPath("$.data.records[0].enabled").value(true))
                .andExpect(jsonPath("$.data.records[0].createdAt").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].updatedAt").doesNotExist());

        ArgumentCaptor<Page<InstrumentDim>> pageCaptor = pageCaptor();
        verify(instrumentDimMapper).selectPage(pageCaptor.capture(), anyQueryWrapper());
        assertEquals(1L, pageCaptor.getValue().getCurrent());
        assertEquals(200L, pageCaptor.getValue().getSize());
    }
}
