package com.crypto.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.AlertQueryDTO;
import com.crypto.api.dto.PageResult;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertService;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 预警服务实现
 * <p>
 * 基于 MyBatis Plus 实现预警记录的持久化操作，并处理多维度的查询请求。
 * 也是 Kafka 消费端落地数据的核心组件。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class AlertServiceImpl implements AlertService {

    private final AlertRecordMapper alertRecordMapper;

    public AlertServiceImpl(AlertRecordMapper alertRecordMapper) {
        this.alertRecordMapper = alertRecordMapper;
    }

    /**
     * 分页查询预警列表
     * <p>
     * 支持多条件组合查询，包括交易对符号、预警类型、严重程度、时间范围等。
     * 使用MyBatis Plus的LambdaQueryWrapper构建动态查询条件。
     *
     * @param queryDTO 查询条件对象，包含所有查询参数和分页信息
     * @return 分页结果，包含预警列表和分页信息
     * @throws IllegalArgumentException 如果时间范围无效
     */
    @Override
    public PageResult<AlertRecord> queryAlerts(AlertQueryDTO queryDTO) {
        // 初始化默认值（分页参数、排序参数等）
        queryDTO.initDefaults();

        // 验证时间范围：开始时间必须早于结束时间
        if (!queryDTO.isValidTimeRange()) {
            throw new IllegalArgumentException("Invalid time range: startTime must be before endTime");
        }

        // 构建MyBatis Plus查询条件
        LambdaQueryWrapper<AlertRecord> queryWrapper = new LambdaQueryWrapper<>();

        // 交易对符号模糊查询
        if (queryDTO.getSymbol() != null && !queryDTO.getSymbol().isEmpty()) {
            queryWrapper.like(AlertRecord::getSymbol, queryDTO.getSymbol());
        }

        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            queryWrapper.eq(AlertRecord::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            queryWrapper.and(qw -> qw.isNull(AlertRecord::getUserId).or().eq(AlertRecord::getUserId, userId));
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
        LocalDateTime parsedStartTime = queryDTO.getParsedStartTime();
        LocalDateTime parsedEndTime = queryDTO.getParsedEndTime();
        if (parsedStartTime != null) {
            queryWrapper.ge(AlertRecord::getTriggerTime, parsedStartTime);
        }
        if (parsedEndTime != null) {
            queryWrapper.le(AlertRecord::getTriggerTime, parsedEndTime);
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

        log.debug("查询预警列表：返回{}条，总计{}条", resultPage.getRecords().size(), resultPage.getTotal());

        return PageResult.of(resultPage);
    }

    /**
     * 根据ID获取预警详情
     *
     * @param id 预警ID
     * @return 预警记录对象，如果不存在则返回null
     */
    @Override
    public AlertRecord getAlertById(Long id) {
        AlertRecord alert = alertRecordMapper.selectById(id);
        if (alert == null) {
            log.warn("预警记录不存在：id={}", id);
        }
        if (alert != null && !isAuthorized(alert)) {
            return null;
        }
        return alert;
    }

    /**
     * 标记预警为已读
     * <p>
     * 将指定预警的isRead字段设置为true，并更新updatedAt时间戳。
     *
     * @param id 预警ID
     * @return 操作是否成功
     */
    @Override
    @Transactional
    public boolean markAsRead(Long id) {
        AlertRecord existing = alertRecordMapper.selectById(id);
        if (existing == null || !isAuthorized(existing)) {
            return false;
        }
        LambdaUpdateWrapper<AlertRecord> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecord::getId, id)
                .set(AlertRecord::getIsRead, true)
                .set(AlertRecord::getUpdatedAt, DateTimeUtil.nowUtc());

        int updated = alertRecordMapper.update(null, updateWrapper);
        log.debug("标记预警为已读：id={}，结果={}", id, updated > 0 ? "成功" : "失败");
        return updated > 0;
    }

    /**
     * 批量标记预警为已读
     * <p>
     * 一次性将多个预警标记为已读，提高操作效率。
     *
     * @param ids 预警ID列表
     * @return 成功标记的数量
     */
    @Override
    @Transactional
    public int batchMarkAsRead(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        LambdaUpdateWrapper<AlertRecord> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.in(AlertRecord::getId, ids)
                .set(AlertRecord::getIsRead, true)
                .set(AlertRecord::getUpdatedAt, DateTimeUtil.nowUtc());
        applyTenantFilter(updateWrapper);

        int count = alertRecordMapper.update(null, updateWrapper);
        log.info("批量标记预警为已读：成功{}条", count);
        return count;
    }

    /**
     * 删除预警
     * <p>
     * 根据预警ID删除预警记录，删除操作不可恢复。
     *
     * @param id 预警ID
     * @return 操作是否成功
     */
    @Override
    @Transactional
    public boolean deleteAlert(Long id) {
        AlertRecord existing = alertRecordMapper.selectById(id);
        if (existing == null || !isAuthorized(existing)) {
            return false;
        }
        int deleted = alertRecordMapper.deleteById(id);
        log.debug("删除预警：id={}，结果={}", id, deleted > 0 ? "成功" : "失败");
        return deleted > 0;
    }

    /**
     * 批量删除预警
     * <p>
     * 一次性删除多个预警记录，删除操作不可恢复。
     *
     * @param ids 预警ID列表
     * @return 成功删除的数量
     */
    @Override
    @Transactional
    public int batchDeleteAlerts(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        // [E6 FIX] 与 deleteAlert() 保持一致的用户级权限校验
        // 先查询所有候选记录，过滤掉无权限的
        LambdaQueryWrapper<AlertRecord> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.in(AlertRecord::getId, ids);
        applyTenantFilter(queryWrapper);
        List<AlertRecord> candidates = alertRecordMapper.selectList(queryWrapper);

        List<Long> authorizedIds = candidates.stream()
                .filter(this::isAuthorized)
                .map(AlertRecord::getId)
                .toList();

        if (authorizedIds.isEmpty()) {
            return 0;
        }

        LambdaQueryWrapper<AlertRecord> deleteWrapper = new LambdaQueryWrapper<>();
        deleteWrapper.in(AlertRecord::getId, authorizedIds);
        int count = alertRecordMapper.delete(deleteWrapper);
        log.info("批量删除预警：请求{}条，授权{}条，成功删除{}条", ids.size(), authorizedIds.size(), count);
        return count;
    }

    @Override
    public Map<String, Object> getAlertStatistics(LocalDateTime startTime, LocalDateTime endTime) {
        LocalDateTime safeStart = startTime != null ? startTime : DateTimeUtil.nowUtc().minusHours(24);
        LocalDateTime safeEnd = endTime != null ? endTime : DateTimeUtil.nowUtc();
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        Map<String, Object> result = alertRecordMapper.getAlertStatistics(safeStart, safeEnd, tenantId);
        return result != null ? result : Map.of(
                "total_count", 0,
                "unread_count", 0,
                "read_count", 0,
                "critical_count", 0,
                "high_count", 0,
                "medium_count", 0,
                "low_count", 0);
    }

    @Override
    public List<Map<String, Object>> countByType(LocalDateTime startTime, LocalDateTime endTime) {
        LocalDateTime safeStart = startTime != null ? startTime : DateTimeUtil.nowUtc().minusHours(24);
        LocalDateTime safeEnd = endTime != null ? endTime : DateTimeUtil.nowUtc();
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        List<Map<String, Object>> result = alertRecordMapper.countByType(safeStart, safeEnd, tenantId);
        return result != null ? result : List.of();
    }

    @Override
    public List<Map<String, Object>> countBySeverity(LocalDateTime startTime, LocalDateTime endTime) {
        LocalDateTime safeStart = startTime != null ? startTime : DateTimeUtil.nowUtc().minusHours(24);
        LocalDateTime safeEnd = endTime != null ? endTime : DateTimeUtil.nowUtc();
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        List<Map<String, Object>> result = alertRecordMapper.countBySeverity(safeStart, safeEnd, tenantId);
        return result != null ? result : List.of();
    }

    /**
     * 统计未读预警数量
     * <p>
     * 统计所有未读预警的总数，用于前端显示未读提示。
     *
     * @return 未读预警数量
     */
    @Override
    public Long countUnread() {
        QueryWrapper<AlertRecord> wrapper = new QueryWrapper<>();
        wrapper.eq("is_read", 0);
        applyTenantFilter(wrapper);
        return alertRecordMapper.selectCount(wrapper);
    }

    /**
     * 获取交易对的最近预警
     * <p>
     * 获取指定交易对最近的预警记录，按触发时间倒序排列。
     *
     * @param symbol 交易对符号，如"BTCUSDT"
     * @param limit  限制数量，范围1-100，默认10
     * @return 最近预警列表，按触发时间倒序
     */
    @Override
    public List<AlertRecord> getRecentAlertsBySymbol(String symbol, int limit) {
        // 限制数量范围：1-100，默认10
        if (limit <= 0) {
            limit = 10;
        }
        if (limit > 100) {
            limit = 100;
        }
        String normalizedSymbol = symbol == null ? null : symbol.trim();
        QueryWrapper<AlertRecord> wrapper = new QueryWrapper<>();
        if (normalizedSymbol != null && !normalizedSymbol.isEmpty()) {
            wrapper.eq("symbol", normalizedSymbol);
        }
        wrapper.orderByDesc("trigger_time").last("LIMIT " + limit);
        applyTenantFilter(wrapper);
        return alertRecordMapper.selectList(wrapper);
    }

    @Override
    public List<Map<String, Object>> getArbitrageWorkbenchItems(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(10, Math.min(limit, 500));
        int fetchLimit = Math.max(safeLimit * 5, 1000);

        QueryWrapper<AlertRecord> wrapper = new QueryWrapper<>();
        wrapper.eq("alert_type", AlertType.ARBITRAGE_OPPORTUNITY.name())
                .ge("trigger_time", DateTimeUtil.nowUtc().minusHours(safeHours))
                .orderByDesc("trigger_time")
                .last("LIMIT " + fetchLimit);
        if (symbol != null && !symbol.isBlank()) {
            wrapper.eq("symbol", symbol.trim());
        }
        applyTenantFilter(wrapper);

        List<AlertRecord> rows = alertRecordMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        String safeExchange = exchange == null ? "" : exchange.trim();
        double safeMinSpreadPct = minSpreadPct == null ? 0.0d : Math.max(minSpreadPct, 0.0d);

        List<Map<String, Object>> items = new ArrayList<>();
        for (AlertRecord row : rows) {
            Map<String, Object> item = toArbitrageWorkbenchItem(row);
            if (item.isEmpty()) {
                continue;
            }
            double rowSpreadPct = toDouble(item.get("spread_pct"));
            if (rowSpreadPct < safeMinSpreadPct) {
                continue;
            }
            if (!safeExchange.isBlank()) {
                String lowExchange = stringValue(item.get("low_exchange"));
                String highExchange = stringValue(item.get("high_exchange"));
                if (!safeExchange.equalsIgnoreCase(lowExchange) && !safeExchange.equalsIgnoreCase(highExchange)) {
                    continue;
                }
            }
            items.add(item);
        }

        items.sort(Comparator.comparing(
                item -> {
                    Object detectedAt = item.get("detected_at");
                    return detectedAt instanceof LocalDateTime time ? time : LocalDateTime.MIN;
                },
                Comparator.reverseOrder()));
        if (items.size() > safeLimit) {
            return List.copyOf(items.subList(0, safeLimit));
        }
        return List.copyOf(items);
    }

    /**
     * 保存预警记录
     * <p>
     * 将预警记录保存到MySQL数据库，自动设置创建时间、更新时间等字段。
     * 此方法通常由KafkaConsumerService调用，用于持久化从Kafka消费的预警数据。
     *
     * @param alertRecord 预警记录对象
     * @return 操作是否成功
     */
    @Override
    @Transactional
    public boolean saveAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return false;
        }

        if (alertRecord.getTenantId() == null) {
            alertRecord.setTenantId(1L);
        }
        if (alertRecord.getSourceExchange() == null || alertRecord.getSourceExchange().isBlank()) {
            alertRecord.setSourceExchange("okx");
        }

        // 设置创建时间和更新时间（如果未设置）
        if (alertRecord.getCreatedAt() == null) {
            alertRecord.setCreatedAt(DateTimeUtil.nowUtc());
        }
        if (alertRecord.getUpdatedAt() == null) {
            alertRecord.setUpdatedAt(DateTimeUtil.nowUtc());
        }

        // 默认未读状态
        if (alertRecord.getIsRead() == null) {
            alertRecord.setIsRead(false);
        }

        try {
            int inserted = alertRecordMapper.insert(alertRecord);
            log.debug("保存预警记录：id={}，交易对={}，类型={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());
            return inserted > 0;
        } catch (DuplicateKeyException ex) {
            log.debug("重复预警已忽略：alertId={}", alertRecord.getAlertId());
            return false;
        }
    }

    /**
     * 清理过期预警
     * <p>
     * 删除超过指定天数的预警记录，用于数据清理和维护。
     * 默认保留30天，删除操作不可恢复。
     *
     * @param days 保留天数，默认30天，表示删除30天前的预警
     * @return 删除的预警数量
     */
    @Override
    @Transactional
    public int deleteExpiredAlerts(int days) {
        int keepDays = days <= 0 ? 30 : days;
        int count = alertRecordMapper.deleteExpiredAlerts(keepDays);

        log.info("清理过期预警：删除{}条（保留{}天）", count, keepDays);
        return count;
    }

    private void applyTenantFilter(QueryWrapper<AlertRecord> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull("user_id").or().eq("user_id", userId));
        }
    }

    private void applyTenantFilter(LambdaQueryWrapper<AlertRecord> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq(AlertRecord::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(AlertRecord::getUserId).or().eq(AlertRecord::getUserId, userId));
        }
    }

    private Map<String, Object> toArbitrageWorkbenchItem(AlertRecord alertRecord) {
        if (alertRecord == null || alertRecord.getAlertType() != AlertType.ARBITRAGE_OPPORTUNITY) {
            return Map.of();
        }
        Map<String, Object> metadata = alertRecord.getMetadata() == null ? Map.of() : alertRecord.getMetadata();
        String lowExchange = stringValue(metadata.get("minExchange"));
        String highExchange = stringValue(metadata.get("maxExchange"));
        if (lowExchange.isBlank() || highExchange.isBlank()) {
            return Map.of();
        }

        BigDecimal lowPrice = toBigDecimal(metadata.get("minPrice"));
        BigDecimal highPrice = toBigDecimal(metadata.get("maxPrice"));
        double spreadPct = toDouble(metadata.get("spreadPct"));
        if (spreadPct <= 0.0d && alertRecord.getChangePercent() != null) {
            spreadPct = alertRecord.getChangePercent().doubleValue();
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("symbol", alertRecord.getSymbol());
        item.put("route", lowExchange + " -> " + highExchange);
        item.put("spread_pct", spreadPct);
        item.put("spread", toBigDecimal(metadata.get("spread")));
        item.put("duration_ms", toNullableLong(metadata.get("durationMs")));
        item.put("high_exchange", highExchange);
        item.put("high_price", highPrice);
        item.put("low_exchange", lowExchange);
        item.put("low_price", lowPrice);
        item.put("exchange_count", toNullableInt(metadata.get("exchangeCount")));
        item.put("detected_at", alertRecord.getTriggerTime());
        item.put("source_type", "mainline_alert");
        item.put("source_label", "主链实时套利预警");
        item.put("severity", alertRecord.getSeverity() == null ? "" : alertRecord.getSeverity().name());
        item.put("alert_id", alertRecord.getAlertId());
        return item;
    }

    private String stringValue(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private double toDouble(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return 0.0d;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (Exception ex) {
            return 0.0d;
        }
    }

    private Long toNullableLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (Exception ex) {
            return null;
        }
    }

    private Integer toNullableInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception ex) {
            return null;
        }
    }

    private BigDecimal toBigDecimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue());
        }
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private void applyTenantFilter(LambdaUpdateWrapper<AlertRecord> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq(AlertRecord::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(AlertRecord::getUserId).or().eq(AlertRecord::getUserId, userId));
        }
    }

    private boolean isAuthorized(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return false;
        }
        if (CurrentUserContext.isAdmin()) {
            return true;
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null && alertRecord.getTenantId() != null
                && !tenantId.equals(alertRecord.getTenantId())) {
            return false;
        }
        Long userId = CurrentUserContext.userIdOrNull();
        if (alertRecord.getUserId() == null) {
            return true;
        }
        return userId != null && userId.equals(alertRecord.getUserId());
    }
}
