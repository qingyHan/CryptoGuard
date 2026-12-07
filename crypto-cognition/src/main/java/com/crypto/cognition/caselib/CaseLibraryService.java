package com.crypto.cognition.caselib;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.caselib.model.CaseRecall;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 历史案例库核心业务实现服务 (CaseLibraryService)。
 * <p>
 * 该服务实现了 {@link CaseLibrarySource} 接口，作为特征库与推理图谱的桥梁。
 * 主要职责包括：
 * 1. 实时相似案例检索召回：计算当前事件的 30 维技术表征，持久化待回标事件，并从 pgvector
 *    在同一表征摘要下按 L2 距离召回 Top-K 历史案例；
 * 2. 后台定时回标：读取至少发生 2 小时的待处理案例，按完整分钟窗口计算收益与回撤，并在待处理状态上提交结果。
 * </p>
 * <p>
 * 注意：所有的后台调度逻辑在执行前必须严格检查 `cognition.caselib.enabled` 与 `cognition.enabled` 配置项。
 * </p>
 */
@Slf4j
@Service
public class CaseLibraryService implements CaseLibrarySource {

    static final String BACKFILL_TASK_NAME = "cognition-case-backfill";

    private final PgvectorClient pgvectorClient;
    private final FeatureVectorizer featureVectorizer;
    private final KlineSource klineSource;
    private final CognitionProperties cognitionProperties;
    private final ScheduledTaskCoordinator scheduledTaskCoordinator;

    @Autowired
    public CaseLibraryService(
            PgvectorClient pgvectorClient,
            FeatureVectorizer featureVectorizer,
            KlineSource klineSource,
            CognitionProperties cognitionProperties,
            ScheduledTaskCoordinator scheduledTaskCoordinator) {
        this.pgvectorClient = pgvectorClient;
        this.featureVectorizer = featureVectorizer;
        this.klineSource = klineSource;
        this.cognitionProperties = cognitionProperties;
        this.scheduledTaskCoordinator = scheduledTaskCoordinator;
    }

