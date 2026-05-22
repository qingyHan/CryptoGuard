package com.crypto.api.cognition.impl;

import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.CaseLibrarySource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 历史相似案例库数据源的 SPI 接口实现类。
 * <p>
 * 该实现类直接委托给 {@link CaseLibraryService} 以避免重复实现，
 * 遵循平台架构设计规范。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Primary
@Service
public class CaseLibrarySourceImpl implements CaseLibrarySource {

    private final CaseLibraryService caseLibraryService;

    public CaseLibrarySourceImpl(CaseLibraryService caseLibraryService) {
        this.caseLibraryService = caseLibraryService;
    }

    /**
     * 根据触发事件召回与其模式最接近的 K 个历史案例。
     *
     * @param trigger 触发事件
     * @param k       召回的最大案例数量
     * @return 历史相似案例结构列表，若发生异常或无数据则返回空列表
     */
    @Override
    public List<Map<String, Object>> recallTop(MarketEvent trigger, int k) {
        if (trigger == null) {
            log.warn("历史案例库召回拦截：触发事件(MarketEvent)为 null");
            return Collections.emptyList();
        }
        log.debug("API层历史案例召回转发：eventId={}, k={}", trigger.getEventId(), k);
        try {
            return caseLibraryService.recallTop(trigger, k);
        } catch (Exception e) {
            log.error("API层转发历史案例召回异常：eventId={}, error={}", trigger.getEventId(), e.getMessage(), e);
            return Collections.emptyList();
        }
    }
}
