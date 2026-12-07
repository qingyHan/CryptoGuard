package com.crypto.cognition.report;

import com.crypto.cognition.logging.DecisionPrincipal;
import com.crypto.cognition.port.outbound.CognitionSidecarGateway;
import com.crypto.cognition.port.outbound.CognitionSidecarOutcomeRecorder;
import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static com.crypto.cognition.testsupport.MockitoGenericSupport.anyResultSetExtractor;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * MonthlyReviewService 单元测试类。
 *
 */
class MonthlyReviewServiceTest {

    private static final long TENANT_ID = 8L;
    private static final LocalDateTime MAY_START = LocalDateTime.of(2026, 5, 1, 0, 0);
    private static final LocalDateTime JUNE_START = LocalDateTime.of(2026, 6, 1, 0, 0);

    private JdbcTemplate mysqlJdbcTemplate;
    private JdbcTemplate clickHouseJdbcTemplate;
    private CognitionSidecarGateway sidecarGateway;
    private ObjectMapper objectMapper;
    private CognitionSidecarOutcomeRecorder outcomeRecorder;
    private MonthlyReviewService monthlyReviewService;

    @BeforeEach
    void setUp() {
        mysqlJdbcTemplate = mock(JdbcTemplate.class);
        clickHouseJdbcTemplate = mock(JdbcTemplate.class);
        sidecarGateway = mock(CognitionSidecarGateway.class);
        objectMapper = new ObjectMapper();
        outcomeRecorder = mock(CognitionSidecarOutcomeRecorder.class);

        monthlyReviewService = new MonthlyReviewService(
                mysqlJdbcTemplate,
                clickHouseJdbcTemplate,
                sidecarGateway,
                objectMapper,
                outcomeRecorder
        );
    }

    @ParameterizedTest
    @CsvSource({"1999, 1", "2201, 1", "2026, 0", "2026, 13"})
    void invalidReportPeriodFailsBeforeReadingData(int year, int month) {
        var principal = new DecisionPrincipal(TENANT_ID, 42L);

        assertThrows(InvalidRequestParameterException.class,
                () -> monthlyReviewService.generateMonthlyReport(principal, year, month));
        verifyNoInteractions(mysqlJdbcTemplate, clickHouseJdbcTemplate, sidecarGateway, outcomeRecorder);
    }

