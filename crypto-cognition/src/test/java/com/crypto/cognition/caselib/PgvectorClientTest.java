package com.crypto.cognition.caselib;

import com.crypto.cognition.testsupport.MockitoGenericSupport;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link PgvectorClient} 单元测试类。
 * <p>
 * 采用 Mockito 对 {@link JdbcTemplate} 进行精准模拟，校验参数化绑定、防 SQL 注入 SQL 预编译格式、
 * 向量转换为 `[0.1, 0.2, ...]` 的 String 表示形式以及 L2 距离匹配的 RowMapper 映射器。
 * </p>
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("PgvectorClient — pgvector 数据库客户端交互")
class PgvectorClientTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    private PgvectorClient pgvectorClient;

    @BeforeEach
    void setUp() {
        pgvectorClient = new PgvectorClient(jdbcTemplate);
    }

    @Test
    @DisplayName("save — 验证案例数据正确持久化，且浮点特征向量已被安全转换为 pgvector 字符串格式")
    void testSaveCaseRecordSuccess() {
        CaseRecord record = CaseRecord.builder()
                .caseId("test-case-001")
                .symbol("BTC_USDT")
                .triggerTime(LocalDateTime.of(2026, 5, 21, 10, 0, 0))
                .eventType("ALERT_PUMP")
                .message("BTC 资金费率暴涨")
                .featureVector(new double[]{0.12, -0.34, 0.56, 0.0})
                .status("PENDING")
                .build();

        doReturn(1).when(jdbcTemplate).update(anyString(), any(Object[].class));

        boolean result = pgvectorClient.save(record);
        assertTrue(result);

        // 捕获传递给 JdbcTemplate.update 的参数列表进行严格校验
        ArgumentCaptor<Object[]> paramCaptor = ArgumentCaptor.forClass(Object[].class);
        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        
        verify(jdbcTemplate).update(sqlCaptor.capture(), paramCaptor.capture());

        String capturedSql = sqlCaptor.getValue();
        // 校验 SQL 必须明确指定 ?::vector 转换，保障强类型操作安全性
        assertTrue(capturedSql.contains("?::vector"));
        assertTrue(capturedSql.contains("INSERT INTO cog_case_library"));

        List<Object> capturedArgs = Arrays.asList(paramCaptor.getValue());
        assertEquals("test-case-001", capturedArgs.get(0));
        assertEquals("BTC_USDT", capturedArgs.get(1));
        assertEquals(DateTimeUtil.toUtcTimestamp(record.getTriggerTime()), capturedArgs.get(2));
        assertEquals("ALERT_PUMP", capturedArgs.get(3));
        assertEquals("BTC 资金费率暴涨", capturedArgs.get(4));
        // 特征向量必须以 pgvector 支持的标准 "[0.12, -0.34, 0.56, 0.0]" 纯 String 载荷绑定
        assertEquals("[0.12, -0.34, 0.56, 0.0]", capturedArgs.get(5));
        assertEquals(PgvectorClient.REPRESENTATION_VERSION, capturedArgs.get(6));
        assertEquals(PgvectorClient.REPRESENTATION_DIGEST, capturedArgs.get(7));
        assertEquals("[0.12, -0.34, 0.56, 0.0]", capturedArgs.get(8));
        assertEquals("PENDING", capturedArgs.get(9));
    }

    @Test
    @DisplayName("save — JdbcTemplate 写入遇到运行时数据库故障时，返回 false 并捕获记录错误")
    void testSaveCaseRecordThrowsException() {
        CaseRecord record = CaseRecord.builder()
                .caseId("fail-case")
                .symbol("ETH_USDT")
                .triggerTime(LocalDateTime.now())
                .featureVector(new double[]{1.0})
                .status("PENDING")
                .build();

        // 模拟外部网络或数据库连接报错
        doThrow(new RuntimeException("PostgreSQL Connection Refused"))
                .when(jdbcTemplate).update(anyString(), any(Object[].class));

        boolean result = pgvectorClient.save(record);
        assertFalse(result);
    }

    @Test
    @DisplayName("findSimilar — 校验同一表征摘要下使用 L2 距离召回")
    void testFindSimilarSuccess() {
        double[] queryVector = new double[]{0.5, 0.5};
        int k = 5;

        when(jdbcTemplate.query(anyString(), MockitoGenericSupport.<CaseRecord>anyRowMapper(), any(), any(), any(), anyInt()))
                .thenReturn(Collections.emptyList());

        List<CaseRecord> results = pgvectorClient.findSimilar(queryVector, k);
        assertNotNull(results);

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> paramCaptor = ArgumentCaptor.forClass(Object.class);

        verify(jdbcTemplate).query(
                sqlCaptor.capture(),
                MockitoGenericSupport.<CaseRecord>anyRowMapper(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                paramCaptor.capture(),
                eq(5));

        String sql = sqlCaptor.getValue();
        assertTrue(sql.contains("1.0 / (1.0 + (representation_vector <-> ?::vector)) AS similarity"));
        assertTrue(sql.contains("representation_digest = ?"));
        assertTrue(sql.contains("outcome_version = 'case-minute-complete-v1'"));
        assertTrue(sql.contains("ORDER BY representation_vector <-> ?::vector"));
        assertTrue(sql.contains("LIMIT ?"));

        List<Object> args = paramCaptor.getAllValues();
        assertEquals("[0.5, 0.5]", args.get(0));
        assertEquals(PgvectorClient.REPRESENTATION_DIGEST, args.get(1));
        assertEquals("[0.5, 0.5]", args.get(2));
    }

    @Test
    void recallFailureIsNotEmptyMatch() {
        when(jdbcTemplate.query(anyString(), MockitoGenericSupport.<CaseRecord>anyRowMapper(), any(), any(), any(), anyInt()))
                .thenThrow(new IllegalStateException("database offline"));
        assertThrows(IllegalStateException.class, () -> pgvectorClient.findSimilar(new double[]{0.1}, 5));
    }

    @Test
    @DisplayName("findPendingCases — 根据指定截止时间点，召回 PENDING 状态的所有案例进行回标")
    void testFindPendingCases() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(2);
        when(jdbcTemplate.query(anyString(), MockitoGenericSupport.<CaseRecord>anyRowMapper(), any(Timestamp.class)))
                .thenReturn(Collections.emptyList());

        List<CaseRecord> pending = pgvectorClient.findPendingCases(cutoff);
        assertNotNull(pending);

        verify(jdbcTemplate).query(
                contains("WHERE status IN ('PENDING', 'WAITING_DATA') AND trigger_time <= ?"),
                MockitoGenericSupport.<CaseRecord>anyRowMapper(),
                eq(DateTimeUtil.toUtcTimestamp(cutoff))
        );
    }

    @Test
    @DisplayName("updateStatus — 正确更新指定案例的后市回标收益及回撤率，标记为已结案")
    void testUpdateStatus() {
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);

        boolean updated = pgvectorClient.updateStatus(
                "case-123", 
                "COMPLETED", 
                0.05, 
                0.12, 
                0.01, 
                0.02, 
                null
        );

        assertTrue(updated);
        verify(jdbcTemplate).update(
                contains("outcome_version = '" + PgvectorClient.OUTCOME_VERSION + "'"),
                eq("COMPLETED"), eq(0.05), eq(0.12), eq(0.01), eq(0.02), isNull(), eq("case-123")
        );
    }

    @Test
    void incompleteOutcomeClearsVersion() {
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(1);
        assertTrue(pgvectorClient.updateStatus("case-123", "WAITING_DATA", null, null, null, null, "窗口不完整"));
        verify(jdbcTemplate).update(contains("outcome_version = NULL"),
                eq("WAITING_DATA"), isNull(), isNull(), isNull(), isNull(), eq("窗口不完整"), eq("case-123"));
    }

    @Test
    @DisplayName("RowMapper — 检验内部 RowMapper 是否能够高容错映射 PostgreSQL 各种空数据与指标字段")
    void testRowMapperMapping() throws SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("case_id")).thenReturn("case-mapped");
        when(rs.getString("symbol")).thenReturn("BTC_USDT");
        when(rs.getTimestamp("trigger_time")).thenReturn(Timestamp.valueOf(LocalDateTime.of(2026, 5, 21, 12, 0, 0)));
        when(rs.getString("event_type")).thenReturn("ANOMALY");
        when(rs.getString("message")).thenReturn("异常交易");
        
        // 模拟 30m / 2h 后市收益与回撤回标值（部分字段为空）
        when(rs.getDouble("post_return_30m")).thenReturn(0.0);
        when(rs.getDouble("post_return_2h")).thenReturn(0.045);
        when(rs.getDouble("max_drawdown_30m")).thenReturn(0.0);
        when(rs.getDouble("max_drawdown_2h")).thenReturn(0.012);
        
        // 模拟 4 次 calls to wasNull() 分别返回 true (is null), false, true (is null), false
        when(rs.wasNull()).thenReturn(true, false, true, false);

        when(rs.getString("status")).thenReturn("COMPLETED");
        when(rs.getTimestamp("created_at")).thenReturn(Timestamp.valueOf(LocalDateTime.now()));
        when(rs.getTimestamp("updated_at")).thenReturn(Timestamp.valueOf(LocalDateTime.now()));
        when(rs.getDouble("similarity")).thenReturn(0.925);

        // 利用反射或间接方式测试内联 RowMapper 实例
        RowMapper<CaseRecord> rowMapper = newCaseRecordRowMapper();

        CaseRecord record = rowMapper.mapRow(rs, 1);
        assertNotNull(record);
        assertEquals("case-mapped", record.getCaseId());
        assertEquals("BTC_USDT", record.getSymbol());
        assertNull(record.getPostReturn30m()); // wasNull 生效，标记为 null
        assertEquals(0.045, record.getPostReturn2h()); // wasNull=false，正常返回数值
        assertNull(record.getMaxDrawdown30m());
        assertEquals(0.012, record.getMaxDrawdown2h());
        assertEquals("COMPLETED", record.getStatus());
        assertEquals(0.925, record.getSimilarity());
    }

    private static RowMapper<CaseRecord> newCaseRecordRowMapper() {
        try {
            Class<?> rowMapperClass = Class.forName("com.crypto.cognition.caselib.PgvectorClient$CaseRecordRowMapper");
            java.lang.reflect.Constructor<?> ctor = rowMapperClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object delegate = ctor.newInstance();
            return (rs, rowNum) -> invokeCaseRecordRowMapper(delegate, rs, rowNum);
        } catch (Exception e) {
            fail("反射获取内嵌 CaseRecordRowMapper 失败: " + e.getMessage());
            throw new AssertionError(e);
        }
    }

    private static CaseRecord invokeCaseRecordRowMapper(Object delegate, ResultSet rs, int rowNum)
            throws SQLException {
        try {
            java.lang.reflect.Method mapRow = delegate.getClass().getDeclaredMethod("mapRow", ResultSet.class, int.class);
            mapRow.setAccessible(true);
            return CaseRecord.class.cast(mapRow.invoke(delegate, rs, rowNum));
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof SQLException sqlException) {
                throw sqlException;
            }
            throw new AssertionError(e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}
