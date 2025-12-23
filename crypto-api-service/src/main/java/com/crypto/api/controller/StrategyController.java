package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;
import com.crypto.api.service.StrategyService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 策略管理API控制器
 * 提供策略配置的增删改查接口
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping(value = "/api/strategies", produces = "application/json;charset=UTF-8")
public class StrategyController {

    private final StrategyService strategyService;

    public StrategyController(StrategyService strategyService) {
        this.strategyService = strategyService;
    }

    /**
     * 查询策略列表
     * <p>
     * GET /api/strategies?current=1&size=20
     * 如果不提供分页参数,返回所有策略(用于前端下拉列表)
     *
     * @param current 当前页码(可选)
     * @param size    每页大小(可选)
     * @return 策略列表或分页结果
     */
    @GetMapping
    public ApiResponse<?> queryStrategies(
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size) {

        log.debug("Query strategies, current: {}, size: {}", current, size);

        // 如果没有分页参数,返回所有策略(兼容前端)
        if (current == null && size == null) {
            List<StrategyConfig> allStrategies = strategyService.queryStrategies(1L, 1000L).getRecords();
            return ApiResponse.success(allStrategies);
        }

        // 返回分页结果
        PageResult<StrategyConfig> result = strategyService.queryStrategies(
            current != null ? current : 1L,
            size != null ? size : 20L
        );

        return ApiResponse.success(result);
    }

    /**
     * 根据ID获取策略详情
     * <p>
     * GET /api/strategies/{id}
     *
     * @param id 策略ID
     * @return 策略详情
     */
    @GetMapping("/{id}")
    public ApiResponse<StrategyConfig> getStrategyById(@PathVariable Long id) {
        log.debug("Get strategy by id: {}", id);

        StrategyConfig strategy = strategyService.getStrategyById(id);

        if (strategy == null) {
            return ApiResponse.notFound("Strategy not found: id=" + id);
        }

        return ApiResponse.success(strategy);
    }

    /**
     * 根据类型查询策略
     * <p>
     * GET /api/strategies/type/{strategyType}
     *
     * @param strategyType 策略类型
     * @return 策略列表
     */
    @GetMapping("/type/{strategyType}")
    public ApiResponse<List<StrategyConfig>> getStrategiesByType(@PathVariable String strategyType) {
        log.debug("Get strategies by type: {}", strategyType);

        List<StrategyConfig> strategies = strategyService.getStrategiesByType(strategyType);

        return ApiResponse.success(strategies);
    }

    /**
     * 查询所有启用的策略
     * <p>
     * GET /api/strategies/enabled
     *
     * @return 启用的策略列表
     */
    @GetMapping("/enabled")
    public ApiResponse<List<StrategyConfig>> getAllEnabledStrategies() {
        log.debug("Get all enabled strategies");

        List<StrategyConfig> strategies = strategyService.getAllEnabledStrategies();

        return ApiResponse.success(strategies);
    }

    /**
     * 创建策略
     * <p>
     * POST /api/strategies
     *
     * @param strategyDTO 策略DTO
     * @return 创建的策略
     */
    @PostMapping
    public ApiResponse<StrategyConfig> createStrategy(@RequestBody StrategyDTO strategyDTO) {
        log.info("Create strategy: name={}, type={}", strategyDTO.getStrategyName(), strategyDTO.getStrategyType());

        try {
            StrategyConfig strategy = strategyService.createStrategy(strategyDTO);
            return ApiResponse.success("Strategy created successfully", strategy);
        } catch (Exception e) {
            log.error("Failed to create strategy: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to create strategy: " + e.getMessage());
        }
    }

