package com.crypto.api;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * API服务启动类 - Spring Boot应用主入口
 * 
 * 系统的API服务模块的启动类，负责启动Spring Boot应用并初始化所有组件。
 * 
 * 主要功能：
 * - 应用启动：启动Spring Boot应用，加载所有配置和Bean
 * - 组件扫描：扫描crypto.api和crypto.common包下的所有组件
 * - 定时任务：启用Spring的定时任务功能（@EnableScheduling），支持StrategyMonitorService等定时任务执行
 * - 依赖注入：自动装配数据库、Redis、Kafka等连接
 * 
 * 启动后的初始化流程：
 * 1. 加载application.yml配置文件
 * 2. 初始化数据源（MySQL、ClickHouse、Redis）
 * 3. 创建Kafka消费者（KafkaConsumerService）
 * 4. 启动WebSocket服务器
 * 5. 启动定时任务（StrategyMonitorService每10秒执行一次）
 * 6. 启动内嵌Tomcat服务器，监听8080端口
 * 
 * 扫描包说明：
 * - com.crypto.api：API服务的所有类（Controller、Service、Config等）
 * - com.crypto.common：公共模块的所有类（Entity、Utils、Constants等）
 * 
 * 关键注解说明：
 * - @SpringBootApplication：Spring
 * Boot主注解，包含@Configuration、@EnableAutoConfiguration、@ComponentScan
 * - @EnableScheduling：启用Spring的定时任务功能，支持@Scheduled注解
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@EnableScheduling
@SpringBootApplication(scanBasePackages = {
        "com.crypto.api",
        "com.crypto.common"
})
public class ApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
        log.info("========================================");
        log.info("Crypto API Service Started Successfully!");
        log.info("========================================");
    }
}
