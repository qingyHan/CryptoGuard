package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.dto.auth.LogoutRequest;
import com.crypto.api.dto.auth.RefreshRequest;
import com.crypto.api.service.AuthService;
import com.crypto.api.dto.auth.RegisterRequest;
import jakarta.validation.Valid;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口（v2）
 */
@RestController
@RequestMapping("/api/v2/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request) {
        try {
            AuthTokenResponse response = authService.login(request);
            return ApiResponse.success("登录成功", response);
        } catch (BadCredentialsException ex) {
            return ApiResponse.unauthorized("用户名或密码错误");
        } catch (Exception ex) {
            return ApiResponse.error("登录异常: " + ex.getMessage());
        }
    }

    @PostMapping("/register")
    public ApiResponse<AuthUserProfile> register(@Valid @RequestBody RegisterRequest request) {
        try {
            AuthUserProfile profile = authService.register(request);
            return ApiResponse.success("注册成功", profile);
        } catch (IllegalArgumentException ex) {
            return ApiResponse.badRequest(ex.getMessage());
        } catch (Exception ex) {
            return ApiResponse.error("注册失败: " + ex.getMessage());
        }
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthTokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        try {
            if (request == null || request.getRefreshToken() == null || request.getRefreshToken().isBlank()) {
                return ApiResponse.badRequest("refreshToken is required");
            }
            return ApiResponse.success(authService.refresh(request.getRefreshToken()));
        } catch (BadCredentialsException ex) {
            return ApiResponse.unauthorized(ex.getMessage());
        }
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestBody(required = false) LogoutRequest request) {
        String refreshToken = request == null ? null : request.getRefreshToken();
        authService.logout(refreshToken);
        return ApiResponse.success("logout success", null);
    }

    @GetMapping("/me")
    public ApiResponse<AuthUserProfile> me() {
        AuthUserProfile profile = authService.currentUser();
        if (profile == null) {
            return ApiResponse.unauthorized("Unauthorized");
        }
        return ApiResponse.success(profile);
    }
}
