package com.crypto.api.config;

import com.crypto.api.entity.ApiAuditLog;
import com.crypto.api.repository.ApiAuditLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * 审计日志异步落库服务。
 * <p>将 DB 写操作从请求线程剥离，避免高并发下同步写库引入尾延迟。</p>
 */
@Slf4j
@Service
public class AuditLogPersistService {

    private final ApiAuditLogMapper apiAuditLogMapper;

    public AuditLogPersistService(ApiAuditLogMapper apiAuditLogMapper) {
        this.apiAuditLogMapper = apiAuditLogMapper;
    }

    /**
     * 异步插入审计日志，失败时仅记录 debug 日志，不影响业务链路。
     */
    @Async("auditTaskExecutor")
    public void persistAsync(ApiAuditLog logRecord) {
        try {
            apiAuditLogMapper.insert(logRecord);
        } catch (Exception e) {
            log.debug("audit log async insert failed: {}", e.getMessage());
        }
    }
}
