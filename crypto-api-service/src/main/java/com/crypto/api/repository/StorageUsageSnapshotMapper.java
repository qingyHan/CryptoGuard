package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.StorageUsageSnapshot;
import org.springframework.stereotype.Repository;

/**
 * 存储占用快照 Mapper
 */
@Repository
public interface StorageUsageSnapshotMapper extends BaseMapper<StorageUsageSnapshot> {
}

