package com.crypto.api.controller;

import com.crypto.api.dto.AlertQueryDTO;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.PageResult;
import com.crypto.api.service.AlertService;
import com.crypto.common.entity.AlertRecord;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 预警管理API控制器
 * 提供预警记录的查询、管理和统计接口
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/alerts")
public class AlertController {

    private final AlertService alertService;

    public AlertController(AlertService alertService) {
        this.alertService = alertService;
    }

    /**
     * 分页查询预警列表
     * <p>
     * GET /api/alerts?symbol=BTC&alertType=PRICE_SPIKE&severity=HIGH&isRead=false&current=1&size=20
     *
     * @param queryDTO 查询条件
     * @return 预警列表分页结果
     */
    @GetMapping
    public ApiResponse<PageResult<AlertRecord>> queryAlerts(AlertQueryDTO queryDTO) {
        log.debug("Query alerts with conditions: {}", queryDTO);

        try {
            PageResult<AlertRecord> result = alertService.queryAlerts(queryDTO);
            return ApiResponse.success(result);
        } catch (IllegalArgumentException e) {
            return ApiResponse.badRequest(e.getMessage());
        } catch (Exception e) {
            log.error("Failed to query alerts: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to query alerts: " + e.getMessage());
        }
    }

    /**
     * 获取预警详情
     * <p>
     * GET /api/alerts/{id}
     *
     * @param id 预警ID
     * @return 预警详情
     */
    @GetMapping("/{id}")
    public ApiResponse<AlertRecord> getAlertById(@PathVariable Long id) {
        log.debug("Get alert by id: {}", id);

        AlertRecord alert = alertService.getAlertById(id);

        if (alert == null) {
            return ApiResponse.notFound("Alert not found: id=" + id);
        }

        return ApiResponse.success(alert);
    }

    /**
     * 标记预警为已读
     * <p>
     * PUT /api/alerts/{id}/read
     *
     * @param id 预警ID
     * @return 操作结果
     */
    @PutMapping("/{id}/read")
    public ApiResponse<Void> markAsRead(@PathVariable Long id) {
        log.info("Mark alert as read: id={}", id);

        if (id == null || id <= 0) {
            return ApiResponse.badRequest("Invalid alert id");
        }

        boolean success = alertService.markAsRead(id);

        if (success) {
            return ApiResponse.success("Alert marked as read successfully", null);
        } else {
            return ApiResponse.error("Failed to mark alert as read");
        }
    }

    /**
     * 批量标记为已读
     * <p>
     * PUT /api/alerts/batch-read
     *
     * @param ids 预警ID列表
     * @return 操作结果
     */
    @PutMapping("/batch-read")
    public ApiResponse<Map<String, Object>> batchMarkAsRead(@RequestBody List<Long> ids) {
        log.info("Batch mark alerts as read: count={}", ids.size());

        int count = alertService.batchMarkAsRead(ids);

        Map<String, Object> result = new HashMap<>();
        result.put("total", ids.size());
        result.put("success", count);

        return ApiResponse.success(result);
    }

    /**
     * 删除预警
     * <p>
     * DELETE /api/alerts/{id}
     *
     * @param id 预警ID
     * @return 操作结果
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteAlert(@PathVariable Long id) {
        log.info("Delete alert: id={}", id);

        if (id == null || id <= 0) {
            return ApiResponse.badRequest("Invalid alert id");
        }

        boolean success = alertService.deleteAlert(id);

        if (success) {
            return ApiResponse.success("Alert deleted successfully", null);
        } else {
            return ApiResponse.error("Failed to delete alert");
        }
    }

    /**
     * 批量删除预警
     * <p>
     * DELETE /api/alerts/batch
     *
     * @param ids 预警ID列表
     * @return 操作结果
     */
    @DeleteMapping("/batch")
    public ApiResponse<Map<String, Object>> batchDeleteAlerts(@RequestBody List<Long> ids) {
        log.info("Batch delete alerts: count={}", ids.size());

        int count = alertService.batchDeleteAlerts(ids);

        Map<String, Object> result = new HashMap<>();
        result.put("total", ids.size());
        result.put("success", count);

        return ApiResponse.success(result);
    }

    /**
     * 获取预警统计信息
     * <p>
     * GET /api/alerts/statistics?startTime=xxx&endTime=xxx
     *
     * @param startTime 开始时间(可选)
     * @param endTime   结束时间(可选)
     * @return 统计信息
     */
    @GetMapping("/statistics")
    public ApiResponse<Map<String, Object>> getStatistics(
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime startTime,
            @RequestParam(required = false)
            @DateTimeFormat(pattern = "yyyy-MM-dd HH:mm:ss") LocalDateTime endTime) {

        log.debug("Get alert statistics, startTime: {}, endTime: {}", startTime, endTime);

        // 默认查询最近24小时
        if (startTime == null) {
            startTime = LocalDateTime.now().minusHours(24);
        }
        if (endTime == null) {
            endTime = LocalDateTime.now();
        }

        Map<String, Object> statistics = new HashMap<>();

        // 基本统计
        Map<String, Object> basicStats = alertService.getAlertStatistics(startTime, endTime);
        statistics.putAll(basicStats);

        // 按类型统计
        List<Map<String, Object>> typeStats = alertService.countByType(startTime, endTime);
        statistics.put("byType", typeStats);

        // 按严重程度统计
        List<Map<String, Object>> severityStats = alertService.countBySeverity(startTime, endTime);
        statistics.put("bySeverity", severityStats);

        // 未读数量
        Long unreadCount = alertService.countUnread();
        statistics.put("unreadCount", unreadCount);

        return ApiResponse.success(statistics);
    }

    /**
     * 获取交易对的最近预警
     * <p>
     * GET /api/alerts/recent/{symbol}?limit=10
     *
     * @param symbol 交易对符号
     * @param limit  限制数量(可选,默认10)
     * @return 最近预警列表
     */
    @GetMapping("/recent/{symbol}")
    public ApiResponse<List<AlertRecord>> getRecentAlerts(
            @PathVariable String symbol,
            @RequestParam(defaultValue = "10") int limit) {

        log.debug("Get recent alerts for symbol: {}, limit: {}", symbol, limit);

        List<AlertRecord> alerts = alertService.getRecentAlertsBySymbol(symbol, limit);

        return ApiResponse.success(alerts);
    }

    /**
     * 获取未读预警数量
     * <p>
     * GET /api/alerts/unread/count
     *
     * @return 未读数量
     */
    @GetMapping("/unread/count")
    public ApiResponse<Long> getUnreadCount() {
        log.debug("Get unread alert count");

        Long count = alertService.countUnread();

        return ApiResponse.success(count);
    }

    /**
     * 清理过期预警
     * <p>
     * DELETE /api/alerts/expired?days=30
     *
     * @param days 保留天数(可选,默认30天)
     * @return 删除数量
     */
    @DeleteMapping("/expired")
    public ApiResponse<Map<String, Object>> deleteExpiredAlerts(
            @RequestParam(defaultValue = "30") int days) {

        log.info("Delete expired alerts, keep days: {}", days);

        int count = alertService.deleteExpiredAlerts(days);

        Map<String, Object> result = new HashMap<>();
        result.put("deleted", count);
        result.put("keepDays", days);

        return ApiResponse.success(result);
    }
}
