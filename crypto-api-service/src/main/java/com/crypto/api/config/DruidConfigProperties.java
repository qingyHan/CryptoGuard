package com.crypto.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Druid连接池配置属性
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "spring.datasource.druid")
public class DruidConfigProperties {

    private int initialSize = 5;
    private int minIdle = 5;
    private int maxActive = 20;
    private long maxWait = 60000L;
    private long timeBetweenEvictionRunsMillis = 60000L;
    private long minEvictableIdleTimeMillis = 300000L;
    private String validationQuery = "SELECT 1";
    private boolean testWhileIdle = true;
    private boolean testOnBorrow = false;
    private boolean testOnReturn = false;

    private StatViewServlet statViewServlet = new StatViewServlet();
    private Filter filter = new Filter();

    /**
     * 监控配置
     */
    @Data
    public static class StatViewServlet {
        private boolean enabled = true;
        private String urlPattern = "/druid/*";
        private String loginUsername = "admin";
        private String loginPassword = "admin123";
    }

    /**
     * 过滤器配置
     */
    @Data
    public static class Filter {
        private Stat stat = new Stat();

        @Data
        public static class Stat {
            private boolean enabled = true;
            private boolean logSlowSql = true;
            private long slowSqlMillis = 2000L;
        }
    }
}
