package com.crypto.api.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.AlertQueryDTO;
import com.crypto.api.dto.PageResult;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.AlertBriefService;
import com.crypto.api.service.AlertCaseIndexService;
import com.crypto.api.service.AlertIngestionResult;
import com.crypto.api.service.AlertService;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertLifecycleStatus;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 预警服务实现
 * <p>
 * 基于 MyBatis Plus 实现预警记录的持久化操作，并处理多维度的查询请求。
 * 也是 Kafka 消费端落地数据的核心组件。
 * </p>
 */
@Slf4j
@Service
public class AlertServiceImpl implements AlertService {

    private static final int MAX_BATCH_IDS = 500;

    private static final String JSON_TYPE_HANDLER_MAPPING =
            "typeHandler=com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler";

    private final AlertRecordMapper alertRecordMapper;
    private final AlertBriefService alertBriefService;
    private final AlertCaseIndexService alertCaseIndexService;
    private final com.crypto.api.repository.AlertIngestionReceiptMapper receiptMapper;
    private final com.crypto.api.service.AlertNotificationRoutingService notificationRoutingService;

    @Value("${crypto.alert.dedup-suppression-minutes:5}")
    private int dedupSuppressionMinutes = 5;

    @Value("${crypto.alert.system-tenant-id:1}")
    private long systemTenantId = 1L;

    @jakarta.annotation.PostConstruct
    void validateSystemTenant() {
        if (systemTenantId <= 0) {
            throw new IllegalArgumentException("crypto.alert.system-tenant-id 必须为正整数");
        }
    }

    public AlertServiceImpl(AlertRecordMapper alertRecordMapper, AlertBriefService alertBriefService,
            AlertCaseIndexService alertCaseIndexService,
            com.crypto.api.repository.AlertIngestionReceiptMapper receiptMapper,
            com.crypto.api.service.AlertNotificationRoutingService notificationRoutingService) {
        this.alertRecordMapper = alertRecordMapper;
        this.alertBriefService = alertBriefService;
        this.alertCaseIndexService = alertCaseIndexService;
        this.receiptMapper = receiptMapper;
        this.notificationRoutingService = notificationRoutingService;
    }

    /**
     * 分页查询预警列表
     * <p>
     * 支持多条件组合查询，包括交易对符号、预警类型、严重程度、时间范围等。
     * 使用MyBatis Plus的LambdaQueryWrapper构建动态查询条件。
     *
     * @param queryDTO 查询条件对象，包含所有查询参数 and 分页信息
     * @return 分页结果，包含预警列表 and 分页信息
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
        LambdaQueryWrapper<AlertRecordPO> queryWrapper = new LambdaQueryWrapper<>();

        // 交易对符号模糊查询
        if (queryDTO.getSymbol() != null && !queryDTO.getSymbol().isEmpty()) {
            queryWrapper.like(AlertRecordPO::getSymbol, queryDTO.getSymbol());
        }

        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            queryWrapper.eq(AlertRecordPO::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            queryWrapper.and(qw -> qw.isNull(AlertRecordPO::getUserId).or().eq(AlertRecordPO::getUserId, userId));
        }

        // 预警类型
        if (queryDTO.getAlertType() != null) {
            queryWrapper.eq(AlertRecordPO::getAlertType, queryDTO.getAlertType());
        }

        // 严重程度
        if (queryDTO.getSeverity() != null) {
            queryWrapper.eq(AlertRecordPO::getSeverity, queryDTO.getSeverity());
        }

        // 是否已读
        if (queryDTO.getIsRead() != null) {
            queryWrapper.eq(AlertRecordPO::getIsRead, queryDTO.getIsRead());
        }

        if (queryDTO.getLifecycleStatus() != null) {
            queryWrapper.eq(AlertRecordPO::getLifecycleStatus, queryDTO.getLifecycleStatus());
        }

        // 时间范围
        LocalDateTime parsedStartTime = queryDTO.getParsedStartTime();
        LocalDateTime parsedEndTime = queryDTO.getParsedEndTime();
        if (parsedStartTime != null) {
            queryWrapper.ge(AlertRecordPO::getTriggerTime, parsedStartTime);
        }
        if (parsedEndTime != null) {
            queryWrapper.le(AlertRecordPO::getTriggerTime, parsedEndTime);
        }

        // 排序
        String orderBy = queryDTO.getOrderBy();
        boolean isDesc = "desc".equalsIgnoreCase(queryDTO.getOrderDirection());

        switch (orderBy) {
            case "trigger_time":
                queryWrapper.orderBy(true, !isDesc, AlertRecordPO::getTriggerTime);
                break;
            case "created_at":
                queryWrapper.orderBy(true, !isDesc, AlertRecordPO::getCreatedAt);
                break;
            case "severity":
                queryWrapper.orderBy(true, !isDesc, AlertRecordPO::getSeverity);
                break;
            default:
                queryWrapper.orderByDesc(AlertRecordPO::getTriggerTime);
        }

        // 分页查询
        Page<AlertRecordPO> page = new Page<>(queryDTO.getCurrent(), queryDTO.getSize());
        Page<AlertRecordPO> resultPage = alertRecordMapper.selectPage(page, queryWrapper);

        log.debug("查询预警列表：返回{}条，总计{}条", resultPage.getRecords().size(), resultPage.getTotal());

        List<AlertRecord> dtoList = resultPage.getRecords().stream()
                .map(AlertRecordPO::toDTO)
                .toList();

        return PageResult.of(resultPage.getCurrent(), resultPage.getSize(), resultPage.getTotal(), dtoList);
    }

    /**
     * 根据ID获取预警详情
     *
     * @param id 预警ID
     * @return 预警记录对象，如果不存在则返回null
     */
    @Override
    public AlertRecord getAlertById(Long id) {
        AlertRecordPO po = alertRecordMapper.selectById(id);
        if (po == null) {
            log.warn("预警记录不存在：id={}", id);
            return null;
        }
        AlertRecord alert = po.toDTO();
        if (!isAuthorized(alert)) {
            return null;
        }
        return alert;
    }

