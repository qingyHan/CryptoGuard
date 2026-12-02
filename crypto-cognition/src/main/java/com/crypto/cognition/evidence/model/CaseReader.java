package com.crypto.cognition.evidence.model;

/** 由 API 认证链确认并显式传入的读取者；不从工具请求或工作线程上下文推断权限。 */
public record CaseReader(long tenantId, long userId, boolean admin) {
    public CaseReader {
        if (tenantId <= 0 || userId <= 0) throw new IllegalArgumentException("case_reader_required");
    }

    public boolean canRead(CaseReference reference, Long ownerId) {
        return reference != null && reference.tenantId() == tenantId
                && (ownerId == null || ownerId > 0 && (admin || ownerId == userId));
    }
}
