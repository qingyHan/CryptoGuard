package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.dto.auth.LogoutRequest;
import com.crypto.api.dto.auth.RefreshRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.service.AuthService;
import com.crypto.api.dto.auth.RegisterRequest;
import jakarta.validation.Valid;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 认证接口。无版本路径是稳定入口，/api/v2 路径仅作兼容保留。
 */
@RestController
@RequestMapping({"/api/auth", "/api/v2/auth"})
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public ApiResponse<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthTokenResponse response = authService.login(request);
        return ApiResponse.success("登录成功", response);
    }

    @PostMapping("/register")
    public ApiResponse<AuthUserProfile> register(@Valid @RequestBody RegisterRequest request) {
        AuthUserProfile profile = authService.register(request);
        return ApiResponse.success("注册成功", profile);
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthTokenResponse> refresh(@Valid @RequestBody RefreshRequest request) {
        if (request == null || request.getRefreshToken() == null || request.getRefreshToken().isBlank()) {
            throw BusinessException.badRequest("refreshToken is required");
        }
        return ApiResponse.success(authService.refresh(request.getRefreshToken()));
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
            throw new InsufficientAuthenticationException("Unauthorized");
        }
        return ApiResponse.success(profile);
    }
}