    /**
     * 更新策略
     * <p>
     * PUT /api/strategies/{id}
     *
     * @param id          策略ID
     * @param strategyDTO 策略DTO
     * @return 更新的策略
     */
    @PutMapping("/{id}")
    public ApiResponse<StrategyConfig> updateStrategy(
            @PathVariable Long id,
            @RequestBody StrategyDTO strategyDTO) {

        log.info("Update strategy: id={}, name={}", id, strategyDTO.getStrategyName());

        try {
            StrategyConfig strategy = strategyService.updateStrategy(id, strategyDTO);
            return ApiResponse.success("Strategy updated successfully", strategy);
        } catch (Exception e) {
            log.error("Failed to update strategy: {}", e.getMessage(), e);
            return ApiResponse.error("Failed to update strategy: " + e.getMessage());
        }
    }

    /**
     * 删除策略
     * <p>
     * DELETE /api/strategies/{id}
     *
     * @param id 策略ID
     * @return 操作结果
     */
    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteStrategy(@PathVariable Long id) {
        log.info("Delete strategy: id={}", id);

        if (id == null || id <= 0) {
            return ApiResponse.badRequest("Invalid strategy id");
        }

        boolean success = strategyService.deleteStrategy(id);

        if (success) {
            return ApiResponse.success("Strategy deleted successfully", null);
        } else {
            return ApiResponse.error("Failed to delete strategy");
        }
    }

    /**
     * 启用/禁用策略
     * <p>
     * PUT /api/strategies/{id}/toggle
     *
     * @param id      策略ID
     * @param enabled 启用状态(true-启用, false-禁用)
     * @return 操作结果
     */
    @PutMapping("/{id}/toggle")
    public ApiResponse<Void> toggleStrategyEnabled(
            @PathVariable Long id,
            @RequestParam Boolean enabled) {

        log.info("Toggle strategy: id={}, enabled={}", id, enabled);

        if (id == null || id <= 0 || enabled == null) {
            return ApiResponse.badRequest("Invalid parameters");
        }

        boolean success = strategyService.toggleStrategyEnabled(id, enabled);

        if (success) {
            String action = enabled ? "enabled" : "disabled";
            return ApiResponse.success("Strategy " + action + " successfully", null);
        } else {
            return ApiResponse.error("Failed to toggle strategy");
        }
    }

    /**
     * 根据交易对查询相关策略
     * <p>
     * GET /api/strategies/symbol/{symbol}
     *
     * @param symbol 交易对符号
     * @return 策略列表
     */
    @GetMapping("/symbol/{symbol}")
    public ApiResponse<List<StrategyConfig>> getStrategiesBySymbol(@PathVariable String symbol) {
        log.debug("Get strategies by symbol: {}", symbol);

        List<StrategyConfig> strategies = strategyService.getStrategiesBySymbol(symbol);

        return ApiResponse.success(strategies);
    }

    /**
     * 获取策略统计信息
     * <p>
     * GET /api/strategies/statistics
     *
     * @return 统计信息
     */
    @GetMapping("/statistics")
    public ApiResponse<Map<String, Object>> getStatistics() {
        log.debug("Get strategy statistics");

        Map<String, Object> statistics = new HashMap<>();

        // 按类型统计
        List<Map<String, Object>> typeStats = strategyService.countByType();
        statistics.put("byType", typeStats);

        // 启用的策略数量
        Long enabledCount = strategyService.countEnabled();
        statistics.put("enabledCount", enabledCount);

        // 总策略数量
        PageResult<StrategyConfig> allStrategies = strategyService.queryStrategies(1L, 1L);
        statistics.put("totalCount", allStrategies.getTotal());

        return ApiResponse.success(statistics);
    }

    /**
     * 验证策略配置
     * <p>
     * POST /api/strategies/validate
     *
     * @param strategyDTO 策略DTO
     * @return 验证结果
     */
    @PostMapping("/validate")
    public ApiResponse<Map<String, Object>> validateStrategy(@RequestBody StrategyDTO strategyDTO) {
        log.debug("Validate strategy: name={}", strategyDTO.getStrategyName());

        boolean valid = strategyService.validateStrategy(strategyDTO);

        Map<String, Object> result = new HashMap<>();
        result.put("valid", valid);

        if (valid) {
            return ApiResponse.success("Strategy configuration is valid", result);
        } else {
            return ApiResponse.badRequest("Strategy configuration is invalid");
        }
    }
}
