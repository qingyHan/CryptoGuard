package com.crypto.collector;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 数据采集服务启动类
 * <p>
 * 数据采集模块主入口。系统的数据采集模块（crypto-collector）的启动类，负责启动数据采集服务。
 * 
 * 主要功能：
 * - 服务启动：启动Spring Boot应用，初始化数据采集服务
 * - 自动初始化：通过@PostConstruct注解，自动初始化DataCollectorService
 * - WebSocket连接：按配置建立 OKX、Binance、Bybit 等交易所的连接
 * - Kafka生产者：初始化Kafka生产者，准备发送数据到消息队列
 * 
 * 启动后的初始化流程（DataCollectorService.init()）：
 * 1. 读取配置的交易对列表（如：BTC-USDT, ETH-USDT）与来源配置
 * 2. 为各交易所创建对应的 WebSocket 客户端并按来源规范化符号
 * 3. 建立连接、订阅交易频道，并由健康协调器维护重连与降载
 * 4. 初始化Redis监控统计
 * 5. 启动监控线程，定期检查连接状态
 * 
 * 数据流向：交易所 WebSocket → TradeEvent 富化/DQ → JSON序列化 → Kafka (crypto-trades主题)
 */
@Slf4j
@EnableScheduling
// 采集器的 ClickHouse 数据源由 CollectorClickHouseConfig 按开关创建。
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
public class CollectorApplication {

    public static void main(String[] args) {
        SpringApplication.run(CollectorApplication.class, args);
        log.info("========================================");
        log.info("Crypto Collector Service Started Successfully!");
        log.info("========================================");
    }
}
