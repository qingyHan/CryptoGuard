package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.UserRole;
import org.springframework.stereotype.Repository;

/**
 * 用户角色关联 Mapper
 */
@Repository
public interface UserRoleMapper extends BaseMapper<UserRole> {
}

