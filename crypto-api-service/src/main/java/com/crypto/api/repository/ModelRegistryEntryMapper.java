package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.ModelRegistryEntryEntity;
import org.springframework.stereotype.Repository;

/**
 * Physical model registry mapper.
 */
@Repository
public interface ModelRegistryEntryMapper extends BaseMapper<ModelRegistryEntryEntity> {
}
