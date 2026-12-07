package com.crypto.api.service.strategy;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 交易策略注册表
 * <p>
 * Spring 容器自动注入所有 {@link TradingStrategy} 实现 Bean，
 * 按 {@link TradingStrategy#getStrategyType()} 建立索引。
 * 用法示例：
 * <pre>
 *   TradingStrategy strategy = registry.resolve("MACD");
 *   BacktestResult result = strategy.run(klines, params);
 * </pre>
 * </p>
 *
 */
@Slf4j
@Component
public class TradingStrategyRegistry {

    private final Map<String, TradingStrategy> registry;
    private final ApplicationContext applicationContext;

    public TradingStrategyRegistry(List<TradingStrategy> strategies, ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
        registry = strategies.stream()
                .collect(Collectors.toMap(
                        s -> s.getStrategyType().toUpperCase(Locale.ROOT),
                        Function.identity(),
                        (a, b) -> {
                            log.warn("Duplicate strategy type '{}': keeping {} over {}",
                                    a.getStrategyType(), a.getClass().getSimpleName(), b.getClass().getSimpleName());
                            return a;
                        }));
        log.info("TradingStrategyRegistry initialized with {} strategies: {}",
                registry.size(), registry.keySet());
    }

    /**
     * 按策略类型名（大小写不敏感）查找策略实现。
     *
     * @param strategyType 策略类型，如 "MACD"、"RSI"、"BOLLINGER"、"KDJ"
     * @return 对应的策略实现
     * @throws IllegalArgumentException 如果策略类型不存在
     */
    public TradingStrategy resolve(String strategyType) {
        if (strategyType == null) {
            throw new IllegalArgumentException("strategyType must not be null");
        }
        TradingStrategy strategy = registry.get(strategyType.toUpperCase(Locale.ROOT));
        if (strategy == null) {
            throw new IllegalArgumentException(
                    "Unknown strategy type '" + strategyType + "'. Supported: " + registry.keySet());
        }
        // 策略实现是 prototype Bean，每次获取新实例，避免不同回测之间串入滚动指标状态。
        return applicationContext.getBean(strategy.getClass());
    }

    /**
     * 判断某策略类型是否已注册。
     */
    public boolean supports(String strategyType) {
        return strategyType != null && registry.containsKey(strategyType.toUpperCase(Locale.ROOT));
    }

    /**
     * 返回所有已注册的策略类型集合。
     */
    public Set<String> supportedTypes() {
        return registry.keySet();
    }
}