    /**
     * 为触发事件确认 PENDING 建档，再按已保存的表征召回相似案例。
     *
     * @param trigger 触发事件
     * @param k       召回的最大案例数量
     * @return 历史相似案例结构列表，仅真实零匹配返回空列表；关闭或查询失败抛出异常
     */
    @Override
    public List<Map<String, Object>> recallTop(MarketEvent trigger, int k) {
        requireEnabled();
        requireTrigger(trigger);
        if (trigger.getCaseReader() == null
                || !trigger.getCaseReader().canRead(trigger.getCaseReference(), trigger.getCaseOwnerId())) {
            throw new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR);
        }
        ensureAnchor(trigger);
        CaseRecall recall = recallSaved(trigger.getEventId(), trigger.getCaseReference().eventRevision(), trigger.getCaseReader(), k);
        if (!recall.available()) throw new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR);
        return recall.cases();
    }

    /** 只使用已建档表征；回标状态不决定触发前表征是否有效。 */
    public CaseRecall recallSaved(String eventId, long eventRevision, CaseReader reader, int k) {
        requireEnabled();
        CaseReference reference = new CaseReference(reader.tenantId(), eventId, eventRevision);
        Optional<List<CaseRecord>> matches = pgvectorClient.findSimilarForCase(reference, reader, k);
        return matches.map(records -> new CaseRecall(true, records.stream().map(this::evidenceRecord).toList()))
                .orElseGet(() -> new CaseRecall(false, List.of()));
    }

    /** 新事件原子建档；并发重复以已保存的身份和表征为准。 */
    public boolean indexEvent(MarketEvent trigger) {
        if (!isCaseLibEnabled()) return false;
        try {
            requireTrigger(trigger);
            ensureAnchor(trigger);
            return true;
        } catch (RuntimeException failure) {
            log.warn("案例自动索引未完成: reason={}", failure.getClass().getSimpleName());
            return false;
        }
    }

    private void ensureAnchor(MarketEvent trigger) {
        Optional<CaseAnchor> existing = pgvectorClient.findAnchor(trigger.getCaseReference());
        if (existing.isEmpty()) {
            savePendingRecord(trigger, vectorizeTrigger(trigger));
            existing = pgvectorClient.findAnchor(trigger.getCaseReference());
        }
        CaseAnchor anchor = existing.orElseThrow(() -> new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR));
        if (!anchor.representationReady() || !Objects.equals(anchor.reference(), trigger.getCaseReference())
                || !Objects.equals(anchor.ownerId(), trigger.getCaseOwnerId())
                || !Objects.equals(anchor.eventType(), trigger.getEventType()) || !Objects.equals(anchor.message(), trigger.getMessage())
                || !Objects.equals(anchor.symbol(), trigger.getSymbol())
                || !Objects.equals(anchor.triggerTime(), trigger.getTriggerTime().truncatedTo(ChronoUnit.MICROS))) {
            throw new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR);
        }
    }

    private void requireEnabled() {
        if (!isCaseLibEnabled()) throw new IllegalStateException("case_library_disabled");
    }

    private static void requireTrigger(MarketEvent trigger) {
        if (trigger == null || trigger.getEventId() == null || trigger.getEventId().isBlank()
                || trigger.getSymbol() == null || trigger.getSymbol().isBlank() || trigger.getTriggerTime() == null
                || trigger.getEventType() == null || trigger.getEventType().isBlank()
                || trigger.getCaseReference() == null || !trigger.getEventId().equals(trigger.getCaseReference().eventId())
                || trigger.getCaseOwnerId() != null && trigger.getCaseOwnerId() <= 0) {
            throw new IllegalArgumentException("case_trigger_required");
        }
    }

    private Map<String, Object> evidenceRecord(CaseRecord record) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("case_id", record.getCaseId());
        map.put("event_id", record.getReference().eventId());
        map.put("event_revision", record.getReference().eventRevision());
        map.put("symbol", record.getSymbol());
        map.put("trigger_time", DateTimeUtil.formatUtcInstant(record.getTriggerTime()));
        map.put("event_type", record.getEventType());
        map.put("message", record.getMessage());
        map.put("similarity", record.getSimilarity());
        map.put("post_return_30m", record.getPostReturn30m());
        map.put("post_return_2h", record.getPostReturn2h());
        map.put("max_drawdown_30m", record.getMaxDrawdown30m());
        map.put("max_drawdown_2h", record.getMaxDrawdown2h());
        map.put("status", record.getStatus());
        map.put("outcome_version", PgvectorClient.OUTCOME_VERSION);
        map.put("outcome_window_end", DateTimeUtil.formatUtcInstant(record.getOutcomeWindowEnd()));
        map.put("outcome_available_at", DateTimeUtil.formatUtcInstant(record.getOutcomeAvailableAt()));
        map.put("knowledge_cutoff", DateTimeUtil.formatUtcInstant(record.getKnowledgeCutoff()));
        map.put("created_at", DateTimeUtil.formatUtcInstant(record.getCreatedAt()));
        return map;
    }

    private double[] vectorizeTrigger(MarketEvent trigger) {
        List<KlineData> klines = klineSource.windowAround(trigger, 60, 0);
        if (klines == null) throw new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR);
        List<KlineData> closed = new ArrayList<>();
        for (KlineData kline : klines) {
            if (kline == null || kline.getOpenTime() == null || kline.getCloseTime() == null) {
                throw new IllegalArgumentException("case_bar_time_required");
            }
            if (!kline.getOpenTime().plusMinutes(1).isAfter(trigger.getTriggerTime())
                    && !kline.getCloseTime().isAfter(trigger.getTriggerTime())) closed.add(kline);
        }
        // close_time 可为桶末尾并被存储截秒；以排他分钟终点确认已收盘，再使用升序副本。
        closed.sort(Comparator.comparing(KlineData::getOpenTime));
        LocalDateTime requiredEnd = trigger.getTriggerTime().truncatedTo(ChronoUnit.MINUTES);
        if (closed.isEmpty() || !closed.getLast().getOpenTime().plusMinutes(1).equals(requiredEnd)) {
            throw new IllegalStateException(CaseRecall.UNAVAILABLE_ERROR);
        }
        return featureVectorizer.vectorize(closed);
    }

    private void savePendingRecord(MarketEvent trigger, double[] featureVector) {
        CaseRecord record = CaseRecord.builder()
                .caseId(trigger.getCaseReference().caseId())
                .reference(trigger.getCaseReference()).ownerId(trigger.getCaseOwnerId())
                .symbol(trigger.getSymbol())
                .triggerTime(trigger.getTriggerTime())
                .eventType(trigger.getEventType())
                .message(trigger.getMessage())
                .featureVector(featureVector)
                .status("PENDING")
                .build();
        pgvectorClient.saveIfAbsent(record);
    }

    /**
     * 定时后台回标调度任务。
     * 每隔 5 分钟扫描一次发生时间超过 2 小时且仍为 PENDING 或 WAITING_DATA 的案例，
     * 从触发后首个完整分钟开盘起，使用同一组 30/120 根已收盘 K 线计算收益与 OHLC 回撤估计，
     * 每个案例独立读取与更新；单案例行情读取失败不阻断其余案例，存储故障向协调器传播。
     */
    @Scheduled(cron = "0 */5 * * * *")
    public void backfillPendingCases() {
        scheduledTaskCoordinator.run(BACKFILL_TASK_NAME, this::backfillPendingCasesInternal);
    }

    private void backfillPendingCasesInternal() {
        // 严格检查认知模块与案例库功能是否启用
        if (!isCaseLibEnabled()) {
            log.debug("定时回标任务已跳过，案例库或认知模块处于禁用状态。");
            return;
        }

        log.info("开始执行后台定时案例回标任务...");
        try {
            // 获取 2 小时之前的临界时刻
            LocalDateTime cutoffTime = DateTimeUtil.nowUtc().minusMinutes(CaseOutcomeCalculator.LONG_WINDOW_MINUTES);
            List<CaseRecord> pendingCases = pgvectorClient.findPendingCases(cutoffTime);

            if (pendingCases.isEmpty()) {
                log.info("没有找到需要回标的历史案例 (cutoffTime={})", cutoffTime);
                return;
            }

            log.info("找到 {} 个待回标的 PENDING 案例，开始批量回标...", pendingCases.size());
            int successCount = 0;
            int failedCount = 0;

            for (CaseRecord pc : pendingCases) {
                // 1. 构建虚拟触发事件以通过 KlineSource 提取后市 K 线序列
                MarketEvent dummyTrigger = MarketEvent.builder()
                        .eventId(pc.getCaseId())
                        .symbol(pc.getSymbol())
                        .eventType(pc.getEventType())
                        .triggerTime(pc.getTriggerTime())
                        .message(pc.getMessage())
                        .build();

                // 开盘时间窗口包含上界，计算器只采用前 120 根完整分钟线。
                List<KlineData> postKlines;
                try {
                    postKlines = klineSource.windowAround(dummyTrigger, 0, CaseOutcomeCalculator.LONG_WINDOW_MINUTES);
                } catch (Exception e) {
                    String status = isPastBackfillDeadline(pc.getTriggerTime())
                            ? "DATA_UNAVAILABLE" : "WAITING_DATA";
                    pgvectorClient.updateStatus(pc.getCaseId(), status,
                            "后市数据源读取失败，等待重新获取");
                    log.warn("单个案例读取失败，继续处理其余案例: caseId={}, reason={}", pc.getCaseId(), e.getClass().getSimpleName());
                    if ("DATA_UNAVAILABLE".equals(status)) failedCount++;
                    continue;
                }

                if (postKlines == null || postKlines.isEmpty()) {
                    String status = isPastBackfillDeadline(pc.getTriggerTime())
                            ? "DATA_UNAVAILABLE" : "WAITING_DATA";
                    String errorMsg = "后市 K 线窗口尚未完整或数据源暂不可用";
                    log.warn("案例回标未完成: caseId={}, symbol={}, status={}",
                            pc.getCaseId(), pc.getSymbol(), status);
                    pgvectorClient.updateStatus(pc.getCaseId(), status, errorMsg);
                    if ("DATA_UNAVAILABLE".equals(status)) {
                        failedCount++;
                    }
                    continue;
                }

                // 不修改数据源拥有的列表；缺口或非法行情不能产生完整窗口统计。
                postKlines = new ArrayList<>(postKlines);
                postKlines.sort(Comparator.nullsFirst(Comparator.comparing(
                        KlineData::getOpenTime, Comparator.nullsFirst(Comparator.naturalOrder()))));
                try {
                    Optional<CaseOutcome> calculated = CaseOutcomeCalculator.calculate(
                            postKlines, pc.getTriggerTime(), DateTimeUtil.nowUtc());
                    if (calculated.isEmpty()) {
                        String status = isPastBackfillDeadline(pc.getTriggerTime())
                                ? "DATA_UNAVAILABLE" : "WAITING_DATA";
                        pgvectorClient.updateStatus(pc.getCaseId(), status,
                                "后市分钟窗口缺失、重复、未收盘或价格无效");
                        if ("DATA_UNAVAILABLE".equals(status)) failedCount++;
                        continue;
                    }
                    CaseOutcome outcome = calculated.orElseThrow();
                    boolean updated = pgvectorClient.completeOutcome(pc.getCaseId(), outcome);
                    if (updated) {
                        successCount++;
                        log.info("案例回标成功: caseId={}, return30m={}, return2h={}, maxDD30m={}, maxDD2h={}",
                                pc.getCaseId(), outcome.return30m(), outcome.return2h(),
                                outcome.maxDrawdown30m(), outcome.maxDrawdown2h());
                    } else {
                        log.info("案例回标未写入，当前状态已不满足待处理前置条件或案例已不存在: caseId={}", pc.getCaseId());
                    }

                } catch (DataAccessException storageFailure) {
                    // 写入结果未知时不能再把该案例写为计算失败；交给任务协调器记录失败并在后续周期重读。
                    throw storageFailure;
                } catch (Exception e) {
                    failedCount++;
                    String errorMsg = "后市数据无法完成案例回标计算";
                    log.error("案例计算回标错误: caseId={}, reason={}", pc.getCaseId(), e.getClass().getSimpleName());
                    pgvectorClient.updateStatus(pc.getCaseId(), "FAILED", errorMsg);
                }
            }

            log.info("案例定时回标任务阶段性完成。成功数量={}, 失败数量={}", successCount, failedCount);

        } catch (RuntimeException e) {
            log.error("定时案例回标任务未完成: reason={}", e.getClass().getSimpleName());
            throw e;
        }
    }

    /**
     * 判断案例库功能在配置上是否被完整启用。
     */
    private boolean isCaseLibEnabled() {
        return cognitionProperties.isEnabled() &&
                cognitionProperties.getCaselib() != null &&
                cognitionProperties.getCaselib().isEnabled();
    }

    private boolean isPastBackfillDeadline(LocalDateTime triggerTime) {
        return triggerTime != null && DateTimeUtil.nowUtc().isAfter(triggerTime.plusHours(24));
    }
}
