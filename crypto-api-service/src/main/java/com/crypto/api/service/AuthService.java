package com.crypto.api.service;

import com.crypto.api.exception.BusinessException;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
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
import com.crypto.api.security.JwtRevocationService;
import com.crypto.api.security.RevocationStoreUnavailableException;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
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
    private final JwtRevocationService jwtRevocationService;

    @Autowired
    public AuthService(AuthenticationManager authenticationManager,
            UserMapper userMapper,
            RoleMapper roleMapper,
            UserRoleMapper userRoleMapper,
            TenantMapper tenantMapper,
            RefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider jwtTokenProvider,
            PasswordEncoder passwordEncoder,
            JwtRevocationService jwtRevocationService) {
        this.authenticationManager = authenticationManager;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
        this.jwtRevocationService = jwtRevocationService;
    }

    /** 保留纯单元测试/嵌入式调用的构造入口；生产环境使用带吊销服务的构造器。 */
    public AuthService(AuthenticationManager authenticationManager,
            UserMapper userMapper,
            RoleMapper roleMapper,
            UserRoleMapper userRoleMapper,
            TenantMapper tenantMapper,
            RefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider jwtTokenProvider,
            PasswordEncoder passwordEncoder) {
        this(authenticationManager, userMapper, roleMapper, userRoleMapper, tenantMapper,
                refreshTokenMapper, jwtTokenProvider, passwordEncoder, null);
    }

    @Transactional(rollbackFor = Exception.class)
    public AuthUserProfile register(RegisterRequest request) {
        log.info("开始处理用户注册请求: username={}", request.getUsername());
        
        // 1. 严格检查用户名冲突
        User existing = userMapper.selectOne(new LambdaQueryWrapper<User>().eq(User::getUsername, request.getUsername()));
        if (existing != null) {
            log.warn("注册失败：用户名 {} 已存在", request.getUsername());
            throw BusinessException.badRequest("该用户名已被占用，请尝试其他名称");
        }

        // 2. 获取默认租户；租户不存在时拒绝注册，不能把用户伪造归属到硬编码 ID。
        Tenant tenant = tenantMapper.selectOne(new LambdaQueryWrapper<Tenant>().eq(Tenant::getTenantCode, "default"));
        if (tenant == null || tenant.getId() == null) {
            throw new IllegalStateException("系统默认租户未配置，暂时无法注册用户");
        }
        Long tenantId = tenant.getId();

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
            // 认证失败不得回退到明文比较；历史明文记录必须通过离线迁移流程处理。
            throw new BadCredentialsException("Invalid username or password");
        }

        User user = findActiveUserByUsername(request.getUsername());
        if (user == null) {
            throw new BadCredentialsException("Invalid username or password");
        }
        // 撤销存储不可用时签发的令牌无法通过任何认证：如实返回 503，不签发（FR-50）
        requireRevocationStore();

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
            throw new BadCredentialsException("Refresh token revoked or expired");
        }

        Long userId = jwtTokenProvider.getUserId(refreshToken);
        User user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw new BadCredentialsException("User not available");
        }
        // 先确认撤销存储可用再轮换：否则旧 refresh 令牌被作废，新令牌却无法使用，用户被迫重新登录
        requireRevocationStore();

        // 刷新令牌是一次性凭据。使用 token hash + revoked 条件原子更新，
        // 使并发 refresh 只有一个请求能够成功，避免同一旧令牌签发多个会话。
        LocalDateTime rotationTime = DateTimeUtil.nowUtc();
        UpdateWrapper<RefreshToken> rotation = new UpdateWrapper<>();
        rotation.eq("id", dbToken.getId())
                .eq("token", refreshTokenHash)
                .eq("revoked", 0)
                .gt("expires_at", rotationTime)
                .set("revoked", 1)
                .set("updated_at", rotationTime);
        if (refreshTokenMapper.update(null, rotation) != 1) {
            throw new BadCredentialsException("Refresh token already rotated");
        }

        List<String> roles = loadRoles(user.getId());
        AuthUserProfile profile = toProfile(user, roles);
        String newAccessToken = jwtTokenProvider.createAccessToken(profile);
        String newRefreshToken = jwtTokenProvider.createRefreshToken(profile);

        // 刷新令牌轮换：旧令牌同时在持久化存储和 JWT 黑名单中吊销。
        revokeJwt(refreshToken);
        persistRefreshToken(user.getId(), newRefreshToken, jwtTokenProvider.getExpiration(newRefreshToken));

        return AuthTokenResponse.builder()
                .accessToken(newAccessToken)
                .refreshToken(newRefreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenTtlSeconds())
                .user(profile)
                .build();
    }

    public long getRefreshTokenTtlSeconds() {
        return jwtTokenProvider.getRefreshTokenTtlSeconds();
    }

    @Transactional(noRollbackFor = RevocationStoreUnavailableException.class)
    public void logout(String refreshToken) {
        logout(refreshToken, null);
    }

    /**
     * 终止当前会话：撤销 refresh token，并在请求携带 access token 时立即加入 JWT 黑名单。
     * access token 不是数据库会话，不能只更新 refresh_tokens 表，否则泄露的 access token
     * 在自身过期前仍可调用受保护接口。
     * <p>撤销存储不可用时，refresh 令牌在库中照常作废（不回滚），再以 503 如实告知 access 令牌的吊销没有记下。</p>
     */
    @Transactional(noRollbackFor = RevocationStoreUnavailableException.class)
    public void logout(String refreshToken, String accessToken) {
        RevocationStoreUnavailableException unrecorded = null;
        if (refreshToken != null && !refreshToken.isBlank()) {
            String refreshTokenHash = hashRefreshToken(refreshToken);
            LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
            wrapper.eq(RefreshToken::getToken, refreshTokenHash)
                    .set(RefreshToken::getRevoked, 1)
                    .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
            refreshTokenMapper.update(null, wrapper);
            unrecorded = revokeJwtRecording(refreshToken, unrecorded);
        }

        if (accessToken != null && !accessToken.isBlank()) {
            unrecorded = revokeJwtRecording(accessToken, unrecorded);
        }

        if (refreshToken != null && !refreshToken.isBlank()) {
            if (unrecorded != null) {
                throw unrecorded;
            }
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
        if (unrecorded != null) {
            throw unrecorded;
        }
    }

    /** 吊销一个令牌；撤销存储不可用时记下异常继续（其余作废照做），由调用方最后抛出。 */
    /**
     * 登出所有设备（FR-26）：作废该用户全部 refresh 令牌，并记下用户级吊销水位，此前签发的 access 令牌全部失效、
     * 已建立的 WebSocket 会话断开。水位写不进时 refresh 令牌照常作废（不回滚），再以 503 如实告知。
     */
    @Transactional(noRollbackFor = RevocationStoreUnavailableException.class)
    public void logoutAll(Long userId) {
        if (jwtRevocationService == null) {
            throw new IllegalStateException("token revocation service is not configured");
        }
        LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
        wrapper.eq(RefreshToken::getUserId, userId)
                .eq(RefreshToken::getRevoked, 0)
                .set(RefreshToken::getRevoked, 1)
                .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
        refreshTokenMapper.update(null, wrapper);
        jwtRevocationService.revokeAllForUser(userId, java.time.Instant.now(),
                java.time.Duration.ofSeconds(jwtTokenProvider.getRefreshTokenTtlSeconds()));
    }

    private RevocationStoreUnavailableException revokeJwtRecording(String token,
            RevocationStoreUnavailableException earlier) {
        try {
            revokeJwt(token);
            return earlier;
        } catch (RevocationStoreUnavailableException unavailable) {
            return earlier == null ? unavailable : earlier;
        }
    }

    private void requireRevocationStore() {
        if (jwtRevocationService != null) {
            jwtRevocationService.requireAvailable();
        }
    }

    private void revokeJwt(String token) {
        if (jwtRevocationService == null || token == null || token.isBlank()) {
            return;
        }
        try {
            if (!jwtTokenProvider.validateToken(token)) {
                return;
            }
            jwtRevocationService.revoke(jwtTokenProvider.getJti(token), jwtTokenProvider.getExpiration(token));
        } catch (RevocationStoreUnavailableException unavailable) {
            throw unavailable;
        } catch (RuntimeException ex) {
            // 令牌解析失败不应把登出请求变成 500 响应。
            log.debug("忽略无效 JWT 吊销请求，errorType={}", ex.getClass().getSimpleName());
        }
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

}
