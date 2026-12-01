package com.crypto.api.service;

import com.crypto.api.entity.AlertRecordPO;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.evidence.model.DataProvenance;
import com.crypto.cognition.evidence.model.MarketEvent;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.concurrent.Executor;

/**
 * 告警解决后异步归档进 pgvector 案例库。
 *
 * <p>解决案例库冷启动：此前只有被问过 Why 的告警才会入库（recallTop 顺带建档），
 * 从未触发召回的告警永远进不了库。现在 RESOLVED 即归档，由既有回标调度补 outcome。</p>
 *
 * <p>边界：索引是尽力而为的旁路——任何失败只记日志，<b>绝不影响解除告警主流程</b>；
 * caseId 复用 alertId（与 Why 召回同源），配合 exists 预检实现跨路径幂等。</p>
 */
@Slf4j
@Service
public class AlertCaseIndexService {

    private final CaseLibraryService caseLibraryService;
    private final Executor caseIndexExecutor;
    private final ObjectMapper objectMapper;
    private final boolean enabled;

    public AlertCaseIndexService(CaseLibraryService caseLibraryService,
            @Qualifier("caseIndexExecutor") Executor caseIndexExecutor,
            ObjectMapper objectMapper,
            @Value("${crypto.alerts.case-index.enabled:true}") boolean enabled) {
        this.caseLibraryService = caseLibraryService;
        this.caseIndexExecutor = caseIndexExecutor;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
    }

    public void indexResolvedAlertAsync(AlertRecordPO alert) {
        if (!enabled || alert == null) {
            return;
        }
        MarketEvent trigger = toMarketEvent(alert);
        if (trigger == null) {
            return;
        }
        try {
            caseIndexExecutor.execute(() -> {
                try {
                    boolean indexed = caseLibraryService.indexEvent(trigger);
                    if (!indexed) {
                        log.info("告警案例自动索引未完成（库关闭/数据不足/写入失败）: caseId={}", trigger.getEventId());
                    }
                } catch (Exception e) {
                    log.warn("告警案例自动索引失败: caseId={}, reason={}",
                            trigger.getEventId(), e.getClass().getSimpleName());
                }
            });
        } catch (Exception e) {
            // 线程池拒绝等——同样不影响主流程
            log.warn("提交告警案例索引任务失败: alertId={}, reason={}",
                    alert.getAlertId(), e.getClass().getSimpleName());
        }
    }

    private MarketEvent toMarketEvent(AlertRecordPO alert) {
        String eventId = alert.getAlertId() != null && !alert.getAlertId().isBlank()
                ? alert.getAlertId()
                : (alert.getId() == null ? null : "alert-" + alert.getId());
        if (eventId == null || alert.getTriggerTime() == null) {
            return null;
        }
        String payloadJson = null;
        try {
            payloadJson = alert.getMetadata() == null ? null : objectMapper.writeValueAsString(alert.getMetadata());
        } catch (Exception e) {
            log.debug("告警 metadata 序列化失败，payloadJson 置空: {}", e.getClass().getSimpleName());
        }
        return MarketEvent.builder()
                .eventId(eventId)
                .eventType(alert.getAlertType() == null ? "ALERT" : alert.getAlertType().name())
                .symbol(alert.getSymbol())
                .triggerTime(alert.getTriggerTime())
                .message(alert.getMessage())
                .payloadJson(payloadJson)
                .provenance(DataProvenance.DERIVED)
                .build();
    }
}
