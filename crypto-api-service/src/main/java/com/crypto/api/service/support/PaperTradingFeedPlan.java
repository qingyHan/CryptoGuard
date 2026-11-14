package com.crypto.api.service.support;

import com.crypto.api.dto.PaperTradingBarRequest;

import java.util.List;

/** 行情读取和信号计算的结果，尚未推进或锁定账户。 */
public record PaperTradingFeedPlan(List<Bar> bars, PaperTradingFeedProgress progress) {
    public PaperTradingFeedPlan {
        bars = List.copyOf(bars);
    }

    public record Bar(PaperTradingBarRequest input, boolean recovery) { }
}
