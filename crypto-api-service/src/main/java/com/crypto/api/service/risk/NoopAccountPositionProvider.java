package com.crypto.api.service.risk;

import org.springframework.stereotype.Component;

/**
 * Explicit fallback provider used until a real exchange account adapter is enabled.
 */
@Component
public class NoopAccountPositionProvider implements AccountPositionProvider {

    @Override
    public String providerType() {
        return "CONFIG_FALLBACK";
    }

    @Override
    public AccountSnapshot getSnapshot(Long tenantId, Long userId, String symbol) {
        return AccountSnapshot.unavailable(providerType(), "external-account-adapter-not-configured");
    }
}
