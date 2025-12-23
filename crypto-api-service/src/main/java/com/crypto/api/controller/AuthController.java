package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.security.JwtTokenProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * 认证控制器
 * 提供用户登录和令牌获取接口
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
     * 验证用户名和密码,返回JWT令牌
     *
     * @param request 登录请求体
     * @return 认证响应(包含JWT令牌)
     */
    @PostMapping("/login")
    public ApiResponse<?> login(@RequestBody LoginRequest request) {
        try {
            if (request == null || request.getUsername() == null || request.getUsername().isBlank()
                    || request.getPassword() == null || request.getPassword().isBlank()) {
                return ApiResponse.badRequest("Username and password are required");
            }

            // 简单的硬编码认证(实际应使用数据库用户和密码)
            // 生产环境应使用真实的用户数据库
            if (authenticateUser(request.getUsername(), request.getPassword())) {
                String token = jwtTokenProvider.generateToken(request.getUsername(), "ADMIN");

                Map<String, Object> data = new HashMap<>();
                data.put("token", token);
                data.put("username", request.getUsername());
                data.put("tokenType", "Bearer");
                data.put("expiresIn", 86400000); // 24小时(毫秒)

                log.info("User login successfully: username={}", request.getUsername());
                return ApiResponse.success("Login successful", data);
            } else {
                log.warn("Login failed: invalid username or password: {}", request.getUsername());
                return ApiResponse.unauthorized("Invalid username or password");
            }
        } catch (Exception e) {
            log.error("Login error: {}", e.getMessage(), e);
            return ApiResponse.error("Login error: " + e.getMessage());
        }
    }

    /**
     * 刷新令牌接口
     * 使用旧令牌获取新的JWT令牌
     *
     * @return 新的JWT令牌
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

            log.info("Token refreshed for user: {}", username);
            return ApiResponse.success("Token refreshed successfully", data);
        } catch (Exception e) {
            log.error("Token refresh error: {}", e.getMessage());
            return ApiResponse.error("Token refresh error: " + e.getMessage());
        }
    }

    /**
     * 验证令牌接口
     * 检查JWT令牌是否有效
     *
     * @return 验证结果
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
            log.error("Token validation error: {}", e.getMessage());
            return ApiResponse.error("Token validation error: " + e.getMessage());
        }
    }

    /**
     * 认证用户
     * 简单的硬编码认证(演示用途)
     * 实际应使用数据库和密码加密
     *
     * @param username 用户名
     * @param password 密码
     * @return 认证是否成功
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
