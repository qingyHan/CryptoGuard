package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.LifecycleJobRun;
import org.springframework.stereotype.Repository;

/**
 * 生命周期作业运行 Mapper
 */
@Repository
public interface LifecycleJobRunMapper extends BaseMapper<LifecycleJobRun> {
}

