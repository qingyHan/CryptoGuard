package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.dto.auth.LogoutRequest;
import com.crypto.api.dto.auth.RefreshRequest;
import com.crypto.api.service.AuthService;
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
    public ApiResponse<AuthTokenResponse> login(@RequestBody LoginRequest request) {
        try {
            return ApiResponse.success(authService.login(request));
        } catch (BadCredentialsException ex) {
            return ApiResponse.unauthorized(ex.getMessage());
        }
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthTokenResponse> refresh(@RequestBody RefreshRequest request) {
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
