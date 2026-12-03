package com.crypto.cognition.sandbox;

import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 反事实回放分享服务 {@link ReplayShareService} 单元测试类。
 */
public class ReplayShareServiceTest {

    private JdbcTemplate mysqlJdbcTemplate;
    private ObjectMapper objectMapper;
    private ReplayShareService replayShareService;

    @BeforeEach
    public void setUp() {
        mysqlJdbcTemplate = mock(JdbcTemplate.class);
        objectMapper = new ObjectMapper();
        replayShareService = new ReplayShareService(mysqlJdbcTemplate, objectMapper);
    }

    @Test
    void rejectsInvalidShareTitleAndSymbolBeforeStorage() {
        var eventTime = LocalDateTime.of(2026, 5, 23, 12, 0);

        assertThrows(InvalidRequestParameterException.class,
                () -> replayShareService.shareReplay(null, null, "BTC-USDT", eventTime, null, null));
        assertThrows(InvalidRequestParameterException.class,
                () -> replayShareService.shareReplay("x".repeat(129), null, "BTC-USDT", eventTime, null, null));
        assertThrows(InvalidRequestParameterException.class,
                () -> replayShareService.shareReplay("回放", null, "invalid symbol", eventTime, null, null));
        verifyNoInteractions(mysqlJdbcTemplate);
    }

    @Test
    public void testShareReplay_成功净化敏感交易字段并完成匿名落库() {
        // Arrange
        String title = "巨鲸大额买入What-If回放";
        String description = "探讨若将该 20M 转账完全剔除的价格走势对比";
        String symbol = "BTC_USDT";
        LocalDateTime eventTime = LocalDateTime.of(2026, 5, 23, 12, 0, 0);

        // 包含敏感字段的原始 JSON 载荷
        String rawMutationSpec = "{"
                + "\"userId\":88888,"
                + "\"orderId\":\"uuid-999-order\","
                + "\"apiKey\":\"xyz-secret-key-123\","
                + "\"ipAddress\":\"192.168.1.1\","
                + "\"nested\":{\"access_token\":\"nested-secret\"},"
                + "\"excludeWhaleTxHash\":\"0xabcdef123456\""
                + "}";

        String postOutcomeAnalysis = "剔除后价格下跌 0.75%。";

        // Act
        String sharedId = replayShareService.shareReplay(
                title, description, symbol, eventTime, rawMutationSpec, postOutcomeAnalysis);

        // Assert
        assertNotNull(sharedId);
        assertTrue(sharedId.startsWith("rep-share-"));

        // 捕获并核实写入 MySQL 的参数
        ArgumentCaptor<Object> paramCaptor = ArgumentCaptor.forClass(Object.class);
        verify(mysqlJdbcTemplate, times(1)).update(
                contains("INSERT INTO shared_replays"),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture()
        );

        List<Object> capturedParams = paramCaptor.getAllValues();
        assertEquals(sharedId, capturedParams.get(0));
        assertEquals(title, capturedParams.get(1));
        assertEquals(description, capturedParams.get(2));

        // 每条分享只保存不可回推用户 ID 的随机贡献者标识。
        String anonymousContributorId = (String) capturedParams.get(3);
        assertNotNull(anonymousContributorId);
        assertEquals(32, anonymousContributorId.length());
        assertNotEquals("88888", anonymousContributorId);

        assertEquals(Timestamp.from(eventTime.toInstant(ZoneOffset.UTC)), capturedParams.get(4));
        assertEquals("BTC-USDT", capturedParams.get(5));

        // 验证敏感信息（userId, orderId, apiKey, ipAddress）已被成功剥离净化，只留下非敏感的 excludeWhaleTxHash
        String cleanSpecJson = (String) capturedParams.get(6);
        assertNotNull(cleanSpecJson);
        assertTrue(cleanSpecJson.contains("excludeWhaleTxHash"));
        assertFalse(cleanSpecJson.contains("userId"));
        assertFalse(cleanSpecJson.contains("orderId"));
        assertFalse(cleanSpecJson.contains("apiKey"));
        assertFalse(cleanSpecJson.contains("ipAddress"));
        assertFalse(cleanSpecJson.contains("nested-secret"));

        assertEquals(postOutcomeAnalysis, capturedParams.get(7));
    }

    @Test
    public void testListSharedReplays_按Symbol和点赞数进行画廊过滤检索() {
        // Arrange
        String symbol = "ETH_USDT";
        String sortBy = "LIKES";
        int limit = 10;

        ReplayShareService.SharedReplayDto mockDto = ReplayShareService.SharedReplayDto.builder()
                .id("rep-share-123")
                .title("以太坊清算 What-If")
                .description("测试")
                .symbol("ETH_USDT")
                .mutationSpec("{}")
                .postOutcomeAnalysis("Markdown 分析")
                .likes(45)
                .downloads(12)
                .build();

        when(mysqlJdbcTemplate.query(
                anyString(),
                MockitoGenericSupport.<ReplayShareService.SharedReplayDto>anyRowMapper(),
                any(Object[].class)))
                .thenReturn(List.of(mockDto));

        // Act
        List<ReplayShareService.SharedReplayDto> results = replayShareService.listSharedReplays(symbol, sortBy, limit);

        // Assert
        assertNotNull(results);
        assertEquals(1, results.size());
        assertEquals("rep-share-123", results.get(0).getId());
        assertEquals("ETH_USDT", results.get(0).getSymbol());
        assertEquals(45, results.get(0).getLikes());

        // 捕获 SQL 判定是否绑定了 symbol 及进行了 ORDER BY likes 排序
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(mysqlJdbcTemplate, times(1)).query(
                sqlCaptor.capture(),
                MockitoGenericSupport.<ReplayShareService.SharedReplayDto>anyRowMapper(),
                any(Object[].class));

        String capturedSql = sqlCaptor.getValue();
        assertTrue(capturedSql.contains("WHERE symbol = ?"));
        assertTrue(capturedSql.contains("ORDER BY likes DESC"));
        assertTrue(capturedSql.contains("LIMIT ?"));
    }

    @Test
    public void testLikeReplay_增加画廊共享回放的热度点赞值() {
        // Arrange
        String targetId = "rep-share-888";
        when(mysqlJdbcTemplate.update(contains("INSERT IGNORE INTO shared_replay_likes"), eq(targetId), eq(42L)))
                .thenReturn(1);
        when(mysqlJdbcTemplate.update(contains("UPDATE shared_replays SET likes = likes + 1"), eq(targetId)))
                .thenReturn(1);

        // Act
        boolean success = replayShareService.likeReplay(targetId, 42L);

        // Assert
        assertTrue(success);
        verify(mysqlJdbcTemplate, times(1)).update(
                contains("INSERT IGNORE INTO shared_replay_likes"), eq(targetId), eq(42L));
        verify(mysqlJdbcTemplate, times(1)).update(
                contains("UPDATE shared_replays SET likes = likes + 1"), eq(targetId));
    }

    @Test
    public void testLikeReplay_重复点赞不会增加计数() {
        when(mysqlJdbcTemplate.update(contains("INSERT IGNORE INTO shared_replay_likes"), eq("rep-share-1"), eq(7L)))
                .thenReturn(0);

        assertFalse(replayShareService.likeReplay("rep-share-1", 7L));
        verify(mysqlJdbcTemplate, never()).update(
                contains("UPDATE shared_replays SET likes = likes + 1"), (Object[]) any());
    }
}
