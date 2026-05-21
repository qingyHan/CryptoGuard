package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.AlertRecordPO;
import org.apache.ibatis.annotations.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 预警记录Mapper
 * <p>
 * 基于MyBatis Plus的数据访问接口
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Repository
public interface AlertRecordMapper extends BaseMapper<AlertRecordPO> {

    /**
     * 查询预警统计信息
     */
    Map<String, Object> getAlertStatistics(@Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime,
            @Param("tenantId") Long tenantId);

    /**
     * 按类型统计预警数量
     */
    List<Map<String, Object>> countByType(@Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime,
            @Param("tenantId") Long tenantId);

    /**
     * 按严重程度统计预警数量
     */
    List<Map<String, Object>> countBySeverity(@Param("startTime") LocalDateTime startTime,
            @Param("endTime") LocalDateTime endTime,
            @Param("tenantId") Long tenantId);

    /**
     * 删除过期预警
     */
    int deleteExpiredAlerts(@Param("days") int days);
}
