package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.entity.RefreshToken;
import com.crypto.api.entity.Role;
import com.crypto.api.entity.User;
import com.crypto.api.repository.RefreshTokenMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.JwtTokenProvider;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 认证服务
 */
@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final RefreshTokenMapper refreshTokenMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;

    public AuthService(AuthenticationManager authenticationManager,
            UserMapper userMapper,
            RoleMapper roleMapper,
            RefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider jwtTokenProvider,
            PasswordEncoder passwordEncoder) {
        this.authenticationManager = authenticationManager;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional
    public AuthTokenResponse login(LoginRequest request) {
        if (request == null || request.getUsername() == null || request.getPassword() == null) {
            throw new BadCredentialsException("Username or password is empty");
        }

        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));
        } catch (DisabledException ex) {
            throw new BadCredentialsException("User is disabled");
        } catch (Exception ex) {
            // 支持历史明文密码平滑迁移：匹配成功后自动升级为 bcrypt
            if (!tryLegacyPlainPassword(request.getUsername(), request.getPassword())) {
                throw new BadCredentialsException("Invalid username or password");
            }
        }

        User user = findActiveUserByUsername(request.getUsername());
        if (user == null) {
            throw new BadCredentialsException("Invalid username or password");
        }

        List<String> roles = loadRoles(user.getId());
        AuthUserProfile profile = toProfile(user, roles);
        String accessToken = jwtTokenProvider.createAccessToken(profile);
        String refreshToken = jwtTokenProvider.createRefreshToken(profile);

        persistRefreshToken(user.getId(), refreshToken, jwtTokenProvider.getExpiration(refreshToken));

        return AuthTokenResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenTtlSeconds())
                .user(profile)
                .build();
    }

    @Transactional
    public AuthTokenResponse refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new BadCredentialsException("Refresh token is required");
        }
        if (!jwtTokenProvider.validateToken(refreshToken)) {
            throw new BadCredentialsException("Invalid refresh token");
        }
        if (!JwtTokenProvider.TOKEN_TYPE_REFRESH.equals(jwtTokenProvider.getTokenType(refreshToken))) {
            throw new BadCredentialsException("Invalid token type");
        }

        LambdaQueryWrapper<RefreshToken> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RefreshToken::getToken, refreshToken)
                .eq(RefreshToken::getRevoked, 0)
                .gt(RefreshToken::getExpiresAt, LocalDateTime.now())
                .last("LIMIT 1");
        RefreshToken dbToken = refreshTokenMapper.selectOne(wrapper);
        if (dbToken == null) {
            throw new BadCredentialsException("Refresh token revoked or expired");
        }

        Long userId = jwtTokenProvider.getUserId(refreshToken);
        User user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw new BadCredentialsException("User not available");
        }

        List<String> roles = loadRoles(user.getId());
        AuthUserProfile profile = toProfile(user, roles);
        String newAccessToken = jwtTokenProvider.createAccessToken(profile);
        String newRefreshToken = jwtTokenProvider.createRefreshToken(profile);

        // rotate refresh token
        dbToken.setRevoked(1);
        dbToken.setUpdatedAt(LocalDateTime.now());
        refreshTokenMapper.updateById(dbToken);
        persistRefreshToken(user.getId(), newRefreshToken, jwtTokenProvider.getExpiration(newRefreshToken));

        return AuthTokenResponse.builder()
                .accessToken(newAccessToken)
                .refreshToken(newRefreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenTtlSeconds())
                .user(profile)
                .build();
    }

    @Transactional
    public void logout(String refreshToken) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
            wrapper.eq(RefreshToken::getToken, refreshToken)
                    .set(RefreshToken::getRevoked, 1)
                    .set(RefreshToken::getUpdatedAt, LocalDateTime.now());
            refreshTokenMapper.update(null, wrapper);
            return;
        }

        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null) {
            return;
        }
        User user = findActiveUserByUsername(authentication.getName());
        if (user == null) {
            return;
        }
        LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(RefreshToken::getUserId, user.getId())
                .eq(RefreshToken::getRevoked, 0)
                .set(RefreshToken::getRevoked, 1)
                .set(RefreshToken::getUpdatedAt, LocalDateTime.now());
        refreshTokenMapper.update(null, wrapper);
    }

    public AuthUserProfile currentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || authentication.getName() == null) {
            return null;
        }
        User user = findActiveUserByUsername(authentication.getName());
        if (user == null) {
            return null;
        }
        return toProfile(user, loadRoles(user.getId()));
    }

    private User findActiveUserByUsername(String username) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(User::getUsername, username).eq(User::getStatus, 1).last("LIMIT 1");
        return userMapper.selectOne(wrapper);
    }

    private List<String> loadRoles(Long userId) {
        return roleMapper.selectRolesByUserId(userId).stream()
                .map(Role::getRoleCode)
                .map(this::normalizeRole)
                .toList();
    }

    private String normalizeRole(String roleCode) {
        if (roleCode == null || roleCode.isBlank()) {
            return "ROLE_USER";
        }
        if (roleCode.startsWith("ROLE_")) {
            return roleCode;
        }
        return "ROLE_" + roleCode.toUpperCase();
    }

    private AuthUserProfile toProfile(User user, List<String> roles) {
        return AuthUserProfile.builder()
                .userId(user.getId())
                .tenantId(user.getTenantId())
                .username(user.getUsername())
                .displayName(user.getDisplayName())
                .email(user.getEmail())
                .roles(roles)
                .build();
    }

    private void persistRefreshToken(Long userId, String token, LocalDateTime expiresAt) {
        RefreshToken entity = RefreshToken.builder()
                .userId(userId)
                .token(token)
                .expiresAt(expiresAt)
                .revoked(0)
                .createdAt(LocalDateTime.now())
                .updatedAt(LocalDateTime.now())
                .build();
        refreshTokenMapper.insert(entity);
    }

    private boolean tryLegacyPlainPassword(String username, String password) {
        User user = findActiveUserByUsername(username);
        if (user == null || user.getPasswordHash() == null) {
            return false;
        }
        // 历史版本可能把明文存到了 password_hash 字段
        if (!password.equals(user.getPasswordHash())) {
            return false;
        }
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
        return true;
    }
}

