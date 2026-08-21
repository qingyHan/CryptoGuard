package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.ModelShadowComparisonEntity;
import org.springframework.stereotype.Repository;

/**
 * 只读影子比较记录存储。
 */
@Repository
public interface ModelShadowComparisonMapper extends BaseMapper<ModelShadowComparisonEntity> {
}
