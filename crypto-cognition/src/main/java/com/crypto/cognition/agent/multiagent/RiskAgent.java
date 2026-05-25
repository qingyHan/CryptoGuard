package com.crypto.cognition.agent.multiagent;

import com.crypto.cognition.caselib.PgvectorClient;
import com.crypto.cognition.caselib.model.CaseRecord;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 风险控制智能体 (RiskAgent)。
 * <p>
 * 负责拉取用户的运行持仓与策略参数，从 pgvector 案例库中召回最坏历史场景，
 * 计算极端最大回撤（Max Drawdown）与 5% 极值尾部风险暴露 (Value-at-Risk, VaR)。
 * 在 Java + Python 混合架构下，该智能体作为确定性计算单元，不再发起大模型调用，
 * 而是收集风险上下文并在 Java 侧产生保底的诊断说明。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Component
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class RiskAgent {

    private final PgvectorClient pgvectorClient;

    @Autowired
    public RiskAgent(PgvectorClient pgvectorClient) {
        this.pgvectorClient = pgvectorClient;
    }

    /**
     * 执行持仓极端尾部风险评估。
     *
     * @param userId        用户 ID
     * @param symbol        交易对名称，如 "BTC_USDT"
     * @param positionSize  当前仓位大小 (例如名义本金 USDT)
     * @return 风险评估响应包
     */
    public RiskResponse analyzeRisk(long userId, String symbol, double positionSize) {
        log.info("RiskAgent 启动风险评估: userId={}, symbol={}, positionSize={}", userId, symbol, positionSize);

        // 1. 基于全零或缺省特征向量，从案例库召回与该 symbol 相关的历史相似案例 (最多 50 个)
        double[] dummyQueryVector = new double[30];
        List<CaseRecord> records = pgvectorClient.findSimilar(dummyQueryVector, 50);

        // 过滤出该 symbol 的案例，如果为空，则使用所有召回案例
        List<CaseRecord> symbolRecords = records.stream()
                .filter(r -> r.getSymbol().equalsIgnoreCase(symbol))
                .collect(Collectors.toList());
        if (symbolRecords.isEmpty()) {
            symbolRecords = records;
        }

        double maxDrawdown = 0.0;
        double valueAtRisk5Pct = -0.05; // 缺省 5% 极值 VaR 为 -5%
        List<Double> returnsList = new ArrayList<>();

        if (!symbolRecords.isEmpty()) {
            for (CaseRecord r : symbolRecords) {
                // 计算历史最大回撤
                if (r.getMaxDrawdown30m() != null) {
                    maxDrawdown = Math.max(maxDrawdown, r.getMaxDrawdown30m());
                }
                if (r.getMaxDrawdown2h() != null) {
                    maxDrawdown = Math.max(maxDrawdown, r.getMaxDrawdown2h());
                }

                // 收集收益率以进行 VaR 计算
                if (r.getPostReturn30m() != null) {
                    returnsList.add(r.getPostReturn30m());
                }
            }

            // 计算 5% 极值 VaR (即最差的 5% 分位数)
            if (!returnsList.isEmpty()) {
                Collections.sort(returnsList);
                int varIndex = (int) Math.ceil(returnsList.size() * 0.05) - 1;
                if (varIndex < 0) {
                    varIndex = 0;
                }
                valueAtRisk5Pct = returnsList.get(varIndex);
            }
        }

        // 计算当前名义风险暴露额度 (VaR 暴露额)
        double currentExposure = positionSize * Math.abs(valueAtRisk5Pct);

        // 评定风险等级
        String riskVerdict = "LOW";
        if (Math.abs(valueAtRisk5Pct) > 0.15 || maxDrawdown > 0.25) {
            riskVerdict = "CRITICAL";
        } else if (Math.abs(valueAtRisk5Pct) > 0.08 || maxDrawdown > 0.15) {
            riskVerdict = "HIGH";
        } else if (Math.abs(valueAtRisk5Pct) > 0.03 || maxDrawdown > 0.08) {
            riskVerdict = "MEDIUM";
        }

        // 2. 产生确定性风险分析报告（免除大模型调用）
        String deterministicMarkdown = String.format(
                "### 🛡️ 风险控制诊断说明\n当前检测到该标的历史最大波动状况，30m 5%% 极值 VaR 为 %.2f%%，最大回撤达 %.2f%%。\n" +
                "**风控建议**：\n- 风险评级处于 **%s** 状态。\n- 建议启动主动性风控，对策略仓位设置 %.2f%% 比例的硬熔断保护阈值。",
                valueAtRisk5Pct * 100.0, maxDrawdown * 100.0, riskVerdict, maxDrawdown * 100.0);

        return RiskResponse.builder()
                .currentExposure(currentExposure)
                .valueAtRisk5Pct(valueAtRisk5Pct)
                .maxHistoricalDrawdown(maxDrawdown)
                .riskVerdict(riskVerdict)
                .riskAnalysisMarkdown(deterministicMarkdown)
                .similarCases(symbolRecords)
                .build();
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RiskResponse {
        private double currentExposure;
        private double valueAtRisk5Pct;
        private double maxHistoricalDrawdown;
        private String riskVerdict;
        private String riskAnalysisMarkdown;
        private List<CaseRecord> similarCases;
    }
}
