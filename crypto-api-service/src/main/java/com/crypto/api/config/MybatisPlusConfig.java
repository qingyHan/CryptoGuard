package com.crypto.api.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis Plus 配置类
 * 配置拦截器、分页插件等
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Configuration
public class MybatisPlusConfig {

    /**
     * 配置 MyBatis Plus 拦截器
     *
     * @return MybatisPlusInterceptor
     */
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // MyBatis Plus 3.5.11+ 已包含了默认的分页拦截器配置
        // 自动支持 MySQL 分页
        return interceptor;
    }
}
