package com.crypto.api.config;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.mybatis.spring.SqlSessionTemplate;

import static org.junit.jupiter.api.Assertions.*;

/** 显式连接本地验收库，仅执行一致性快照 SELECT，不建表、不写入或清理业务数据。 */
@EnabledIfEnvironmentVariable(named = "TEST_MYSQL_PAGINATION_URL", matches = ".+")
@SuppressWarnings("resource")
class MysqlPaginationReadOnlyIntegrationTest {
    @Test
    void productionFactoryMustCountLimitAndFilterWithinSameSnapshot() throws Exception {
        var dataSource = new DriverManagerDataSource(System.getenv("TEST_MYSQL_PAGINATION_URL"),
                System.getenv("TEST_MYSQL_PAGINATION_USER"), System.getenv("TEST_MYSQL_PAGINATION_PASSWORD"));
        var factory = new MysqlDataSourceConfig().mysqlSqlSessionFactory(dataSource,
                new MybatisPlusConfig().mybatisPlusInterceptor());
        var manager = new DataSourceTransactionManager(dataSource);
        var transaction = new TransactionTemplate(manager);
        transaction.setReadOnly(true);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var session = new SqlSessionTemplate(factory);
        transaction.executeWithoutResult(status -> {
            var mapper = session.getMapper(AlertRecordMapper.class);
            long count = mapper.selectCount(null);
            assertTrue(count >= 2, "只读验收库需至少两条告警，不在测试中创建数据");
            var first = mapper.selectPage(new Page<AlertRecordPO>(1, 1),
                    new LambdaQueryWrapper<AlertRecordPO>().orderByAsc(AlertRecordPO::getId));
            assertEquals(count, first.getTotal());
            assertEquals(1, first.getRecords().size());
            var second = mapper.selectPage(new Page<AlertRecordPO>(2, 1),
                    new LambdaQueryWrapper<AlertRecordPO>().orderByAsc(AlertRecordPO::getId));
            assertEquals(count, second.getTotal());
            assertEquals(1, second.getRecords().size());
            assertNotEquals(first.getRecords().getFirst().getId(), second.getRecords().getFirst().getId());
            String symbol = first.getRecords().getFirst().getSymbol();
            var filter = new LambdaQueryWrapper<AlertRecordPO>().eq(AlertRecordPO::getSymbol, symbol);
            long filteredCount = mapper.selectCount(filter);
            var filtered = mapper.selectPage(new Page<AlertRecordPO>(1, 1), filter);
            assertEquals(filteredCount, filtered.getTotal());
            assertEquals(symbol, filtered.getRecords().getFirst().getSymbol());
        });
    }
}
