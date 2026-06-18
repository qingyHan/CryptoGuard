package com.crypto.api.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.Map;

/**
 * 预警归因服务 — 在高优预警落库后异步生成 legacy LLM 归因解释。
 *
 * <p>事件触发式（非 Chat Bot）：仅对 HIGH/CRITICAL 预警自动生成归因，
 * 结果写回 alert metadata 的 {@code explanation} 字段。</p>
 *
 * <p>P3 后该路径明确为非 Agent legacy 路径；Agent 推理仍由 Python sidecar
 * 单一拥有。Java legacy LLM 默认关闭，如果未显式启用或未配置，本服务安全降级为 no-op。</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class AlertExplanationService {

    private static final String SYSTEM_PROMPT =
            "你是一个加密货币市场分析师。根据以下预警数据，用简洁的中文生成三段式归因：\n" +
            "1. 【事件概述】一句话描述发生了什么\n" +
            "2. 【可能原因】列出 2-3 个最可能的市场原因\n" +
            "3. 【操作建议】给出 1-2 条具体操作建议\n" +
            "总字数控制在 200 字以内。";

    private final LlmClient llmClient;
    private final AlertService alertService;

    public AlertExplanationService(LlmClient llmClient, AlertService alertService) {
        this.llmClient = llmClient;
        this.alertService = alertService;
    }

    /**
     * 判断归因服务是否可用。
     */
    public boolean isEnabled() {
        return llmClient.isEnabled();
    }

    /**
     * 异步为指定预警生成归因解释。
     *
     * @param alertId  预警 ID
     * @param type     预警类型（如 PRICE_SPIKE, ARBITRAGE_OPPORTUNITY 等）
     * @param metadata 预警元数据
     */
    @Async
    public void generateExplanationAsync(Long alertId, String type, Map<String, Object> metadata) {
        if (!llmClient.isEnabled()) {
            log.debug("LLM 未配置，跳过预警 {} 的归因生成", alertId);
            return;
        }

        try {
            String userPrompt = buildUserPrompt(type, metadata);
            String explanation = llmClient.chatCompletion(SYSTEM_PROMPT, userPrompt);

            if (explanation != null && !explanation.isBlank()) {
                alertService.updateAlertExplanation(alertId, explanation);
                log.info("预警 {} 归因生成成功，长度 {} 字符", alertId, explanation.length());
            } else {
                log.debug("预警 {} 归因生成返回空结果", alertId);
            }
        } catch (Exception e) {
            log.warn("预警 {} 归因生成失败: {}", alertId, e.getMessage());
        }
    }

    private String buildUserPrompt(String type, Map<String, Object> metadata) {
        StringBuilder sb = new StringBuilder();
        sb.append("预警类型: ").append(type).append("\n");
        if (metadata != null) {
            metadata.forEach((key, value) -> {
                if (value != null && !"explanation".equals(key)) {
                    sb.append(key).append(": ").append(value).append("\n");
                }
            });
        }
        return sb.toString();
    }
}
