package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.DataRetentionPolicy;
import org.springframework.stereotype.Repository;

/**
 * 数据保留策略 Mapper
 */
@Repository
public interface DataRetentionPolicyMapper extends BaseMapper<DataRetentionPolicy> {
}

