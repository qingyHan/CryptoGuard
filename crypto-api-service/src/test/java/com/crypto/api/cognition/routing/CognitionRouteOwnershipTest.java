package com.crypto.api.cognition.routing;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.crypto.api.cognition.routing.CognitionRouteOwnership.Owner.JAVA_FALLBACK;
import static com.crypto.api.cognition.routing.CognitionRouteOwnership.Owner.JAVA_ONLY;
import static com.crypto.api.cognition.routing.CognitionRouteOwnership.Owner.PYTHON_PRIMARY;
import static org.junit.jupiter.api.Assertions.*;

class CognitionRouteOwnershipTest {

    @Test
    void agentConversationRoutesShouldRemainPythonPrimaryWithoutJavaFallback() {
        List<String> routes = List.of(
                "/api/cognition/chat",
                "/api/cognition/chat/stream",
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
                "/api/cognition/chat/stream",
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
                "/api/cognition/scaling/suggestions",
                "/api/cognition/report/monthly"
        );

        for (String route : routes) {
            assertTrue(CognitionRouteOwnership.find(route).isPresent(), "missing ownership policy: " + route);
        }
    }

    /**
     * 只有“先调用 Python、失败或响应越界后进入本地确定性规则”的路由才算 JAVA_FALLBACK。
     * 所有网络访问必须经过 CognitionSidecarGateway，业务服务不持有 HTTP 或内部令牌。
     */
    @Test
    void fallbackRoutesShouldDeclarePythonPathAndFallbackReason() {
        List<String> routes = List.of(
                "/api/cognition/why/{alertId}",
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
    void diagnosesArePythonOwnedAndHaveNoJavaRuleFallback() {
        for (String route : List.of("/api/cognition/diagnose", "/api/cognition/ops/diagnose")) {
            var policy = CognitionRouteOwnership.require(route);
            assertEquals(PYTHON_PRIMARY, policy.owner());
            assertFalse(policy.javaFallbackAllowed());
            assertNotNull(policy.pythonPath());
        }
    }

    @Test
    void cepCompilerIsPythonOwnedWithoutJavaNaturalLanguageFallback() {
        var policy = CognitionRouteOwnership.require("/api/cognition/cep/compile");
        assertEquals(PYTHON_PRIMARY, policy.owner());
        assertEquals("/api/cognition/cep/compile", policy.pythonPath());
        assertFalse(policy.javaFallbackAllowed());
    }

    @Test
    void javaOnlyRoutesShouldNotPretendToHavePythonOwnership() {
        List<String> routes = List.of(
                "/api/cognition/feedback",
                "/api/cognition/kpi",
                "/api/cognition/kpi/event",
                "/api/cognition/cep/dryrun",
                "/api/cognition/scaling/suggestions"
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
    void pythonPrimaryPathsShouldRejectUntrustedPathVariables() {
        CognitionRouteOwnership.Policy policy = CognitionRouteOwnership.require(
                "/api/cognition/chat/sessions/{sessionId}/messages");

        assertThrows(IllegalArgumentException.class,
                () -> policy.pythonPath(Map.of("sessionId", "../ops/runtime?userId=7#fragment")));
    }

    @Test
    void cognitionControllerShouldResolveAgentPathsFromOwnershipRegistry() throws IOException {
        String controller = readControllerSource();

        assertTrue(controller.contains("CognitionRouteOwnership"),
                "CognitionController should consume the route ownership registry");
        assertFalse(controller.contains("\"/api/cognition/agent"),
                "Python Agent sidecar paths must live in CognitionRouteOwnership, not in controller literals");
    }

    private static String readControllerSource() throws IOException {
        Path modulePath = Path.of("src/main/java/com/crypto/api/controller/CognitionController.java");
        Path rootPath = Path.of("crypto-api-service/src/main/java/com/crypto/api/controller/CognitionController.java");
        return Files.readString(Files.exists(modulePath) ? modulePath : rootPath);
    }
}
