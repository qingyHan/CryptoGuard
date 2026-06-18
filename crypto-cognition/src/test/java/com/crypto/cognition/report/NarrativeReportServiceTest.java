package com.crypto.cognition.report;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.cognition.why.WhyEngineService;
import com.crypto.cognition.why.model.WhyResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.crypto.cognition.config.CognitionProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 叙事日报与周报生成服务 {@link NarrativeReportService} 单元测试类。
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@SuppressWarnings("deprecation") // Test intentionally covers legacy Java narrative-report fallback behavior.
public class NarrativeReportServiceTest {

    private WhyEngineService whyEngineService;
    private JdbcTemplate mysqlJdbcTemplate;
    private JdbcTemplate clickHouseJdbcTemplate;
    private ObjectMapper objectMapper;
    private CognitionProperties cognitionProperties;
    private HttpClient httpClient;
    private NarrativeReportService reportService;

    @BeforeEach
    public void setUp() {
        whyEngineService = mock(WhyEngineService.class);
        mysqlJdbcTemplate = mock(JdbcTemplate.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        httpClient = mock(HttpClient.class);
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule());

        cognitionProperties = new CognitionProperties();
        cognitionProperties.setEnabled(true);
        cognitionProperties.setPythonEngineUrl("http://localhost:8000");

        reportService = new NarrativeReportService(
                whyEngineService,
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                objectMapper,
                cognitionProperties,
                httpClient
        );
    }

    @Test
    public void testGenerateReport_无高危预警触发优雅降级空报告() {
        // Arrange
        when(mysqlJdbcTemplate.query(anyString(), MockitoGenericSupport.<MarketEvent>anyRowMapper(), any(Timestamp.class)))
                .thenReturn(Collections.emptyList());

        // Act
        NarrativeReportResult result = reportService.generateReport("DAILY");

        // Assert
        assertNotNull(result);
        assertTrue(result.getReportId().startsWith("rep-empty-"));
        assertEquals("DAILY", result.getReportType());
        assertTrue(result.getContent().contains("在过去的监控周期内，系统未检测到任何 HIGH/CRITICAL 等级的高危异常告警"));
        assertEquals("市场状态平稳，未产生异常高危警报。", result.getSummary());

        // Verify clickhouse persist
        verify(clickHouseJdbcTemplate, times(1)).update(
                contains("INSERT INTO cog_narrative_reports"),
                eq(result.getReportId()),
                eq("DAILY"),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any(Timestamp.class)
        );
    }

    @Test
    public void testGenerateReport_多路高危事件并发分析与合成报告() throws Exception {
        // Arrange
        MarketEvent event1 = MarketEvent.builder()
                .eventId("alert-1")
                .eventType("PRICE_SPIKE")
                .symbol("BTC-USDT")
                .triggerTime(LocalDateTime.now())
                .message("BTC 价格暴涨监控")
                .payloadJson("{}")
                .build();

        when(mysqlJdbcTemplate.query(anyString(), MockitoGenericSupport.<MarketEvent>anyRowMapper(), any(Timestamp.class)))
                .thenReturn(List.of(event1));

        WhyResponse whyResponse = WhyResponse.builder()
                .correlationId("why-alert-1")
                .summary("由于链上巨鲸大额买入，导致市场深度瞬间击穿")
                .drivers(List.of(
                        WhyResponse.Driver.builder()
                                .claim("链上巨鲸资金流入 [node-1]")
                                .confidence(0.95)
                                .build()
                ))
                .build();

        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);

        java.net.http.HttpResponse<String> mockResponse = MockitoGenericSupport.httpResponse(
                200,
                "{\"markdownContent\":\"# 加密货币市场异常每日叙事性分析报告\\n\\n## 1. 宏观执行摘要\\n大单买入推高了价格。\",\"executiveSummary\":\"加密货币市场异常每日叙事性分析报告\"}");

        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenReturn(mockResponse);

        // Act
        NarrativeReportResult result = reportService.generateReport("DAILY");

        // Assert
        assertNotNull(result);
        assertFalse(result.getReportId().startsWith("rep-empty-"));
        assertEquals("DAILY", result.getReportType());
        assertTrue(result.getContent().contains("大单买入推高了价格"));
        assertEquals("加密货币市场异常每日叙事性分析报告", result.getSummary());

        verify(whyEngineService, times(1)).analyze(any(MarketEvent.class));
        verify(clickHouseJdbcTemplate, times(1)).update(
                contains("INSERT INTO cog_narrative_reports"),
                eq(result.getReportId()),
                eq("DAILY"),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any(Timestamp.class)
        );
    }

    @Test
    public void testGenerateReport_大模型生成异常触发本地降级模板() throws Exception {
        // Arrange
        MarketEvent event1 = MarketEvent.builder()
                .eventId("alert-2")
                .eventType("PRICE_DROP")
                .symbol("ETH-USDT")
                .triggerTime(LocalDateTime.now())
                .message("ETH 价格暴跌预警")
                .payloadJson("{}")
                .build();

        when(mysqlJdbcTemplate.query(anyString(), MockitoGenericSupport.<MarketEvent>anyRowMapper(), any(Timestamp.class)))
                .thenReturn(List.of(event1));

        WhyResponse whyResponse = WhyResponse.builder()
                .correlationId("why-alert-2")
                .summary("由于去中心化质押协议发生清算套利导致闪崩")
                .build();

        when(whyEngineService.analyze(any(MarketEvent.class))).thenReturn(whyResponse);
        when(httpClient.send(any(HttpRequest.class), MockitoGenericSupport.<String>anyBodyHandler()))
                .thenThrow(new IOException("Python service offline"));

        // Act
        NarrativeReportResult result = reportService.generateReport("WEEKLY");

        // Assert
        assertNotNull(result);
        assertEquals("WEEKLY", result.getReportType());
        assertTrue(result.getContent().contains("本报告为大模型网关不可用时自动触发的规则化降级本地报告"));
        assertTrue(result.getContent().contains("由于去中心化质押协议发生清算套利导致闪崩"));
        assertEquals("市场异动分析模板降级汇总报告。", result.getSummary());

        verify(clickHouseJdbcTemplate, times(1)).update(
                contains("INSERT INTO cog_narrative_reports"),
                eq(result.getReportId()),
                eq("WEEKLY"),
                anyString(),
                anyString(),
                anyString(),
                anyString(),
                any(Timestamp.class)
        );
    }
}
