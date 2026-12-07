package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.entity.BacktestRun;
import com.crypto.api.entity.BacktestRunTag;
import com.crypto.api.repository.BacktestRunMapper;
import com.crypto.api.repository.BacktestRunTagMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.BuildInfoService;
import com.crypto.api.service.backtest.BacktestJobStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;

import com.crypto.api.dto.EquityPoint;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import org.mockito.quality.Strictness;
import org.mockito.junit.jupiter.MockitoSettings;
/**
 * 单元测试：BacktestRunPersistenceService
 *
 * <p>覆盖持久化核心路径：参数快照生成、Hash 计算、Mapper 调用、标签写入、访问控制。</p>
 */
@DisplayName("BacktestRunPersistenceService")
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BacktestRunPersistenceServiceTest {

    @Mock
    private BacktestRunMapper backtestRunMapper;
    @Mock
    private BacktestRunTagMapper backtestRunTagMapper;
    @Mock
    private BuildInfoService buildInfoService;
    @Mock
    private BacktestRunSchemaSupport schemaSupport;
    @Mock
    private BacktestJobStore jobStore;
    private BacktestRunPersistenceService service;

    /** 使用真实 ObjectMapper，确保序列化路径被执行 */
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        service = new BacktestRunPersistenceService(backtestRunMapper, backtestRunTagMapper, buildInfoService,
                objectMapper, schemaSupport, jobStore);

        when(buildInfoService.getCodeVersion()).thenReturn("v1.0-test");
        when(buildInfoService.getBuildTime()).thenReturn("2026-02-28");
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(true);
        setupUserContext(42L, 7L, false);
    }

    @Test
    @DisplayName("FR-15：标签按键读出；数据库故障上抛")
    void loadRunTagsReadsEveryTagByKeyAndDoesNotHideAFailure() {
        when(backtestRunTagMapper.selectList(org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(
                com.crypto.api.entity.BacktestRunTag.builder().runId("1234567890abcdef1234567890abcdef").tagKey("code_version").tagValue("v1.0").build(),
                com.crypto.api.entity.BacktestRunTag.builder().runId("1234567890abcdef1234567890abcdef").tagKey("data_version").tagValue("dv-7").build()));

        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Map.of("code_version", "v1.0", "data_version", "dv-7"), service.loadRunTags("1234567890abcdef1234567890abcdef"));

        when(backtestRunTagMapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DataAccessResourceFailureException.class,
                () -> service.loadRunTags("1234567890abcdef1234567890abcdef"));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ─── persistRun ────────────────────────────────────────────────────────

    @Test
    @DisplayName("canAccessRun: 数据库故障上抛，不伪装成「找不到运行」（N-18）")
    void canAccessRun_databaseFailurePropagates() {
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                BacktestRun.class);
        when(backtestRunMapper.selectOne(any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("mysql down"));

        assertThatThrownBy(() -> service.canAccessRun("0123456789abcdef0123456789abcdef"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    @DisplayName("listRecentRuns: 数据库故障上抛，不伪装成「没有运行记录」（FR-14）")
    void listRecentRuns_databaseFailurePropagates() {
        // Lambda 条件构造需要实体元数据；单测中手动初始化（运行时由 MyBatis-Plus 自动完成）
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                BacktestRun.class);
        when(backtestRunMapper.selectList(any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("mysql down"));

        assertThatThrownBy(() -> service.listRecentRuns(10))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    @DisplayName("persistRun: 结果 JSON 超过 result_json 列容量 → 明确拒绝，不写库（N-01）")
    void persistRun_resultTooLarge_rejectedBeforeInsert() {
        List<EquityPoint> curve = new ArrayList<>();
        for (int i = 0; i < 260_000; i++) {
            curve.add(EquityPoint.builder()
                    .timestamp(1_700_000_000_000L + i)
                    .equity(new BigDecimal("10000.12345678"))
                    .cash(new BigDecimal("10000.12345678"))
                    .position(new BigDecimal("0.00000000"))
                    .build());
        }
        BacktestResult huge = minimalResult();
        huge.setEquityCurve(curve);

        assertThatThrownBy(() -> service.persistRun("run-huge", minimalParams(), huge, null))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getBizCode())
                        .isEqualTo(BizCode.BACKTEST_RESULT_TOO_LARGE.getCode()));
        verify(backtestRunMapper, never()).insert(any(BacktestRun.class));
    }

    @Test
    @DisplayName("persistRun: 结果序列化失败 → 抛出异常，不把 toString() 当 JSON 写库")
    void persistRun_serializationFailure_propagates() throws Exception {
        ObjectMapper failing = mock(ObjectMapper.class);
        when(failing.writeValueAsString(any())).thenThrow(
                new com.fasterxml.jackson.core.JsonGenerationException(
                        "boom", (com.fasterxml.jackson.core.JsonGenerator) null));
        service = new BacktestRunPersistenceService(backtestRunMapper, backtestRunTagMapper, buildInfoService,
                failing, schemaSupport, jobStore);

        assertThatThrownBy(() -> service.persistRun("run-bad-json", minimalParams(), minimalResult(), null))
                .isInstanceOf(IllegalStateException.class);
        verify(backtestRunMapper, never()).insert(any(BacktestRun.class));
    }


    @Test
    @DisplayName("persistRun: 正常路径 → BacktestRunMapper.insert 被调用一次")
    void persistRun_happy_insertsCalled() {
        service.persistRun("run-001", minimalParams(), minimalResult(), null);

        verify(backtestRunMapper, times(1)).insert(any(BacktestRun.class));
    }

    @Test
    @DisplayName("persistRun: BacktestRun 字段正确填充")
    void persistRun_correctFields() {
        ArgumentCaptor<BacktestRun> captor = ArgumentCaptor.forClass(BacktestRun.class);

        service.persistRun("run-XYZ", minimalParams(), minimalResult(), null);

        verify(backtestRunMapper).insert(captor.capture());
        BacktestRun run = captor.getValue();
        assertThat(run.getRunId()).isEqualTo("run-XYZ");
        assertThat(run.getSymbol()).isEqualTo("BTC-USDT");
        assertThat(run.getStrategyType()).isEqualTo("MACD");
        assertThat(run.getStatus()).isEqualTo("SUCCESS");
        assertThat(run.getTenantId()).isEqualTo(42L);
        assertThat(run.getUserId()).isEqualTo(7L);
        assertThat(run.getCodeVersion()).isEqualTo("v1.0-test");
        assertThat(run.getResultJson()).isNotBlank();
    }

    @Test
    @DisplayName("persistRun: dataMeta receives persisted build identity and parameter hash")
    void persistRun_withMeta_buildIdentityPopulated() {
        BacktestRunPersistenceService.BacktestDataMeta meta = new BacktestRunPersistenceService.BacktestDataMeta();
        meta.engineMode = "kline";
        meta.dataSource = "clickhouse";
        meta.interval = "1m";
        meta.dataCount = 500;

        service.persistRun("run-002", minimalParams(), minimalResult(), meta);

        assertThat(meta.paramsHash).isNotBlank().hasSize(16);
        assertThat(meta.codeVersion).isEqualTo("v1.0-test");
    }

    @Test
    @DisplayName("persistRun: 来源标签与持久化的输入、构建和参数身份完整对应")
    void persistRun_withMeta_tagsMatchThePersistedManifest() {
        BacktestRunPersistenceService.BacktestDataMeta meta = new BacktestRunPersistenceService.BacktestDataMeta();
        meta.engineMode = "BAR";
        meta.dataSource = "KLINE";
        meta.interval = "1m";
        meta.dataCount = 500;
        meta.dataStart = LocalDateTime.of(2023, 11, 15, 0, 0);
        meta.dataEnd = meta.dataStart.plusMinutes(500);
        meta.dataVersion = "v2";

        service.persistRun("run-003", minimalParams(), minimalResult(), meta);

        var captor = ArgumentCaptor.forClass(BacktestRunTag.class);
        verify(backtestRunTagMapper, times(9)).insert(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(tag -> assertThat(tag.getRunId()).isEqualTo("run-003"));
        Map<String, String> tags = captor.getAllValues().stream()
                .collect(java.util.stream.Collectors.toMap(BacktestRunTag::getTagKey, BacktestRunTag::getTagValue));
        assertThat(tags).containsExactlyInAnyOrderEntriesOf(Map.of(
                "data_version", "v2", "engine_mode", "BAR", "data_source", "KLINE", "data_count", "500",
                "data_start", meta.dataStart.toString(), "data_end", meta.dataEnd.toString(),
                "code_version", "v1.0-test", "build_time", "2026-02-28", "params_hash", meta.paramsHash));
    }

    @Test
    @DisplayName("persistRun: dataMeta=null → 不抛出异常")
    void persistRun_nullMeta_noException() {
        assertThatCode(() ->
                service.persistRun("run-004", minimalParams(), minimalResult(), null))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("persistRun: params.strategyParams 非空 → strategy_params 标签被写入")
    void persistRun_strategyParams_tagWritten() throws Exception {
        BacktestParams params = BacktestParams.builder()
                .symbol("BTC-USDT")
                .startTime(1_700_000_000_000L)
                .endTime(1_700_100_000_000L)
                .initialCash(new BigDecimal("10000"))
                .strategyType("MACD")
                .strategyParams(Map.of("fast", 12, "slow", 26))
                .build();

        service.persistRun("run-005", params, minimalResult(), null);

        var captor = ArgumentCaptor.forClass(BacktestRunTag.class);
        verify(backtestRunTagMapper).insert(captor.capture());
        assertThat(captor.getValue().getTagKey()).isEqualTo("strategy_params");
        assertThat(objectMapper.readTree(captor.getValue().getTagValue()))
                .isEqualTo(objectMapper.valueToTree(params.getStrategyParams()));
    }

    @Test
    @DisplayName("persistRun: mapper 抛出异常 → 向上传播，调用方不得返回伪完成状态")
    void persistRun_mapperThrows_exceptionPropagates() {
        when(backtestRunMapper.insert((BacktestRun) any())).thenThrow(new RuntimeException("DB error"));

        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () ->
                service.persistRun("run-006", minimalParams(), minimalResult(), null));
    }

    @Test
    void persistRun_tagFailurePropagatesInsteadOfAcceptingAnIncompleteManifest() {
        when(backtestRunTagMapper.insert((BacktestRunTag) any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("tag insert failed"));

        BacktestParams params = minimalParams();
        params.setFeeRate(new BigDecimal("0.001"));
        assertThatThrownBy(() -> service.persistRun("run-tags-fail", params, minimalResult(), null))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @Test
    void persistRun_missingFullResultColumnRejectsBeforeWriting() {
        when(schemaSupport.isResultJsonColumnAvailable()).thenReturn(false);

        assertThatThrownBy(() -> service.persistRun("run-no-schema", minimalParams(), minimalResult(), null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("migrations");
        verifyNoInteractions(backtestRunMapper, backtestRunTagMapper);
    }

    @Test
    void persistJobRun_lostCommitClaimDoesNotWriteAnyRunOrTags() {
        var meta = new BacktestRunPersistenceService.BacktestDataMeta();

        assertThatThrownBy(() -> service.persistJobRun("job-lost", "run-lost", minimalParams(), minimalResult(), meta))
                .isInstanceOf(java.util.concurrent.CancellationException.class);
        verifyNoInteractions(backtestRunMapper, backtestRunTagMapper);
    }

    @Test
    @DisplayName("persistRun: paramsHash 长度恰好 16 字符")
    void persistRun_paramsHash_is16Chars() {
        BacktestRunPersistenceService.BacktestDataMeta meta = new BacktestRunPersistenceService.BacktestDataMeta();
        meta.engineMode = "kline";
        meta.dataSource = "ch";
        meta.interval = "1m";

        service.persistRun("run-007", minimalParams(), minimalResult(), meta);

        assertThat(meta.paramsHash).hasSize(16);
    }

    @Test
    @DisplayName("persistRun: 两次相同参数 → paramsHash 幂等相同")
    void persistRun_sameParams_sameHash() {
        BacktestRunPersistenceService.BacktestDataMeta meta1 = new BacktestRunPersistenceService.BacktestDataMeta();
        meta1.engineMode = "kline"; meta1.dataSource = "ch"; meta1.interval = "1m";
        BacktestRunPersistenceService.BacktestDataMeta meta2 = new BacktestRunPersistenceService.BacktestDataMeta();
        meta2.engineMode = "kline"; meta2.dataSource = "ch"; meta2.interval = "1m";

        BacktestParams p = minimalParams();
        service.persistRun("run-A", p, minimalResult(), meta1);
        service.persistRun("run-B", p, minimalResult(), meta2);

        assertThat(meta1.paramsHash).isEqualTo(meta2.paramsHash);
    }

    // ─── canAccessRun ────────────────────────────────────────────────────────

    @Test
    @DisplayName("canAccessRun: mapper 返回 null → 返回 false")
    void canAccessRun_notFound_returnsFalse() {
        when(backtestRunMapper.selectOne(any())).thenReturn(null);

        assertThat(service.canAccessRun("run-MISSING")).isFalse();
    }

    @Test
    @DisplayName("canAccessRun: mapper 返回记录 → 返回 true")
    void canAccessRun_found_returnsTrue() {
        when(backtestRunMapper.selectOne(any())).thenReturn(new BacktestRun());

        assertThat(service.canAccessRun("run-FOUND")).isTrue();
    }

    @Test
    @DisplayName("loadPersistedResult: result_json 存在时，返回完整反序列化结果")
    void loadPersistedResult_shouldDeserializeFullResult() throws Exception {
        BacktestResult expected = BacktestResult.builder()
                .strategyName("MACD")
                .totalReturn(12.5)
                .maxDrawdown(3.2)
                .sharpeRatio(1.8)
                .finalCapital(11250.0)
                .trades(java.util.List.of(com.crypto.api.dto.Trade.builder().timestamp(1L).type("SELL").build()))
                .equityCurve(java.util.List.of(com.crypto.api.dto.EquityPoint.builder().timestamp(1L).build()))
                .build();

        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-json")
                .resultJson(objectMapper.writeValueAsString(expected))
                .build());

        BacktestResult actual = service.loadPersistedResult("run-json");

        assertThat(actual).isNotNull();
        assertThat(actual.getStrategyName()).isEqualTo("MACD");
        assertThat(actual.getTrades()).hasSize(1);
        assertThat(actual.getEquityCurve()).hasSize(1);
    }

    @Test
    @DisplayName("loadPersistedResult: 历史记录无 result_json 时，回退到摘要结果")
    void loadPersistedResult_shouldFallbackToSummary() {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-summary")
                .strategyType("RSI")
                .totalReturn(new BigDecimal("9.9"))
                .maxDrawdown(new BigDecimal("2.1"))
                .sharpeRatio(new BigDecimal("1.2"))
                .finalCash(new BigDecimal("10990"))
                .build());

        BacktestResult actual = service.loadPersistedResult("run-summary");

        assertThat(actual).isNotNull();
        assertThat(actual.getStrategyName()).isEqualTo("RSI");
        assertThat(actual.getTotalReturn()).isEqualTo(9.9);
        assertThat(actual.getTrades()).isEmpty();
        assertThat(actual.getEquityCurve()).isEmpty();
    }

    @Test
    void loadPersistedResult_databaseFailureDoesNotBecomeAMissingRun() {
        when(backtestRunMapper.selectOne(any())).thenThrow(
                new org.springframework.dao.DataAccessResourceFailureException("read failed"));

        assertThatThrownBy(() -> service.loadPersistedResult("run-read-failed"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "null"})
    void loadPersistedResult_corruptFullResultDoesNotBecomeAnEmptySummary(String json) {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-corrupt").resultJson(json).finalCash(new BigDecimal("10990")).build());

        assertThatThrownBy(() -> service.loadPersistedResult("run-corrupt"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void loadSuccessfulSource_corruptParamsDoNotBecomeAnUnavailableSource() {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-corrupt-source").status("SUCCESS").paramsJson("{").build());

        assertThatThrownBy(() -> service.loadAccessibleSuccessfulSource("run-corrupt-source"))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{", "[]", "null", "{\"dataVersion\":1}"})
    void loadSuccessfulSource_corruptManifestDoesNotBecomeAnUnknownVersion(String snapshot) throws Exception {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-corrupt-version").status("SUCCESS")
                .paramsJson(objectMapper.writeValueAsString(minimalParams())).dataSnapshot(snapshot).build());

        assertThatThrownBy(() -> service.loadAccessibleSuccessfulSource("run-corrupt-version"))
                .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{}", "{\"dataVersion\":null}"})
    void loadSuccessfulSource_legacyMissingVersionRemainsExplicitlyUnknown(String snapshot) throws Exception {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("run-legacy-version").status("SUCCESS")
                .paramsJson(objectMapper.writeValueAsString(minimalParams())).dataSnapshot(snapshot).build());

        assertThat(service.loadAccessibleSuccessfulSource("run-legacy-version").dataVersion()).isEqualTo("UNKNOWN");
    }

    @Test
    @DisplayName("loadAccessibleSuccessfulSource: 只接受当前用户可访问且成功持久化的参数快照")
    void loadAccessibleSuccessfulSource_shouldReturnTrustedPersistedParams() throws Exception {
        BacktestParams params = minimalParams();
        params.setStrategyParams(Map.of("fastPeriod", 12));
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("a".repeat(32))
                .status("SUCCESS")
                .paramsJson(objectMapper.writeValueAsString(params))
                .dataSnapshot("{\"dataVersion\":\"canonical-v1\"}")
                .codeVersion("build-123")
                .build());

        BacktestRunPersistenceService.BacktestRunSource source =
                service.loadAccessibleSuccessfulSource("a".repeat(32));

        assertThat(source).isNotNull();
        assertThat(source.runId()).isEqualTo("a".repeat(32));
        assertThat(source.params().getStrategyParams()).containsEntry("fastPeriod", 12);
        assertThat(source.dataVersion()).isEqualTo("canonical-v1");
        assertThat(source.codeVersion()).isEqualTo("build-123");
    }

    @Test
    @DisplayName("loadAccessibleSuccessfulSource: 非成功、缺参数或无访问权限的运行不可作为模拟盘来源")
    void loadAccessibleSuccessfulSource_shouldRejectUntrustedRuns() throws Exception {
        when(backtestRunMapper.selectOne(any())).thenReturn(BacktestRun.builder()
                .runId("b".repeat(32))
                .status("RUNNING")
                .paramsJson(objectMapper.writeValueAsString(minimalParams()))
                .build());

        assertThat(service.loadAccessibleSuccessfulSource("b".repeat(32))).isNull();

        when(backtestRunMapper.selectOne(any())).thenReturn(null);
        assertThat(service.loadAccessibleSuccessfulSource("c".repeat(32))).isNull();
    }

    // ─── helpers ────────────────────────────────────────────────────────────

    private BacktestParams minimalParams() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .startTime(1_700_000_000_000L)
                .endTime(1_700_100_000_000L)
                .initialCash(new BigDecimal("10000"))
                .strategyType("MACD")
                .build();
    }

    private BacktestResult minimalResult() {
        return BacktestResult.builder()
                .totalReturn(12.5)
                .maxDrawdown(3.2)
                .sharpeRatio(1.8)
                .finalCapital(11250.0)
                .build();
    }

    private void setupUserContext(Long tenantId, Long userId, boolean isAdmin) {
        AuthContext authCtx = new AuthContext();
        authCtx.setTenantId(tenantId);
        authCtx.setUserId(userId);
        authCtx.setRoles(isAdmin
                ? java.util.List.of("ROLE_ADMIN")
                : java.util.List.of("ROLE_USER"));
        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken("user", null, java.util.List.of());
        auth.setDetails(authCtx);
        SecurityContextHolder.setContext(new SecurityContextImpl(auth));
    }
}