    @Test
    void shouldGenerateReportUsingLocalFallbackWhenCognitionDisabled() {
        // Given
        Long userId = 88888L;
        int year = 2026;
        int month = 5;
        when(sidecarGateway.isEnabled()).thenReturn(false);

        // 模拟 ClickHouse 全局反馈指标（80% 建议接受率，10 个样本）
        when(clickHouseJdbcTemplate.query(
                contains("cog_feedback_log"),
                anyResultSetExtractor(),
                eq(202605)
        )).thenReturn(new MonthlyReviewService.FeedbackMetric("AVAILABLE", 10L, 0.80f));

        // 模拟 MySQL 决策轨迹查询
        stubHistory(userId, List.of(Map.of("actionType", "SIGNAL_VERDICT", "actionDetail", "Accepted signal")));

        // When
        String report = monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), year, month);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("月度认知复盘与诊断报告 (生成降级)"));
        assertTrue(report.contains("用户 ID**: `88888`"));
        assertTrue(report.contains("全局建议接受率**: `80.00%（全局，样本 10）`"));
        assertTrue(report.contains("不是个人胜率、收益率或认知评分"));

        // 验证 ClickHouse 是否落库成功
        ArgumentCaptor<Object> argCaptor = ArgumentCaptor.forClass(Object.class);
        verify(clickHouseJdbcTemplate).update(
                contains("INSERT INTO crypto_data.tenant_monthly_reports"),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture(),
                argCaptor.capture()
        );

        List<Object> values = argCaptor.getAllValues();
        assertNotNull(values.get(0)); // report_id
        assertEquals(List.of(TENANT_ID, userId, "2026-05", report, "AVAILABLE", 10L, 0.80f),
                values.subList(1, values.size()));
    }

    @Test
    void shouldGenerateReportUsingLocalFallbackWhenHttpExceptionOccurs() {
        // Given
        Long userId = 99999L;
        int year = 2026;
        int month = 5;
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(
                eq("/api/cognition/review/monthly"),
                any(),
                eq(MonthlyReviewService.MonthlyReviewResponseDto.class)))
                .thenThrow(new CognitionSidecarGateway.SidecarCallException(
                        "/api/cognition/review/monthly", 503, "Sidecar unavailable", null));

        // 模拟 ClickHouse 全局建议接受率
        when(clickHouseJdbcTemplate.query(
                anyString(),
                anyResultSetExtractor(),
                eq(202605)
        )).thenReturn(new MonthlyReviewService.FeedbackMetric("AVAILABLE", 20L, 0.70f));

        // 模拟 MySQL 决策轨迹查询为空
        stubHistory(userId, List.of());

        // When
        String report = monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), year, month);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("月度认知复盘与诊断报告 (生成降级)"));
        assertTrue(report.contains("用户 ID**: `99999`"));
        assertTrue(report.contains("全局建议接受率**: `70.00%（全局，样本 20）`"));
        assertTrue(report.contains("不是个人胜率、收益率或认知评分"));

        // HTTP 失败后仍落库，但保留真实指标语义，不生成认知评分。
        verify(clickHouseJdbcTemplate, times(1)).update(
                contains("INSERT INTO crypto_data.tenant_monthly_reports"),
                anyString(),
                eq(TENANT_ID),
                eq(userId),
                eq("2026-05"),
                eq(report),
                eq("AVAILABLE"),
                eq(20L),
                eq(0.70f)
        );
    }

    @Test
    void shouldExposeNoSampleInsteadOfInventingDefaultAccuracy() {
        // Given
        Long userId = 77777L;
        when(sidecarGateway.isEnabled()).thenReturn(false);

        // 无样本时必须显式 NO_SAMPLE，不得伪造 75% 胜率。
        when(clickHouseJdbcTemplate.query(
                anyString(),
                anyResultSetExtractor(),
                anyInt()
        )).thenReturn(MonthlyReviewService.FeedbackMetric.noSample());

        stubHistory(userId, List.of());

        // When
        String report = monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), 2026, 5);

        // Then
        assertNotNull(report);
        assertTrue(report.contains("全局建议接受率**: `不可用（NO_SAMPLE）`"));
        assertTrue(report.contains("不是个人胜率、收益率或认知评分"));
        assertFalse(report.contains("75.00%"));
    }

    @ParameterizedTest
    @CsvSource({
        "SIDECAR, '# ⚠️ 月度认知复盘与诊断报告 (生成降级)', SIDECAR, NONE",
        "DETERMINISTIC_FALLBACK, '# 改用模板', DETERMINISTIC_FALLBACK, CALL_FAILED",
        ", '# 旧侧车正文', DETERMINISTIC_FALLBACK, INVALID_RESPONSE",
        "FAILED, '# 无效路径正文', DETERMINISTIC_FALLBACK, INVALID_RESPONSE"
    })
    void recordsStructuredSidecarOutcome(String path, String markdown,
            CognitionSidecarOutcomeRecorder.ExecutionPath expectedPath,
            CognitionSidecarOutcomeRecorder.Reason expectedReason) {
        long userId = 42L;
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(eq("/api/cognition/review/monthly"), any(),
                eq(MonthlyReviewService.MonthlyReviewResponseDto.class)))
                .thenReturn(new MonthlyReviewService.MonthlyReviewResponseDto(markdown, path));
        stubHistory(userId, List.of());

        String report = monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), 2026, 5);

        if (expectedReason == CognitionSidecarOutcomeRecorder.Reason.INVALID_RESPONSE) {
            assertTrue(report.contains("用户 ID**: `42`"));
        } else {
            assertEquals(markdown, report);
        }
        verify(outcomeRecorder).record(CognitionSidecarOutcomeRecorder.Capability.MONTHLY_REVIEW,
                expectedPath, expectedReason);
        verifyNoMoreInteractions(outcomeRecorder);
    }

    @Test
    void sendsJournalDateTimeAsUtcAtTheEndOfTheSelectedMonth() throws Exception {
        long userId = 42L;
        var row = mock(ResultSet.class);
        var eventTime = JUNE_START.minusSeconds(1);
        when(row.getObject("created_at", LocalDateTime.class)).thenReturn(eventTime);
        when(row.getString("action_type")).thenReturn("SIGNAL_VERDICT");
        when(mysqlJdbcTemplate.query(
                contains("WHERE tenant_id = ? AND user_id = ?"),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                eq(TENANT_ID), eq(userId), eq(MAY_START), eq(JUNE_START)
        )).thenAnswer(invocation -> {
            RowMapper<Map<String, Object>> mapping = invocation.getArgument(1);
            return List.of(mapping.mapRow(row, 0));
        });
        when(sidecarGateway.isEnabled()).thenReturn(true);
        when(sidecarGateway.post(eq("/api/cognition/review/monthly"), any(),
                eq(MonthlyReviewService.MonthlyReviewResponseDto.class)))
                .thenReturn(new MonthlyReviewService.MonthlyReviewResponseDto("复盘", "SIDECAR"));

        monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), 2026, 5);

        var request = ArgumentCaptor.forClass(MonthlyReviewService.MonthlyReviewRequestDto.class);
        verify(sidecarGateway).post(eq("/api/cognition/review/monthly"), request.capture(),
                eq(MonthlyReviewService.MonthlyReviewResponseDto.class));
        var history = objectMapper.readTree(request.getValue().getDecisionHistoryJson());
        assertEquals(1, history.size());
        assertEquals("2026-05-31T23:59:59Z", history.get(0).path("createdAt").asText());
    }

    @Test
    void shouldStopBeforeGeneratingAReportWhenDecisionHistoryIsUnavailable() {
        long userId = 42L;
        when(mysqlJdbcTemplate.query(
                contains("WHERE tenant_id = ? AND user_id = ?"),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                eq(TENANT_ID), eq(userId), eq(MAY_START), eq(JUNE_START)
        )).thenThrow(new DataAccessResourceFailureException("journal unavailable"));

        assertThrows(DataAccessResourceFailureException.class, () ->
                monthlyReviewService.generateMonthlyReport(new DecisionPrincipal(TENANT_ID, userId), 2026, 5));
        verifyNoInteractions(sidecarGateway, clickHouseJdbcTemplate);
    }

    private void stubHistory(long userId, List<Map<String, Object>> history) {
        when(mysqlJdbcTemplate.query(
                contains("WHERE tenant_id = ? AND user_id = ?"),
                MockitoGenericSupport.<Map<String, Object>>anyRowMapper(),
                eq(TENANT_ID), eq(userId), eq(MAY_START), eq(JUNE_START)
        )).thenReturn(history);
    }
}
