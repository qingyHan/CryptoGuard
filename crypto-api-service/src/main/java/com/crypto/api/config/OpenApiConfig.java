package com.crypto.api.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * OpenAPI (Swagger) 配置
 * 
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@Configuration
public class OpenApiConfig {

    @Value("${server.port:8081}")
    private int serverPort;

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("加密货币实时预警系统 API")
                        .version("2.0.0")
                        .description("""
                                # 功能概述

                                本系统提供以下核心API：

                                - **市场数据**: K线数据查询、实时价格
                                - **预警管理**: 预警规则配置、预警记录查询
                                - **策略回测**: MACD/RSI策略回测
                                - **数据流监控**: Kafka/Flink运行状态

                                ## 认证方式

                                所有非公开接口需要JWT Token认证
                                """)
                        .contact(new Contact()
                                .name("Crypto Analysis Team")
                                .email("crypto@example.com"))
                        .license(new License()
                                .name("MIT License")
                                .url("https://opensource.org/licenses/MIT")))
                .servers(List.of(
                        new Server()
                                .url("http://localhost:" + serverPort)
                                .description("本地开发环境"),
                        new Server()
                                .url("http://api.crypto.example.com")
                                .description("生产环境")));
    }
}
