package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.entity.InstrumentDim;
import com.crypto.api.repository.InstrumentDimMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 启动时补齐核心交易对映射（幂等）
 * 用于兼容已有 MySQL 数据卷，避免仅依赖 init.sql 首次初始化。
 */
@Slf4j
@Component
public class InstrumentSeedBootstrapInitializer implements CommandLineRunner {

    private static final List<Seed> CORE_SEEDS = List.of(
            // USDT
            new Seed("okx", "BTC-USDT", "BTC-USDT", "BTC", "USDT", 1),
            new Seed("okx", "ETH-USDT", "ETH-USDT", "ETH", "USDT", 1),
            new Seed("okx", "BNB-USDT", "BNB-USDT", "BNB", "USDT", 1),
            new Seed("okx", "SOL-USDT", "SOL-USDT", "SOL", "USDT", 1),
            new Seed("binance", "BTCUSDT", "BTC-USDT", "BTC", "USDT", 1),
            new Seed("binance", "ETHUSDT", "ETH-USDT", "ETH", "USDT", 1),
            new Seed("binance", "BNBUSDT", "BNB-USDT", "BNB", "USDT", 1),
            new Seed("binance", "SOLUSDT", "SOL-USDT", "SOL", "USDT", 1),
            new Seed("bybit", "BTCUSDT", "BTC-USDT", "BTC", "USDT", 1),
            new Seed("bybit", "ETHUSDT", "ETH-USDT", "ETH", "USDT", 1),
            new Seed("bybit", "BNBUSDT", "BNB-USDT", "BNB", "USDT", 1),
            new Seed("bybit", "SOLUSDT", "SOL-USDT", "SOL", "USDT", 1),

            // USDC
            new Seed("okx", "BTC-USDC", "BTC-USDC", "BTC", "USDC", 1),
            new Seed("okx", "ETH-USDC", "ETH-USDC", "ETH", "USDC", 1),
            new Seed("okx", "BNB-USDC", "BNB-USDC", "BNB", "USDC", 1),
            new Seed("okx", "SOL-USDC", "SOL-USDC", "SOL", "USDC", 1),
            new Seed("binance", "BTCUSDC", "BTC-USDC", "BTC", "USDC", 1),
            new Seed("binance", "ETHUSDC", "ETH-USDC", "ETH", "USDC", 1),
            new Seed("binance", "BNBUSDC", "BNB-USDC", "BNB", "USDC", 1),
            new Seed("binance", "SOLUSDC", "SOL-USDC", "SOL", "USDC", 1),
            new Seed("bybit", "BTCUSDC", "BTC-USDC", "BTC", "USDC", 1),
            new Seed("bybit", "ETHUSDC", "ETH-USDC", "ETH", "USDC", 1),
            new Seed("bybit", "BNBUSDC", "BNB-USDC", "BNB", "USDC", 1),
            new Seed("bybit", "SOLUSDC", "SOL-USDC", "SOL", "USDC", 1),

            // BTC quote
            new Seed("okx", "ETH-BTC", "ETH-BTC", "ETH", "BTC", 1),
            new Seed("okx", "BNB-BTC", "BNB-BTC", "BNB", "BTC", 1),
            new Seed("okx", "SOL-BTC", "SOL-BTC", "SOL", "BTC", 1),
            new Seed("binance", "ETHBTC", "ETH-BTC", "ETH", "BTC", 1),
            new Seed("binance", "BNBBTC", "BNB-BTC", "BNB", "BTC", 1),
            new Seed("binance", "SOLBTC", "SOL-BTC", "SOL", "BTC", 1),
            new Seed("bybit", "ETHBTC", "ETH-BTC", "ETH", "BTC", 1),
            new Seed("bybit", "BNBBTC", "BNB-BTC", "BNB", "BTC", 1),
            new Seed("bybit", "SOLBTC", "SOL-BTC", "SOL", "BTC", 1),

            // ETH quote
            new Seed("okx", "BNB-ETH", "BNB-ETH", "BNB", "ETH", 1),
            new Seed("okx", "SOL-ETH", "SOL-ETH", "SOL", "ETH", 1),
            new Seed("binance", "BNBETH", "BNB-ETH", "BNB", "ETH", 1),
            new Seed("binance", "SOLETH", "SOL-ETH", "SOL", "ETH", 1),
            new Seed("bybit", "BNBETH", "BNB-ETH", "BNB", "ETH", 1),
            new Seed("bybit", "SOLETH", "SOL-ETH", "SOL", "ETH", 1));

    private final InstrumentDimMapper instrumentDimMapper;

    public InstrumentSeedBootstrapInitializer(InstrumentDimMapper instrumentDimMapper) {
        this.instrumentDimMapper = instrumentDimMapper;
    }

    @Transactional
    @Override
    public void run(String... args) {
        int inserted = 0;
        int updated = 0;
        for (Seed seed : CORE_SEEDS) {
            UpsertResult result = upsert(seed);
            if (result == UpsertResult.INSERTED) {
                inserted++;
            } else if (result == UpsertResult.UPDATED) {
                updated++;
            }
        }
        if (inserted > 0 || updated > 0) {
            log.info("Instrument seed bootstrap finished: inserted={}, updated={}, totalSeeds={}",
                    inserted, updated, CORE_SEEDS.size());
        }
    }

    private UpsertResult upsert(Seed seed) {
        LambdaQueryWrapper<InstrumentDim> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(InstrumentDim::getExchange, seed.exchange())
                .eq(InstrumentDim::getSourceSymbol, seed.sourceSymbol())
                .last("LIMIT 1");
        InstrumentDim existed = instrumentDimMapper.selectOne(wrapper);
        LocalDateTime now = DateTimeUtil.nowUtc();
        if (existed == null) {
            InstrumentDim insert = InstrumentDim.builder()
                    .exchange(seed.exchange())
                    .sourceSymbol(seed.sourceSymbol())
                    .stdSymbol(seed.stdSymbol())
                    .baseCurrency(seed.baseCurrency())
                    .quoteCurrency(seed.quoteCurrency())
                    .status(seed.status())
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            instrumentDimMapper.insert(insert);
            return UpsertResult.INSERTED;
        }

        boolean changed = false;
        if (!safeEquals(existed.getStdSymbol(), seed.stdSymbol())) {
            existed.setStdSymbol(seed.stdSymbol());
            changed = true;
        }
        if (!safeEquals(existed.getBaseCurrency(), seed.baseCurrency())) {
            existed.setBaseCurrency(seed.baseCurrency());
            changed = true;
        }
        if (!safeEquals(existed.getQuoteCurrency(), seed.quoteCurrency())) {
            existed.setQuoteCurrency(seed.quoteCurrency());
            changed = true;
        }
        if (!safeEquals(existed.getStatus(), seed.status())) {
            existed.setStatus(seed.status());
            changed = true;
        }
        if (!changed) {
            return UpsertResult.SKIPPED;
        }
        existed.setUpdatedAt(now);
        instrumentDimMapper.updateById(existed);
        return UpsertResult.UPDATED;
    }

    private boolean safeEquals(Object a, Object b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.equals(b);
    }

    private record Seed(
            String exchange,
            String sourceSymbol,
            String stdSymbol,
            String baseCurrency,
            String quoteCurrency,
            Integer status) {
    }

    private enum UpsertResult {
        INSERTED,
        UPDATED,
        SKIPPED
    }
}
