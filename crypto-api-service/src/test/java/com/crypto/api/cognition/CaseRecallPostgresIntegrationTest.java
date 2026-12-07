package com.crypto.api.cognition;

import com.crypto.api.cognition.sidecar.InternalDataController;
import com.crypto.api.repository.*;
import com.crypto.api.service.*;
import com.crypto.cognition.caselib.*;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.api.security.AuthContext;
import com.crypto.common.entity.KlineData;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import com.crypto.cognition.evidence.source.*;
import com.crypto.cognition.evidence.EvidenceGraphBuilder;
import com.crypto.cognition.evidence.model.NodeType;
import com.crypto.api.security.CurrentUserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.*;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Path;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 使用生产案例 DDL 验证存储表征、并发认领和 UTC 合同；仅合成数据。 */
@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class CaseRecallPostgresIntegrationTest {
    @Container
    static final GenericContainer<?> POSTGRES = new GenericContainer<>("pgvector/pgvector:pg16")
            .withEnv("POSTGRES_DB", "case_contract").withEnv("POSTGRES_USER", "case_contract")
            .withEnv("POSTGRES_PASSWORD", "synthetic-verification-only").withExposedPorts(5432)
            .withLabel("cryptoguard.purpose", "disposable-case-recall-verification")
            .withCreateContainerCmdModifier(command -> command.getHostConfig()
                    .withMemory(384L * 1024 * 1024).withNanoCPUs(1_500_000_000L)
                    .withPortBindings(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(5432))))
            .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

    private final CaseReader reader = new CaseReader(1, 7, false);
    private HikariDataSource dataSource;
    private PostgresCaseReads reads;
    private JdbcTemplate jdbc;
    private PgvectorClient repository;
    private CaseLibraryService service;
    private KlineSource klines;
    private FeatureVectorizer vectorizer;
    private final LocalDateTime at = LocalDateTime.of(2026, 12, 1, 0, 0, 0, 123456789);

    @BeforeEach
    void setUp() {
        var auth = new UsernamePasswordAuthenticationToken("case-contract-user", null, List.of());
        auth.setDetails(AuthContext.builder().tenantId(1L).userId(7L).roles(List.of("ROLE_USER")).build());
        SecurityContextHolder.getContext().setAuthentication(auth);
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/case_contract");
        dataSource.setUsername("case_contract");
        dataSource.setPassword("synthetic-verification-only");
        dataSource.setMaximumPoolSize(3);
        dataSource.setConnectionInitSql("SET TIME ZONE 'Asia/Shanghai'");
        new ResourceDatabasePopulator(new FileSystemResource(Path.of("..", "docker", "postgres", "init", "case-library-schema.sql")))
                .execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("TRUNCATE TABLE cog_case_library");
        var properties = new CognitionProperties();
        var datasource = properties.getCaselib().getDatasource();
        reads = new PostgresCaseReads(jdbc, dataSource, 2, datasource.getDeadlineReadShutdownGrace(),
                datasource.getDeadlineReadTransportGrace());
        repository = new PgvectorClient(jdbc, reads);
        properties.setEnabled(true);
        properties.getCaselib().setEnabled(true);
        klines = mock(KlineSource.class);
        vectorizer = mock(FeatureVectorizer.class);
        service = new CaseLibraryService(repository, vectorizer, klines, properties, (task, action) -> false);
    }

    @AfterEach
    void closePool() {
        SecurityContextHolder.clearContext();
        if (reads != null) reads.close();
        if (dataSource != null) dataSource.close();
    }

    @Test
    void expiredRecallCancelsThePostgresQueryBeforeTheLockIsReleased() throws Exception {
        repository.saveIfAbsent(record("anchor", 0));
        assertTrue(service.recallSaved("anchor", 1, reader, 5).available());
        String blockedSql = "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                + "AND state = 'active' AND wait_event_type = 'Lock' AND query LIKE 'SELECT matches.%'";
        try (var caller = Executors.newSingleThreadExecutor(); var lock = dataSource.getConnection()) {
            lock.setAutoCommit(false);
            try (var statement = lock.createStatement()) {
                statement.execute("LOCK TABLE cog_case_library IN ACCESS EXCLUSIVE MODE");
            }
            try {
                var budget = CognitionRequestBudget.start(Duration.ofSeconds(2));
                var recall = caller.submit(() -> budget.run(() -> service.recallSaved("anchor", 1, reader, 5)));
                long inspectionEnds = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1_500);
                while (jdbc.queryForObject(blockedSql, Integer.class) == 0 && System.nanoTime() < inspectionEnds) {
                    Thread.sleep(20);
                }
                assertEquals(1, jdbc.queryForObject(blockedSql, Integer.class));
                var failure = assertThrows(ExecutionException.class, () -> recall.get(2, TimeUnit.SECONDS));
                assertInstanceOf(CognitionRequestBudget.Expired.class, failure.getCause());
                long cancelEnds = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                while (jdbc.queryForObject(blockedSql, Integer.class) != 0 && System.nanoTime() < cancelEnds) {
                    Thread.sleep(20);
                }
                assertEquals(0, jdbc.queryForObject(blockedSql, Integer.class));
            } finally {
                lock.rollback();
            }
        }
        assertEquals("0", jdbc.queryForObject("SHOW statement_timeout", String.class));
        assertTrue(service.recallSaved("anchor", 1, reader, 5).available());
    }

    @Test
    void sourceAndCallbackUseTheSameStoredRepresentationAndQualification() {
        assertFalse(service.recallSaved("anchor", 1, reader, 5).available());
        repository.saveIfAbsent(record("anchor", 0));
        assertTrue(service.recallSaved("anchor", 1, reader, 5).available());
        assertTrue(service.recallSaved("anchor", 1, reader, 5).cases().isEmpty());
        completedHistorical(record("near-a", 0), 0d, 0d, 0d, 0d);
        completedHistorical(record("near-b", 1), 0.1, 0.2, 0.01, 0.02);
        var event = MarketEvent.builder().eventId("anchor").symbol("BTC-USDT").triggerTime(at).eventType("PRICE_SURGE").message("合成事件")
                .caseReference(reference("anchor")).caseOwnerId(7L).caseReader(reader).build();
        var source = service.recallTop(event, 1);
        Map<?, ?> callback = assertInstanceOf(Map.class, controller().recallCases(Map.of("eventId", "anchor", "eventRevision", 1, "k", 1)));
        assertEquals(source, callback.get("cases"));
        assertEquals(reference("near-a").caseId(), source.getFirst().get("case_id"));
        assertEquals(1d, source.getFirst().get("similarity"));
        assertEquals(0d, source.getFirst().get("post_return_30m"));
        assertEquals(0d, source.getFirst().get("post_return_2h"));
        verifyNoInteractions(klines, vectorizer);
        jdbc.update("UPDATE cog_case_library SET status='WAITING_DATA' WHERE event_id='anchor'");
        assertEquals(source, service.recallSaved("anchor", 1, reader, 1).cases());
        jdbc.update("UPDATE cog_case_library SET outcome_version='legacy' WHERE event_id='near-a'");
        assertEquals(reference("near-b").caseId(), service.recallSaved("anchor", 1, reader, 1).cases().getFirst().get("case_id"));
        jdbc.update("UPDATE cog_case_library SET representation_digest='legacy' WHERE event_id='anchor'");
        assertFalse(service.recallSaved("anchor", 1, reader, 5).available());
        assertThrows(IllegalStateException.class, () -> service.recallTop(event, 5));
    }

    @Test
    void concurrentClaimsKeepOneVectorAndUtcWallClockIdentity() throws Exception {
        LocalDateTime before = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC'", LocalDateTime.class);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> { start.await(); repository.saveIfAbsent(record("anchor", 0)); return true; });
            var second = executor.submit(() -> { start.await(); repository.saveIfAbsent(record("anchor", 1)); return true; });
            start.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertTrue(second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM cog_case_library", Integer.class));
        String stored = jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library", String.class);
        repository.saveIfAbsent(record("anchor", 2));
        assertEquals(stored, jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library", String.class));
        assertEquals(at.truncatedTo(ChronoUnit.MICROS), repository.findAnchor(reference("anchor")).orElseThrow().triggerTime());
        LocalDateTime created = jdbc.queryForObject("SELECT created_at FROM cog_case_library", LocalDateTime.class);
        LocalDateTime after = jdbc.queryForObject("SELECT CURRENT_TIMESTAMP AT TIME ZONE 'UTC'", LocalDateTime.class);
        assertNotNull(created); assertFalse(created.isBefore(before)); assertFalse(created.isAfter(after));
        assertEquals(1, repository.findPendingCases(at.plusSeconds(1)).size());
        assertEquals(0, repository.findPendingCases(at.minusSeconds(1)).size());
        assertTrue(repository.completeOutcome(reference("anchor").caseId(),
                new CaseOutcome(0.1, 0.2, 0.01, 0.02, at.plusHours(2))));
        assertFalse(repository.updateStatus(reference("anchor").caseId(), "WAITING_DATA", "模拟迟到任务"));
        assertEquals("COMPLETED", jdbc.queryForObject("SELECT status FROM cog_case_library WHERE event_id='anchor'", String.class));
        assertEquals(PgvectorClient.OUTCOME_VERSION,
                jdbc.queryForObject("SELECT outcome_version FROM cog_case_library WHERE event_id='anchor'", String.class));
    }

    @Test
    void caseStorageAcceptsTheAlertSourcesFullSymbolWidth() {
        String symbol = "ABCDEFGHIJKLMNO-USDT";
        assertEquals(20, symbol.length());
        var pending = record("long-symbol", 0);
        pending.setSymbol(symbol);
        repository.saveIfAbsent(pending);
        assertEquals(symbol, repository.findAnchor(pending.getReference()).orElseThrow().symbol());
    }

    @Test
    void incompleteTailStaysUnavailableUntilTheSameFactCanBeStoredWithItsFinalCompleteMinute() {
        var properties = new CognitionProperties();
        properties.setEnabled(true);
        properties.getCaselib().setEnabled(true);
        var actualVectorizer = new FeatureVectorizer();
        service = new CaseLibraryService(repository, actualVectorizer, klines, properties, (task, action) -> false);
        var pending = record("tail-recovery", 0);
        MarketEvent trigger = event(pending);
        List<KlineData> complete = new ArrayList<>();
        LocalDateTime end = at.truncatedTo(ChronoUnit.MINUTES);
        for (int index = 0; index < 60; index++) {
            LocalDateTime open = end.minusMinutes(60).plusMinutes(index);
            BigDecimal price = BigDecimal.valueOf(100 + index);
            complete.add(KlineData.builder().symbol(trigger.getSymbol()).interval("1m").openTime(open)
                    .closeTime(open.plusMinutes(1).minusSeconds(1)).open(price).high(price).low(price).close(price)
                    .volume(BigDecimal.TEN).trades(5).build());
        }
        when(klines.windowAround(trigger, 60, 0)).thenReturn(List.copyOf(complete.subList(0, 50)),
                List.copyOf(complete.subList(0, 50)), List.copyOf(complete));
        assertFalse(service.indexEvent(trigger));
        assertThrows(IllegalStateException.class, () -> service.recallTop(trigger, 5));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM cog_case_library", Integer.class));
        Map<?, ?> unavailable = assertInstanceOf(Map.class,
                controller().recallCases(Map.of("eventId", trigger.getEventId(), "eventRevision", 1, "k", 5)));
        assertEquals(false, unavailable.get("available"));
        assertTrue(service.indexEvent(trigger));
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM cog_case_library", Integer.class));
        String savedVector = jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library", String.class);
        assertTrue(service.recallTop(trigger, 5).isEmpty());
        Map<?, ?> available = assertInstanceOf(Map.class,
                controller().recallCases(Map.of("eventId", trigger.getEventId(), "eventRevision", 1, "k", 5)));
        assertEquals(true, available.get("available"));
        assertEquals(List.of(), available.get("cases"));
        assertEquals(savedVector, jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library", String.class));
        verify(klines, times(3)).windowAround(trigger, 60, 0);
    }

    @Test
    void eachFactRevisionKeepsItsOwnVectorAndBothEntryPointsUseTheRequestedRevision() {
        var first = record("origin", 0);
        var second = record("origin", 1);
        second.setReference(new CaseReference(1, "origin", 2));
        second.setCaseId(second.getReference().caseId());
        second.setTriggerTime(at.plusMinutes(2));
        second.setMessage("修订后的合成事件");
        completed(first);
        completed(second);
        completedHistorical(record("historical", 0));
        String firstVector = jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library "
                + "WHERE event_id='origin' AND event_revision=1", String.class);
        repository.saveIfAbsent(record("origin", 2));
        assertEquals(firstVector, jdbc.queryForObject("SELECT representation_vector::text FROM cog_case_library "
                + "WHERE event_id='origin' AND event_revision=1", String.class));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM cog_case_library WHERE event_id='origin'", Integer.class));
        var initial = service.recallTop(event(first), 5);
        var revised = service.recallTop(event(second), 5);
        assertEquals(1, initial.size());
        assertEquals("historical", initial.getFirst().get("event_id"));
        assertEquals("historical", revised.getFirst().get("event_id"));
        assertEquals(1d, initial.getFirst().get("similarity"));
        assertEquals(1d / (1d + Math.sqrt(2)), (Double) revised.getFirst().get("similarity"), 1e-12);
        var callback = controller();
        Map<?, ?> originalReply = assertInstanceOf(Map.class,
                callback.recallCases(Map.of("eventId", "origin", "eventRevision", 1, "k", 5)));
        Map<?, ?> revisedReply = assertInstanceOf(Map.class,
                callback.recallCases(Map.of("eventId", "origin", "eventRevision", 2, "k", 5)));
        assertEquals(initial, originalReply.get("cases"));
        assertEquals(revised, revisedReply.get("cases"));
        assertEquals(1L, originalReply.get("event_revision"));
        assertEquals(2L, revisedReply.get("event_revision"));
        verifyNoInteractions(klines, vectorizer);
    }

    @Test
    void theOriginalAnchorAndEveryCandidateRespectTenantOwnerAndAdminVisibility() {
        repository.saveIfAbsent(record("anchor", 0));
        var sharedAnchor = record("shared-anchor", 0); sharedAnchor.setOwnerId(null);
        repository.saveIfAbsent(sharedAnchor);
        completedHistorical(record("own", 0));
        var shared = record("shared", 0); shared.setOwnerId(null); completedHistorical(shared);
        var peer = record("peer-private", 0); peer.setOwnerId(8L); completedHistorical(peer);
        var foreign = caseRecord(new CaseReference(2, "foreign", 1), null, 0); completedHistorical(foreign);

        assertEquals(Set.of("own", "shared"), visibleEvents(service.recallSaved("anchor", 1, reader, 10)));
        assertFalse(service.recallSaved("anchor", 1, new CaseReader(1, 9, false), 10).available());
        assertEquals(Set.of("own", "shared", "peer-private"),
                visibleEvents(service.recallSaved("anchor", 1, new CaseReader(1, 9, true), 10)));
        assertFalse(service.recallSaved("anchor", 1, new CaseReader(2, 7, false), 10).available());
        assertFalse(service.recallSaved("anchor", 1, new CaseReader(2, 9, true), 10).available());
        assertEquals(Set.of("shared"),
                visibleEvents(service.recallSaved("shared-anchor", 1, new CaseReader(1, 9, false), 10)));
        assertFalse(service.recallSaved("shared-anchor", 1, new CaseReader(2, 9, true), 10).available());
    }

    @Test
    void bothRecallPathsOnlyUseFactsAndOutcomesKnownAtTheAnchorsStoredTime() {
        var anchor = record("knowledge-anchor", 0);
        repository.saveIfAbsent(anchor);
        LocalDateTime cutoff = at.truncatedTo(ChronoUnit.MICROS);
        var known = record("known-before", 0);
        completedHistorical(known);
        jdbc.update("UPDATE cog_case_library SET updated_at=? WHERE case_id=?", cutoff.plusDays(1), known.getCaseId());
        var boundary = record("known-at-cutoff", 0);
        completedHistorical(boundary);
        jdbc.update("UPDATE cog_case_library SET outcome_available_at=? WHERE case_id=?", cutoff, boundary.getCaseId());
        var lateOutcome = record("late-outcome", 0);
        completedHistorical(lateOutcome);
        jdbc.update("UPDATE cog_case_library SET outcome_available_at=? WHERE case_id=?",
                cutoff.plusNanos(1_000), lateOutcome.getCaseId());
        var lateRegistration = record("late-registration", 0);
        completedHistorical(lateRegistration);
        jdbc.update("UPDATE cog_case_library SET created_at=?, outcome_available_at=? WHERE case_id=?",
                cutoff.plusSeconds(1), cutoff.plusSeconds(2), lateRegistration.getCaseId());
        completed(record("same-time-event", 0));
        var laterEvent = record("later-event", 0);
        laterEvent.setTriggerTime(at.plusMinutes(1));
        completed(laterEvent);

        Set<Object> expected = Set.of("known-before", "known-at-cutoff");
        var direct = service.recallTop(event(anchor), 20);
        assertEquals(expected, direct.stream().map(row -> row.get("event_id")).collect(Collectors.toSet()));
        Map<?, ?> reply = assertInstanceOf(Map.class,
                controller().recallCases(Map.of("eventId", "knowledge-anchor", "eventRevision", 1, "k", 20)));
        assertEquals(direct, reply.get("cases"));
        for (var row : direct) {
            assertEquals(com.crypto.common.utils.DateTimeUtil.formatUtcInstant(cutoff), row.get("knowledge_cutoff"));
            assertNotNull(row.get("outcome_window_end"));
            assertNotNull(row.get("outcome_available_at"));
        }
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class,
                () -> jdbc.update("UPDATE cog_case_library SET outcome_window_end=? WHERE case_id=?",
                        cutoff.plusSeconds(1), boundary.getCaseId()));
    }

    @Test
    void graphCollectionUsesTheCapturedReaderWithoutThreadLocalAuthority() throws Exception {
        var anchor = record("anchor", 0); repository.saveIfAbsent(anchor);
        completedHistorical(record("historical", 0));
        MarketEvent trigger = event(anchor);
        SecurityContextHolder.clearContext();
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        var builder = new EvidenceGraphBuilder(mock(KlineSource.class), mock(OrderbookSource.class), mock(TradeSource.class),
                mock(OnChainEventSource.class), mock(FeatureSource.class), (captured, k) -> {
                    assertNull(CurrentUserContext.get());
                    return service.recallTop(captured, k);
                }, mock(ModelPredictionSource.class), mock(SuspectSource.class), mapper);
        try {
            var graph = builder.buildFor(trigger);
            assertEquals("RETURNED", graph.getCollectionStatus().get("CASE_HISTORY"));
            var payload = mapper.readTree(graph.nodesByType(NodeType.CASE_HISTORY).getFirst().getPayload());
            assertEquals("historical", payload.path("event_id").asText());
            assertEquals(1, payload.path("event_revision").asLong());
            assertFalse(payload.has("owner_id"));
            assertFalse(payload.has("tenant_id"));
        } finally {
            builder.close();
        }
    }

    private void completed(CaseRecord record) {
        repository.saveIfAbsent(record);
        LocalDateTime end = record.getTriggerTime().truncatedTo(ChronoUnit.MINUTES).plusHours(2);
        if (record.getTriggerTime().getNano() != 0 || record.getTriggerTime().getSecond() != 0) end = end.plusMinutes(1);
        assertTrue(repository.completeOutcome(record.getCaseId(), new CaseOutcome(0d, 0.1, 0d, 0.01, end)));
    }

    private void completedHistorical(CaseRecord record) {
        completedHistorical(record, 0d, 0.1, 0d, 0.01);
    }

    /** 合成可知历史：事件早三小时，窗口和结果均在锚点之前完成；不改生产时钟。 */
    private void completedHistorical(CaseRecord record, double r30, double r2, double dd30, double dd2) {
        record.setTriggerTime(at.minusHours(3));
        repository.saveIfAbsent(record);
        LocalDateTime end = at.truncatedTo(ChronoUnit.MINUTES).minusHours(1).plusMinutes(1);
        assertTrue(repository.completeOutcome(record.getCaseId(), new CaseOutcome(r30, r2, dd30, dd2, end)));
        jdbc.update("UPDATE cog_case_library SET created_at=?, outcome_available_at=? WHERE case_id=?",
                at.minusHours(3).plusMinutes(1), at.minusSeconds(1), record.getCaseId());
    }

    private Set<Object> visibleEvents(com.crypto.cognition.caselib.model.CaseRecall recall) {
        assertTrue(recall.available());
        return recall.cases().stream().map(row -> row.get("event_id")).collect(Collectors.toSet());
    }

    private MarketEvent event(CaseRecord record) {
        return MarketEvent.builder().eventId(record.getReference().eventId()).eventType(record.getEventType())
                .symbol(record.getSymbol()).triggerTime(record.getTriggerTime()).message(record.getMessage())
                .caseReference(record.getReference()).caseOwnerId(record.getOwnerId()).caseReader(reader).build();
    }

    private CaseReference reference(String id) {
        return new CaseReference(reader.tenantId(), id, 1);
    }

    private CaseRecord record(String id, int feature) {
        return caseRecord(reference(id), 7L, feature);
    }

    private CaseRecord caseRecord(CaseReference reference, Long ownerId, int feature) {
        double[] vector = new double[30]; vector[feature] = 1;
        return CaseRecord.builder().caseId(reference.caseId()).reference(reference).ownerId(ownerId).symbol("BTC-USDT").triggerTime(at).eventType("PRICE_SURGE")
                .message("合成事件").featureVector(vector).status("PENDING").build();
    }

    private InternalDataController controller() {
        return new InternalDataController(mock(ClickHouseRepository.class), service, mock(AlertService.class),
                mock(AlertRecordMapper.class), mock(ReleaseGateService.class), mock(DataFlowMonitorService.class),
                mock(LatencyMonitorService.class), mock(SourceHealthEvidenceService.class), mock(OrderbookSource.class),
                mock(DqDiagnosisService.class), mock(ModelPredictionSource.class), mock(FeatureSource.class),
                mock(FeatureModelRepository.class), mock(OnChainAnalyticsRepository.class));
    }
}
