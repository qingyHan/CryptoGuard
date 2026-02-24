package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.User;
import org.springframework.stereotype.Repository;

/**
 * 用户 Mapper
 */
@Repository
public interface UserMapper extends BaseMapper<User> {
}

