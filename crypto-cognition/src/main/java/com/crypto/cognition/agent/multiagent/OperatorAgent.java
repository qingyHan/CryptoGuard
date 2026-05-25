package com.crypto.cognition.agent.multiagent;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * 操作控制智能体 (OperatorAgent)。
 * <p>
 * 负责安全地产生针对量化策略的防御性操作建议（如“减轻敞口”、“防抖调宽”或“网格熔断”）。
 * 每个操作建议包都会被打上唯一的、防伪造的 SHA-256 二次安全签名哈希，以保证在进入执行通道前，必须经过用户显式授权。
 * 在 Java + Python 混合架构下，该智能体作为确定性安全签发单元，不再发起大模型调用。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Component
@Deprecated(since = "3.0.0") // Python sidecar migration — see plandoc/ADR-002
public class OperatorAgent {

    private static final String SALT = "CRYPTO_COGNITION_SECURE_SALT_2026";

    public OperatorAgent() {
        // 无参构造函数，Java 侧无需大模型网关依赖
    }

    /**
     * 根据当前风控状况，制定推荐的策略防御操作，并签发安全证书。
     *
     * @param userId                 用户 ID
     * @param symbol                 标的资产对名称
     * @param riskVerdict            风险评级 ("LOW", "MEDIUM", "HIGH", "CRITICAL")
     * @param maxHistoricalDrawdown  历史最大价格回撤比例
     * @return 携带不可伪造数字签名的操作建议包
     */
    public OperatorResponse analyzeAction(long userId, String symbol, String riskVerdict, double maxHistoricalDrawdown) {
        log.info("OperatorAgent 开始推演安全执行决策: userId={}, symbol={}, riskVerdict={}", userId, symbol, riskVerdict);

        long timestamp = System.currentTimeMillis();

        // 1. 基于确定性风控规则库确定基础操作建议
        String actionType;
        String actionName;
        if ("CRITICAL".equalsIgnoreCase(riskVerdict)) {
            actionType = "GRID_MELTDOWN";
            actionName = "网格紧急熔断 (强制离场)";
        } else if ("HIGH".equalsIgnoreCase(riskVerdict)) {
            actionType = "MITIGATE_EXPOSURE";
            actionName = "主动减轻风险敞口 (平仓50%)";
        } else if ("MEDIUM".equalsIgnoreCase(riskVerdict)) {
            actionType = "WIDEN_GRID_INTERVAL";
            actionName = "策略防抖调宽 (网格区间扩大 1.5 倍)";
        } else {
            actionType = "NO_ACTION";
            actionName = "暂无防御性动作建议 (继续观察)";
        }

        // 2. 生成抗伪造安全签名哈希: SHA-256(actionType + userId + timestamp + SALT)
        String signature = computeSignature(actionType, userId, timestamp);

        // 3. 生成确定性安全操作指南（免除大模型调用）
        String secureExplanation = String.format(
                "### 🛡️ 操作动作建议与二次验证说明\n" +
                "**建议动作**：`%s`\n\n" +
                "**决策依据**：\n" +
                "- 当前系统风险定级为 `%s`，历史极端回撤达到 %.2f%%。\n" +
                "- 建议调宽网格安全边际或立即执行安全离场，以避免遭遇高频行情插针导致仓位爆破。\n\n" +
                "**安全签名校验信息**：\n" +
                "- **签名哈希 (SHA-256)**: `%s`\n" +
                "- **操作时间戳**: `%d`\n" +
                "*请点击确认执行，系统将安全校验哈希并向网格引擎派发指令。*",
                actionName, riskVerdict, maxHistoricalDrawdown * 100.0, signature, timestamp);

        return OperatorResponse.builder()
                .actionType(actionType)
                .signature(signature)
                .timestamp(timestamp)
                .explanationMarkdown(secureExplanation)
                .build();
    }

    /**
     * 计算 SHA-256 签名哈希。
     */
    private String computeSignature(String actionType, long userId, long timestamp) {
        String message = actionType + userId + timestamp + SALT;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(message.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            return hexString.toString();
        } catch (NoSuchAlgorithmException e) {
            log.error("SHA-256 算法不支持", e);
            throw new IllegalStateException("无法进行安全哈希签名", e);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OperatorResponse {
        private String actionType;
        private String signature;
        private long timestamp;
        private String explanationMarkdown;
    }
}
