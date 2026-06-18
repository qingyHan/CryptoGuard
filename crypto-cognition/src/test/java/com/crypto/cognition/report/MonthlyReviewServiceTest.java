package com.crypto.cognition.report;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static com.crypto.cognition.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * MonthlyReviewService 单元测试类。
 *
 * @author Antigravity
 * @since 1.0.0
 */
@SuppressWarnings("deprecation") // Test intentionally covers the legacy Java monthly-report fallback.
class MonthlyReviewServiceTest {

    private JdbcTemplate mysqlJdbcTemplate;
    private JdbcTemplate clickHouseJdbcTemplate;
    private CognitionProperties cognitionProperties;
    private ObjectMapper objectMapper;
    private MonthlyReviewService monthlyReviewService;

    @BeforeEach
    void setUp() {
        mysqlJdbcTemplate = mock(JdbcTemplate.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        cognitionProperties = new CognitionProperties();
        objectMapper = new ObjectMapper();

        monthlyReviewService = new MonthlyReviewService(
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                cognitionProperties,
                objectMapper
        );
    }

    @Test
    void shouldGenerateReportUsingLocalFallbackWhenCognitionDisabled() {
        // Given
        Long userId = 88888L;
        int year = 2026;
        int month = 5;
        cognitionProperties.setEnabled(false); // 关闭 Python 引擎

        // 模拟 ClickHouse 胜率查询 (返回 80% 胜率)
        when(clickHouseJdbcTemplate.query(
                contains("cog_feedback_log"),
                anyResultSetExtractor(),
                eq(202605)
        )).thenReturn(0.80f);

        // 模拟 MySQL 决策轨迹查询
        List<Map<String, Object>> mockHistory = new ArrayList<>();
        Map<String, Object> record = new LinkedHashMap<>();
        record.put("actionType", "SIGNAL_VERDICT");
        record.put("actionDetail", "Accepted signal");
        record.put("featureSnapshot", "{}");
        record.put("createdAt", "2026-05-21 12:00:00");
        mockHistory.add(record);

        when(mysqlJdbcTemplate.query(
                contains("decision_journals"),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                eq(userId),
                eq("2026-05")
        )).thenReturn(mockHistory);

        // When
        String report = monthlyReviewService.generateMonthlyReport(userId, year, month);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("月度认知复盘与诊断报告 (生成降级)"));
        assertTrue(report.contains("用户 ID**: `88888`"));
        assertTrue(report.contains("当月胜率**: `80.00%`"));
        assertTrue(report.contains("认知得分**: `92.00`")); // 60.0 + 0.8 * 40.0 = 92.0

        // 验证 ClickHouse 是否落库成功
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(clickHouseJdbcTemplate).update(
                contains("INSERT INTO crypto_data.user_monthly_reports"),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture()
        );

        List<Object> values = argCaptor.getAllValues();
        assertNotNull(values.get(0)); // report_id
        assertEquals(userId, values.get(1)); // user_id
        assertEquals("2026-05", values.get(2)); // year_month
        assertEquals(report, values.get(3)); // content
        assertEquals(92.0f, (Float) values.get(4), 0.01f); // cognitive_score
        assertEquals(0.80f, (Float) values.get(5), 0.01f); // verdict_accuracy
    }

    @Test
    void shouldGenerateReportUsingLocalFallbackWhenHttpExceptionOccurs() {
        // Given
        Long userId = 99999L;
        int year = 2026;
        int month = 5;
        cognitionProperties.setEnabled(true);
        // 设置一个无效的 Python 服务端 URL 触发 HTTP 连接异常，确保自愈降级
        cognitionProperties.setPythonEngineUrl("http://invalid-engine-service-host-port:8989");

        // 模拟 ClickHouse 胜率查询 (返回 70% 胜率)
        when(clickHouseJdbcTemplate.query(
                anyString(),
                anyResultSetExtractor(),
                eq(202605)
        )).thenReturn(0.70f);

        // 模拟 MySQL 决策轨迹查询为空
        when(mysqlJdbcTemplate.query(
                anyString(),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                eq(userId),
                anyString()
        )).thenReturn(Collections.emptyList());

        // When
        String report = monthlyReviewService.generateMonthlyReport(userId, year, month);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("月度认知复盘与诊断报告 (生成降级)"));
        assertTrue(report.contains("用户 ID**: `99999`"));
        assertTrue(report.contains("当月胜率**: `70.00%`"));
        assertTrue(report.contains("认知得分**: `88.00`")); // 60.0 + 0.7 * 40.0 = 88.0

        // 验证即使 HTTP 请求抛出异常，Java 侧也优雅落库降级报告，实现 100% 高可用
        verify(clickHouseJdbcTemplate, times(1)).update(
                contains("INSERT INTO crypto_data.user_monthly_reports"),
                anyString(),
                eq(userId),
                eq("2026-05"),
                eq(report),
                eq(88.0f),
                eq(0.70f)
        );
    }

    @Test
    void shouldCalculateDefaultAccuracyWhenNoSamplesFound() {
        // Given
        Long userId = 77777L;
        cognitionProperties.setEnabled(false);

        // 模拟 ClickHouse 胜率查询返回 0 total，返回默认基准 75% 胜率
        when(clickHouseJdbcTemplate.query(
                anyString(),
                anyResultSetExtractor(),
                anyInt()
        )).thenReturn(0.75f);

        when(mysqlJdbcTemplate.query(
                anyString(),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                anyLong(),
                anyString()
        )).thenReturn(Collections.emptyList());

        // When
        String report = monthlyReviewService.generateMonthlyReport(userId, 2026, 5);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("当月胜率**: `75.00%`"));
        assertTrue(report.contains("认知得分**: `90.00`")); // 60.0 + 0.75 * 40.0 = 90.0
    }
}
