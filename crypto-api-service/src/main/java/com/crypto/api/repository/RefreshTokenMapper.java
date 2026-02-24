package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.RefreshToken;
import org.springframework.stereotype.Repository;

/**
 * 刷新令牌 Mapper
 */
@Repository
public interface RefreshTokenMapper extends BaseMapper<RefreshToken> {
}

