package com.crypto.api.config;

import com.alibaba.druid.pool.DruidDataSource;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import javax.sql.DataSource;
import java.util.Objects;

/**
 * MySQL数据源配置
 * <p>
 * 配置主数据源，使用Druid连接池和MyBatis Plus
 */
@Data
@Slf4j
@Configuration
@ConfigurationProperties(prefix = "spring.datasource")
@MapperScan(basePackages = "com.crypto.api.repository", sqlSessionFactoryRef = "mysqlSqlSessionFactory")
public class MysqlDataSourceConfig {

    private String url = "jdbc:mysql://localhost:3306/crypto_analysis";
    private String username;
    private String password;
    private String driverClassName = "com.mysql.cj.jdbc.Driver";

    /**
     * 配置MySQL数据源
     * <p>
     * 使用Druid作为连接池，配置连接池参数和验证机制
     *
     * @return MySQL数据源实例
     */
    @Bean(name = "mysqlDataSource")
    @Primary // 设置为主数据源
    public DataSource mysqlDataSource(DruidConfigProperties druid) {
        DruidDataSource dataSource = new DruidDataSource();
        dataSource.setUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setDriverClassName(driverClassName);

        // 连接池与验证配置取自 spring.datasource.druid.*（C-03：此前写死，yml 不生效）
        dataSource.setInitialSize(druid.getInitialSize());
        dataSource.setMinIdle(druid.getMinIdle());
        dataSource.setMaxActive(druid.getMaxActive());
        dataSource.setMaxWait(druid.getMaxWait());
        dataSource.setTimeBetweenEvictionRunsMillis(druid.getTimeBetweenEvictionRunsMillis());
        dataSource.setMinEvictableIdleTimeMillis(druid.getMinEvictableIdleTimeMillis());
        dataSource.setValidationQuery(druid.getValidationQuery());
        dataSource.setTestWhileIdle(druid.isTestWhileIdle());
        dataSource.setTestOnBorrow(druid.isTestOnBorrow());
        dataSource.setTestOnReturn(druid.isTestOnReturn());

        log.info("MySQL数据源配置完成：{}", url);
        return dataSource;
    }

    /**
     * 配置MySQL SqlSessionFactory（配置MyBatis Plus）
     * <p>
     * 设置Mapper XML文件位置和实体类别名包，配置MyBatis Plus相关参数
     *
     * @param mysqlDataSource MySQL数据源
     * @param mybatisPlusInterceptor 共享分页拦截器
     * @return SqlSessionFactory实例
     * @throws Exception 配置异常
     */
    @Bean(name = "mysqlSqlSessionFactory")
    @Primary
    public SqlSessionFactory mysqlSqlSessionFactory(
            @Qualifier("mysqlDataSource") DataSource mysqlDataSource,
            MybatisPlusInterceptor mybatisPlusInterceptor) throws Exception {
        MybatisSqlSessionFactoryBean factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(mysqlDataSource);
        // 自建工厂不会自动安装 Spring 中的插件；所有 MySQL mapper 必须共用此分页边界。
        factory.setPlugins(mybatisPlusInterceptor);
        // 设置Mapper XML文件位置：扫描classpath下所有mapper目录的XML文件
        factory.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath*:/mapper/**/*.xml"));
        
        // 设置实体类别名包：在Mapper XML中可以直接使用类名，不需要写全限定名
        factory.setTypeAliasesPackage("com.crypto.common.entity,com.crypto.api.entity");

        // MyBatis Plus配置
        MybatisConfiguration configuration = new MybatisConfiguration();
        
        // 下划线转驼峰：数据库字段 user_name → Java属性 userName
        configuration.setMapUnderscoreToCamelCase(true);
        
        // 禁用缓存：每次查询都从数据库读取最新数据，避免缓存不一致问题
        configuration.setCacheEnabled(false);
        
        factory.setConfiguration(configuration);

        // C-03：自建工厂不会读取 yml 的 mybatis-plus.global-config，逻辑删除此前不生效（删除策略为物理删除）
        com.baomidou.mybatisplus.core.config.GlobalConfig.DbConfig dbConfig =
                new com.baomidou.mybatisplus.core.config.GlobalConfig.DbConfig();
        dbConfig.setIdType(com.baomidou.mybatisplus.annotation.IdType.AUTO);
        dbConfig.setLogicDeleteField("isDeleted");
        dbConfig.setLogicDeleteValue("1");
        dbConfig.setLogicNotDeleteValue("0");
        com.baomidou.mybatisplus.core.config.GlobalConfig globalConfig =
                com.baomidou.mybatisplus.core.toolkit.GlobalConfigUtils.defaults();
        globalConfig.setDbConfig(dbConfig);
        factory.setGlobalConfig(globalConfig);

        log.info("MySQL SqlSessionFactory配置完成（使用MyBatis Plus）");
        return Objects.requireNonNull(factory.getObject(), "SqlSessionFactory creation failed");
    }

    /**
     * 配置MySQL事务管理器
     * <p>
     * 创建DataSourceTransactionManager实例，用于管理MySQL数据库事务。
     * 支持@Transactional注解，保证多个数据库操作要么全部成功，要么全部失败。
     *
     * @param mysqlDataSource MySQL数据源
     * @return 事务管理器实例
     */
    @Bean(name = "mysqlTransactionManager")
    @Primary
    @SuppressWarnings("null")
    public DataSourceTransactionManager mysqlTransactionManager(DataSource mysqlDataSource) {
        return new DataSourceTransactionManager(mysqlDataSource);
    }

    /**
     * MySQL JdbcTemplate（供治理/统计类 SQL 使用）
     */
    @Bean(name = "mysqlJdbcTemplate")
    @Primary
    @SuppressWarnings("null")
    public JdbcTemplate mysqlJdbcTemplate(@Qualifier("mysqlDataSource") DataSource mysqlDataSource) {
        return new JdbcTemplate(mysqlDataSource);
    }

    /**
     * 配置MySQL SqlSessionTemplate
     * <p>
     * 创建SqlSessionTemplate实例，用于执行MyBatis操作。
     * 通常通过Mapper接口使用，不需要直接使用SqlSessionTemplate。
     *
     * @param mysqlSqlSessionFactory SqlSessionFactory实例
     * @return SqlSessionTemplate实例
     */
    @Bean(name = "mysqlSqlSessionTemplate")
    @Primary
    public SqlSessionTemplate mysqlSqlSessionTemplate(SqlSessionFactory mysqlSqlSessionFactory) {
        return new SqlSessionTemplate(mysqlSqlSessionFactory);
    }
}
