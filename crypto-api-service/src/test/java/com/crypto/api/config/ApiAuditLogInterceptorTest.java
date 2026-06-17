package com.crypto.api.config;

import com.crypto.api.entity.ApiAuditLog;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiAuditLogInterceptorTest {

    @Test
    void loginRequestBodyShouldNotBePersistedInAuditLog() throws Exception {
        AuditLogPersistService persistService = mock(AuditLogPersistService.class);
        ClientIpResolver clientIpResolver = mock(ClientIpResolver.class);
        when(clientIpResolver.resolve(any())).thenReturn("127.0.0.1");

        ApiAuditLogInterceptor interceptor = new ApiAuditLogInterceptor(persistService, clientIpResolver);
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
        request.setContentType("application/json");
        request.setContent("""
                {"username":"admin","password":"top-secret-password","refreshToken":"secret-token"}
                """.getBytes(StandardCharsets.UTF_8));
        request.addHeader("X-Request-Id", "audit-login-1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(401);

        interceptor.preHandle(request, response, new Object());
        interceptor.afterCompletion(request, response, new Object(), null);

        ArgumentCaptor<ApiAuditLog> captor = ArgumentCaptor.forClass(ApiAuditLog.class);
        verify(persistService).persistAsync(captor.capture());
        ApiAuditLog auditLog = captor.getValue();

        assertEquals("/api/auth/login", auditLog.getEndpoint());
        assertEquals("POST", auditLog.getMethod());
        assertEquals("audit-login-1", auditLog.getRequestId());

        String persistedShape = auditLog.toString().toLowerCase(Locale.ROOT);
        assertFalse(persistedShape.contains("top-secret-password"));
        assertFalse(persistedShape.contains("secret-token"));
        assertFalse(persistedShape.contains("password"));
        assertFalse(persistedShape.contains("token"));
        assertFalse(Arrays.stream(ApiAuditLog.class.getDeclaredFields())
                .map(field -> field.getName().toLowerCase(Locale.ROOT))
                .anyMatch(name -> name.contains("body")
                        || name.contains("payload")
                        || name.contains("password")
                        || name.contains("token")));
    }
}
