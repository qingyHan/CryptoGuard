package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.UserSymbolPreference;
import org.springframework.stereotype.Repository;

/**
 * 用户交易对偏好 Mapper
 */
@Repository
public interface UserSymbolPreferenceMapper extends BaseMapper<UserSymbolPreference> {
}