    @Override
    public AlertRecord getAlertByExternalId(String alertId) {
        if (alertId == null || alertId.isBlank()) {
            return null;
        }
        AlertRecordPO po = alertRecordMapper.selectByAlertId(alertId.trim());
        if (po == null || !isAuthorized(po.toDTO())) {
            return null;
        }
        return po.toDTO();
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
        AlertRecordPO existing = alertRecordMapper.selectById(id);
        if (existing == null || !isAuthorized(existing.toDTO())) {
            return false;
        }
        AlertLifecycleStatus nextLifecycle = existing.getLifecycleStatus() == AlertLifecycleStatus.RESOLVED
                ? AlertLifecycleStatus.RESOLVED : AlertLifecycleStatus.ACKED;
        LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecordPO::getId, id)
                .set(AlertRecordPO::getIsRead, true)
                .set(AlertRecordPO::getLifecycleStatus, nextLifecycle)
                .set(AlertRecordPO::getUpdatedAt, DateTimeUtil.nowUtc());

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
        if (ids.size() > MAX_BATCH_IDS) {
            throw new IllegalArgumentException("too many alert ids");
        }

        LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.in(AlertRecordPO::getId, ids)
                .set(AlertRecordPO::getIsRead, true)
                .setSql("lifecycle_status = CASE WHEN lifecycle_status = 'RESOLVED' THEN lifecycle_status ELSE 'ACKED' END")
                .set(AlertRecordPO::getUpdatedAt, DateTimeUtil.nowUtc());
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
        AlertRecordPO existing = alertRecordMapper.selectById(id);
        if (existing == null || !isAuthorized(existing.toDTO())) {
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
        if (ids.size() > MAX_BATCH_IDS) {
            throw new IllegalArgumentException("too many alert ids");
        }

        LambdaQueryWrapper<AlertRecordPO> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.in(AlertRecordPO::getId, ids);
        applyTenantFilter(queryWrapper);
        List<AlertRecordPO> candidates = alertRecordMapper.selectList(queryWrapper);

        List<Long> authorizedIds = candidates.stream()
                .map(AlertRecordPO::toDTO)
                .filter(this::isAuthorized)
                .map(AlertRecord::getId)
                .toList();

        if (authorizedIds.isEmpty()) {
            return 0;
        }

        LambdaQueryWrapper<AlertRecordPO> deleteWrapper = new LambdaQueryWrapper<>();
        deleteWrapper.in(AlertRecordPO::getId, authorizedIds);
        int count = alertRecordMapper.delete(deleteWrapper);
        log.info("批量删除预警：请求{}条，授权{}条，成功删除{}条", ids.size(), authorizedIds.size(), count);
        return count;
    }

