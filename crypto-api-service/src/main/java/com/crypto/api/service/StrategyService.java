package com.crypto.api.service;

import com.crypto.api.dto.PageResult;
import com.crypto.api.dto.StrategyDTO;
import com.crypto.api.entity.StrategyConfig;

import java.util.List;
import java.util.Map;

/**
 * 策略服务接口
 * 提供策略配置的管理功能
 */
public interface StrategyService {

    /**
     * 分页查询策略列表
     *
     * @param current 当前页码
     * @param size    每页大小
     * @return 分页结果
     */
    PageResult<StrategyConfig> queryStrategies(Long current, Long size);

    /**
     * 当前用户可见的全部策略（FR-47：此前经分页取，被截到 100 条）。超过不分页上限时以 400 拒绝并提示分页。
     */
    List<StrategyConfig> listAllStrategies();

    /**
     * 根据类型查询策略
     *
     * @param strategyType 策略类型
     * @return 策略列表
     */
    List<StrategyConfig> getStrategiesByType(String strategyType);

    /**
     * 查询所有启用的策略
     *
     * @return 策略列表
     */
    List<StrategyConfig> getAllEnabledStrategies();

    /**
     * 查询所有需要由后台监控执行的启用策略。
     *
     * <p>该查询不应复用当前登录用户视角的过滤条件，否则后台任务会漏掉真实用户策略。</p>
     *
     * @return 策略列表
     */
    List<StrategyConfig> listEnabledStrategiesForMonitoring();

    /**
     * 根据ID查询策略
     *
     * @param id 策略ID
     * @return 策略配置
     */
    StrategyConfig getStrategyById(Long id);

    /**
     * 创建策略
     *
     * @param strategyDTO 策略DTO
     * @return 创建的策略
     */
    StrategyConfig createStrategy(StrategyDTO strategyDTO);

    /**
     * 更新策略
     *
     * @param id          策略ID
     * @param strategyDTO 策略DTO
     * @return 更新的策略
     */
    StrategyConfig updateStrategy(Long id, StrategyDTO strategyDTO);

    /**
     * 删除策略
     *
     * @param id 策略ID
     * @return 是否成功
     */
    boolean deleteStrategy(Long id);

    /**
     * 切换策略启用状态
     *
     * @param id      策略ID
     * @param enabled 启用状态
     * @return 是否成功
     */
    boolean toggleStrategyEnabled(Long id, Boolean enabled);

    /**
     * 更新策略触发信息
     *
     * @param id 策略ID
     * @return 是否成功
     */
    boolean updateTriggerInfo(Long id);

    /**
     * 根据交易对查询相关策略
     *
     * @param symbol 交易对符号
     * @return 策略列表
     */
    List<StrategyConfig> getStrategiesBySymbol(String symbol);

    /**
     * 统计各类型策略数量
     *
     * @return 统计结果
     */
    List<Map<String, Object>> countByType();

    /**
     * 统计启用的策略数量
     *
     * @return 启用数量
     */
    Long countEnabled();

    /**
     * 检查策略配置（FR-09）：名称、类型、交易对与按类型的参数规则（{@link StrategyParameterRules}）。
     *
     * @param strategyDTO 策略DTO
     * @return 全部问题；空表示可以保存
     */
    List<StrategyParameterRules.Problem> checkStrategy(StrategyDTO strategyDTO);
}
