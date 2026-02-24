package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.BacktestRunTag;
import org.springframework.stereotype.Repository;

/**
 * 回测运行标签 Mapper
 */
@Repository
public interface BacktestRunTagMapper extends BaseMapper<BacktestRunTag> {
}

