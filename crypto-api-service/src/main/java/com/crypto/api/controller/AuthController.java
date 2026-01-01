package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.security.JwtTokenProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 认证控制器
 * <p>
 * 提供用户认证和JWT令牌管理接口，是系统安全认证的核心入口。
 * <p>
 * 主要功能：
 * <ul>
 * <li>用户登录：验证用户名密码，生成JWT令牌</li>
 * <li>令牌刷新：使用旧令牌获取新令牌，延长会话时间</li>
 * <li>令牌验证：验证JWT令牌的有效性</li>
 * </ul>
 * <p>
 * 认证方式：
 * <ul>
 * <li>当前使用硬编码用户（演示用途）</li>
 * <li>生产环境应使用数据库用户表和密码加密</li>
 * </ul>
 * <p>
 * 安全说明：
 * <ul>
 * <li>JWT令牌包含用户名和角色信息</li>
 * <li>令牌有效期：24小时</li>
 * <li>令牌格式：Bearer {token}</li>
 * </ul>
 *
 * @author Crypto Analysis Platform
 * @since 1.0.0
 */
@Slf4j
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final JwtTokenProvider jwtTokenProvider;

    public AuthController(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    /**
     * 用户登录接口
     * <p>
     * 验证用户名和密码，验证成功后生成JWT令牌并返回。
     * <p>
     * 示例请求：{@code POST /api/auth/login}
     * <p>
     * 请求体：{@code {"username": "admin", "password": "admin123"}}
     * <p>
     * 响应：包含JWT令牌、用户名、令牌类型、过期时间等信息
     *
     * @param request 登录请求体，包含用户名和密码
     * @return 认证响应，包含JWT令牌和用户信息
     */
    @PostMapping("/login")
    public ApiResponse<?> login(@RequestBody LoginRequest request) {
        try {
            if (request == null || request.getUsername() == null || request.getUsername().isBlank()
                    || request.getPassword() == null || request.getPassword().isBlank()) {
                return ApiResponse.badRequest("Username and password are required");
            }

            // 简单的硬编码认证（实际应使用数据库用户和密码）
            // 生产环境应使用真实的用户数据库和密码加密
            if (authenticateUser(request.getUsername(), request.getPassword())) {
                String token = jwtTokenProvider.generateToken(request.getUsername(), "ADMIN");

                Map<String, Object> data = new HashMap<>();
                data.put("token", token);
                data.put("username", request.getUsername());
                data.put("tokenType", "Bearer");
                data.put("expiresIn", 86400000); // 24小时（毫秒）

                log.info("用户登录成功：用户名={}", request.getUsername());
                return ApiResponse.success("Login successful", data);
            } else {
                log.warn("登录失败：用户名或密码错误：{}", request.getUsername());
                return ApiResponse.unauthorized("Invalid username or password");
            }
        } catch (Exception e) {
            log.error("登录错误：{}", e.getMessage(), e);
            return ApiResponse.error("Login error: " + e.getMessage());
        }
    }

    /**
     * 刷新令牌接口
     * <p>
     * 使用有效的旧令牌获取新的JWT令牌，延长会话时间。
     * <p>
     * 示例请求：{@code POST /api/auth/refresh}
     * <p>
     * 请求头：{@code Authorization: Bearer {token}}
     * <p>
     * 响应：包含新的JWT令牌和过期时间
     *
     * @param bearerToken Authorization请求头，格式：Bearer {token}
     * @return 新的JWT令牌和相关信息
     */
    @PostMapping("/refresh")
    public ApiResponse<?> refreshToken(@RequestHeader("Authorization") String bearerToken) {
        try {
            if (bearerToken == null || bearerToken.isBlank()) {
                return ApiResponse.badRequest("Authorization header is required");
            }

            String token = JwtTokenProvider.extractTokenFromBearer(bearerToken);

            if (token == null || !jwtTokenProvider.validateToken(token)) {
                return ApiResponse.unauthorized("Invalid or expired token");
            }

            String username = jwtTokenProvider.getUsernameFromToken(token);
            String role = jwtTokenProvider.getRoleFromToken(token);

            if (username == null) {
                return ApiResponse.error("Cannot extract username from token");
            }

            String newToken = jwtTokenProvider.generateToken(username, role);

            Map<String, Object> data = new HashMap<>();
            data.put("token", newToken);
            data.put("tokenType", "Bearer");
            data.put("expiresIn", 86400000);

            log.info("刷新令牌成功：用户={}", username);
            return ApiResponse.success("Token refreshed successfully", data);
        } catch (Exception e) {
            log.error("刷新令牌错误：{}", e.getMessage());
            return ApiResponse.error("Token refresh error: " + e.getMessage());
        }
    }

    /**
     * 验证令牌接口
     * <p>
     * 检查JWT令牌是否有效，包括签名验证、过期时间检查等。
     * <p>
     * 示例请求：{@code GET /api/auth/validate}
     * <p>
     * 请求头：{@code Authorization: Bearer {token}}
     * <p>
     * 响应：包含验证结果和用户名（如果有效）
     *
     * @param bearerToken Authorization请求头，格式：Bearer {token}
     * @return 验证结果，包含是否有效和用户名信息
     */
    @GetMapping("/validate")
    public ApiResponse<?> validateToken(@RequestHeader("Authorization") String bearerToken) {
        try {
            if (bearerToken == null || bearerToken.isBlank()) {
                return ApiResponse.badRequest("Authorization header is required");
            }

            String token = JwtTokenProvider.extractTokenFromBearer(bearerToken);

            if (token == null) {
                return ApiResponse.badRequest("No token provided");
            }

            boolean valid = jwtTokenProvider.validateToken(token);

            Map<String, Object> data = new HashMap<>();
            data.put("valid", valid);

            if (valid) {
                String username = jwtTokenProvider.getUsernameFromToken(token);
                data.put("username", username);
                return ApiResponse.success("Token is valid", data);
            } else {
                return ApiResponse.unauthorized("Token is invalid or expired");
            }
        } catch (Exception e) {
            log.error("令牌验证错误：{}", e.getMessage());
            return ApiResponse.error("Token validation error: " + e.getMessage());
        }
    }

    /**
     * 认证用户
     * <p>
     * 简单的硬编码认证（演示用途），实际应使用数据库和密码加密。
     * <p>
     * 当前支持的演示用户：
     * <ul>
     * <li>admin / admin123</li>
     * <li>user / user123</li>
     * <li>test / test123</li>
     * </ul>
     * <p>
     * 生产环境应使用UserDetailsService和PasswordEncoder进行认证。
     *
     * @param username 用户名
     * @param password 密码
     * @return 认证是否成功，true表示认证成功，false表示认证失败
     */
    private boolean authenticateUser(String username, String password) {
        // 演示用户凭证(生产环境应从数据库读取)
        // 实际应使用 UserDetailsService 和 PasswordEncoder
        return ("admin".equals(username) && "admin123".equals(password))
                || ("user".equals(username) && "user123".equals(password))
                || ("test".equals(username) && "test123".equals(password));
    }

    /**
     * 登录请求体
     * <p>
     * 用于接收前端提交的用户名和密码。
     */
    public static class LoginRequest {
        private String username;
        private String password;

        public LoginRequest() {}

        public LoginRequest(String username, String password) {
            this.username = username;
            this.password = password;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }
}
