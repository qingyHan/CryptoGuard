package com.crypto.api.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

/**
 * RestTemplate配置类
 * 
 * 提供全局复用的RestTemplate实例，避免每次请求都创建新对象。
 * 配置了连接超时和读取超时，提升系统稳定性。
 *
 * @author Crypto Analysis Platform
 * @since 2.0.0
 */
@Configuration
public class RestTemplateConfig {

    /**
     * 创建默认RestTemplate Bean
     * 使用SimpleClientHttpRequestFactory配置超时
     * 
     * @return 配置好的RestTemplate实例
     */
    @Bean
    public RestTemplate restTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000); // 连接超时5秒
        factory.setReadTimeout(10000); // 读取超时10秒
        return new RestTemplate(factory);
    }

    /**
     * 创建用于Flink API调用的RestTemplate
     * 配置更短的超时时间，适用于内部服务调用
     * 
     * @return 配置好的RestTemplate实例
     */
    @Bean("flinkRestTemplate")
    public RestTemplate flinkRestTemplate() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000); // 连接超时3秒
        factory.setReadTimeout(5000); // 读取超时5秒
        return new RestTemplate(factory);
    }
}
