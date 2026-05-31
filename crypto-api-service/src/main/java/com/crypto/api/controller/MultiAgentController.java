package com.crypto.api.controller;

import com.crypto.api.cognition.sidecar.CognitionRouter;
import com.crypto.api.cognition.sidecar.CognitionRouter.RouteResult;
import com.crypto.api.dto.ApiResponse;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 多智能体联邦协同控制器 (MultiAgentController)。
 * <p>
 * 为 ChatWorkspace 提供一站式多智能体协同会商 REST API 接口。
 * </p>
 * <p>
 * <b>[3.1.0] Java agent 退役：</b>原 Java 本地虚拟线程联邦实现（{@code CoordinatingAgent}）已删除，
 * 全部多智能体协同推理统一经 {@link CognitionRouter} 转发到 Python FastAPI Sidecar。
 * Python 不可用 / 熔断时直接返回 503，不再保留 Java 兜底实现。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/v2/cognition/agent")
public class MultiAgentController {

    private static final String PY_PATH = "/api/v1/cognition/agent/federate";

    private final CognitionRouter cognitionRouter;

    @Autowired
    public MultiAgentController(CognitionRouter cognitionRouter) {
        this.cognitionRouter = cognitionRouter;
    }

    /**
     * 启动多智能体联邦协同会商端点（Python Sidecar 专属）。
     *
     * @param request 联邦协同会商请求参数包
     * @return 携带联邦决策报告的统一 API 响应
     */
    @PostMapping("/federate")
    public ApiResponse<FederatedAgentResponse> federate(
            @RequestBody FederatedAgentRequest request) {
        log.info("收到联邦智能体协同会商请求: userId={}, symbol={}, positionSize={}",
                request.getUserId(), request.getSymbol(), request.getPositionSize());

        if (request.getSymbol() == null || request.getSymbol().trim().isEmpty()) {
            return ApiResponse.error(400, "交易对参数 symbol 不能为空");
        }
        if (request.getQuery() == null || request.getQuery().trim().isEmpty()) {
            return ApiResponse.error(400, "会商请求问题 query 不能为空");
        }

        // 构造 Python 端 payload（与 FastAPI 端约定的 snake/camel-case 兼容）
        Map<String, Object> payload = new HashMap<>(4);
        payload.put("userId", request.getUserId());
        payload.put("symbol", request.getSymbol());
        payload.put("query", request.getQuery());
        payload.put("positionSize", request.getPositionSize());

        // 统一经 Router 转发到 Python Sidecar；Java 兜底已退役，故不提供 javaFallback
        RouteResult<FederatedAgentResponse> result = cognitionRouter.routePost(
                PY_PATH,
                payload,
                FederatedAgentResponse.class,
                null
        );

        if (result.isFailed() || result.getValue() == null) {
            log.error("多智能体联邦协同失败（Python Sidecar 不可用 / 熔断）: {}", result.getError());
            return ApiResponse.error(503, "多智能体协同服务暂不可用，请稍后重试");
        }

        log.info("多智能体联邦协同由 Python Sidecar 服务完成");
        return ApiResponse.success(result.getValue());
    }

    /**
     * 联邦协同会商请求 DTO。
     */
    @Data
    public static class FederatedAgentRequest {
        /** 用户唯一追踪标识 */
        private long userId;

        /** 交易对名称，如 "BTC_USDT" */
        private String symbol;

        /** 会商的核心意图或用户指令，如 "市场大跌，网格是否安全？" */
        private String query;

        /** 策略当前运行的名义仓位本金价值 (USDT) */
        private double positionSize;
    }

    /**
     * 联邦协同会商响应 DTO（与 Python Sidecar 返回结构对齐）。
     */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class FederatedAgentResponse {
        private String symbol;
        private String marketTrend;
        private double confidence;
        private double currentExposure;
        private double valueAtRisk5Pct;
        private double maxHistoricalDrawdown;
        private String riskVerdict;
        private String actionType;
        private String signature;
        private long timestamp;
        private String consolidatedAnalysisMarkdown;
    }
}
