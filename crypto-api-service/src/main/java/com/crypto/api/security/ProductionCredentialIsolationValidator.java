package com.crypto.api.security;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

import static com.crypto.api.security.ProductionTokenPolicy.isProduction;
import static com.crypto.api.security.ProductionTokenPolicy.validateProductionToken;

/**
 * 校验 API 进程可见的生产令牌职责隔离，避免一个凭据同时承担 JWT 或内部调用角色。
 */
@Component
public class ProductionCredentialIsolationValidator {

    private final SecurityConfigProperties securityProperties;
    private final String javaActiveToken;
    private final String javaRotationToken;
    private final String cognitionOutboundToken;
    private final String cognitionPrincipalSigningSecret;
    private final String cognitionPrincipalSigningSecretRotation;
    private final boolean cognitionEnabled;
    private final Environment environment;

    public ProductionCredentialIsolationValidator(
            SecurityConfigProperties securityProperties,
            @Value("${cognition.internal-api-token:}") String javaActiveToken,
            @Value("${cognition.internal-api-rotation-token:}") String javaRotationToken,
            @Value("${cognition.py.outbound-token:}") String cognitionOutboundToken,
            @Value("${cognition.py.principal-signing-secret:}") String cognitionPrincipalSigningSecret,
            @Value("${cognition.py.principal-signing-secret-rotation:}") String cognitionPrincipalSigningSecretRotation,
            @Value("${cognition.py.enabled:true}") boolean cognitionEnabled,
            Environment environment) {
        this.securityProperties = securityProperties;
        this.javaActiveToken = nullToEmpty(javaActiveToken);
        this.javaRotationToken = nullToEmpty(javaRotationToken);
        this.cognitionOutboundToken = nullToEmpty(cognitionOutboundToken);
        this.cognitionPrincipalSigningSecret = nullToEmpty(cognitionPrincipalSigningSecret);
        this.cognitionPrincipalSigningSecretRotation = nullToEmpty(cognitionPrincipalSigningSecretRotation);
        this.cognitionEnabled = cognitionEnabled;
        this.environment = environment;
    }

    @PostConstruct
    void validate() {
        if (!isProduction(environment)) {
            return;
        }

        List<NamedToken> tokens = new ArrayList<>();
        addRequired(tokens, "JWT_SECRET", securityProperties.getJwt().getSecret());
        addOptional(tokens, "JWT_SECRET_ROTATION", securityProperties.getJwt().getRotationSecret());
        addRequired(tokens, "JAVA_API_INTERNAL_TOKEN", javaActiveToken);
        addOptional(tokens, "JAVA_API_INTERNAL_TOKEN_ROTATION", javaRotationToken);
        if (cognitionEnabled) {
            addRequired(tokens, "COGNITION_PY_INTERNAL_TOKEN", cognitionOutboundToken);
            addRequired(tokens, "COGNITION_PRINCIPAL_SIGNING_SECRET", cognitionPrincipalSigningSecret);
            addOptional(tokens, "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION", cognitionPrincipalSigningSecretRotation);
        } else {
            addOptional(tokens, "COGNITION_PY_INTERNAL_TOKEN", cognitionOutboundToken);
            addOptional(tokens, "COGNITION_PRINCIPAL_SIGNING_SECRET", cognitionPrincipalSigningSecret);
            addOptional(tokens, "COGNITION_PRINCIPAL_SIGNING_SECRET_ROTATION", cognitionPrincipalSigningSecretRotation);
        }

        for (int left = 0; left < tokens.size(); left++) {
            for (int right = left + 1; right < tokens.size(); right++) {
                NamedToken first = tokens.get(left);
                NamedToken second = tokens.get(right);
                if (MessageDigest.isEqual(
                        first.value().getBytes(StandardCharsets.UTF_8),
                        second.value().getBytes(StandardCharsets.UTF_8))) {
                    throw new IllegalStateException(
                            first.name() + " and " + second.name()
                                    + " must use distinct production token values");
                }
            }
        }
    }

    private static void addRequired(List<NamedToken> tokens, String name, String value) {
        String token = nullToEmpty(value);
        if (token.isEmpty()) {
            throw new IllegalStateException(name + " must be configured in production");
        }
        addValidated(tokens, name, token);
    }

    private static void addOptional(List<NamedToken> tokens, String name, String value) {
        String token = nullToEmpty(value);
        if (!token.isEmpty()) {
            addValidated(tokens, name, token);
        }
    }

    private static void addValidated(List<NamedToken> tokens, String name, String token) {
        if (!token.equals(token.trim())) {
            throw new IllegalStateException(name + " must not contain surrounding whitespace in production");
        }
        validateProductionToken(name, token);
        tokens.add(new NamedToken(name, token));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private record NamedToken(String name, String value) {
    }
}
