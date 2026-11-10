package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.PageResult;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.entity.PaperTradingPosition;
import com.crypto.api.entity.PaperTradingTrade;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.security.AuthContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("PaperTradingPersistenceService")
@ExtendWith(MockitoExtension.class)
class PaperTradingPersistenceServiceTest {

    @Mock
    private PaperTradingPositionMapper positionMapper;
    @Mock
    private PaperTradingTradeMapper tradeMapper;

    private PaperTradingPersistenceService service;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        // Lambda 条件的 SQL 片段需要实体元数据；运行时由 MyBatis-Plus 自动初始化
        if (TableInfoHelper.getTableInfo(PaperTradingPosition.class) == null) {
            TableInfoHelper.initTableInfo(
                    new MapperBuilderAssistant(new MybatisConfiguration(), ""), PaperTradingPosition.class);
        }
        objectMapper = new ObjectMapper();
        service = new PaperTradingPersistenceService(positionMapper, tradeMapper, objectMapper);
        setupUserContext(7L, 42L);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("首次保存快照时插入 position，并只追加新增 trades")
    void saveSnapshot_shouldInsertPositionAndAppendTrades() {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-save", "BTC-USDT", "MANUAL", params());
        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        PaperTradingSnapshot snapshot = engine.onBar(bar(2_000L, "101", "101", "HOLD"));
        when(positionMapper.selectOne(any())).thenReturn(null);

        service.saveSnapshot(snapshot);

        ArgumentCaptor<PaperTradingPosition> positionCaptor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).insert(positionCaptor.capture());
        assertThat(positionCaptor.getValue().getAccountId()).isEqualTo("paper-save");
        assertThat(positionCaptor.getValue().getTenantId()).isEqualTo(42L);
        assertThat(positionCaptor.getValue().getUserId()).isEqualTo(7L);
        assertThat(positionCaptor.getValue().getEngineStateJson()).isNotBlank();
        verify(tradeMapper).insert(any(PaperTradingTrade.class));
    }

    @Test
    @DisplayName("已有 tradeCount 时保存快照不重复插入旧成交")
    void saveSnapshot_shouldNotDuplicatePersistedTrades() {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-existing", "BTC-USDT", "MANUAL", params());
        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        PaperTradingSnapshot snapshot = engine.onBar(bar(2_000L, "101", "101", "HOLD"));
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .id(99L)
                .accountId("paper-existing")
                .tradeCount(1)
                .build());

        service.saveSnapshot(snapshot);

        verify(positionMapper).updateById(any(PaperTradingPosition.class));
        verify(tradeMapper, never()).insert(any(PaperTradingTrade.class));
    }

    @Test
    @DisplayName("保存快照时持久化实时喂数元数据")
    void saveSnapshot_shouldPersistRealtimeFeedMetadata() {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-meta", "BTC-USDT", "MACD", params());
        PaperTradingSnapshot snapshot = engine.onBar(PaperTradingBarRequest.builder()
                .timestamp(1_000L)
                .open(new BigDecimal("100"))
                .close(new BigDecimal("101"))
                .signal("BUY")
                .signalLabel("MODEL BUY")
                .feedMode("REALTIME")
                .interval("1m")
                .signalSource("MODEL")
                .dataSource("REALTIME_KLINE")
                .dataFreshnessMs(250L)
                .build());
        when(positionMapper.selectOne(any())).thenReturn(null);

        service.saveSnapshot(snapshot);

        ArgumentCaptor<PaperTradingPosition> positionCaptor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).insert(positionCaptor.capture());
        assertThat(positionCaptor.getValue().getFeedMode()).isEqualTo("REALTIME");
        assertThat(positionCaptor.getValue().getInterval()).isEqualTo("1m");
        assertThat(positionCaptor.getValue().getLastBarTimestamp()).isEqualTo(1_000L);
        assertThat(positionCaptor.getValue().getSignalSource()).isEqualTo("MODEL");
        assertThat(positionCaptor.getValue().getLastSignal()).isEqualTo("BUY");
        assertThat(positionCaptor.getValue().getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(positionCaptor.getValue().getDataFreshnessMs()).isEqualTo(250L);
    }

    @Test
    @DisplayName("来源回测创建的账户持久化来源追溯字段")
    void saveSnapshot_shouldPersistBacktestSourceProvenance() {
        PaperTradingSnapshot snapshot = PaperTradingEngine.start(
                "paper-source", "BTC-USDT", "MACD", params()).snapshot();
        snapshot.setSourceBacktestRunId("a".repeat(32));
        snapshot.setSourceDataVersion("canonical-v1");
        snapshot.setSourceCodeVersion("build-123");
        when(positionMapper.selectOne(any())).thenReturn(null);

        service.saveSnapshot(snapshot);

        ArgumentCaptor<PaperTradingPosition> positionCaptor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).insert(positionCaptor.capture());
        assertThat(positionCaptor.getValue().getSourceBacktestRunId()).isEqualTo("a".repeat(32));
        assertThat(positionCaptor.getValue().getSourceDataVersion()).isEqualTo("canonical-v1");
        assertThat(positionCaptor.getValue().getSourceCodeVersion()).isEqualTo("build-123");
        assertThat(positionCaptor.getValue().getSourceOwnerKey()).isEqualTo("USER:7");
    }

    @Test
    @DisplayName("saveSnapshot 必须事务包裹，避免 position 前进但 trade 未落库")
    void saveSnapshot_shouldBeTransactional() throws Exception {
        Method method = PaperTradingPersistenceService.class
                .getMethod("saveSnapshot", PaperTradingSnapshot.class);

        assertThat(method.getAnnotation(Transactional.class)).isNotNull();
    }

    @Test
    @DisplayName("loadEngine 从 engine_state_json 恢复可继续运行的 PaperTradingEngine")
    void loadEngine_shouldRestoreEngineFromPersistedState() throws Exception {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-load", "BTC-USDT", "MANUAL", params());
        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        String stateJson = objectMapper.writeValueAsString(engine.snapshotState());
        String paramsJson = objectMapper.writeValueAsString(params());
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .accountId("paper-load")
                .tenantId(42L)
                .userId(7L)
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .paramsJson(paramsJson)
                .engineStateJson(stateJson)
                .status("RUNNING")
                .build());

        PaperTradingEngine restored = service.loadEngine("paper-load");
        PaperTradingSnapshot snapshot = restored.onBar(bar(2_000L, "105", "105", "HOLD"));

        assertThat(snapshot.getAccountId()).isEqualTo("paper-load");
        assertThat(snapshot.getResult().getTrades()).hasSize(1);
        assertThat(snapshot.getResult().getTrades().get(0).getPrice()).isEqualByComparingTo("105");
    }

    @Test
    @DisplayName("loadSnapshot 从 position 恢复最近一次实时喂数状态")
    void loadSnapshot_shouldRestoreRealtimeFeedMetadata() throws Exception {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-meta-load", "BTC-USDT", "MACD", params());
        PaperTradingSnapshot snapshot = engine.onBar(PaperTradingBarRequest.builder()
                .timestamp(1_000L)
                .open(new BigDecimal("100"))
                .close(new BigDecimal("101"))
                .signal("BUY")
                .feedMode("REALTIME")
                .interval("1m")
                .signalSource("MODEL")
                .dataSource("REALTIME_KLINE")
                .dataFreshnessMs(250L)
                .build());
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .accountId("paper-meta-load")
                .tenantId(42L)
                .userId(7L)
                .symbol("BTC-USDT")
                .strategyType("MACD")
                .status("RUNNING")
                .initialCash(new BigDecimal("10000"))
                .paramsJson(objectMapper.writeValueAsString(params()))
                .engineStateJson(objectMapper.writeValueAsString(snapshot.getEngineState()))
                .resultJson(objectMapper.writeValueAsString(snapshot.getResult()))
                .feedMode("REALTIME")
                .interval("1m")
                .lastBarTimestamp(1_000L)
                .signalSource("MODEL")
                .lastSignal("BUY")
                .dataSource("REALTIME_KLINE")
                .dataFreshnessMs(250L)
                .build());

        PaperTradingSnapshot restored = service.loadSnapshot("paper-meta-load");

        assertThat(restored.getFeedMode()).isEqualTo("REALTIME");
        assertThat(restored.getInterval()).isEqualTo("1m");
        assertThat(restored.getLastBarTimestamp()).isEqualTo(1_000L);
        assertThat(restored.getSignalSource()).isEqualTo("MODEL");
        assertThat(restored.getSignal()).isEqualTo("BUY");
        assertThat(restored.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(restored.getDataFreshnessMs()).isEqualTo(250L);
    }

    @Test
    @DisplayName(" 更新既有账户时必须保留原归属，不得用当前上下文覆写 tenant/user")
    void saveSnapshot_shouldPreserveExistingOwnershipOnUpdate() {
        // 场景：调度线程（无认证上下文 → default tenant=1/user=null）或 ADMIN 代操作时，
        // update 覆写归属会把账户改挂到错误的 tenant/user 下。
        PaperTradingEngine engine = PaperTradingEngine.start("paper-owner", "BTC-USDT", "MANUAL", params());
        PaperTradingSnapshot snapshot = engine.onBar(bar(2_000L, "101", "101", "HOLD"));
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .id(88L)
                .accountId("paper-owner")
                .tenantId(999L)
                .userId(555L)
                .tradeCount(0)
                .build());

        service.saveSnapshot(snapshot);

        ArgumentCaptor<PaperTradingPosition> positionCaptor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).updateById(positionCaptor.capture());
        assertThat(positionCaptor.getValue().getTenantId())
                .as("update 必须保留既有 tenantId，而不是当前上下文的 42")
                .isEqualTo(999L);
        assertThat(positionCaptor.getValue().getUserId())
                .as("update 必须保留既有 userId，而不是当前上下文的 7")
                .isEqualTo(555L);
    }

    @Test
    @DisplayName("系统调度保存按 accountId 更新用户账户并保留原归属")
    void saveSnapshotSystem_shouldUpdateUserOwnedPosition() {
        SecurityContextHolder.clearContext();
        PaperTradingSnapshot snapshot = PaperTradingEngine.start(
                "paper-system-save", "BTC-USDT", "MANUAL", params()).snapshot();
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .id(89L)
                .accountId("paper-system-save")
                .tenantId(999L)
                .userId(555L)
                .tradeCount(0)
                .build());

        service.saveSnapshotSystem(snapshot);

        ArgumentCaptor<PaperTradingPosition> captor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).updateById(captor.capture());
        assertThat(captor.getValue().getTenantId()).isEqualTo(999L);
        assertThat(captor.getValue().getUserId()).isEqualTo(555L);

        when(positionMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> service.saveSnapshotSystem(snapshot))
                .isInstanceOfSatisfying(BusinessException.class,
                        ex -> assertThat(ex.getHttpStatus().value()).isEqualTo(404));
        verify(positionMapper, never()).insert(any(PaperTradingPosition.class));
    }

    @Test
    @DisplayName(" listRealtimeFeedCandidates 只取 REALTIME 账户并按 limit 截断")
    void listRealtimeFeedCandidates_shouldFilterAndLimit() {
        when(positionMapper.selectList(any())).thenReturn(List.of(
                PaperTradingPosition.builder().accountId("acc-1").feedMode("REALTIME").build(),
                PaperTradingPosition.builder().accountId("acc-2").feedMode("REALTIME").build()));

        List<String> candidates = service.listRealtimeFeedCandidates(2);

        assertThat(candidates).containsExactly("acc-1", "acc-2");
    }

    @Test
    @DisplayName(" loadEngineSystem 不做用户上下文过滤（仅供调度器）")
    void loadEngineSystem_shouldLoadWithoutUserContextFilter() throws Exception {
        SecurityContextHolder.clearContext();
        PaperTradingEngine engine = PaperTradingEngine.start("paper-sys", "BTC-USDT", "MANUAL", params());
        engine.onBar(bar(1_000L, "100", "100", "BUY"));
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .accountId("paper-sys")
                .tenantId(999L)
                .userId(555L)
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .paramsJson(objectMapper.writeValueAsString(params()))
                .engineStateJson(objectMapper.writeValueAsString(engine.snapshotState()))
                .status("RUNNING")
                .build());

        PaperTradingEngine restored = service.loadEngineSystem("paper-sys");

        assertThat(restored.getSymbol()).isEqualTo("BTC-USDT");
    }

    @Test
    @DisplayName("FR-17 账户列表只含当前租户、当前用户（及无主）且未删除的账户，按更新时间倒序分页")
    @SuppressWarnings("unchecked")
    void listAccessibleAccounts_scopesToCallerAndHidesDeleted() throws Exception {
        PaperTradingEngine engine = PaperTradingEngine.start("paper-list", "BTC-USDT", "MANUAL", params());
        PaperTradingSnapshot snapshot = engine.onBar(bar(1_000L, "100", "100", "HOLD"));
        Page<PaperTradingPosition> page = new Page<>(2, 5, 6);
        page.setRecords(List.of(PaperTradingPosition.builder()
                .accountId("paper-list")
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .status("STOPPED")
                .initialCash(new BigDecimal("10000"))
                .tradeCount(0)
                .feedMode("REALTIME")
                .interval("1m")
                .lastBarTimestamp(1_000L)
                .resultJson(objectMapper.writeValueAsString(snapshot.getResult()))
                .createdAt(java.time.LocalDateTime.of(2026, 11, 3, 8, 0))
                .build()));
        ArgumentCaptor<Page<PaperTradingPosition>> pageCaptor = ArgumentCaptor.forClass(Page.class);
        ArgumentCaptor<Wrapper<PaperTradingPosition>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        when(positionMapper.selectPage(pageCaptor.capture(), wrapperCaptor.capture())).thenReturn(page);

        PageResult<PaperTradingAccountSummary> result = service.listAccessibleAccounts(2, 5);

        assertThat(pageCaptor.getValue().getCurrent()).isEqualTo(2);
        assertThat(pageCaptor.getValue().getSize()).isEqualTo(5);
        LambdaQueryWrapper<PaperTradingPosition> wrapper =
                (LambdaQueryWrapper<PaperTradingPosition>) wrapperCaptor.getValue();
        String sql = wrapper.getSqlSegment();
        assertThat(sql).contains("tenant_id =", "user_id IS NULL", "user_id =", "status <>",
                "ORDER BY updated_at DESC");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(42L, 7L, "DELETED");
        assertThat(result.getTotal()).isEqualTo(6);
        assertThat(result.getCurrent()).isEqualTo(2);
        PaperTradingAccountSummary row = result.getRecords().get(0);
        assertThat(row.getAccountId()).isEqualTo("paper-list");
        assertThat(row.getStatus()).isEqualTo("STOPPED");
        assertThat(row.getFinalCapital()).isEqualTo(10000.0);
        assertThat(row.getCreatedAt()).isEqualTo(1_793_692_800_000L);
        assertThat(row.getUpdatedAt()).as("没有更新时间就不报，不拿当前时间顶替").isNull();
    }

    @Test
    @DisplayName("FR-17 管理员的账户列表同样只列自己的账户（按 id 打开他人账户仍可）")
    @SuppressWarnings("unchecked")
    void listAccessibleAccounts_adminListsOwnAccounts() {
        setupUserContext(9L, 42L, "ROLE_ADMIN");
        ArgumentCaptor<Wrapper<PaperTradingPosition>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        when(positionMapper.selectPage(any(), wrapperCaptor.capture())).thenReturn(new Page<>(1, 20, 0));

        service.listAccessibleAccounts(1, 20);

        LambdaQueryWrapper<PaperTradingPosition> wrapper =
                (LambdaQueryWrapper<PaperTradingPosition>) wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("user_id =");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(9L);
    }

    @Test
    @DisplayName("FR-17 分页参数越界直接拒绝，不悄悄改成默认值")
    void listAccessibleAccounts_rejectsOutOfRangePaging() {
        assertThatThrownBy(() -> service.listAccessibleAccounts(0, 20))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.listAccessibleAccounts(1, 0))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.listAccessibleAccounts(1, 101))
                .isInstanceOf(BusinessException.class);
        verify(positionMapper, never()).selectPage(any(), any());
    }

    @Test
    @DisplayName("FR-17 已删除账户对详情、成交不可见")
    @SuppressWarnings("unchecked")
    void accessibleLookups_hideDeletedAccounts() {
        ArgumentCaptor<Wrapper<PaperTradingPosition>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        when(positionMapper.selectOne(wrapperCaptor.capture())).thenReturn(null);

        assertThatThrownBy(() -> service.loadSnapshot("paper-gone"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getBizCode())
                .isEqualTo(BizCode.BACKTEST_RUN_NOT_FOUND.getCode());

        LambdaQueryWrapper<PaperTradingPosition> wrapper =
                (LambdaQueryWrapper<PaperTradingPosition>) wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("status <>");
        assertThat(wrapper.getParamNameValuePairs().values()).contains("DELETED");
    }

    @Test
    @DisplayName("FR-17 已停止账户不再接受喂数（409），请求路径与调度路径一致")
    void loadEngineForUpdate_stoppedAccountIsConflict() throws Exception {
        when(positionMapper.selectOne(any())).thenReturn(position("paper-stopped", "STOPPED"));

        assertThatThrownBy(() -> service.loadEngineForUpdate("paper-stopped"))
                .isInstanceOf(BusinessException.class)
                .satisfies(ex -> {
                    BusinessException business = (BusinessException) ex;
                    assertThat(business.getBizCode()).isEqualTo(BizCode.PAPER_ACCOUNT_STOPPED.getCode());
                    assertThat(business.getHttpStatus().value()).isEqualTo(409);
                });
        assertThatThrownBy(() -> service.loadEngineSystemForUpdate("paper-stopped"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getBizCode())
                .isEqualTo(BizCode.PAPER_ACCOUNT_STOPPED.getCode());
    }

    @Test
    @DisplayName("FR-17 调度系统路径也看不到已删除账户")
    void loadEngineSystemForUpdate_deletedAccountIsNotFound() throws Exception {
        when(positionMapper.selectOne(any())).thenReturn(position("paper-deleted", "DELETED"));

        assertThatThrownBy(() -> service.loadEngineSystemForUpdate("paper-deleted"))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getBizCode())
                .isEqualTo(BizCode.BACKTEST_RUN_NOT_FOUND.getCode());
    }

    @Test
    @DisplayName("FR-17 停止：加锁读取后把状态改为 STOPPED；重复停止幂等")
    @SuppressWarnings("unchecked")
    void changeStatus_stopsUnderRowLock() throws Exception {
        ArgumentCaptor<Wrapper<PaperTradingPosition>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        when(positionMapper.selectOne(wrapperCaptor.capture())).thenReturn(position("paper-run", "RUNNING"));

        PaperTradingSnapshot stopped = service.changeStatus("paper-run", PaperTradingPersistenceService.STATUS_STOPPED);

        assertThat(stopped.getStatus()).isEqualTo("STOPPED");
        LambdaQueryWrapper<PaperTradingPosition> wrapper =
                (LambdaQueryWrapper<PaperTradingPosition>) wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("FOR UPDATE", "tenant_id =");
        ArgumentCaptor<PaperTradingPosition> updated = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).updateById(updated.capture());
        assertThat(updated.getValue().getStatus()).isEqualTo("STOPPED");
    }

    @Test
    @DisplayName("FR-17 删除为软删除：状态改为 DELETED，成交与来源保留")
    void changeStatus_softDeletes() throws Exception {
        when(positionMapper.selectOne(any())).thenReturn(position("paper-stop", "STOPPED"));

        service.changeStatus("paper-stop", PaperTradingPersistenceService.STATUS_DELETED);

        ArgumentCaptor<PaperTradingPosition> updated = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).updateById(updated.capture());
        assertThat(updated.getValue().getStatus()).isEqualTo("DELETED");
        verify(positionMapper, never()).deleteById(any(PaperTradingPosition.class));
        verify(tradeMapper, never()).delete(any());
    }

    @Test
    @DisplayName("FR-17 状态变更找不到账户（含已删除、他人账户）为 404")
    void changeStatus_missingAccountIsNotFound() {
        when(positionMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.changeStatus("paper-none", PaperTradingPersistenceService.STATUS_STOPPED))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getBizCode())
                .isEqualTo(BizCode.BACKTEST_RUN_NOT_FOUND.getCode());
        verify(positionMapper, never()).updateById(any(PaperTradingPosition.class));
    }

    @Test
    @DisplayName("FR-17 保存快照不改写既有状态（引擎快照恒为 RUNNING）")
    void saveSnapshot_keepsPersistedStatus() {
        PaperTradingSnapshot snapshot = PaperTradingEngine.start(
                "paper-keep", "BTC-USDT", "MANUAL", params()).snapshot();
        when(positionMapper.selectOne(any())).thenReturn(PaperTradingPosition.builder()
                .id(77L)
                .accountId("paper-keep")
                .status("STOPPED")
                .tradeCount(0)
                .build());

        service.saveSnapshot(snapshot);

        ArgumentCaptor<PaperTradingPosition> captor = ArgumentCaptor.forClass(PaperTradingPosition.class);
        verify(positionMapper).updateById(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo("STOPPED");
    }

    @Test
    @DisplayName("FR-17 自动喂数候选只取运行中的账户")
    @SuppressWarnings("unchecked")
    void listRealtimeFeedCandidates_onlyRunningAccounts() {
        ArgumentCaptor<Wrapper<PaperTradingPosition>> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        when(positionMapper.selectList(wrapperCaptor.capture())).thenReturn(List.of());

        service.listRealtimeFeedCandidates(5);

        LambdaQueryWrapper<PaperTradingPosition> wrapper =
                (LambdaQueryWrapper<PaperTradingPosition>) wrapperCaptor.getValue();
        assertThat(wrapper.getSqlSegment()).contains("status =");
        assertThat(wrapper.getParamNameValuePairs().values()).contains("RUNNING");
    }

    @Test
    @DisplayName("FR-41 恢复引擎时带回库中的喂数元数据；FR-21 读出的快照带交易参数")
    void restoredEngineAndSnapshotCarryFeedMetadataAndSettings() throws Exception {
        PaperTradingPosition position = position("paper-meta", "RUNNING");
        position.setFeedMode("REALTIME");
        position.setInterval("1m");
        position.setLastSignal("HOLD");
        position.setSignalSource("SYSTEM");
        position.setDataSource("REALTIME_KLINE");
        position.setDataFreshnessMs(250L);
        when(positionMapper.selectOne(any())).thenReturn(position);

        PaperTradingSnapshot restored = service.loadEngineForUpdate("paper-meta").snapshot();
        PaperTradingSnapshot read = service.loadSnapshot("paper-meta");

        assertThat(restored.getFeedMode()).isEqualTo("REALTIME");
        assertThat(restored.getDataSource()).isEqualTo("REALTIME_KLINE");
        assertThat(restored.getDataFreshnessMs()).isEqualTo(250L);
        assertThat(read.getFeeRate()).isEqualByComparingTo("0");
        assertThat(read.getSlippageBps()).isZero();
        assertThat(read.getPositionSize()).isEqualByComparingTo("1");
    }

    @Test
    @DisplayName("FR-17 快照没有更新时间时不报，不拿当前时间顶替")
    void loadSnapshot_missingUpdatedAtIsNull() throws Exception {
        when(positionMapper.selectOne(any())).thenReturn(position("paper-no-time", "RUNNING"));

        assertThat(service.loadSnapshot("paper-no-time").getUpdatedAt()).isNull();
    }

    private PaperTradingPosition position(String accountId, String status) throws Exception {
        PaperTradingEngine engine = PaperTradingEngine.start(accountId, "BTC-USDT", "MANUAL", params());
        return PaperTradingPosition.builder()
                .id(5L)
                .accountId(accountId)
                .tenantId(42L)
                .userId(7L)
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .status(status)
                .initialCash(new BigDecimal("10000"))
                .tradeCount(0)
                .paramsJson(objectMapper.writeValueAsString(params()))
                .engineStateJson(objectMapper.writeValueAsString(engine.snapshotState()))
                .resultJson(objectMapper.writeValueAsString(engine.snapshot().getResult()))
                .build();
    }

    private BacktestParams params() {
        return BacktestParams.builder()
                .symbol("BTC-USDT")
                .strategyType("MANUAL")
                .startTime(1_000L)
                .endTime(2_000L)
                .initialCash(new BigDecimal("10000"))
                .feeRate(BigDecimal.ZERO)
                .slippageBps(0)
                .positionSize(BigDecimal.ONE)
                .build();
    }

    private PaperTradingBarRequest bar(long timestamp, String open, String close, String signal) {
        return PaperTradingBarRequest.builder()
                .timestamp(timestamp)
                .open(new BigDecimal(open))
                .close(new BigDecimal(close))
                .signal(signal)
                .signalLabel(signal)
                .build();
    }

    private void setupUserContext(Long userId, Long tenantId) {
        setupUserContext(userId, tenantId, "ROLE_USER");
    }

    private void setupUserContext(Long userId, Long tenantId, String role) {
        AuthContext authCtx = new AuthContext();
        authCtx.setTenantId(tenantId);
        authCtx.setUserId(userId);
        authCtx.setRoles(List.of(role));
        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken("user", null, List.of());
        auth.setDetails(authCtx);
        SecurityContextHolder.setContext(new SecurityContextImpl(auth));
    }
}