    @Override
    public Map<String, Object> getAlertStatistics(LocalDateTime startTime, LocalDateTime endTime) {
        LocalDateTime safeStart = startTime != null ? startTime : DateTimeUtil.nowUtc().minusHours(24);
        LocalDateTime safeEnd = endTime != null ? endTime : DateTimeUtil.nowUtc();
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        Long userId = CurrentUserContext.isAdmin() ? null : CurrentUserContext.userIdOrNull();
        Map<String, Object> result = alertRecordMapper.getAlertStatistics(safeStart, safeEnd, tenantId, userId);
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
        Long userId = CurrentUserContext.isAdmin() ? null : CurrentUserContext.userIdOrNull();
        List<Map<String, Object>> result = alertRecordMapper.countByType(safeStart, safeEnd, tenantId, userId);
        return result != null ? result : List.of();
    }

    @Override
    public List<Map<String, Object>> countBySeverity(LocalDateTime startTime, LocalDateTime endTime) {
        LocalDateTime safeStart = startTime != null ? startTime : DateTimeUtil.nowUtc().minusHours(24);
        LocalDateTime safeEnd = endTime != null ? endTime : DateTimeUtil.nowUtc();
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        Long userId = CurrentUserContext.isAdmin() ? null : CurrentUserContext.userIdOrNull();
        List<Map<String, Object>> result = alertRecordMapper.countBySeverity(safeStart, safeEnd, tenantId, userId);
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
        QueryWrapper<AlertRecordPO> wrapper = new QueryWrapper<>();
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
        if (limit <= 0) {
            limit = 10;
        }
        if (limit > 100) {
            limit = 100;
        }
        String normalizedSymbol = symbol == null ? null : symbol.trim();
        QueryWrapper<AlertRecordPO> wrapper = new QueryWrapper<>();
        if (normalizedSymbol != null && !normalizedSymbol.isEmpty()) {
            wrapper.eq("symbol", normalizedSymbol);
        }
        wrapper.orderByDesc("trigger_time").last("LIMIT " + limit);
        applyTenantFilter(wrapper);
        return alertRecordMapper.selectList(wrapper).stream()
                .map(AlertRecordPO::toDTO)
                .toList();
    }

    @Override
    public List<Map<String, Object>> getArbitrageWorkbenchItems(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        int safeHours = Math.max(1, Math.min(recentHours, 168));
        int safeLimit = Math.max(10, Math.min(limit, 500));
        int fetchLimit = Math.max(safeLimit * 5, 1000);

        QueryWrapper<AlertRecordPO> wrapper = new QueryWrapper<>();
        wrapper.eq("alert_type", AlertType.ARBITRAGE_OPPORTUNITY.name())
                .ge("trigger_time", DateTimeUtil.nowUtc().minusHours(safeHours))
                .orderByDesc("trigger_time")
                .last("LIMIT " + fetchLimit);
        if (symbol != null && !symbol.isBlank()) {
            wrapper.eq("symbol", symbol.trim());
        }
        applyTenantFilter(wrapper);

        List<AlertRecordPO> rows = alertRecordMapper.selectList(wrapper);
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }

        String safeExchange = exchange == null ? "" : exchange.trim();
        double safeMinSpreadPct = minSpreadPct == null ? 0.0d : Math.max(minSpreadPct, 0.0d);

