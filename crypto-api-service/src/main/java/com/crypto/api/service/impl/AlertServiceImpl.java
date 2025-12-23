package com.crypto.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.AlertQueryDTO;
import com.crypto.api.dto.PageResult;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 预警服务实现类
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@Service
public class AlertServiceImpl implements AlertService {

    private final AlertRecordMapper alertRecordMapper;

    public AlertServiceImpl(AlertRecordMapper alertRecordMapper) {
        this.alertRecordMapper = alertRecordMapper;
    }

    @Override
    public PageResult<AlertRecord> queryAlerts(AlertQueryDTO queryDTO) {
        // 初始化默认值
        queryDTO.initDefaults();

        // 验证时间范围
        if (!queryDTO.isValidTimeRange()) {
            throw new IllegalArgumentException("Invalid time range: startTime must be before endTime");
        }

        // 构建查询条件
        LambdaQueryWrapper<AlertRecord> queryWrapper = new LambdaQueryWrapper<>();

        // 交易对符号模糊查询
        if (queryDTO.getSymbol() != null && !queryDTO.getSymbol().isEmpty()) {
            queryWrapper.like(AlertRecord::getSymbol, queryDTO.getSymbol());
        }

        // 预警类型
        if (queryDTO.getAlertType() != null) {
            queryWrapper.eq(AlertRecord::getAlertType, queryDTO.getAlertType());
        }

        // 严重程度
        if (queryDTO.getSeverity() != null) {
            queryWrapper.eq(AlertRecord::getSeverity, queryDTO.getSeverity());
        }

        // 是否已读
        if (queryDTO.getIsRead() != null) {
            queryWrapper.eq(AlertRecord::getIsRead, queryDTO.getIsRead());
        }

        // 时间范围
        if (queryDTO.getStartTime() != null) {
            queryWrapper.ge(AlertRecord::getTriggerTime, queryDTO.getStartTime());
        }
        if (queryDTO.getEndTime() != null) {
            queryWrapper.le(AlertRecord::getTriggerTime, queryDTO.getEndTime());
        }

        // 排序
        String orderBy = queryDTO.getOrderBy();
        boolean isDesc = "desc".equalsIgnoreCase(queryDTO.getOrderDirection());

        switch (orderBy) {
            case "trigger_time":
                queryWrapper.orderBy(true, !isDesc, AlertRecord::getTriggerTime);
                break;
            case "created_at":
                queryWrapper.orderBy(true, !isDesc, AlertRecord::getCreatedAt);
                break;
            case "severity":
                queryWrapper.orderBy(true, !isDesc, AlertRecord::getSeverity);
                break;
            default:
                queryWrapper.orderByDesc(AlertRecord::getTriggerTime);
        }

        // 分页查询
        Page<AlertRecord> page = new Page<>(queryDTO.getCurrent(), queryDTO.getSize());
        Page<AlertRecord> resultPage = alertRecordMapper.selectPage(page, queryWrapper);

        log.debug("Queried {} alerts, total: {}", resultPage.getRecords().size(), resultPage.getTotal());

        return PageResult.of(resultPage);
    }

    @Override
    public AlertRecord getAlertById(Long id) {
        AlertRecord alert = alertRecordMapper.selectById(id);
        if (alert == null) {
            log.warn("Alert not found: id={}", id);
        }
        return alert;
    }

    @Override
    @Transactional
    public boolean markAsRead(Long id) {
        LambdaUpdateWrapper<AlertRecord> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecord::getId, id)
                .set(AlertRecord::getIsRead, true)
                .set(AlertRecord::getUpdatedAt, LocalDateTime.now());

        int updated = alertRecordMapper.update(null, updateWrapper);
        log.debug("Marked alert {} as read: {}", id, updated > 0);
        return updated > 0;
    }

    @Override
    @Transactional
    public int batchMarkAsRead(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        LambdaUpdateWrapper<AlertRecord> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.in(AlertRecord::getId, ids)
                .set(AlertRecord::getIsRead, true)
                .set(AlertRecord::getUpdatedAt, LocalDateTime.now());

        int count = alertRecordMapper.update(null, updateWrapper);
        log.info("Batch marked {} alerts as read", count);
        return count;
    }

    @Override
    @Transactional
    public boolean deleteAlert(Long id) {
        int deleted = alertRecordMapper.deleteById(id);
        log.debug("Deleted alert {}: {}", id, deleted > 0);
        return deleted > 0;
    }

    @Override
    @Transactional
    // @SuppressWarnings("deprecation")
    public int batchDeleteAlerts(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        int count = alertRecordMapper.deleteBatchIds(ids);
        log.info("Batch deleted {} alerts", count);
        return count;
    }

    @Override
    public Map<String, Object> getAlertStatistics(LocalDateTime startTime, LocalDateTime endTime) {
        // Not yet implemented - to be added with custom SQL
        log.debug("Alert statistics not yet implemented");
        return Map.of();
    }

    @Override
    public List<Map<String, Object>> countByType(LocalDateTime startTime, LocalDateTime endTime) {
        // Not yet implemented - to be added with custom SQL
        return List.of();
    }

    @Override
    public List<Map<String, Object>> countBySeverity(LocalDateTime startTime, LocalDateTime endTime) {
        // Not yet implemented - to be added with custom SQL
        return List.of();
    }

    @Override
    public Long countUnread() {
        QueryWrapper<AlertRecord> wrapper = new QueryWrapper<>();
        wrapper.eq("is_read", 0);
        return alertRecordMapper.selectCount(wrapper);
    }

    @Override
    public List<AlertRecord> getRecentAlertsBySymbol(String symbol, int limit) {
        if (limit <= 0) {
            limit = 10;
        }
        if (limit > 100) {
            limit = 100;
        }
        QueryWrapper<AlertRecord> wrapper = new QueryWrapper<>();
        wrapper.eq("symbol", symbol).orderByDesc("trigger_time").last("LIMIT " + limit);
        return alertRecordMapper.selectList(wrapper);
    }

    @Override
    @Transactional
    public boolean saveAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return false;
        }

        // 设置创建时间
        if (alertRecord.getCreatedAt() == null) {
            alertRecord.setCreatedAt(LocalDateTime.now());
        }
        if (alertRecord.getUpdatedAt() == null) {
            alertRecord.setUpdatedAt(LocalDateTime.now());
        }

        // 默认未读
        if (alertRecord.getIsRead() == null) {
            alertRecord.setIsRead(false);
        }

        int inserted = alertRecordMapper.insert(alertRecord);
        log.debug("Saved alert: id={}, symbol={}, type={}",
                alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());
        return inserted > 0;
    }

    @Override
    @Transactional
    public int deleteExpiredAlerts(int days) {
        if (days <= 0) {
            days = 30; // 默认保留30天
        }

        // Delete alerts older than specified days
        LocalDateTime cutoffTime = LocalDateTime.now().minusDays(days);

        // First query to count, then delete
        LambdaQueryWrapper<AlertRecord> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.lt(AlertRecord::getTriggerTime, cutoffTime);
        long countLong = alertRecordMapper.selectCount(queryWrapper);
        int count = (int) countLong;

        LambdaUpdateWrapper<AlertRecord> deleteWrapper = new LambdaUpdateWrapper<>();
        deleteWrapper.lt(AlertRecord::getTriggerTime, cutoffTime);
        alertRecordMapper.delete(deleteWrapper);

        log.info("Deleted {} expired alerts (older than {} days)", count, days);
        return count;
    }
}
