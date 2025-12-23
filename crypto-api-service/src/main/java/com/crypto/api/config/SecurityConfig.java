package com.crypto.api.config;

import com.crypto.api.security.JwtAuthenticationFilter;
import com.crypto.api.security.JwtTokenProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Spring Security 安全配置类
 * 
 * 配置系统的安全策略，包括认证、授权、会话管理等。
 * 
 * 安全策略说明：
 * 1. 认证方式：JWT（JSON Web Token）无状态认证
 * 2. 会话管理：无状态（STATELESS），不使用Session
 * 3. CSRF防护：已禁用（REST API通常不需要）
 * 4. 密码加密：使用BCrypt算法加密存储
 * 
 * 公开API端点（无需认证）：
 * - /api/auth/** - 认证相关（登录、注册）
 * - /api/market/** - 市场数据（公开数据）
 * - /api/alerts/** - 预警数据（公开访问）
 * - /api/strategies/** - 策略管理（当前公开，后续可加权限）
 * - /api/monitor/** - 监控数据（系统状态）
 * - /ws/** - WebSocket连接（实时推送）
 * 
 * 注意：当前配置为开发模式，所有端点都允许访问。生产环境应：
 * - 启用JWT认证保护敏感接口
 * - 配置角色权限控制
 * - 启用HTTPS
 * - 配置CORS策略限制跨域访问
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtTokenProvider jwtTokenProvider;

    public SecurityConfig(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    /**
     * 密码编码器
     *
     * @return BCryptPasswordEncoder
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * 认证管理器
     *
     * @param config 认证配置
     * @return AuthenticationManager
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    /**
     * JWT认证过滤器
     *
     * @return JwtAuthenticationFilter
     */
    @Bean
    public JwtAuthenticationFilter jwtAuthenticationFilter() {
        return new JwtAuthenticationFilter(jwtTokenProvider);
    }

    /**
     * Security过滤链配置
     *
     * @param http HttpSecurity
     * @return SecurityFilterChain
     */
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                // 禁用CSRF(REST API通常禁用)
                .csrf(csrf -> csrf.disable())

                // 设置会话管理策略为无状态(JWT方式)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))

                // 配置授权规则
                .authorizeHttpRequests(authz -> authz
                        // 允许这些端点无需认证访问
                        .requestMatchers(
                                "/api/auth/**",                    // 认证端点
                                "/api/public/**",                  // 公开API
                                "/api/market/**",                  // 市场数据(公开访问)
                                "/api/kline/**",                   // K线数据(公开访问)
                                "/api/alerts/**",                  // 预警数据(公开访问)
                                "/api/strategies/**",              // 策略管理(公开访问)
                                "/api/monitor/**",                 // 监控数据(公开访问)
                                "/api/backtest/**",                // 回测(公开访问)
                                "/api/analysis/**",                // 分析(公开访问)
                                "/api/symbols/**",                 // 交易对配置(公开访问)
                                "/actuator/**",                     // Spring Actuator端点
                                "/health",                          // 健康检查
                                "/druid/**",                        // Druid监控
                                "/doc.html",                        // Swagger UI
                                "/swagger-ui/**",                   // Swagger UI
                                "/v3/api-docs/**",                  // OpenAPI
                                "/ws/**"                            // WebSocket(后续添加授权)
                        ).permitAll()
                        // 暂时允许所有请求，方便开发调试
                        .anyRequest().permitAll()
                )

                // 添加JWT过���器
                .addFilterBefore(jwtAuthenticationFilter(), UsernamePasswordAuthenticationFilter.class)

                // 异常处理
                .exceptionHandling(exceptionHandling -> exceptionHandling
                        .authenticationEntryPoint((request, response, authException) -> {
                            response.setContentType("application/json");
                            response.setStatus(401);
                            response.getWriter().write("{\"error\": \"Unauthorized\", \"message\": \"" + authException.getMessage() + "\"}");
                        })
                        .accessDeniedHandler((request, response, accessDeniedException) -> {
                            response.setContentType("application/json");
                            response.setStatus(403);
                            response.getWriter().write("{\"error\": \"Forbidden\", \"message\": \"" + accessDeniedException.getMessage() + "\"}");
                        })
                );

        return http.build();
    }
}
