package com.crypto.api.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.PageResult;
import com.crypto.api.entity.SymbolConfig;
import com.crypto.api.service.SymbolConfigService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 交易对配置管理控制器
 * 提供交易对的增删改查功能
 *
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/symbol-config")
public class SymbolConfigController {

    @Autowired
    private SymbolConfigService symbolConfigService;

    /**
     * 查询所有启用的交易对
     */
    @GetMapping("/active")
    public ApiResponse<List<SymbolConfig>> getActiveSymbols() {
        List<SymbolConfig> symbols = symbolConfigService.getAllActiveSymbols();
        return ApiResponse.success(symbols);
    }

    /**
     * 分页查询交易对配置
     */
    @GetMapping("/page")
    public ApiResponse<PageResult<SymbolConfig>> querySymbolConfigs(
            @RequestParam(defaultValue = "1") Long current,
            @RequestParam(defaultValue = "20") Long size,
            @RequestParam(required = false) String symbol,
            @RequestParam(required = false) Boolean isActive) {

        Page<SymbolConfig> page = symbolConfigService.querySymbolConfigs(current, size, symbol, isActive);

        PageResult<SymbolConfig> result = new PageResult<>();
        result.setRecords(page.getRecords());
        result.setTotal(page.getTotal());
        result.setPages(page.getPages());
        result.setCurrent(page.getCurrent());
        result.setSize(page.getSize());

        return ApiResponse.success(result);
    }

    /**
     * 根据ID获取交易对配置
     */
    @GetMapping("/{id}")
    public ApiResponse<SymbolConfig> getSymbolConfigById(@PathVariable Long id) {
        SymbolConfig config = symbolConfigService.getById(id);
        if (config == null) {
            return ApiResponse.error("交易对配置不存在");
        }
        return ApiResponse.success(config);
    }

    /**
     * 新增交易对配置
     */
    @PostMapping
    public ApiResponse<String> addSymbolConfig(@RequestBody SymbolConfig config) {
        // 参数校验
        if (config.getSymbol() == null || config.getSymbol().isEmpty()) {
            return ApiResponse.error("交易对符号不能为空");
        }
        if (config.getBaseCurrency() == null || config.getBaseCurrency().isEmpty()) {
            return ApiResponse.error("基础货币不能为空");
        }
        if (config.getQuoteCurrency() == null || config.getQuoteCurrency().isEmpty()) {
            return ApiResponse.error("计价货币不能为空");
        }

        boolean success = symbolConfigService.addSymbolConfig(config);
        if (success) {
            log.info("Successfully added symbol config: {}", config.getSymbol());
            return ApiResponse.success("添加成功");
        } else {
            return ApiResponse.error("添加失败，交易对可能已存在");
        }
    }

    /**
     * 更新交易对配置
     */
    @PutMapping("/{id}")
    public ApiResponse<String> updateSymbolConfig(
            @PathVariable Long id,
            @RequestBody SymbolConfig config) {

        config.setId(id);
        boolean success = symbolConfigService.updateSymbolConfig(config);
        if (success) {
            log.info("Successfully updated symbol config ID: {}", id);
            return ApiResponse.success("更新成功");
        } else {
            return ApiResponse.error("更新失败");
        }
    }

    /**
     * 删除交易对配置
     */
    @DeleteMapping("/{id}")
    public ApiResponse<String> deleteSymbolConfig(@PathVariable Long id) {
        boolean success = symbolConfigService.deleteSymbolConfig(id);
        if (success) {
            log.info("Successfully deleted symbol config ID: {}", id);
            return ApiResponse.success("删除成功");
        } else {
            return ApiResponse.error("删除失败");
        }
    }

    /**
     * 启用/禁用交易对
     */
    @PatchMapping("/{id}/toggle")
    public ApiResponse<String> toggleSymbolStatus(
            @PathVariable Long id,
            @RequestParam boolean isActive) {

        boolean success = symbolConfigService.toggleSymbolStatus(id, isActive);
        if (success) {
            log.info("Successfully toggled symbol config ID: {} to {}", id, isActive);
            return ApiResponse.success(isActive ? "已启用" : "已禁用");
        } else {
            return ApiResponse.error("操作失败");
        }
    }

    /**
     * 批量删除交易对配置
     */
    @DeleteMapping("/batch")
    public ApiResponse<String> batchDelete(@RequestBody List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ApiResponse.error("请选择要删除的交易对");
        }

        boolean success = symbolConfigService.batchDelete(ids);
        if (success) {
            log.info("Successfully batch deleted {} symbol configs", ids.size());
            return ApiResponse.success("批量删除成功");
        } else {
            return ApiResponse.error("批量删除失败");
        }
    }

    /**
     * 获取所有可采集的交易对
     */
    @GetMapping("/collectable")
    public ApiResponse<List<SymbolConfig>> getCollectableSymbols() {
        List<SymbolConfig> symbols = symbolConfigService.getCollectableSymbols();
        return ApiResponse.success(symbols);
    }
}
