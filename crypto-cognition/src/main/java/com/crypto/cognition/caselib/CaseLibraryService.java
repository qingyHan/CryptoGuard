package com.crypto.cognition.caselib;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 历史案例库核心业务实现服务 (CaseLibraryService)。
 * <p>
 * 该服务实现了 {@link CaseLibrarySource} 接口，作为特征库与推理图谱的桥梁。
 * 主要职责包括：
 * 1. 实时相似案例检索召回：计算当前事件的 30 维技术表征，持久化待回标事件，并从 pgvector
 *    在同一表征摘要下按 L2 距离召回 Top-K 历史案例；
 * 2. 后台定时回标：异步拉取已发生 2 小时以上的 pending 案例，通过 {@link KlineSource} 查询其后市的 K 线序列，精准计算 30 分钟和 2 小时区间的价格收益率与最大回撤（Max Drawdown），并将状态回填为 COMPLETED/FAILED。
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
     * 根据触发事件召回与其模式最接近的 K 个历史案例，并在后台开启该事件的 PENDING 归档。
     *
     * @param trigger 触发事件
     * @param k       召回的最大案例数量
     * @return 历史相似案例结构列表，若关闭或无匹配数据则返回空列表
     */
    @Override
    public List<Map<String, Object>> recallTop(MarketEvent trigger, int k) {
        // 1. 严格检查模块开关
        if (!isCaseLibEnabled()) {
            log.warn("案例库检索功能已关闭，跳过召回。");
            return Collections.emptyList();
        }

        if (trigger == null) {
            log.warn("输入的触发事件 trigger 为 null，无法进行特征检索。");
            return Collections.emptyList();
        }

        try {
            log.info("开始检索相似历史案例: eventId={}, symbol={}, triggerTime={}",
                    trigger.getEventId(), trigger.getSymbol(), trigger.getTriggerTime());

            // 2. 抓取触发时刻前 60 分钟的历史 K 线并计算 30 维特征向量
            double[] featureVector = vectorizeTrigger(trigger);

            // 3. 建档与 resolve 自动索引共用同一 caseId；任一路径已建档时都不得重复 INSERT
            boolean saveSuccess = pgvectorClient.exists(trigger.getEventId())
                    || savePendingRecord(trigger, featureVector);
            if (!saveSuccess) {
                log.error("将当前触发案例持久化至 pgvector 失败: caseId={}", trigger.getEventId());
            }

            // 4. 使用同一表征摘要下的 L2 距离召回已完成回标的历史案例
            List<CaseRecord> similarRecords = pgvectorClient.findSimilar(featureVector, k);
            List<Map<String, Object>> resultList = new ArrayList<>();
            for (CaseRecord r : similarRecords) {
                Map<String, Object> map = new HashMap<>();
                map.put("case_id", r.getCaseId());
                map.put("symbol", r.getSymbol());
                map.put("trigger_time", r.getTriggerTime().toString());
                map.put("event_type", r.getEventType());
                map.put("message", r.getMessage());
                map.put("similarity", r.getSimilarity());
                map.put("post_return_30m", r.getPostReturn30m());
                map.put("post_return_2h", r.getPostReturn2h());
                map.put("max_drawdown_30m", r.getMaxDrawdown30m());
                map.put("max_drawdown_2h", r.getMaxDrawdown2h());
                resultList.add(map);
            }

            log.info("相似案例召回成功: caseId={}, 召回数量={}", trigger.getEventId(), resultList.size());
            return resultList;

        } catch (Exception e) {
            log.error("召回相似案例时发生非预期异常: triggerId={}, error={}", trigger.getEventId(), e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /**
     * 独立索引入口：把事件向量化后以 PENDING 状态入库，不做召回。
     * <p>
     * 供告警解决（RESOLVED）等自动归档路径调用，解决"从未被问过 Why 的告警永远进不了案例库"
     * 的冷启动缺口。与 {@link #recallTop} 的建档口径一致（前 60 分钟 K 线 → 30 维向量 → PENDING，
     * 由既有回标调度补 outcome）；通过 {@code exists} 预检实现跨路径静默幂等。
     * </p>
     *
     * @return 已存在或写入成功返回 true；关闭/入参非法/写入失败返回 false
     */
    public boolean indexEvent(MarketEvent trigger) {
        if (!isCaseLibEnabled()) {
            return false;
        }
        if (trigger == null || trigger.getEventId() == null || trigger.getEventId().isBlank()
                || trigger.getTriggerTime() == null) {
            log.warn("indexEvent 入参不完整，跳过案例索引。");
            return false;
        }
        try {
            if (pgvectorClient.exists(trigger.getEventId())) {
                log.debug("案例已存在，跳过重复索引: caseId={}", trigger.getEventId());
                return true;
            }
            return savePendingRecord(trigger, vectorizeTrigger(trigger));
        } catch (Exception e) {
            log.error("自动索引案例失败: caseId={}, error={}", trigger.getEventId(), e.getMessage(), e);
            return false;
        }
    }

    private double[] vectorizeTrigger(MarketEvent trigger) {
        List<KlineData> klines = klineSource.windowAround(trigger, 60, 0);
        if (klines == null || klines.isEmpty()) {
            log.warn("未抓取到触发前历史 K 线，案例不会写入伪造的默认向量。eventId={}", trigger.getEventId());
        }
        return featureVectorizer.vectorize(klines);
    }

    private boolean savePendingRecord(MarketEvent trigger, double[] featureVector) {
        CaseRecord record = CaseRecord.builder()
                .caseId(trigger.getEventId())
                .symbol(trigger.getSymbol())
                .triggerTime(trigger.getTriggerTime())
                .eventType(trigger.getEventType())
                .message(trigger.getMessage())
                .featureVector(featureVector)
                .status("PENDING")
                .build();
        return pgvectorClient.save(record);
    }

    /**
     * 定时后台回标调度任务。
     * 每隔 5 分钟扫描一次发生时间超过 2 小时且仍为 PENDING 状态的案例，
     * 获取后市 2 小时内完整的 1m K 线数据，统一计算 30m/2h 的收益与最大回撤并回填，
     * 避免了冗余网络开销，一笔事务内高效完成。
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
            LocalDateTime cutoffTime = DateTimeUtil.nowUtc().minusHours(2);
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

                // 2. 抓取事件发生后 2 小时 (120 分钟) 的后市行情数据 (注意：beforeMinutes = 0, afterMinutes = 120)
                List<KlineData> postKlines = klineSource.windowAround(dummyTrigger, 0, 120);

                if (postKlines == null || postKlines.isEmpty()) {
                    String status = isPastBackfillDeadline(pc.getTriggerTime())
                            ? "DATA_UNAVAILABLE" : "WAITING_DATA";
                    String errorMsg = "后市 K 线窗口尚未完整或数据源暂不可用";
                    log.warn("案例回标未完成: caseId={}, symbol={}, status={}",
                            pc.getCaseId(), pc.getSymbol(), status);
                    pgvectorClient.updateStatus(pc.getCaseId(), status, null, null, null, null, errorMsg);
                    if ("DATA_UNAVAILABLE".equals(status)) {
                        failedCount++;
                    }
                    continue;
                }

                // 确保 K 线按开盘时间升序排序
                postKlines.sort(Comparator.comparing(KlineData::getOpenTime));

                // 3. 计算多维度价格指标与回撤率
                Double return30m = null;
                Double return2h = null;
                Double maxDrawdown30m = null;
                Double maxDrawdown2h = null;

                try {
                    // 起始基准价格：以后市第一根 K 线的 Open 价格为准
                    BigDecimal startPriceDecimal = postKlines.get(0).getOpen();
                    if (startPriceDecimal == null || startPriceDecimal.compareTo(BigDecimal.ZERO) <= 0) {
                        // 回退使用 Close 价格
                        startPriceDecimal = postKlines.get(0).getClose();
                    }

                    if (startPriceDecimal == null || startPriceDecimal.compareTo(BigDecimal.ZERO) <= 0) {
                        throw new IllegalArgumentException("起始价格无效，无法计算百分比变化");
                    }

                    double startPrice = startPriceDecimal.doubleValue();

                    LocalDateTime triggerTime = pc.getTriggerTime();
                    LocalDateTime limit30m = triggerTime.plusMinutes(30);
                    LocalDateTime limit2h = triggerTime.plusHours(2);

                    double peak30m = startPrice;
                    double maxDD30mVal = 0.0;
                    KlineData lastKline30m = null;

                    double peak2h = startPrice;
                    double maxDD2hVal = 0.0;
                    KlineData lastKline2h = null;

                    for (KlineData k : postKlines) {
                        if (k == null || k.getCloseTime() == null || k.getClose() == null
                                || k.getClose().signum() <= 0) {
                            continue;
                        }
                        LocalDateTime kTime = k.getCloseTime();
                        if (kTime.isBefore(triggerTime) || kTime.isAfter(limit2h)) {
                            continue;
                        }
                        double high = k.getHigh() != null ? k.getHigh().doubleValue() : k.getClose().doubleValue();
                        double low = k.getLow() != null ? k.getLow().doubleValue() : k.getClose().doubleValue();
                        double close = k.getClose().doubleValue();

                        // 30 分钟区间累计统计；结算收益只接受精确的 30 分钟收盘点。
                        if (!kTime.isAfter(limit30m)) {
                            if (high > peak30m) {
                                peak30m = high;
                            }
                            double dd = (peak30m - low) / peak30m;
                            if (dd > maxDD30mVal) {
                                maxDD30mVal = dd;
                            }
                            if (kTime.isEqual(limit30m)) {
                                lastKline30m = k;
                            }
                        }

                        // 2 小时区间累计统计；结算收益只接受精确的 2 小时收盘点。
                        if (!kTime.isAfter(limit2h)) {
                            if (high > peak2h) {
                                peak2h = high;
                            }
                            double dd = (peak2h - low) / peak2h;
                            if (dd > maxDD2hVal) {
                                maxDD2hVal = dd;
                            }
                            if (kTime.isEqual(limit2h)) {
                                lastKline2h = k;
                            }
                        }
                    }

                    // 计算收益率 (Close - Start) / Start
                    if (lastKline30m != null) {
                        return30m = (lastKline30m.getClose().doubleValue() - startPrice) / startPrice;
                        maxDrawdown30m = maxDD30mVal;
                    }
                    if (lastKline2h != null) {
                        return2h = (lastKline2h.getClose().doubleValue() - startPrice) / startPrice;
                        maxDrawdown2h = maxDD2hVal;
                    }

                    if (lastKline30m == null || lastKline2h == null) {
                        String status = isPastBackfillDeadline(pc.getTriggerTime())
                                ? "DATA_UNAVAILABLE" : "WAITING_DATA";
                        String errorMsg = "后市 30 分钟或 2 小时精确结算点缺失";
                        pgvectorClient.updateStatus(pc.getCaseId(), status, null, null, null, null, errorMsg);
                        if ("DATA_UNAVAILABLE".equals(status)) {
                            failedCount++;
                        }
                        continue;
                    }

                    // 4. 将计算出的指标数据更新回 PostgreSQL (状态切为 COMPLETED)
                    boolean updateSuccess = pgvectorClient.updateStatus(
                            pc.getCaseId(),
                            "COMPLETED",
                            return30m,
                            return2h,
                            maxDrawdown30m,
                            maxDrawdown2h,
                            null
                    );

                    if (updateSuccess) {
                        successCount++;
                        log.info("案例回标成功: caseId={}, return30m={}, return2h={}, maxDD30m={}, maxDD2h={}",
                                pc.getCaseId(), return30m, return2h, maxDrawdown30m, maxDrawdown2h);
                    } else {
                        failedCount++;
                        log.error("持久化回标指标到 pgvector 数据库失败: caseId={}", pc.getCaseId());
                    }

                } catch (Exception e) {
                    failedCount++;
                    String errorMsg = "回标计算过程中抛出异常: " + e.getMessage();
                    log.error("案例计算回标错误: caseId={}, error={}", pc.getCaseId(), e.getMessage(), e);
                    pgvectorClient.updateStatus(pc.getCaseId(), "FAILED", null, null, null, null, errorMsg);
                }
            }

            log.info("案例定时回标任务阶段性完成。成功数量={}, 失败数量={}", successCount, failedCount);

        } catch (Exception e) {
            log.error("定时案例回标调度任务遇到全局严重故障: error={}", e.getMessage(), e);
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
