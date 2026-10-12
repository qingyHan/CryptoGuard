package com.crypto.cognition.evidence.source;

import com.crypto.cognition.evidence.model.MarketEvent;

import java.util.List;
import java.util.Map;

/**
 * 历史相似案例库的 SPI 接口。
 * <p>
 * 用于通过高维特征向量化或统计模式，从 Case Library 检索并召回与当前触发事件最相似的 K 个历史行情片段。
 * </p>
 */
public interface CaseLibrarySource {

    /**
     * 根据触发事件召回与其模式最接近的 K 个历史案例。
     *
     * @param trigger 触发事件
     * @param k       召回的最大案例数量
     * @return 历史相似案例结构列表，若无匹配数据则返回空列表
     * @throws IllegalStateException 来源关闭或不可用；调用方不得将其解释成零匹配
     */
    List<Map<String, Object>> recallTop(MarketEvent trigger, int k);
}
