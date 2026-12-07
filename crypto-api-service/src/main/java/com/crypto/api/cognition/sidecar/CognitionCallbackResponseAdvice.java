package com.crypto.api.cognition.sidecar;

import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.Map;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(basePackageClasses = InternalDataController.class)
public class CognitionCallbackResponseAdvice implements ResponseBodyAdvice<Object> {

    private static final ResponseEntity<Map<String, String>> EXPIRED_RESPONSE = ResponseEntity
            .status(HttpStatus.GATEWAY_TIMEOUT)
            .body(Map.of("error", CognitionRequestBudget.DEADLINE_EXCEEDED_CODE));

    @ExceptionHandler(CognitionRequestBudget.Expired.class)
    public ResponseEntity<Map<String, String>> expiredCognitionCallback() {
        return EXPIRED_RESPONSE;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return MappingJackson2HttpMessageConverter.class.isAssignableFrom(converterType);
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        try {
            CognitionRequestBudget.requireCurrentTime();
            return body;
        } catch (CognitionRequestBudget.Expired expired) {
            response.setStatusCode(EXPIRED_RESPONSE.getStatusCode());
            return EXPIRED_RESPONSE.getBody();
        }
    }
}
