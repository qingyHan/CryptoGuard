package com.crypto.api.security;

import org.springframework.core.env.Environment;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 生产凭据的统一结构与弱值校验策略。
 */
public final class ProductionTokenPolicy {

    private static final int MIN_TOKEN_LENGTH = 43;
    private static final int MAX_TOKEN_LENGTH = 128;
    private static final int MIN_DISTINCT_CHARACTERS = 12;
    private static final Pattern BASE64_URL_PATTERN = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Set<String> PRODUCTION_PROFILES = Set.of("prod", "production");
    private static final List<String> KNOWN_WEAK_PATTERNS = List.of(
            "admin123456", "changeme", "replace_with", "local-dev", "local_dev",
            "local-placeholder", "default", "test-secret", "test_secret",
            "test-token", "test_token", "example");

    private ProductionTokenPolicy() {
    }

    public static boolean isProduction(Environment environment) {
        return environment != null
                && Arrays.stream(environment.getActiveProfiles())
                        .anyMatch(PRODUCTION_PROFILES::contains);
    }

    public static void validateProductionToken(String name, String token) {
        if (token == null || token.length() < MIN_TOKEN_LENGTH || token.length() > MAX_TOKEN_LENGTH) {
            throw new IllegalStateException(
                    name + " must contain 43 to 128 unpadded base64url characters in production");
        }
        if (!BASE64_URL_PATTERN.matcher(token).matches()) {
            throw new IllegalStateException(
                    name + " must use only unpadded base64url characters in production");
        }
        if (findKnownWeakPattern(token) != null) {
            throw new IllegalStateException(name + " contains a known weak development pattern");
        }
        Set<Integer> distinctCharacters = new HashSet<>();
        token.codePoints().forEach(distinctCharacters::add);
        if (distinctCharacters.size() < MIN_DISTINCT_CHARACTERS) {
            throw new IllegalStateException(
                    name + " must contain at least 12 distinct characters in production");
        }
    }

    public static String findKnownWeakPattern(String token) {
        if (token == null) {
            return null;
        }
        String lowered = token.toLowerCase(Locale.ROOT);
        return KNOWN_WEAK_PATTERNS.stream()
                .filter(lowered::contains)
                .findFirst()
                .orElse(null);
    }
}
