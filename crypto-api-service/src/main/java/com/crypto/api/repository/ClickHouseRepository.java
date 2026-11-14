package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * ClickHouse查询Repository
 * <p>
 * 用于查询ClickHouse中的K线数据和交易数据。
 * 使用JdbcTemplate执行SQL查询，将结果映射为Java对象。
 * <p>
 * <b>主要功能：</b>
 * <ul>
 * <li><b>K线数据查询：</b>支持按交易对、时间周期、时间范围查询K线数据</li>
 * <li><b>最新K线查询：</b>获取指定交易对和周期的最新K线数据</li>
 * <li><b>24小时统计：</b>计算24小时内的最高价、最低价、成交量等统计信息</li>
 * <li><b>交易对列表：</b>查询数据库中所有交易对列表</li>
 * <li><b>数据统计：</b>统计K线数据总数和按交易对统计</li>
 * </ul>
 * <p>
 * <b>数据来源：</b>
 * 优先从 ClickHouse canonical {@code dws_kline_*} 表读取；迁移期由
 * {@code ClickHouseKlineRepository} 按显式兼容策略回退到 legacy 表。
 */
@Repository
public class ClickHouseRepository {
    /** canonical 与兼容读取共同保证的安全页容量，不是历史窗口的总行数上限。 */
    public static final int KLINE_PAGE_SIZE = 50_000;

    private final ClickHouseKlineRepository klineRepository;
    private final ClickHouseMetadataRepository metadataRepository;
    private final ClickHouseDqRepository dqRepository;
    private final ClickHouseArbitrageRepository arbitrageRepository;
    private final ClickHouseSourceHealthRepository sourceHealthRepository;

    public ClickHouseRepository(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this(clickHouseJdbcTemplate, false);
    }

    @Autowired
    public ClickHouseRepository(
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            @Value("${crypto.kline.canonical-strict-mode:false}") boolean canonicalStrictMode) {
        this.klineRepository = new ClickHouseKlineRepository(clickHouseJdbcTemplate, canonicalStrictMode);
        this.metadataRepository = new ClickHouseMetadataRepository(clickHouseJdbcTemplate);
        this.dqRepository = new ClickHouseDqRepository(clickHouseJdbcTemplate);
        this.arbitrageRepository = new ClickHouseArbitrageRepository(clickHouseJdbcTemplate);
        this.sourceHealthRepository = new ClickHouseSourceHealthRepository(clickHouseJdbcTemplate);
    }

    public boolean supportsCanonicalKlineInterval(String interval) {
        return klineRepository.supportsCanonicalKlineInterval(interval);
    }

