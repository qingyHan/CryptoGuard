package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.PaperTradingBarRequest;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.lang.reflect.Method;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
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
        AuthContext authCtx = new AuthContext();
        authCtx.setTenantId(tenantId);
        authCtx.setUserId(userId);
        authCtx.setRoles(List.of("ROLE_USER"));
        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken("user", null, List.of());
        auth.setDetails(authCtx);
        SecurityContextHolder.setContext(new SecurityContextImpl(auth));
    }
}
