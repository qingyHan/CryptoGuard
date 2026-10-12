package com.crypto.api.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** 验证生产会话工厂实际安装分页插件，而不只验证 Spring 中存在插件定义。 */
class MysqlPaginationWiringTest {
    @Test
    void productionFactoryMustInstallPaginationInterceptor() throws Exception {
        var factory = new MysqlDataSourceConfig().mysqlSqlSessionFactory(mock(DataSource.class),
                new MybatisPlusConfig().mybatisPlusInterceptor());
        assertTrue(factory.getConfiguration().getInterceptors().stream()
                .anyMatch(MybatisPlusInterceptor.class::isInstance),
                "生产 MySQL 工厂必须安装分页插件，否则 records 没有限制且 total 保持默认零");
    }
}
