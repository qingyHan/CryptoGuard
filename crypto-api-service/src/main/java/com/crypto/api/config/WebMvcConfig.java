package com.crypto.api.config;

import com.crypto.api.cognition.outbound.CognitionStreamResponse;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.ByteArrayHttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.lang.NonNull;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Web MVC配置
 * 配置HTTP消息转换器，确保响应使用UTF-8编码
 */
@Slf4j
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final ApiAuditLogInterceptor apiAuditLogInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;
    private final InternalApiAuthInterceptor internalApiAuthInterceptor;
    private final DeprecatedApiInterceptor deprecatedApiInterceptor;

    public WebMvcConfig(ApiAuditLogInterceptor apiAuditLogInterceptor,
                        RateLimitInterceptor rateLimitInterceptor,
                        InternalApiAuthInterceptor internalApiAuthInterceptor,
                        DeprecatedApiInterceptor deprecatedApiInterceptor) {
        this.apiAuditLogInterceptor = apiAuditLogInterceptor;
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.internalApiAuthInterceptor = internalApiAuthInterceptor;
        this.deprecatedApiInterceptor = deprecatedApiInterceptor;
    }

    /**
     * 配置HTTP消息转换器
     * 确保所有响应都使用UTF-8编码
     *
     * @param converters 消息转换器列表
     */
    @Override
    public void extendMessageConverters(@NonNull List<HttpMessageConverter<?>> converters) {
        boolean hasByteArrayConverter = false;
        for (int i = 0; i < converters.size(); i++) {
            HttpMessageConverter<?> converter = converters.get(i);
            if (converter instanceof ByteArrayHttpMessageConverter) {
                hasByteArrayConverter = true;
            }
            if (converter instanceof StringHttpMessageConverter) {
                StringHttpMessageConverter stringConverter = new StringHttpMessageConverter(StandardCharsets.UTF_8);
                stringConverter.setWriteAcceptCharset(false);
                converters.set(i, stringConverter);
            } else if (converter instanceof MappingJackson2HttpMessageConverter jsonConverter) {
                jsonConverter.setDefaultCharset(StandardCharsets.UTF_8);
            }
        }
        // springdoc returns OpenAPI JSON as byte[], so keep byte[] handling before Jackson.
        if (!hasByteArrayConverter) {
            converters.add(0, new ByteArrayHttpMessageConverter());
        }

        log.info("HTTP消息转换器配置完成：使用UTF-8编码");
    }

    @Override
    public void addInterceptors(@NonNull InterceptorRegistry registry) {
        // 内部 API 统一鉴权，最高优先级，未通过直接拒绝（早于限流/审计）
        registry.addInterceptor(internalApiAuthInterceptor)
                .addPathPatterns("/api/internal/**")
                .order(-1);
        registry.addInterceptor(deprecatedApiInterceptor)
                .addPathPatterns("/api/**")
                .order(0);
        // Rate limiting rejects before audit logging; deprecation headers are added earlier.
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/api/**")
                .order(1);
        registry.addInterceptor(apiAuditLogInterceptor)
                .addPathPatterns("/api/**")
                .order(2);
        registry.addInterceptor(new CognitionStreamResponse.CleanupInterceptor())
                .addPathPatterns("/api/cognition/chat/stream")
                .order(3);
    }
}

