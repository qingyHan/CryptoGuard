package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.AlertNotificationRule;
import org.apache.ibatis.annotations.Mapper;

/**
 * Mapper for alert notification routing rules.
 */
@Mapper
public interface AlertNotificationRuleMapper extends BaseMapper<AlertNotificationRule> {
}
