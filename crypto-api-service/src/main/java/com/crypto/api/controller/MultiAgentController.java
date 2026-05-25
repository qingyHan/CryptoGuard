package com.crypto.api.controller;

import com.crypto.api.cognition.sidecar.CognitionRouter;
import com.crypto.api.cognition.sidecar.CognitionRouter.RouteResult;
import com.crypto.api.dto.ApiResponse;
import com.crypto.cognition.agent.multiagent.CoordinatingAgent;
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
 * 路由策略：经 {@link CognitionRouter} 统一转发到 Python FastAPI Sidecar，
 * 失败 / 熔断时由本地 {@link CoordinatingAgent} 虚拟线程联邦协同兜底。
 * </p>
 * <p>
 * 关键依赖：
 * <ul>
 *   <li>{@code CognitionRouter} —— 统一熔断 + 路由策略入口（{@code cognition.py.*}）</li>
 *   <li>{@code CoordinatingAgent} —— Java 本地联邦实现，作为 fallback</li>
 * </ul>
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

    private final CoordinatingAgent coordinatingAgent;
    private final CognitionRouter cognitionRouter;

    @Autowired
    public MultiAgentController(
            CoordinatingAgent coordinatingAgent,
            CognitionRouter cognitionRouter) {
        this.coordinatingAgent = coordinatingAgent;
        this.cognitionRouter = cognitionRouter;
    }

    /**
     * 启动多智能体联邦协同会商端点。
     * <p>
     * Sidecar-first → Java fallback；返回结果会在响应体里携带 {@code source}（"py"/"java"）
     * 元信息以便前端区分服务来源（可用于灰度展示与告警）。
     * </p>
     *
     * @param request 联邦协同会商请求参数包
     * @return 携带联邦决策报告的统一 API 响应
     */
    @PostMapping("/federate")
    public ApiResponse<CoordinatingAgent.FederatedAgentResponse> federate(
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

        // 经统一 Router 转发；失败 / 熔断时执行 Java 本地虚拟线程联邦
        RouteResult<CoordinatingAgent.FederatedAgentResponse> result = cognitionRouter.routePost(
                PY_PATH,
                payload,
                CoordinatingAgent.FederatedAgentResponse.class,
                () -> coordinatingAgent.federate(
                        request.getUserId(),
                        request.getSymbol(),
                        request.getQuery(),
                        request.getPositionSize())
        );

        if (result.isFailed()) {
            log.error("多智能体联邦协同全部失败: {}", result.getError());
            return ApiResponse.error(500, "多智能体联邦协同处理失败: " + result.getError());
        }

        if (result.isJavaFallback()) {
            log.warn("多智能体联邦协同已降级到 Java 本地实现，原因: {}", result.getFallbackReason());
        } else {
            log.info("多智能体联邦协同由 Python Sidecar 服务完成");
        }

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
}
