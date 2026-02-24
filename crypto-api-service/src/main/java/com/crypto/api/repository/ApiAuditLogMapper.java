package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.ApiAuditLog;
import org.springframework.stereotype.Repository;

/**
 * API 审计日志 Mapper
 */
@Repository
public interface ApiAuditLogMapper extends BaseMapper<ApiAuditLog> {
}

