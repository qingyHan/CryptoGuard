package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.UserDashboardEntity;
import org.springframework.stereotype.Repository;

/**
 * 动态看板 Mapper 数据访问层
 *
 * @author Qingyang Han
 * @since 3.6.0
 */
@Repository
public interface UserDashboardMapper extends BaseMapper<UserDashboardEntity> {
}
