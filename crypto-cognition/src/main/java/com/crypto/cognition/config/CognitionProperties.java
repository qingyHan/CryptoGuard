package com.crypto.cognition.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * 认知层 Spring 配置属性映射类。
 * <p>
 * 从 application-cognition.yml 中绑定 "cognition" 前缀的配置参数。
 * </p>
 */
@Data
@ConfigurationProperties(prefix = "cognition")
public class CognitionProperties {

    /** 是否启用认知模块，默认启用 */
    private boolean enabled = true;

    /** 案例库（Case Library）向量召回相关配置 */
    private CaseLibProperties caselib = new CaseLibProperties();

    @Data
    public static class CaseLibProperties {
        /** 是否启用案例库功能，默认启用 */
        private boolean enabled = true;

        /** PostgreSQL 数据源配置 */
        private PgDataSourceProperties datasource = new PgDataSourceProperties();
    }

    @Data
    public static class PgDataSourceProperties {
        /** JDBC 链接 URL */
        private String url = "jdbc:postgresql://localhost:5432/crypto_analysis";

        /** 数据库用户名 */
        private String username = "postgres";

        /** 数据库密码 */
        private String password = "";

        /** 驱动类名 */
        private String driverClassName = "org.postgresql.Driver";
        private int maximumPoolSize = 5;
        private int deadlineReadConcurrency = 3;
        private Duration deadlineReadShutdownGrace = Duration.ofSeconds(5);
        /** 请求期限后，供 PostgreSQL 取消响应和事务收尾使用的传输宽限。 */
        private Duration deadlineReadTransportGrace = Duration.ofMillis(250);
    }

}
