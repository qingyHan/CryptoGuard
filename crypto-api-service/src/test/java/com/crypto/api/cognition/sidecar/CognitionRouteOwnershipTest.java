package com.crypto.api.cognition.sidecar;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.crypto.api.cognition.sidecar.CognitionRouteOwnership.Owner.JAVA_FALLBACK;
import static com.crypto.api.cognition.sidecar.CognitionRouteOwnership.Owner.JAVA_ONLY;
import static com.crypto.api.cognition.sidecar.CognitionRouteOwnership.Owner.PYTHON_PRIMARY;
import static org.junit.jupiter.api.Assertions.*;

class CognitionRouteOwnershipTest {

    @Test
    void agentConversationRoutesShouldRemainPythonPrimaryWithoutJavaFallback() {
        List<String> routes = List.of(
                "/api/cognition/chat",
                "/api/cognition/chat/sessions",
                "/api/cognition/chat/sessions/{sessionId}/messages",
                "/api/cognition/chat/sessions/{sessionId}"
        );

        for (String route : routes) {
            CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(route);

            assertEquals(PYTHON_PRIMARY, policy.owner(), route);
            assertFalse(policy.javaFallbackAllowed(), route + " must not route Agent reasoning back to Java");
            assertNotNull(policy.pythonPath(), route + " must declare the Python sidecar route");
            assertTrue(policy.pythonPath().startsWith("/api/cognition/agent"), route);
        }
    }

    @Test
    void everyPublicCognitionRouteShouldHaveAnExplicitOwnershipPolicy() {
        List<String> routes = List.of(
                "/api/cognition/why/{alertId}",
                "/api/cognition/feedback",
                "/api/cognition/kpi",
                "/api/cognition/kpi/event",
                "/api/cognition/chat",
                "/api/cognition/chat/sessions",
                "/api/cognition/chat/sessions/{sessionId}/messages",
                "/api/cognition/chat/sessions/{sessionId}",
                "/api/cognition/cep/compile",
                "/api/cognition/cep/dryrun",
                "/api/cognition/sandbox/replay",
                "/api/cognition/sandbox/share",
                "/api/cognition/sandbox/gallery",
                "/api/cognition/sandbox/gallery/{id}/like",
                "/api/cognition/diagnose",
                "/api/cognition/ops/diagnose",
                "/api/cognition/model/drift-check",
                "/api/cognition/model/retrain",
                "/api/cognition/scaling/suggestions",
                "/api/cognition/dashboard/save",
                "/api/cognition/dashboard/load/{id}",
                "/api/cognition/dashboard/share",
                "/api/cognition/dashboard/share/{shareCode}",
                "/api/cognition/dashboard/gallery",
                "/api/cognition/report/monthly"
        );

        for (String route : routes) {
            assertTrue(CognitionRouteOwnership.find(route).isPresent(), "missing ownership policy: " + route);
        }
    }

    /**
     * 只有"Java 实现自己会先代理到 Python、失败再本地降级"的路由才算 JAVA_FALLBACK。
     * 对应 WhyEngineService / CepRuleCompiler / MonthlyReviewService —— 三者都持有 HttpClient
     * 直连 sidecar（经 SidecarRequestFactory 带内部令牌），Python 不可用时才落到模板或正则实现。
     * <p>
     * {@code /api/cognition/ops/diagnose} 不在此列：OpsCopilotService 只调用 Java LlmGateway，
     * 从不请求 Python，因此它是 JAVA_ONLY，不能声明 pythonPath 假装有 Python 主路径。
     * </p>
     */
    @Test
    void fallbackRoutesShouldDeclarePythonPathAndFallbackReason() {
        List<String> routes = List.of(
                "/api/cognition/why/{alertId}",
                "/api/cognition/cep/compile",
                "/api/cognition/report/monthly"
        );

        for (String route : routes) {
            CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(route);

            assertEquals(JAVA_FALLBACK, policy.owner(), route);
            assertTrue(policy.javaFallbackAllowed(), route);
            assertNotNull(policy.pythonPath(), route);
            assertFalse(policy.fallbackReason().isBlank(), route);
        }
    }

    @Test
    void javaOnlyRoutesShouldNotPretendToHavePythonOwnership() {
        List<String> routes = List.of(
                "/api/cognition/feedback",
                "/api/cognition/kpi",
                "/api/cognition/kpi/event",
                "/api/cognition/cep/dryrun",
                "/api/cognition/ops/diagnose",
                "/api/cognition/model/drift-check",
                "/api/cognition/model/retrain",
                "/api/cognition/scaling/suggestions",
                "/api/cognition/dashboard/save",
                "/api/cognition/dashboard/load/{id}",
                "/api/cognition/dashboard/share",
                "/api/cognition/dashboard/share/{shareCode}",
                "/api/cognition/dashboard/gallery"
        );

        for (String route : routes) {
            CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(route);

            assertEquals(JAVA_ONLY, policy.owner(), route);
            assertNull(policy.pythonPath(), route);
            assertFalse(policy.javaFallbackAllowed(), route);
        }
    }

    @Test
    void pythonPrimaryPathsShouldExpandPathVariables() {
        CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(
                "/api/cognition/chat/sessions/{sessionId}/messages");

        String expanded = policy.pythonPath(Map.of("sessionId", "session-123"));

        assertEquals("/api/cognition/agent/sessions/session-123/messages", expanded);
    }

    @Test
    void cognitionControllerShouldResolveAgentPathsFromOwnershipRegistry() throws IOException {
        String controller = readControllerSource();

        assertTrue(controller.contains("CognitionRouteOwnership"),
                "CognitionController should consume the P3 route ownership registry");
        assertFalse(controller.contains("\"/api/cognition/agent"),
                "Python Agent sidecar paths must live in CognitionRouteOwnership, not in controller literals");
    }

    private static String readControllerSource() throws IOException {
        Path modulePath = Path.of("src/main/java/com/crypto/api/controller/CognitionController.java");
        Path rootPath = Path.of("crypto-api-service/src/main/java/com/crypto/api/controller/CognitionController.java");
        return Files.readString(Files.exists(modulePath) ? modulePath : rootPath);
    }
}
