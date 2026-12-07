package com.crypto.api.controller;

import com.crypto.api.config.ClientIpResolver;
import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.dto.auth.LogoutRequest;
import com.crypto.api.dto.auth.RefreshRequest;
import com.crypto.api.dto.auth.RegisterRequest;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.security.LoginAttemptLimiter;
import com.crypto.api.service.AuthService;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/**
 * 认证接口。统一使用无版本路径（接口已彻底移除 v1/v2 版本前缀）。
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String DEFAULT_REFRESH_COOKIE_NAME = "crypto_refresh_token";

    private final AuthService authService;
    private final LoginAttemptLimiter loginAttemptLimiter;
    private final ClientIpResolver clientIpResolver;
    private final String refreshCookieName;
    private final boolean refreshCookieSecure;

    public AuthController(AuthService authService,
            LoginAttemptLimiter loginAttemptLimiter,
            ClientIpResolver clientIpResolver,
            @Value("${crypto.auth.refresh-cookie-name:crypto_refresh_token}") String refreshCookieName,
            @Value("${crypto.auth.refresh-cookie-secure:false}") boolean refreshCookieSecure) {
        this.authService = authService;
        this.loginAttemptLimiter = loginAttemptLimiter;
        this.clientIpResolver = clientIpResolver;
        this.refreshCookieName = refreshCookieName == null || refreshCookieName.isBlank()
                ? DEFAULT_REFRESH_COOKIE_NAME : refreshCookieName;
        this.refreshCookieSecure = refreshCookieSecure;
    }

    @PostMapping("/login")
    public ApiResponse<AuthTokenResponse> login(@Valid @RequestBody LoginRequest request,
            HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        // 该约束 / 按账号与来源地址限流，补在按 IP 的请求限流之上
        String clientIp = clientIpResolver.resolve(httpRequest);
        loginAttemptLimiter.requireAllowed(request.getUsername(), clientIp);
        AuthTokenResponse tokenResponse;
        try {
            tokenResponse = authService.login(request);
        } catch (AuthenticationException rejected) {
            // 认证基础设施故障不能消耗账号的错密预算。
            if (!(rejected instanceof AuthenticationServiceException)) {
                loginAttemptLimiter.recordFailure(request.getUsername(), clientIp);
            }
            throw rejected;
        }
        loginAttemptLimiter.reset(request.getUsername(), clientIp);
        writeRefreshCookie(tokenResponse, httpResponse);
        return ApiResponse.success("登录成功", tokenResponse);
    }

    @PostMapping("/register")
    public ApiResponse<AuthUserProfile> register(@Valid @RequestBody RegisterRequest request) {
        AuthUserProfile profile = authService.register(request);
        return ApiResponse.success("注册成功", profile);
    }

    @PostMapping("/refresh")
    public ApiResponse<AuthTokenResponse> refresh(@RequestBody(required = false) RefreshRequest request,
            HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        String refreshToken = request != null && request.getRefreshToken() != null
                && !request.getRefreshToken().isBlank()
                ? request.getRefreshToken() : readRefreshCookie(httpRequest);
        if (refreshToken == null || refreshToken.isBlank()) {
            throw BusinessException.badRequest("refreshToken is required");
        }
        AuthTokenResponse response = authService.refresh(refreshToken);
        writeRefreshCookie(response, httpResponse);
        return ApiResponse.success(response);
    }

    @PostMapping("/logout")
    public ApiResponse<Void> logout(@RequestBody(required = false) LogoutRequest request,
            HttpServletRequest httpRequest, HttpServletResponse httpResponse) {
        String refreshToken = request != null && request.getRefreshToken() != null
                && !request.getRefreshToken().isBlank()
                ? request.getRefreshToken() : readRefreshCookie(httpRequest);
        String accessToken = extractBearerToken(httpRequest);
        if (accessToken == null) {
            authService.logout(refreshToken);
        } else {
            authService.logout(refreshToken, accessToken);
        }
        clearRefreshCookie(httpResponse);
        return ApiResponse.success("logout success", null);
    }

    /** 登出所有设备：需已登录；该用户此前的全部会话失效，本设备的 refresh Cookie 一并清除。 */
    @PostMapping("/logout-all")
    public ApiResponse<Void> logoutAll(HttpServletResponse httpResponse) {
        Long userId = CurrentUserContext.userIdOrNull();
        if (userId == null) {
            throw BusinessException.unauthenticated("缺少有效登录用户上下文");
        }
        authService.logoutAll(userId);
        clearRefreshCookie(httpResponse);
        return ApiResponse.success("logout-all success", null);
    }

    @GetMapping("/me")
    public ApiResponse<AuthUserProfile> me() {
        AuthUserProfile profile = authService.currentUser();
        if (profile == null) {
            throw new InsufficientAuthenticationException("Unauthorized");
        }
        return ApiResponse.success(profile);
    }

    private void writeRefreshCookie(AuthTokenResponse tokenResponse, HttpServletResponse response) {
        if (tokenResponse == null || tokenResponse.getRefreshToken() == null) {
            return;
        }
        ResponseCookie cookie = ResponseCookie.from(refreshCookieName, tokenResponse.getRefreshToken())
                .httpOnly(true)
                .secure(refreshCookieSecure)
                .sameSite("Lax")
                .path("/api/auth")
                .maxAge(Duration.ofSeconds(authService.getRefreshTokenTtlSeconds()))
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private void clearRefreshCookie(HttpServletResponse response) {
        ResponseCookie cookie = ResponseCookie.from(refreshCookieName, "")
                .httpOnly(true)
                .secure(refreshCookieSecure)
                .sameSite("Lax")
                .path("/api/auth")
                .maxAge(Duration.ZERO)
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    private String readRefreshCookie(HttpServletRequest request) {
        if (request == null || request.getCookies() == null) {
            return null;
        }
        for (Cookie cookie : request.getCookies()) {
            if (refreshCookieName.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }

    private String extractBearerToken(HttpServletRequest request) {
        if (request == null) {
            return null;
        }
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        String token = authorization.substring("Bearer ".length()).trim();
        return token.isEmpty() ? null : token;
    }
}
