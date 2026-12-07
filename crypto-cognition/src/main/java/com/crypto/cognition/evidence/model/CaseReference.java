package com.crypto.cognition.evidence.model;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** 原告警的持久事实版本；摘要只确定案例身份，不能代替权限校验。 */
public record CaseReference(long tenantId, String eventId, long eventRevision) {
    public CaseReference {
        if (tenantId <= 0 || eventRevision <= 0 || eventId == null || eventId.length() > 128
                || !eventId.matches("[A-Za-z0-9][A-Za-z0-9._:-]*")) {
            throw new IllegalArgumentException("case_fact_reference_required");
        }
    }

    public String caseId() {
        String identity = String.join("\n", "alert-case-v1", Long.toString(tenantId), eventId,
                Long.toString(eventRevision));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }
}
