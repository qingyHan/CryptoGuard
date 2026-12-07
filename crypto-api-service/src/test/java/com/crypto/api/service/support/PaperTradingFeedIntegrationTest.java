package com.crypto.api.service.support;

import com.crypto.api.config.PaperTradingFeedProperties;
import com.crypto.api.config.PaperTradingAutoFeedProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.MarketDataDTO;
import com.crypto.api.dto.PaperTradingBarRequest;
import com.crypto.api.dto.Trade;
import com.crypto.api.entity.PaperTradingTrade;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.port.outbound.MarketDataQueryPort;
import com.crypto.api.repository.PaperTradingPositionMapper;
import com.crypto.api.repository.PaperTradingTradeMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.service.KpiEventService;
import com.crypto.api.service.PaperTradingAutoFeedScheduler;
import com.crypto.api.service.PaperTradingService;
import com.crypto.api.service.strategy.StrategyLatestSignalParityTest;
import com.crypto.api.testfixture.MysqlTestDatabase;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 实际 MySQL 下的恢复、条件提交、跨连接可见性与慢外部读取竞争。 */
@Tag("integration")
class PaperTradingFeedIntegrationTest {
    private static final long START = Instant.parse("2026-01-01T00:00:00Z").toEpochMilli();
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochMilli(at(5)), ZoneOffset.UTC);
    private static MysqlTestDatabase database;
    private static PaperTradingPositionMapper positions;
    private static PaperTradingTradeMapper trades;

    @BeforeAll
    static void start() {
        database = MysqlTestDatabase.start();
        var session = database.mappers(PaperTradingPositionMapper.class, PaperTradingTradeMapper.class);
        positions = session.getMapper(PaperTradingPositionMapper.class);
        trades = session.getMapper(PaperTradingTradeMapper.class);
    }

    @AfterAll
    static void stop() {
        if (database != null) database.close();
    }

    @AfterEach
    void clearIdentity() {
        SecurityContextHolder.clearContext();
        database.jdbc().update("DELETE FROM paper_trading_trade");
        database.jdbc().update("DELETE FROM paper_trading_position");
    }

    @Test
    void executionResetIsAtomicAndPreservesIdentityAndStrategyConfiguration() {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        feed(persistence, market(), new PaperTradingFeedProperties()).feed(account, null);
        String run = UUID.randomUUID().toString().replace("-", "");
        seedExecutionReset(run);
        try {
            database.jdbc().execute("""
                    CREATE TRIGGER reject_execution_reset BEFORE DELETE ON backtest_jobs FOR EACH ROW
                    SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'injected reset failure'
                    """);
            try {
                assertThatThrownBy(PaperTradingFeedIntegrationTest::resetExecutionData)
                        .isInstanceOf(org.springframework.jdbc.datasource.init.ScriptException.class);
                assertThat(lastBar(account)).isEqualTo(at(4));
                assertThat(tradeCount(account)).isEqualTo(1);
            } finally {
                database.jdbc().execute("DROP TRIGGER reject_execution_reset");
            }
            resetExecutionData();
            resetExecutionData();
            for (String table : List.of("paper_trading_trade", "paper_trading_position", "backtest_jobs", "backtest_run_tags", "backtest_runs")) {
                assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
                        .as(table).isZero();
            }
            assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM users WHERE username = 'execution-reset-sentinel'", Integer.class))
                    .isEqualTo(1);
            assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM strategy_config WHERE strategy_name = 'execution-reset-sentinel'", Integer.class))
                    .isEqualTo(1);
        } finally {
            database.jdbc().update("DELETE FROM users WHERE username = 'execution-reset-sentinel'");
            database.jdbc().update("DELETE FROM strategy_config WHERE strategy_name = 'execution-reset-sentinel'");
        }
    }

    @Test
    void actualFillSlippageCostSurvivesTheAccountCommitAndRestart() {
        login();
        var persistence = persistence(trades);
        String account = UUID.randomUUID().toString().replace("-", "");
        var parameters = params();
        parameters.setSlippageBps(100);
        parameters.setPositionSize(new BigDecimal("0.505"));
        persistence.saveSnapshot(PaperTradingEngine.start(account, "BTC-USDT", "MANUAL", parameters).snapshot());
        var service = database.transactional(PaperTradingService.class, new PaperTradingService(persistence,
                feed(persistence, market(), new PaperTradingFeedProperties()), mock(BacktestRunPersistenceService.class)));
        var signals = List.of("BUY", "SELL", "HOLD");
        for (int minute = 0; minute < signals.size(); minute++) {
            var input = bar(minute, signals.get(minute));
            input.setOpen(new BigDecimal("100"));
            input.setClose(new BigDecimal("100"));
            service.onBar(account, input);
        }

        var reloaded = persistence(trades).loadSnapshot(account);
        assertThat(reloaded.getResult().getFinalCapital()).isEqualTo(9900d);
        assertThat(reloaded.getResult().getTotalSlippage()).isEqualTo(100d);
        assertThat(reloaded.getEngineState().getTotalSlippage()).isEqualByComparingTo("100");
        assertThat(persistence.listTrades(account)).hasSize(2).allSatisfy(fill ->
                assertThat(fill.getQuantity()).isEqualByComparingTo("50"));
    }

    private static void seedExecutionReset(String run) {
        database.jdbc().update("""
                INSERT INTO backtest_runs
                    (run_id,tenant_id,user_id,strategy_type,symbol,interval_val,start_time,end_time,initial_cash)
                VALUES (?,42,7,'MACD','BTC-USDT','1m',UTC_TIMESTAMP(),UTC_TIMESTAMP(),10000)
                """, run);
        database.jdbc().update("INSERT INTO backtest_run_tags (run_id,tag_key,tag_value) VALUES (?,'data_version','reset-test')", run);
        database.jdbc().update("""
                INSERT INTO backtest_jobs (job_id,tenant_id,status,phase,params_json,run_id,instance_id,created_at,heartbeat_at)
                VALUES (?,42,'SUCCEEDED','DONE','{}',?,'reset-test',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """, run, run);
        database.jdbc().update("INSERT INTO users (tenant_id,username,password_hash) VALUES (42,'execution-reset-sentinel','synthetic-unusable-hash')");
        database.jdbc().update("""
                INSERT INTO strategy_config (strategy_name,strategy_type,symbols,parameters)
                VALUES ('execution-reset-sentinel','MACD','BTC-USDT','{}')
                """);
    }

    private static void resetExecutionData() {
        database.jdbc().execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new FileSystemResource(
                    Path.of("..", "docker", "mysql", "maintenance", "reset-execution-experiments.sql")));
            return null;
        });
    }

    @Test
    void failedCandidatesRotateWithoutChangingBusinessProgressAndSurviveSchedulerRestart() {
        login();
        var persistence = persistence(trades);
        String broken = seed(persistence);
        String healthy = seed(persistence);
        database.jdbc().update("UPDATE paper_trading_position SET engine_state_json = ?, updated_at = ? WHERE account_id = ?",
                "{", "2020-01-01 00:00:00", broken);
        var properties = new PaperTradingAutoFeedProperties();
        properties.setEnabled(true);
        properties.setMaxAccountsPerCycle(1);
        var coordinator = mock(ScheduledJobCoordinator.class);
        when(coordinator.run(any(), any())).thenAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return true;
        });
        var metrics = new SimpleMeterRegistry();
        try {
            var scheduler = new PaperTradingAutoFeedScheduler(persistence,
                    feed(persistence, market(), new PaperTradingFeedProperties()), mock(KpiEventService.class),
                    properties, coordinator, metrics);
            scheduler.runAutoFeed();
            // 新的读侧与调度器必须从数据库恢复轮转顺序，不能依赖进程内游标。
            var restarted = persistence(trades);
            var nextScheduler = new PaperTradingAutoFeedScheduler(restarted,
                    feed(restarted, market(), new PaperTradingFeedProperties()), mock(KpiEventService.class),
                    properties, coordinator, metrics);
            nextScheduler.runAutoFeed();

            assertThat(lastBar(healthy)).isEqualTo(at(4));
            assertThat(lastBar(broken)).isEqualTo(at(0));
            assertThat(database.jdbc().queryForObject("SELECT COUNT(*) FROM paper_trading_position WHERE last_feed_attempt_at IS NOT NULL",
                    Integer.class)).isEqualTo(2);
            assertThat(database.jdbc().queryForObject("SELECT updated_at FROM paper_trading_position WHERE account_id = ?",
                    java.time.LocalDateTime.class, broken)).isEqualTo(java.time.LocalDateTime.of(2020, 1, 1, 0, 0));
            assertThat(metrics.counter("paper_trading.auto_feed.account", "outcome", "failed").count()).isEqualTo(1);
            assertThat(restarted.listRealtimeFeedCandidates(1)).containsExactly(broken);
        } finally {
            metrics.close();
        }
    }

    @Test
    void staleSystemCandidateCannotResumeAnAccountAfterTheUserWritesDebugInput() {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        assertThat(persistence.listRealtimeFeedCandidates(1)).containsExactly(account);
        var market = market();
        var feed = feed(persistence, market, new PaperTradingFeedProperties());
        var service = database.transactional(PaperTradingService.class,
                new PaperTradingService(persistence, feed, mock(BacktestRunPersistenceService.class)));
        service.onBar(account, bar(1, "HOLD"));
        assertThat(persistence.recordRealtimeFeedAttempt(account)).isFalse();

        assertThatThrownBy(() -> feed.feedSystem(account))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getHttpStatus().value()).isEqualTo(409));
        verifyNoInteractions(market);
        assertThat(persistence.loadSnapshot(account).getFeedMode()).isEqualTo("MANUAL_DEBUG");
        assertThat(lastBar(account)).isEqualTo(at(1));
        // 明确的用户实时请求仍可重新开启，不把自动任务的限制误用于公开入口。
        assertThat(feed.feed(account, null).getFeedMode()).isEqualTo("REALTIME");
        assertThat(lastBar(account)).isEqualTo(at(4));
    }

    @Test
    void boundedRecoveryMatchesSequentialExecutionAndReloadsItsProgressAndTradeProvenance() {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        var properties = new PaperTradingFeedProperties();
        properties.setMaxBarsPerBatch(2);
        var feed = feed(persistence, market(), properties);

        long recoveryStarted = System.currentTimeMillis();
        var first = feed.feed(account, null);
        assertThat(first.getTenantId()).isEqualTo(42L);
        assertThat(new ObjectMapper().findAndRegisterModules().valueToTree(first).has("tenantId")).isFalse();
        assertThat(first.getFeedProgress().status()).isEqualTo(PaperTradingFeedProgress.Status.RECOVERING);
        assertThat(first.getFeedProgress().nextBarTimestamp()).isEqualTo(at(3));
        assertThat(first.getFeedProgress().totalRecoveredBars()).isEqualTo(2);
        assertThat(first.getFeedProgress().lastRecoveryAt()).isBetween(recoveryStarted, System.currentTimeMillis());
        var complete = feed.feed(account, null);
        assertThat(complete.getFeedProgress().status()).isEqualTo(PaperTradingFeedProgress.Status.CURRENT);
        assertThat(complete.getFeedProgress().totalRecoveredBars()).isEqualTo(3);

        var sequential = PaperTradingEngine.start(account, "BTC-USDT", "MANUAL", params());
        sequential.onBar(bar(0, "BUY"));
        for (int minute = 1; minute <= 4; minute++) sequential.onBar(bar(minute, "HOLD"));
        assertThat(complete.getResult().getFinalCapital()).isEqualTo(sequential.snapshot().getResult().getFinalCapital());
        assertThat(complete.getResult().getEquityCurve()).usingRecursiveComparison()
                .withComparatorForType(BigDecimal::compareTo, BigDecimal.class)
                .isEqualTo(sequential.snapshot().getResult().getEquityCurve());
        assertThat(complete.getResult().getTrades()).singleElement().satisfies(fill -> {
            assertThat(fill.getTimestamp()).isEqualTo(at(1));
            assertThat(fill.getPrice()).isEqualByComparingTo("105");
            assertThat(fill.getCalculationMode()).isEqualTo(Trade.CalculationMode.RECOVERY);
            assertThat(fill.getCalculatedAt()).isGreaterThan(at(5));
        });
        var restarted = persistence(trades);
        assertThat(restarted.loadSnapshot(account).getFeedProgress()).isEqualTo(complete.getFeedProgress());
        assertThat(restarted.listTrades(account)).singleElement().satisfies(fill -> {
            assertThat(fill.getCalculationMode()).isEqualTo(Trade.CalculationMode.RECOVERY);
            assertThat(fill.getCalculatedAt()).isEqualTo(complete.getResult().getTrades().getFirst().getCalculatedAt());
        });
        var duplicate = feed.feed(account, null);
        assertThat(duplicate.getAccepted()).isFalse();
        assertThat(duplicate.getFeedProgress().totalRecoveredBars()).isEqualTo(3);
        assertThat(duplicate.getResult().getEquityCurve()).hasSize(5);
        assertThat(tradeCount(account)).isEqualTo(1);
    }

    @Test
    void rejectedTradeInsertRollsBackProgressAndEngineAndCanBeRetried() {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        String trigger = "paper_reject_" + account;
        database.jdbc().execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON paper_trading_trade FOR EACH ROW "
                + "BEGIN IF NEW.account_id = '" + account + "' THEN "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'injected trade failure'; END IF; END");
        var feed = feed(persistence, market(), new PaperTradingFeedProperties());
        try {
            assertThatThrownBy(() -> feed.feed(account, null)).isInstanceOf(DataAccessException.class);
            assertThat(lastBar(account)).isEqualTo(at(0));
            assertThat(progressJson(account)).isNull();
            assertThat(tradeCount(account)).isZero();
            assertThat(persistence.loadSnapshot(account).getResult().getEquityCurve()).hasSize(1);
        } finally {
            database.jdbc().execute("DROP TRIGGER " + trigger);
        }
        var retried = feed.feed(account, null);
        assertThat(retried.getLastBarTimestamp()).isEqualTo(at(4));
        assertThat(retried.getFeedProgress().totalRecoveredBars()).isEqualTo(3);
        assertThat(tradeCount(account)).isEqualTo(1);
    }

    @Test
    void concurrentFeedsFromTheSameCursorHaveOneWinnerAndDoNotDuplicateTrades() throws Exception {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        CountDownLatch loaded = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        var market = market();
        when(market.getKlineData(any())).thenAnswer(invocation -> {
            loaded.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return rows();
        });
        var feed = feed(persistence, market, new PaperTradingFeedProperties());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var left = workers.submit(() -> runFeed(feed, account));
            var right = workers.submit(() -> runFeed(feed, account));
            try {
                assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
                release.countDown();
                int succeeded = 0;
                int conflicted = 0;
                for (var future : List.of(left, right)) {
                    try {
                        assertThat(future.get(10, TimeUnit.SECONDS).getLastBarTimestamp()).isEqualTo(at(4));
                        succeeded++;
                    } catch (ExecutionException rejected) {
                        assertThat(rejected.getCause()).isInstanceOfSatisfying(BusinessException.class,
                                error -> assertThat(error.getBizCode()).isEqualTo(BizCode.RESOURCE_CONFLICT.getCode()));
                        conflicted++;
                    }
                }
                assertThat(succeeded).isEqualTo(1);
                assertThat(conflicted).isEqualTo(1);
            } finally {
                release.countDown();
            }
        }
        assertThat(lastBar(account)).isEqualTo(at(4));
        assertThat(tradeCount(account)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"STOPPED", "DELETED"})
    void slowMarketReadDoesNotBlockStatusChangeOrOverwriteIt(String status) throws Exception {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var market = market();
        when(market.getKlineData(any())).thenAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            reading.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return rows();
        });
        var feed = feed(persistence, market, new PaperTradingFeedProperties());
        try (var workers = Executors.newFixedThreadPool(2)) {
            var pending = workers.submit(() -> runFeed(feed, account));
            try {
                assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();
                var changed = workers.submit(() -> {
                    login();
                    try {
                        if ("DELETED".equals(status)) {
                            persistence.deleteAccount(account);
                            return "DELETED";
                        }
                        return persistence.stopAccount(account).getStatus();
                    } finally {
                        SecurityContextHolder.clearContext();
                    }
                });
                assertThat(changed.get(3, TimeUnit.SECONDS)).isEqualTo(status);
                assertThat(lastBar(account)).isEqualTo(at(0));
                release.countDown();
                assertThatThrownBy(() -> pending.get(10, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .cause().isInstanceOfSatisfying(BusinessException.class, error ->
                                assertThat(error.getHttpStatus().value()).isEqualTo("STOPPED".equals(status) ? 409 : 404));
            } finally {
                release.countDown();
            }
        }
        assertThat(tradeCount(account)).isZero();
        assertThat(progressJson(account)).isNull();
    }

    @Test
    void corruptHistoryCanBeSoftDeletedWithoutDecodingOrRewritingIt() {
        login();
        var persistence = persistence(trades);
        String account = seed(persistence);
        database.jdbc().update("UPDATE paper_trading_position SET engine_state_json = ? WHERE account_id = ?", "{", account);

        assertThatThrownBy(() -> persistence.loadSnapshot(account)).isInstanceOf(IllegalStateException.class);
        persistence.deleteAccount(account);

        assertThat(database.jdbc().queryForObject("SELECT status FROM paper_trading_position WHERE account_id = ?",
                String.class, account)).isEqualTo("DELETED");
        assertThat(database.jdbc().queryForObject("SELECT engine_state_json FROM paper_trading_position WHERE account_id = ?",
                String.class, account)).isEqualTo("{");
        assertThat(lastBar(account)).isEqualTo(at(0));
        assertThat(tradeCount(account)).isZero();
        assertThatThrownBy(() -> persistence.loadSnapshotSystem(account))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getHttpStatus().value()).isEqualTo(404));
    }

    @Test
    void newAccountStateAndTradesAreInvisibleUntilTheSameCommitCompletes() throws Exception {
        login();
        String account = seed(persistence(trades));
        CountDownLatch inserting = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var blocking = mock(PaperTradingTradeMapper.class);
        when(blocking.insert(any(PaperTradingTrade.class))).thenAnswer(invocation -> {
            inserting.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return trades.insert((PaperTradingTrade) invocation.getArgument(0));
        });
        var feed = feed(persistence(blocking), market(), new PaperTradingFeedProperties());
        try (var workers = Executors.newSingleThreadExecutor()) {
            var pending = workers.submit(() -> runFeed(feed, account));
            try {
                assertThat(inserting.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(lastBar(account)).isEqualTo(at(0));
                assertThat(progressJson(account)).isNull();
                assertThat(tradeCount(account)).isZero();
            } finally {
                release.countDown();
            }
            assertThat(pending.get(10, TimeUnit.SECONDS).getLastBarTimestamp()).isEqualTo(at(4));
        }
        assertThat(lastBar(account)).isEqualTo(at(4));
        assertThat(progressJson(account)).isNotBlank();
        assertThat(tradeCount(account)).isEqualTo(1);
    }

    private static PaperTradingSnapshot runFeed(PaperTradingFeedService feed, String account) {
        login();
        try {
            return feed.feed(account, null);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static PaperTradingPersistenceService persistence(PaperTradingTradeMapper tradeMapper) {
        return database.transactional(PaperTradingPersistenceService.class,
                new PaperTradingPersistenceService(positions, tradeMapper, new ObjectMapper().findAndRegisterModules()));
    }

    private static String seed(PaperTradingPersistenceService persistence) {
        String account = UUID.randomUUID().toString().replace("-", "");
        var engine = PaperTradingEngine.start(account, "BTC-USDT", "MANUAL", params());
        var seed = engine.onBar(bar(0, "BUY"));
        seed.setFeedMode("REALTIME");
        persistence.saveSnapshot(seed);
        return account;
    }

    private static PaperTradingFeedService feed(PaperTradingPersistenceService persistence, MarketDataQueryPort market,
            PaperTradingFeedProperties properties) {
        return new PaperTradingFeedService(persistence,
                new PaperTradingFeedPlanner(market, StrategyLatestSignalParityTest.registry(), properties, CLOCK));
    }

    private static MarketDataQueryPort market() {
        var market = mock(MarketDataQueryPort.class);
        when(market.getKlineData(any())).thenReturn(rows());
        return market;
    }

    private static MarketDataDTO.KlineResponse rows() {
        var rows = IntStream.rangeClosed(1, 4).mapToObj(minute -> MarketDataDTO.KlineData.builder()
                .openTime(Instant.ofEpochMilli(at(minute))).open(Integer.toString(100 + minute * 5))
                .close(Integer.toString(101 + minute * 5)).high("130").low("90").volume("10").build()).toList();
        return MarketDataDTO.KlineResponse.builder().data(rows).count(rows.size()).build();
    }

    private static PaperTradingBarRequest bar(int minute, String signal) {
        return PaperTradingBarRequest.builder().timestamp(at(minute)).interval("1m")
                .open(BigDecimal.valueOf(100 + minute * 5)).close(BigDecimal.valueOf(101 + minute * 5))
                .signal(signal).feedMode("REALTIME").signalSource("MANUAL").dataSource("REALTIME_KLINE").build();
    }

    private static BacktestParams params() {
        return BacktestParams.builder().symbol("BTC-USDT").strategyType("MANUAL").interval("1m")
                .startTime(at(0)).endTime(at(5)).initialCash(new BigDecimal("10000"))
                .feeRate(BigDecimal.ZERO).slippageBps(0).positionSize(BigDecimal.ONE).build();
    }

    private static long at(int minute) {
        return START + minute * 60_000L;
    }

    private static Long lastBar(String account) {
        return database.jdbc().queryForObject("SELECT last_bar_timestamp FROM paper_trading_position WHERE account_id = ?", Long.class, account);
    }

    private static String progressJson(String account) {
        return database.jdbc().queryForObject("SELECT feed_progress_json FROM paper_trading_position WHERE account_id = ?", String.class, account);
    }

    private static int tradeCount(String account) {
        return database.jdbc().queryForObject("SELECT COUNT(*) FROM paper_trading_trade WHERE account_id = ?", Integer.class, account);
    }

    private static void login() {
        var auth = new AuthContext();
        auth.setTenantId(42L);
        auth.setUserId(7L);
        auth.setRoles(List.of("ROLE_USER"));
        var token = new UsernamePasswordAuthenticationToken("execution-user", null, List.of());
        token.setDetails(auth);
        SecurityContextHolder.setContext(new SecurityContextImpl(token));
    }
}
