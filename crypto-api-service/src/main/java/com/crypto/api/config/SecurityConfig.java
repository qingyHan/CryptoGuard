package com.crypto.api.config;

import com.crypto.api.security.JwtAuthenticationFilter;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;

/**
 * Spring Security 安全配置类
 */
@Configuration
@EnableWebSecurity
// 启用方法级鉴权，@PreAuthorize 与 URL 规则同时生效（此前注解未被处理）
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;

    @Value("${springdoc.swagger-ui.enabled:false}")
    private boolean swaggerEnabled;

    public SecurityConfig(JwtAuthenticationFilter jwtAuthenticationFilter) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> {})
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(context -> context.securityContextRepository(
                        new RequestAttributeSecurityContextRepository()))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(authz -> {
                        // Public endpoints
                        authz.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        // Actuator 在独立管理端口运行时，kubelet 仍从应用监听器检查健康组。
                        .requestMatchers(HttpMethod.GET, "/livez", "/readyz").permitAll()
                        .requestMatchers(
                                "/api/auth/login",
                                "/api/auth/register",
                                "/api/auth/refresh",
                                "/api/auth/logout",
                                "/ws/**",
                                "/actuator/health",
                                "/actuator/health/**",
                                "/actuator/info",
                                // Kubernetes 抓取走独立管理端口，由平台 NetworkPolicy 限定来源。
                                "/actuator/prometheus")
                        .permitAll()
                        // 内部 API 用 X-Internal-Token（非 JWT）鉴权，由
                        // InternalApiAuthInterceptor 统一负责；此处放行以绕开 JWT 授权链。
                        // 生产环境另以 nginx / k8s NetworkPolicy 限制网络可达性。
                        .requestMatchers("/api/internal/**").permitAll();

                        // Swagger: only public when enabled (dev/test), gated behind auth in production
                        if (swaggerEnabled) {
                            authz.requestMatchers(
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html").permitAll();
                        }

                        authz.requestMatchers(HttpMethod.GET, "/api/market/mappings").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/market/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/backtests/strategies").permitAll()

                        // 组件内部监控、DQ 处置与确认记录（含操作人、工单、备注）、手动刷新行情只给 ADMIN / OPS；
                        // 运行总览、DQ 事件态与处置计划仍对登录用户开放（前端普通用户在用）
                        .requestMatchers(HttpMethod.GET,
                                "/api/monitor/kafka/**", "/api/monitor/flink/**", "/api/monitor/clickhouse/**",
                                "/api/monitor/redis/**", "/api/monitor/scheduler/**",
                                "/api/monitor/dq/remediation/history", "/api/monitor/dq/remediation/manual",
                                "/api/monitor/dq/remediation/manual/history", "/api/monitor/dq/incident/ack",
                                "/api/monitor/dq/incident/ack/history", "/api/monitor/dq/incident/lifecycle/history")
                        .hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.POST, "/api/market/refresh/**").hasAnyRole("ADMIN", "OPS")

                        // Protected endpoints
                        .requestMatchers(HttpMethod.GET, "/api/monitor/**").authenticated()
                         .requestMatchers(HttpMethod.DELETE, "/api/alerts/expired").hasAnyRole("ADMIN", "OPS")
                         .requestMatchers("/api/symbol-config/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin/storage/**", "/api/admin/lifecycle/**")
                        .hasAnyRole("ADMIN", "OPS")
                        .requestMatchers("/api/admin/symbols/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin/system/consoles").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers("/api/admin/settings/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/monitor/dq/remediation/manual",
                                "/api/monitor/dq/remediation/manual/release", "/api/monitor/dq/incident/ack")
                        .hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.POST, "/api/monitor/**").denyAll()
                        .requestMatchers(HttpMethod.POST, "/api/analysis/model/registry/**",
                                "/api/analysis/model/training/**").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.GET, "/api/analysis/model/training/**").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.GET, "/api/cognition/kpi").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers("/api/user/symbols/**").authenticated()
                        .requestMatchers("/api/user/preferences/**").authenticated()
                        .requestMatchers("/api/strategies/**", "/api/alerts/**", "/api/analysis/**").authenticated()
                        .requestMatchers("/api/backtests/**", "/api/cognition/**").authenticated()
                        .requestMatchers("/api/auth/me", "/api/auth/logout-all").authenticated()
                        .anyRequest().authenticated();
                })
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint())
                        .accessDeniedHandler(accessDeniedHandler()))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authenticationConfiguration)
            throws Exception {
        return authenticationConfiguration.getAuthenticationManager();
    }

    @Bean
    public AuthenticationEntryPoint authenticationEntryPoint() {
        return (request, response, authException) -> {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":401,\"message\":\"Unauthorized\"}");
        };
    }

    @Bean
    public AccessDeniedHandler accessDeniedHandler() {
        return (request, response, accessDeniedException) -> {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":403,\"message\":\"Forbidden\"}");
        };
    }
}
