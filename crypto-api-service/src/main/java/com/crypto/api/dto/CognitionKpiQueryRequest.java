package com.crypto.api.dto;

/**
 * 认知 KPI 查询范围。
 *
 * <p>将模拟盘与决策质量的过滤维度分组，避免控制器向聚合服务传递持续增长的字符串参数列表。</p>
 */
public record CognitionKpiQueryRequest(
        String symbol,
        PaperTradingFilters paperTrading,
        DecisionQualityFilters decisionQuality) {

    public CognitionKpiQueryRequest {
        paperTrading = paperTrading == null ? PaperTradingFilters.empty() : paperTrading;
        decisionQuality = decisionQuality == null ? DecisionQualityFilters.empty() : decisionQuality;
    }

    public static CognitionKpiQueryRequest empty() {
        return new CognitionKpiQueryRequest(null, null, null);
    }

    public record PaperTradingFilters(
            String feedMode,
            String signalSource,
            String strategyType,
            String interval,
            String accountId) {

        public static PaperTradingFilters empty() {
            return new PaperTradingFilters(null, null, null, null, null);
        }
    }

    public record DecisionQualityFilters(
            String outcomeHorizonMinutes,
            String lookbackHours,
            String windowAnchor,
            String signalSource,
            String strategyType,
            String interval,
            String accountId) {

        public static DecisionQualityFilters empty() {
            return new DecisionQualityFilters(null, null, null, null, null, null, null);
        }
    }
}
