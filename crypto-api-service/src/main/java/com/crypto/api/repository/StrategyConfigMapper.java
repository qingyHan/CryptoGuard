package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.StrategyConfig;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/**
 * 策略配置Mapper
 * <p>
 * 基于MyBatis Plus的数据访问接口
 */
@Repository
public interface StrategyConfigMapper extends BaseMapper<StrategyConfig> {

    @Select("SELECT strategy_type AS type, COUNT(*) AS count FROM strategy_config "
            + "WHERE tenant_id = #{tenantId} AND is_deleted = 0 "
            + "AND (#{admin} = TRUE OR user_id IS NULL OR user_id = #{userId}) "
            + "GROUP BY strategy_type")
    List<Map<String, Object>> countByType(
            @Param("tenantId") Long tenantId,
            @Param("userId") Long userId,
            @Param("admin") boolean admin);
}