    /**
     * 查询K线数据
     * <p>
     * 根据交易对符号、时间周期、时间范围等条件查询K线数据。
     * 支持可选的时间范围和数量限制，按开盘时间倒序排列。
     *
     * @param symbol    交易对符号，如"BTCUSDT"、"ETHUSDT"
     * @param interval  时间周期，如"1m"、"1h"、"1d"
     * @param startTime 开始时间，可选，格式：LocalDateTime
     * @param endTime   结束时间，可选，格式：LocalDateTime
     * @param limit     限制数量，可选，如果指定则限制返回数量
     * @return K线数据列表，按开盘时间倒序排列
     * @throws RuntimeException 如果查询失败
     */
    public List<KlineData> queryKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        return klineRepository.queryKlineData(symbol, interval, startTime, endTime, limit);
    }

    /**
     * 查询 canonical K 线数据。
     *
     * <p>优先读取 `dws_kline_*`，若 interval 当前没有 canonical 表或查询失败，
     * 自动回退到 legacy `kline_data`，保证迁移期间服务路径稳定。</p>
     */
    public List<KlineData> queryCanonicalKlineData(String symbol, String interval,
            LocalDateTime startTime, LocalDateTime endTime, Integer limit) {
        return klineRepository.queryCanonicalKlineData(symbol, interval, startTime, endTime, limit);
    }

    /**
     * 查询最新的K线数据
     *
     * @param symbol   交易对符号
     * @param interval 时间周期
     * @return 最新的K线数据
     */
    public KlineData queryLatestKline(String symbol, String interval) {
        return klineRepository.queryLatestKline(symbol, interval);
    }

    public KlineData queryLatestCanonicalKline(String symbol, String interval) {
        return klineRepository.queryLatestCanonicalKline(symbol, interval);
    }

    /**
     * 批量查询最新的K线数据
     *
     * @param symbols   交易对列表
     * @param interval  时间周期
     * @return key=symbol, value=最新K线
     */
    public Map<String, KlineData> queryLatestKlinesBatch(List<String> symbols, String interval) {
        return klineRepository.queryLatestKlinesBatch(symbols, interval);
    }

    public Map<String, KlineData> queryLatestCanonicalKlinesBatch(List<String> symbols, String interval) {
        return klineRepository.queryLatestCanonicalKlinesBatch(symbols, interval);
    }

    /**
     * 查询指定分钟前的K线数据
     * 用于计算涨跌幅
     *
     * @param symbol        交易对符号
     * @param interval      时间周期
     * @param minutesOffset 分钟偏移量（如5表示5分钟前）
     * @return 指定时间前的K线数据
     */
    public KlineData queryKlineByTimeOffset(String symbol, String interval, int minutesOffset) {
        return klineRepository.queryKlineByTimeOffset(symbol, interval, minutesOffset);
    }

    /**
     * 获取N分钟前的开盘价
     * @param symbol 交易对
     * @param minutes 分钟数
     * @return 开盘价
     */
    public java.math.BigDecimal getOpenPriceBefore(String symbol, int minutes) {
        return klineRepository.getOpenPriceBefore(symbol, minutes);
    }

    public java.math.BigDecimal getCanonicalOpenPriceBefore(String symbol, int minutes) {
        return klineRepository.getCanonicalOpenPriceBefore(symbol, minutes);
    }

    /**
     * 查询24小时统计数据
     * 使用数据库中最新24小时的数据而非当前时间计算
     *
     * @param symbol 交易对符号
     * @return 统计数据(Map格式)
     */
    public java.util.Map<String, Object> query24hStatistics(String symbol) {
        return klineRepository.query24hStatistics(symbol);
    }

    /**
     * 批量查询24小时统计数据
     *
     * @param symbols 交易对列表
     * @return key=symbol, value=统计数据
     */
    public Map<String, Map<String, Object>> query24hStatisticsBatch(List<String> symbols) {
        return klineRepository.query24hStatisticsBatch(symbols);
    }

    public Map<String, Map<String, Object>> queryCanonical24hStatisticsBatch(List<String> symbols) {
        return klineRepository.queryCanonical24hStatisticsBatch(symbols);
    }

    /**
     * 批量获取N分钟前的开盘价
     *
     * @param symbols 交易对列表
     * @param minutes 分钟数
     * @return key=symbol, value=open price
     */
    public Map<String, java.math.BigDecimal> getOpenPriceBeforeBatch(List<String> symbols, int minutes) {
        return klineRepository.getOpenPriceBeforeBatch(symbols, minutes);
    }

    public Map<String, java.math.BigDecimal> getCanonicalOpenPriceBeforeBatch(List<String> symbols, int minutes) {
        return klineRepository.getCanonicalOpenPriceBeforeBatch(symbols, minutes);
    }

    /**
     * 查询交易对列表
     *
     * @return 交易对列表
     */
    public List<String> querySymbolList() {
        return metadataRepository.querySymbolList();
    }

    /**
     * 查询数据库中K线数据总数
     *
     * @return 总数
     */
    public Long countKlineData() {
        return metadataRepository.countKlineData();
    }

    /**
     * 查询某个交易对的K线数据数量
     *
     * @param symbol 交易对符号
     * @return 数量
     */
    public Long countKlineBySymbol(String symbol) {
        return metadataRepository.countKlineBySymbol(symbol);
    }

    /**
     * 查询DQ指标趋势
     *
     * @param limit 返回条数
     * @return 指标列表
     */
    public List<java.util.Map<String, Object>> queryDqMetrics(int limit) {
        return dqRepository.queryDqMetrics(limit);
    }

    /**
     * 查询源健康指标趋势
     *
     * @param limit 返回条数
     * @return 指标列表
     */
    public List<java.util.Map<String, Object>> querySourceHealthMetrics(int limit) {
        return sourceHealthRepository.querySourceHealthMetrics(limit);
    }

    /**
     * 查询套利机会摘要。
     */
    public java.util.Map<String, Object> queryArbitrageSummary(int recentHours) {
        return arbitrageRepository.queryArbitrageSummary(recentHours);
    }

    /**
     * 查询套利活跃交易对 TopN。
     */
    public List<java.util.Map<String, Object>> queryArbitrageSymbolSummary(int recentHours, int limit) {
        return arbitrageRepository.queryArbitrageSymbolSummary(recentHours, limit);
    }

    /**
     * 查询套利交易所路线 TopN。
     */
    public List<java.util.Map<String, Object>> queryArbitrageRouteSummary(int recentHours, int limit) {
        return arbitrageRepository.queryArbitrageRouteSummary(recentHours, limit);
    }

    /**
     * 查询套利明细。
     */
    public List<java.util.Map<String, Object>> queryArbitrageAlerts(String symbol, String exchange, Double minSpreadPct, int recentHours, int limit) {
        return arbitrageRepository.queryArbitrageAlerts(symbol, exchange, minSpreadPct, recentHours, limit);
    }

    /**
     * 查询 DQ 隔离事件摘要
     */
    public java.util.Map<String, Object> queryDqQuarantineSummary(int recentHours) {
        return dqRepository.queryDqQuarantineSummary(recentHours);
    }

    /**
     * 查询 DQ 隔离原因 TopN
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineReasonSummary(int recentHours, int limit) {
        return dqRepository.queryDqQuarantineReasonSummary(recentHours, limit);
    }

    /**
     * 查询最近 N 分钟的 DQ 隔离摘要。
     */
    public java.util.Map<String, Object> queryDqQuarantineSummaryByRecentMinutes(int recentMinutes) {
        return dqRepository.queryDqQuarantineSummaryByRecentMinutes(recentMinutes);
    }

    /**
     * 查询最近 N 分钟的 DQ 隔离原因 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineReasonSummaryByRecentMinutes(int recentMinutes, int limit) {
        return dqRepository.queryDqQuarantineReasonSummaryByRecentMinutes(recentMinutes, limit);
    }

    /**
     * 查询最近 N 分钟的 DQ 隔离来源交易所 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineExchangeSummary(int recentMinutes, int limit) {
        return dqRepository.queryDqQuarantineExchangeSummary(recentMinutes, limit);
    }

    /**
     * 查询最近 N 分钟某交易所的 DQ 隔离交易对 TopN。
     */
    public List<java.util.Map<String, Object>> queryDqQuarantineSymbolSummaryByRecentMinutes(
            int recentMinutes,
            String exchange,
            int limit) {
        return dqRepository.queryDqQuarantineSymbolSummaryByRecentMinutes(recentMinutes, exchange, limit);
    }

    /**
     * 查询 DQ 隔离事件明细
     */
    // 跨源可疑事件读路径（monitor 域公开端点使用）
    public List<java.util.Map<String, Object>> querySuspectEvents(String symbol, String source,
            double minSigma, int recentHours, int limit) {
        return dqRepository.querySuspectEvents(symbol, source, minSigma, recentHours, limit);
    }

    public java.util.Map<String, Object> querySuspectSummary(String symbol, String source,
            double minSigma, int recentHours) {
        return dqRepository.querySuspectSummary(symbol, source, minSigma, recentHours);
    }

    public List<java.util.Map<String, Object>> querySuspectSourceSummary(String symbol,
            double minSigma, int recentHours, int limit) {
        return dqRepository.querySuspectSourceSummary(symbol, minSigma, recentHours, limit);
    }

    public List<java.util.Map<String, Object>> queryDqQuarantineEvents(String symbol, String exchange, String reasonCode, int limit) {
        return dqRepository.queryDqQuarantineEvents(symbol, exchange, reasonCode, limit);
    }

}
