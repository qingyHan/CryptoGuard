package com.crypto.api.service.risk;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pluggable account position source for realtime risk decisions.
 */
public interface AccountPositionProvider {

    String providerType();

    AccountSnapshot getSnapshot(Long tenantId, Long userId, String symbol);

    record AccountSnapshot(
            boolean available,
            String provider,
            BigDecimal accountEquity,
            BigDecimal currentExposure,
            Map<String, Object> metadata) {

        public static AccountSnapshot unavailable(String provider, String reason) {
            return new AccountSnapshot(false, provider, null, null, Map.of("reason", reason));
        }

        public boolean hasPositionEvidence() {
            return available && accountEquity != null && accountEquity.signum() > 0
                    && currentExposure != null && currentExposure.signum() >= 0;
        }

        public Map<String, Object> toMap() {
            boolean hasEvidence = hasPositionEvidence();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("available", hasEvidence);
            payload.put("provider", provider);
            payload.put("accountEquity", hasEvidence ? accountEquity : null);
            payload.put("currentExposure", hasEvidence ? currentExposure : null);
            payload.put("metadata", metadata == null ? Map.of() : metadata);
            return payload;
        }
    }
}
