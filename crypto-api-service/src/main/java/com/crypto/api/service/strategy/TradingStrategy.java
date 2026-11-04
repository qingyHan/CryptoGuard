package com.crypto.api.service.strategy;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.common.entity.KlineData;

import java.util.List;

/**
 * 交易策略接口
 * <p>
 * 定义所有回测策略的统一契约，支持策略注册、发现和多态调用。
 * 遵循开闭原则（OCP）：新增策略只需实现本接口并注册为 Spring Bean，
 * 无需修改 {@code BacktestService} 的任何已有逻辑。
 * </p>
 *
 * <h3>设计模式</h3>
 * <ul>
 *   <li>Strategy Pattern：将策略算法封装在各自的类中，使得算法可以互相替换</li>
 *   <li>Open/Closed Principle：对扩展开放（新策略只需实现接口），对修改关闭</li>
 * </ul>
 *
 */
public interface TradingStrategy {

    /**
     * 策略唯一标识，对应 {@code BacktestParams.strategyType}。
     * 例如：{@code "MACD"}、{@code "RSI"}、{@code "BOLLINGER"}、{@code "KDJ"}。
     */
    String getStrategyType();

    /**
     * 策略中文显示名，用于日志和回测报告。
     */
    String getStrategyName();

    /**
     * 执行本策略所需的最少 K 线数量。
     */
    int getMinDataPoints();

    /**
     * 执行策略回测，返回完整的回测结果。
     *
     * @param klines K 线序列（时间升序）
     * @param params 回测参数（初始资金/手续费/滑点/仓位比例等）
     * @return 回测结果，包含权益曲线、交易记录和绩效指标
     * @throws IllegalArgumentException 当 {@code klines} 数量不足时
     */
    BacktestResult run(List<KlineData> klines, BacktestParams params);

    /**
     * 计算最后一根 K 线的信号：与 {@link #run} 同一套预热与逐根循环，因此在同一 K 线序列上与回测
     * 在该根给出的信号相同（模拟盘按此计算策略信号，FR-18）。
     *
     * @throws IllegalArgumentException K 线不足 {@link #requiredBars} 根，或最后一根没有收盘价
     */
    AbstractTradingStrategy.SignalResult latestSignal(List<KlineData> klines, BacktestParams params);

    /**
     * 校验策略参数（FR-12）：越界、无法解析或相互矛盾时抛出 {@link IllegalArgumentException} 并指明参数。
     * 提交回测（含任务）时在载入数据之前调用。
     */
    void validateParams(BacktestParams params);

    /** 让最后一根 K 线得到信号所需的最少 K 线数（含预热，随策略参数变化）。 */
    int requiredBars(BacktestParams params);
}