        List<Map<String, Object>> items = new ArrayList<>();
        for (AlertRecordPO row : rows) {
            Map<String, Object> item = toArbitrageWorkbenchItem(row.toDTO());
            if (item.isEmpty()) {
                continue;
            }
            Double rowSpreadPct = toDouble(item.get("spread_pct"));
            if (rowSpreadPct == null || rowSpreadPct < safeMinSpreadPct) {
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
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public boolean saveAlert(AlertRecord alertRecord) {
        AlertIngestionResult result = ingestAlert(alertRecord);
        return result.status() == AlertIngestionResult.Status.CREATED
                || result.status() == AlertIngestionResult.Status.ESCALATED;
    }

    @Override
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public AlertIngestionResult ingestAlert(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return AlertIngestionResult.invalid();
        }

        LocalDateTime now = DateTimeUtil.nowUtc();
        normalizeIncomingAlert(alertRecord, now);
        String eventKey = sha256(alertRecord.getTenantId() + "|" + alertRecord.getUserId()
                + "|" + alertRecord.getSourceExchange() + "|" + alertRecord.getAlertId());
        if (receiptMapper.claim(eventKey) == 0) {
            Long existingId = receiptMapper.findAlertId(eventKey);
            AlertRecordPO existing = existingId == null ? null : alertRecordMapper.selectById(existingId);
            // 历史告警清理后仍保留身份凭据，重放不能重新创建已经处理过的事件。
            return existing == null ? AlertIngestionResult.deduped(alertRecord)
                    : AlertIngestionResult.deduped(existing.toDTO());
        }
        AlertIngestionResult result = persistIncomingAlert(alertRecord, now);
        if (!result.persisted() || alertRecord.getId() == null) {
            throw new IllegalStateException("告警写入未产生持久化标识");
        }
        receiptMapper.complete(eventKey, alertRecord.getId());
        if (result.shouldNotify()) {
            notificationRoutingService.enqueueAlert(alertRecord);
        }
        return result;
    }

    private AlertIngestionResult persistIncomingAlert(AlertRecord alertRecord, LocalDateTime now) {
        AlertRecordPO active = findActiveAlert(alertRecord);
        if (active != null) {
            ActiveAlertMerge merge = mergeIntoActiveAlert(active, alertRecord, now);
            copyPersistedFields(merge.record(), alertRecord);
            log.debug("预警已收敛到活跃事件：fingerprint={}，dedupCount={}，escalated={}",
                    merge.record().getFingerprint(), alertRecord.getDedupCount(), merge.escalated());
            return merge.escalated()
                    ? AlertIngestionResult.escalated(alertRecord)
                    : AlertIngestionResult.deduped(alertRecord);
        }

        try {
            AlertRecordPO po = AlertRecordPO.fromDTO(alertRecord);
            int inserted = alertRecordMapper.insert(po);
            alertRecord.setId(po.getId());
            log.debug("保存预警记录：id={}，交易对={}，类型={}",
                    alertRecord.getId(), alertRecord.getSymbol(), alertRecord.getAlertType());
            if (inserted > 0) {
                requestBriefForCreatedAlert(alertRecord);
                return AlertIngestionResult.created(alertRecord);
            }
            return AlertIngestionResult.invalid();
        } catch (DuplicateKeyException ex) {
            // 活跃 fingerprint 唯一键消除 API 副本间的先查后插竞态；
            // 重新读取胜出记录并合并本次事件，避免并发摄取时丢失去重计数。
            AlertRecordPO winner = findActiveAlert(alertRecord);
            if (winner != null) {
                ActiveAlertMerge merge = mergeIntoActiveAlert(winner, alertRecord, now);
                copyPersistedFields(merge.record(), alertRecord);
                return merge.escalated()
                        ? AlertIngestionResult.escalated(alertRecord)
                        : AlertIngestionResult.deduped(alertRecord);
            }
            throw new IllegalStateException(
                    "active alert unique-key conflict without a readable winner");
        }
    }

    @Override
    @Transactional
    public boolean resolveAlert(Long id) {
        AlertRecordPO existing = alertRecordMapper.selectById(id);
        if (existing == null || !isAuthorized(existing.toDTO())) {
            return false;
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecordPO::getId, id)
                .set(AlertRecordPO::getLifecycleStatus, AlertLifecycleStatus.RESOLVED)
                .set(AlertRecordPO::getResolvedAt, now)
                .set(AlertRecordPO::getIsRead, true)
                .set(AlertRecordPO::getUpdatedAt, now);
        int updated = alertRecordMapper.update(null, updateWrapper);
        log.info("解除预警：id={}，结果={}", id, updated > 0 ? "成功" : "失败");
        if (updated > 0) {
            // RESOLVED 即异步归档进案例库（旁路，失败不影响解除结果）
            alertCaseIndexService.indexResolvedAlertAsync(existing);
        }
        return updated > 0;
    }

    @Override
    @Transactional
    public void updateAlertExplanation(Long alertId, String explanation) {
        if (alertId == null || explanation == null || explanation.isBlank()) {
            return;
        }
        AlertRecordPO existing = alertRecordMapper.selectById(alertId);
        if (existing == null) {
            return;
        }
        Map<String, Object> metadata = existing.getMetadata() == null
                ? new HashMap<>()
                : new HashMap<>(existing.getMetadata());
        metadata.put("explanation", explanation);
        LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
        updateWrapper.eq(AlertRecordPO::getId, alertId)
                .set(AlertRecordPO::getMetadata, metadata, JSON_TYPE_HANDLER_MAPPING)
                .set(AlertRecordPO::getUpdatedAt, DateTimeUtil.nowUtc());
        alertRecordMapper.update(null, updateWrapper);
    }

    private void normalizeIncomingAlert(AlertRecord alertRecord, LocalDateTime now) {
        if (alertRecord.getSymbol() == null || alertRecord.getSymbol().isBlank()
                || alertRecord.getAlertType() == null || alertRecord.getSeverity() == null) {
            throw new IllegalArgumentException("告警必须声明交易对、类型和严重程度");
        }
        if (alertRecord.getAlertId() == null || alertRecord.getAlertId().isBlank()) {
            alertRecord.setAlertId(AlertRecord.generateAlertId());
        }
        if (alertRecord.getTenantId() == null) {
            if (alertRecord.getUserId() != null || alertRecord.getStrategyId() != null) {
                throw new IllegalArgumentException("用户或策略告警必须由生产者声明租户，禁止自动归属");
            }
            // 公共市场流水线由部署绑定到一个运营工作区，不隐式分发到其他租户。
            alertRecord.setTenantId(systemTenantId);
        }
        if (alertRecord.getTenantId() <= 0 || (alertRecord.getUserId() != null && alertRecord.getUserId() <= 0)) {
            throw new IllegalArgumentException("告警租户和用户标识必须为正整数");
        }
        if (alertRecord.getSourceExchange() == null || alertRecord.getSourceExchange().isBlank()) {
            alertRecord.setSourceExchange("unknown");
        } else {
            alertRecord.setSourceExchange(alertRecord.getSourceExchange().trim().toLowerCase(java.util.Locale.ROOT));
        }
        if (alertRecord.getTriggerTime() == null) {
            alertRecord.setTriggerTime(now);
        }
        if (alertRecord.getCreatedAt() == null) {
            alertRecord.setCreatedAt(now);
        }
        if (alertRecord.getUpdatedAt() == null) {
            alertRecord.setUpdatedAt(now);
        }
        if (alertRecord.getIsRead() == null) {
            alertRecord.setIsRead(false);
        }
        if (alertRecord.getLifecycleStatus() == null) {
            alertRecord.setLifecycleStatus(AlertLifecycleStatus.OPEN);
        }
        if (alertRecord.getDedupCount() == null || alertRecord.getDedupCount() < 1) {
            alertRecord.setDedupCount(1);
        }
        if (alertRecord.getFirstSeenAt() == null) {
            alertRecord.setFirstSeenAt(alertRecord.getTriggerTime());
        }
        if (alertRecord.getLastSeenAt() == null) {
            alertRecord.setLastSeenAt(alertRecord.getTriggerTime());
        }
        if (alertRecord.getSuppressedUntil() == null) {
            alertRecord.setSuppressedUntil(now.plusMinutes(Math.max(1, dedupSuppressionMinutes)));
        }
        if (alertRecord.getRoutingChannel() == null || alertRecord.getRoutingChannel().isBlank()) {
            alertRecord.setRoutingChannel(resolveRoutingChannel(alertRecord.getSeverity()));
        }
        if (alertRecord.getFingerprint() == null || alertRecord.getFingerprint().isBlank()) {
            alertRecord.setFingerprint(buildFingerprint(alertRecord));
        }
    }

    private AlertRecordPO findActiveAlert(AlertRecord alertRecord) {
        if (alertRecord.getFingerprint() == null || alertRecord.getFingerprint().isBlank()) {
            return null;
        }
        LambdaQueryWrapper<AlertRecordPO> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(AlertRecordPO::getFingerprint, alertRecord.getFingerprint())
                .eq(AlertRecordPO::getTenantId, alertRecord.getTenantId())
                .in(AlertRecordPO::getLifecycleStatus, AlertLifecycleStatus.OPEN, AlertLifecycleStatus.ACKED)
                .orderByDesc(AlertRecordPO::getLastSeenAt)
                .last("LIMIT 1");
        if (alertRecord.getUserId() == null) {
            wrapper.isNull(AlertRecordPO::getUserId);
        } else {
            wrapper.eq(AlertRecordPO::getUserId, alertRecord.getUserId());
        }
        return alertRecordMapper.selectOne(wrapper);
    }

    private ActiveAlertMerge mergeIntoActiveAlert(
            AlertRecordPO initial,
            AlertRecord incoming,
            LocalDateTime now) {
        AlertRecordPO active = initial;
        for (int attempt = 0; attempt < 8; attempt++) {
            Integer expectedCount = active.getDedupCount();
            int dedupCount = Math.max(1, expectedCount == null ? 1 : expectedCount) + 1;
            boolean escalated = isSeverityEscalated(incoming.getSeverity(), active.getSeverity());
            AlertSeverity nextSeverity = escalated ? incoming.getSeverity() : active.getSeverity();
            LocalDateTime incomingSeenAt = incoming.getTriggerTime() == null ? now : incoming.getTriggerTime();
            LocalDateTime latestSeenAt = active.getLastSeenAt() == null
                    ? incomingSeenAt
                    : active.getLastSeenAt().isAfter(incomingSeenAt)
                    ? active.getLastSeenAt()
                    : incomingSeenAt;
            Map<String, Object> mergedMetadata = mergeAlertMetadata(active.toDTO(), incoming, dedupCount);

            LambdaUpdateWrapper<AlertRecordPO> updateWrapper = new LambdaUpdateWrapper<>();
            updateWrapper.eq(AlertRecordPO::getId, active.getId())
                    .in(AlertRecordPO::getLifecycleStatus,
                            AlertLifecycleStatus.OPEN, AlertLifecycleStatus.ACKED)
                    .set(AlertRecordPO::getAlertType, incoming.getAlertType())
                    .set(AlertRecordPO::getSeverity, nextSeverity)
                    .set(AlertRecordPO::getTriggerTime, latestSeenAt)
                    .set(AlertRecordPO::getCurrentPrice, incoming.getCurrentPrice())
                    .set(AlertRecordPO::getChangePercent, incoming.getChangePercent())
                    .set(AlertRecordPO::getMessage, incoming.getMessage())
                    .set(AlertRecordPO::getMetadata, mergedMetadata, JSON_TYPE_HANDLER_MAPPING)
                    .set(AlertRecordPO::getDqScore, incoming.getDqScore())
                    .set(AlertRecordPO::getLifecycleStatus, AlertLifecycleStatus.OPEN)
                    .set(AlertRecordPO::getDedupCount, dedupCount)
                    .set(AlertRecordPO::getLastSeenAt, latestSeenAt)
                    .set(AlertRecordPO::getSuppressedUntil,
                            now.plusMinutes(Math.max(1, dedupSuppressionMinutes)))
                    .set(AlertRecordPO::getRoutingChannel,
                            escalated ? resolveRoutingChannel(nextSeverity) : "suppressed")
                    .set(AlertRecordPO::getUpdatedAt, now);
            if (expectedCount == null) {
                updateWrapper.isNull(AlertRecordPO::getDedupCount);
            } else {
                updateWrapper.eq(AlertRecordPO::getDedupCount, expectedCount);
            }
            if (alertRecordMapper.update(null, updateWrapper) == 1) {
                active.setAlertType(incoming.getAlertType());
                active.setSeverity(nextSeverity);
                active.setTriggerTime(latestSeenAt);
                active.setCurrentPrice(incoming.getCurrentPrice());
                active.setChangePercent(incoming.getChangePercent());
                active.setMessage(incoming.getMessage());
                active.setMetadata(mergedMetadata);
                active.setDqScore(incoming.getDqScore());
                active.setLifecycleStatus(AlertLifecycleStatus.OPEN);
                active.setDedupCount(dedupCount);
                active.setLastSeenAt(latestSeenAt);
                active.setSuppressedUntil(now.plusMinutes(Math.max(1, dedupSuppressionMinutes)));
                active.setRoutingChannel(escalated ? resolveRoutingChannel(nextSeverity) : "suppressed");
                active.setUpdatedAt(now);
                return new ActiveAlertMerge(active, escalated);
            }
            AlertRecordPO refreshed = alertRecordMapper.selectById(active.getId());
            if (refreshed == null
                    || (refreshed.getLifecycleStatus() != AlertLifecycleStatus.OPEN
                    && refreshed.getLifecycleStatus() != AlertLifecycleStatus.ACKED)) {
                throw new IllegalStateException("active alert changed lifecycle during deduplication");
            }
            active = refreshed;
        }
        throw new IllegalStateException("active alert deduplication exceeded optimistic retry limit");
    }

    private record ActiveAlertMerge(AlertRecordPO record, boolean escalated) {
    }

    private Map<String, Object> mergeAlertMetadata(AlertRecord active, AlertRecord incoming, int dedupCount) {
        Map<String, Object> merged = new LinkedHashMap<>();
        if (incoming.getMetadata() != null) {
            merged.putAll(incoming.getMetadata());
        }
        Map<String, Object> existing = active.getMetadata();
        if (existing != null && existing.get("explanation") != null && !merged.containsKey("explanation")) {
            merged.put("explanation", existing.get("explanation"));
        }
        merged.put("dedupCount", dedupCount);
        merged.put("dedupFingerprint", active.getFingerprint());
        merged.put("lastSuppressedAlertId", incoming.getAlertId());
        return merged;
    }

    private void copyPersistedFields(AlertRecordPO persisted, AlertRecord incoming) {
        incoming.setId(persisted.getId());
        incoming.setAlertId(persisted.getAlertId());
        incoming.setSeverity(persisted.getSeverity());
        incoming.setLifecycleStatus(persisted.getLifecycleStatus());
        incoming.setFingerprint(persisted.getFingerprint());
        incoming.setDedupCount(persisted.getDedupCount());
        incoming.setFirstSeenAt(persisted.getFirstSeenAt());
        incoming.setLastSeenAt(persisted.getLastSeenAt());
        incoming.setResolvedAt(persisted.getResolvedAt());
        incoming.setSuppressedUntil(persisted.getSuppressedUntil());
        incoming.setRoutingChannel(persisted.getRoutingChannel());
        incoming.setCreatedAt(persisted.getCreatedAt());
        incoming.setUpdatedAt(persisted.getUpdatedAt());
        incoming.setMetadata(persisted.getMetadata());
    }

    private boolean isSeverityEscalated(AlertSeverity incoming, AlertSeverity current) {
        if (incoming == null || current == null) {
            return incoming != null && current == null;
        }
        return incoming.getLevel() > current.getLevel();
    }

    private void requestBriefForCreatedAlert(AlertRecord alertRecord) {
        if (alertBriefService == null || alertRecord == null) {
            return;
        }
        AlertSeverity severity = alertRecord.getSeverity();
        if (severity == AlertSeverity.CRITICAL || severity == AlertSeverity.HIGH) {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        alertBriefService.submitBriefGeneration(alertRecord);
                    }
                });
            } else {
                alertBriefService.submitBriefGeneration(alertRecord);
            }
        }
    }

    private String resolveRoutingChannel(AlertSeverity severity) {
        if (severity == AlertSeverity.CRITICAL || severity == AlertSeverity.HIGH) {
            return "priority";
        }
        return "realtime";
    }

    private String buildFingerprint(AlertRecord alertRecord) {
        String symbol = stringValue(alertRecord.getSymbol()).toUpperCase();
        String route = "";
        Map<String, Object> metadata = alertRecord.getMetadata();
        if (metadata != null) {
            route = stringValue(metadata.getOrDefault("fingerprintHint",
                    stringValue(metadata.get("minExchange")) + ">" + stringValue(metadata.get("maxExchange"))));
        }
        String raw = String.join("|",
                stringValue(alertRecord.getTenantId()),
                stringValue(alertRecord.getUserId()),
                stringValue(alertRecord.getSourceExchange()).toLowerCase(),
                stringValue(alertRecord.getStrategyId()),
                alertRecord.getAlertType() == null ? "UNKNOWN" : alertRecord.getAlertType().name(),
                symbol,
                route);
        return sha256(raw);
    }

    private String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder builder = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                builder.append(String.format("%02x", b));
            }
            return builder.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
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
        if (!CurrentUserContext.isAdmin() && !CurrentUserContext.isOps()) {
            throw com.crypto.api.exception.BusinessException.forbidden("清理过期预警");
        }
        int keepDays = days <= 0 ? 30 : days;
        int count = alertRecordMapper.deleteExpiredAlerts(keepDays, CurrentUserContext.tenantIdOrDefault());

        log.info("清理过期预警：删除{}条（保留{}天）", count, keepDays);
        return count;
    }

    private void applyTenantFilter(QueryWrapper<AlertRecordPO> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq("tenant_id", tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull("user_id").or().eq("user_id", userId));
        }
    }

    private void applyTenantFilter(LambdaQueryWrapper<AlertRecordPO> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq(AlertRecordPO::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(AlertRecordPO::getUserId).or().eq(AlertRecordPO::getUserId, userId));
        }
    }

    private void applyTenantFilter(LambdaUpdateWrapper<AlertRecordPO> wrapper) {
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId != null) {
            wrapper.eq(AlertRecordPO::getTenantId, tenantId);
        }
        if (!CurrentUserContext.isAdmin()) {
            Long userId = CurrentUserContext.userIdOrNull();
            wrapper.and(qw -> qw.isNull(AlertRecordPO::getUserId).or().eq(AlertRecordPO::getUserId, userId));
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

        // 净价差成本分解：ArbitrageAnalysisFunction 输出 netSpreadPct/grossSpreadPct/
        // net/gross 已是百分数，成本字段为小数比例；仅缺失净值时使用旧行 changePercent。
        Double netSpreadPct = toDouble(metadata.get("netSpreadPct"));
        if (netSpreadPct == null) {
            netSpreadPct = toDouble(alertRecord.getChangePercent());
        }
        Double grossSpreadPct = toDouble(metadata.get("grossSpreadPct"));

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("symbol", alertRecord.getSymbol());
        item.put("route", lowExchange + " -> " + highExchange);
        // spread_pct 维持"净价差%"语义（topSymbols/topRoutes 据此排序与展示真实可套利空间）
        item.put("spread_pct", netSpreadPct);
        item.put("spread", toBigDecimal(metadata.get("spread")));
        // 成本瀑布分解（前端机会卡片：毛价差 − 往返成本 = 净价差）
        item.put("net_spread_pct", netSpreadPct);
        item.put("gross_spread_pct", grossSpreadPct);
        item.put("round_trip_cost_pct", ratioToPercent(metadata.get("roundTripCost")));
        item.put("buy_leg_fee_pct", ratioToPercent(metadata.get("buyLegFee")));
        item.put("sell_leg_fee_pct", ratioToPercent(metadata.get("sellLegFee")));
        item.put("slippage_buffer_pct", ratioToPercent(metadata.get("slippageBuffer")));
        item.put("confidence", metadata.containsKey("confidence") ? toDouble(metadata.get("confidence")) : null);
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

    private Double toDouble(Object value) {
        if (!(value instanceof Number) && !(value instanceof String)) return null;
        try {
            double number = Double.parseDouble(String.valueOf(value));
            return Double.isFinite(number) ? number : null;
        } catch (Exception ex) {
            return null;
        }
    }

    private Double ratioToPercent(Object value) {
        Double number = toDouble(value);
        return number == null ? null : toDouble(number * 100.0);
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

    private boolean isAuthorized(AlertRecord alertRecord) {
        if (alertRecord == null) {
            return false;
        }
        if (CurrentUserContext.isAdmin()) {
            return true;
        }
        Long tenantId = CurrentUserContext.tenantIdOrDefault();
        if (tenantId == null || alertRecord.getTenantId() == null
                || !tenantId.equals(alertRecord.getTenantId())) {
            return false;
        }
        Long userId = CurrentUserContext.userIdOrNull();
        if (alertRecord.getUserId() == null) {
            return true;
        }
        return userId != null && userId.equals(alertRecord.getUserId());
    }
}
