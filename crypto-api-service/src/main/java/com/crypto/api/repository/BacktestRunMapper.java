package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.BacktestRun;
import org.springframework.stereotype.Repository;

/**
 * 回测运行记录 Mapper
 */
@Repository
public interface BacktestRunMapper extends BaseMapper<BacktestRun> {
}

