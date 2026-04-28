package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.crypto.api.dto.auth.AuthTokenResponse;
import com.crypto.api.dto.auth.AuthUserProfile;
import com.crypto.api.dto.auth.LoginRequest;
import com.crypto.api.dto.auth.RegisterRequest;
import com.crypto.api.entity.RefreshToken;
import com.crypto.api.entity.Role;
import com.crypto.api.entity.Tenant;
import com.crypto.api.entity.User;
import com.crypto.api.entity.UserRole;
import com.crypto.api.repository.RefreshTokenMapper;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.TenantMapper;
import com.crypto.api.repository.UserRoleMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.security.JwtTokenProvider;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 认证服务
 */
@Slf4j
@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final UserRoleMapper userRoleMapper;
    private final TenantMapper tenantMapper;
    private final RefreshTokenMapper refreshTokenMapper;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;

    public AuthService(AuthenticationManager authenticationManager,
            UserMapper userMapper,
            RoleMapper roleMapper,
            UserRoleMapper userRoleMapper,
            TenantMapper tenantMapper,
            RefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider jwtTokenProvider,
            PasswordEncoder passwordEncoder) {
        this.authenticationManager = authenticationManager;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
    }

    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfile register(RegisterRequest request) {
        log.info("开始处理用户注册请求: username={}", request.getUsername());
        
        // 1. 严格检查用户名冲突
        User existing = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername()));
        if (existing != null) {
            log.warn("注册失败：用户名 {} 已存在", request.getUsername());
            throw new IllegalArgumentException("该用户名已被占用，请尝试其他名称");
        }

        // 2. 获取默认租户（确保基础数据健壮性）
        Tenant tenant = tenantMapper.selectOne(new LambdaQueryWrapper<Tenant>().eq(Tenant::getTenantCode, "default"));
        Long tenantId = tenant != null ? tenant.getId() : 1L;

        // 3. 构造并持久化用户
        LocalDateTime now = DateTimeUtil.nowUtc();
        User user = User.builder()
                .tenantId(tenantId)
                .username(request.getUsername())
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .displayName(request.getDisplayName() != null && !request.getDisplayName().isBlank() ? request.getDisplayName() : request.getUsername())
                .email(request.getEmail())
                .status(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
        
        int rows = userMapper.insert(user);
        if (rows <= 0) {
            throw new RuntimeException("数据库写入失败，请联系管理员");
        }

        // 4. 分配权限角色 (ROLE_USER)
        Role userRole = roleMapper.selectOne(new LambdaQueryWrapper<Role>().eq(Role::getRoleCode, "ROLE_USER"));
        if (userRole == null) {
            log.error("系统配置错误：找不到 ROLE_USER 角色定义");
            throw new RuntimeException("系统角色配置异常");
        }

        UserRole ur = UserRole.builder()
                .userId(user.getId())
                .roleId(userRole.getId())
                .createdAt(now)
                .build();
        userRoleMapper.insert(ur);

        log.info("用户 {} 注册成功，已存入数据库，ID: {}", user.getUsername(), user.getId());
        return toProfile(user, List.of("ROLE_USER"));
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

        String refreshTokenHash = hashRefreshToken(refreshToken);
        RefreshToken dbToken = selectActiveRefreshToken(refreshTokenHash);
        if (dbToken == null) {
            dbToken = selectActiveRefreshToken(refreshToken);
        }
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
        dbToken.setToken(refreshTokenHash);
        dbToken.setRevoked(1);
        dbToken.setUpdatedAt(DateTimeUtil.nowUtc());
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
            String refreshTokenHash = hashRefreshToken(refreshToken);
            LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
            wrapper.and(token -> token.eq(RefreshToken::getToken, refreshTokenHash)
                            .or()
                            .eq(RefreshToken::getToken, refreshToken))
                    .set(RefreshToken::getRevoked, 1)
                    .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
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
                .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
        refreshTokenMapper.update(null, wrapper);
    }

    /**
     * 定时清理过期/已吊销的刷新令牌（每天凌晨2点执行）
     * <p>
     * 删除已过期超过7天的令牌记录，防止refresh_tokens表无限增长
     */
    @Scheduled(cron = "0 0 2 * * ?")
    @Transactional
    public void cleanupExpiredRefreshTokens() {
        LocalDateTime cutoff = DateTimeUtil.nowUtc().minusDays(7);
        LambdaQueryWrapper<RefreshToken> wrapper = new LambdaQueryWrapper<>();
        wrapper.lt(RefreshToken::getExpiresAt, cutoff)
                .or()
                .eq(RefreshToken::getRevoked, 1)
                .lt(RefreshToken::getUpdatedAt, cutoff);
        int deleted = refreshTokenMapper.delete(wrapper);
        if (deleted > 0) {
            log.info("已清理 {} 条过期/吊销的刷新令牌", deleted);
        }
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
        String tokenHash = hashRefreshToken(token);
        RefreshToken entity = RefreshToken.builder()
                .userId(userId)
                .token(tokenHash)
                .expiresAt(expiresAt)
                .revoked(0)
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
                .build();
        refreshTokenMapper.insert(entity);
    }

    private RefreshToken selectActiveRefreshToken(String tokenOrHash) {
        LambdaQueryWrapper<RefreshToken> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(RefreshToken::getToken, tokenOrHash)
                .eq(RefreshToken::getRevoked, 0)
                .gt(RefreshToken::getExpiresAt, DateTimeUtil.nowUtc())
                .last("LIMIT 1");
        return refreshTokenMapper.selectOne(wrapper);
    }

    private String hashRefreshToken(String token) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 digest is unavailable", ex);
        }
    }

    private boolean tryLegacyPlainPassword(String username, String password) {
        User user = findActiveUserByUsername(username);
        if (user == null || user.getPasswordHash() == null) {
            return false;
        }
        // 历史版本可能把明文存到了 password_hash 字段
        // 使用常量时间比较防止时序攻击
        if (!java.security.MessageDigest.isEqual(
                password.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                user.getPasswordHash().getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            return false;
        }
        // 自动迁移为 bcrypt 哈希
        user.setPasswordHash(passwordEncoder.encode(password));
        user.setUpdatedAt(DateTimeUtil.nowUtc());
        userMapper.updateById(user);
        log.info("已自动迁移用户 {} 的明文密码为 bcrypt 哈希", username);
        return true;
    }
}
