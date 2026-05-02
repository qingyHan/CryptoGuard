package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.RiskExecutionConfig;
import org.apache.ibatis.annotations.Mapper;

/**
 * Mapper for realtime execution risk configuration.
 */
@Mapper
public interface RiskExecutionConfigMapper extends BaseMapper<RiskExecutionConfig> {
}
