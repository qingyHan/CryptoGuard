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
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Spring Security 安全配置类
 */
@Configuration
@EnableWebSecurity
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
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(authz -> {
                        // Public endpoints
                        authz.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/api/auth/login",
                                "/api/auth/register",
                                "/api/auth/refresh",
                                "/api/v2/auth/login",
                                "/api/v2/auth/register",
                                "/api/v2/auth/refresh",
                                "/ws/**",
                                "/actuator/health",
                                "/actuator/info",
                                // [S3 可观测性] Prometheus 抓取端点必须放行，否则 scrape 401 → 应用指标全空。
                                // 生产环境同 /api/internal：以 management 独立端口 + nginx/NetworkPolicy 限制网络可达。
                                "/actuator/prometheus")
                        .permitAll()
                        // [C4] 内部 API 用 X-Internal-Token（非 JWT）鉴权，由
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

                        authz.requestMatchers(HttpMethod.GET, "/api/market/mappings", "/api/v2/market/mappings").authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/market/**", "/api/v2/market/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/backtest/strategies", "/api/backtests/strategies").permitAll()

                        // Protected endpoints
                        .requestMatchers(HttpMethod.GET, "/api/monitor/**").authenticated()
                        .requestMatchers("/api/symbol-config/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin/storage/**", "/api/admin/lifecycle/**",
                                "/api/v2/admin/storage/**", "/api/v2/admin/lifecycle/**")
                        .hasAnyRole("ADMIN", "OPS")
                        .requestMatchers("/api/admin/symbols/**", "/api/v2/admin/symbols/**").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/api/monitor/**").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.POST, "/api/analysis/model/registry/**").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers(HttpMethod.POST, "/api/v2/analysis/model/registry/**").hasAnyRole("ADMIN", "OPS")
                        .requestMatchers("/api/user/symbols/**", "/api/v2/user/symbols/**").authenticated()
                        .requestMatchers("/api/user/preferences/**", "/api/v2/user/preferences/**").authenticated()
                        .requestMatchers("/api/strategies/**", "/api/alerts/**", "/api/analysis/**").authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/backtest/**").authenticated()
                        .requestMatchers("/api/backtests/**", "/api/v2/backtests/**", "/api/v2/analysis/**",
                                "/api/cognition/**").authenticated()
                        .requestMatchers("/api/auth/logout", "/api/auth/me",
                                "/api/v2/auth/logout", "/api/v2/auth/me").authenticated()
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
