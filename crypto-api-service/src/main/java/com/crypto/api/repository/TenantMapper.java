package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.Tenant;
import org.springframework.stereotype.Repository;

/**
 * 租户 Mapper
 */
@Repository
public interface TenantMapper extends BaseMapper<Tenant> {
}

