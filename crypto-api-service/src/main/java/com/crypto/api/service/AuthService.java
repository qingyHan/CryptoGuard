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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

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
    private final TransactionTemplate tokenTransaction;

    @Autowired
    public AuthService(AuthenticationManager authenticationManager,
            UserMapper userMapper,
            RoleMapper roleMapper,
            UserRoleMapper userRoleMapper,
            TenantMapper tenantMapper,
            RefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider jwtTokenProvider,
            PasswordEncoder passwordEncoder,
            JwtRevocationService jwtRevocationService,
            PlatformTransactionManager transactionManager) {
        this.authenticationManager = authenticationManager;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.tenantMapper = tenantMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
        this.jwtRevocationService = jwtRevocationService;
        this.tokenTransaction = new TransactionTemplate(transactionManager);
        this.tokenTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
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

    public AuthTokenResponse login(LoginRequest request) {
        requireNoTransaction();
        if (request == null || request.getUsername() == null || request.getPassword() == null) {
            throw new BadCredentialsException("Username or password is empty");
        }

        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.getUsername(), request.getPassword()));
        } catch (DisabledException ex) {
            throw new BadCredentialsException("User is disabled");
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

        RefreshToken persisted = refreshToken(user.getId(), refreshToken, jwtTokenProvider.getExpiration(refreshToken));
        tokenTransaction.executeWithoutResult(tx -> persistRefreshToken(persisted));

        return AuthTokenResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(jwtTokenProvider.getAccessTokenTtlSeconds())
                .user(profile)
                .build();
    }

    public AuthTokenResponse refresh(String refreshToken) {
        requireNoTransaction();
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
        if (userId == null || !userId.equals(dbToken.getUserId())) {
            throw new BadCredentialsException("Refresh token owner mismatch");
        }
        User user = userMapper.selectById(userId);
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw new BadCredentialsException("User not available");
        }
        // 先确认撤销存储可用再轮换：否则旧 refresh 令牌被作废，新令牌却无法使用，用户被迫重新登录
        requireRevocationStore();

        List<String> roles = loadRoles(user.getId());
        AuthUserProfile profile = toProfile(user, roles);
        String newAccessToken = jwtTokenProvider.createAccessToken(profile);
        String newRefreshToken = jwtTokenProvider.createRefreshToken(profile);

        RefreshToken replacement = refreshToken(user.getId(), newRefreshToken,
                jwtTokenProvider.getExpiration(newRefreshToken));
        // 刷新凭据只由 MySQL 校验；访问认证拒绝 refresh 类型，不需要跨存储重复吊销。
        tokenTransaction.executeWithoutResult(tx -> {
            LocalDateTime rotationTime = DateTimeUtil.nowUtc();
            UpdateWrapper<RefreshToken> rotation = new UpdateWrapper<>();
            rotation.eq("id", dbToken.getId())
                    .eq("user_id", userId)
                    .eq("token", refreshTokenHash)
                    .eq("revoked", 0)
                    .gt("expires_at", rotationTime)
                    .set("revoked", 1)
                    .set("updated_at", rotationTime);
            if (refreshTokenMapper.update(null, rotation) != 1) {
                throw new BadCredentialsException("Refresh token already rotated");
            }
            persistRefreshToken(replacement);
        });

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

    public void logout(String refreshToken) {
        logout(refreshToken, null);
    }

    /**
     * 终止当前会话：撤销 refresh token，并在请求携带 access token 时立即加入 JWT 黑名单。
     * access token 不是数据库会话，不能只更新 refresh_tokens 表，否则泄露的 access token
     * 在自身过期前仍可调用受保护接口。
     * <p>MySQL 刷新令牌更新先独立完成并立即释放连接，随后在事务外调用 Redis 吊销；
     * 撤销存储不可用时，refresh 令牌在库中已作废，再以 503 如实告知 access 令牌的吊销没有记下。</p>
     */
    public void logout(String refreshToken, String accessToken) {
        requireNoTransaction();
        boolean hasRefreshToken = refreshToken != null && !refreshToken.isBlank();
        if (hasRefreshToken) {
            String refreshTokenHash = hashRefreshToken(refreshToken);
            LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
            wrapper.eq(RefreshToken::getToken, refreshTokenHash)
                    .set(RefreshToken::getRevoked, 1)
                    .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
            refreshTokenMapper.update(null, wrapper);
        } else {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication != null && authentication.getName() != null) {
                User user = findActiveUserByUsername(authentication.getName());
                if (user != null) {
                    LambdaUpdateWrapper<RefreshToken> wrapper = new LambdaUpdateWrapper<>();
                    wrapper.eq(RefreshToken::getUserId, user.getId())
                            .eq(RefreshToken::getRevoked, 0)
                            .set(RefreshToken::getRevoked, 1)
                            .set(RefreshToken::getUpdatedAt, DateTimeUtil.nowUtc());
                    refreshTokenMapper.update(null, wrapper);
                }
            }
        }

        RevocationStoreUnavailableException unrecorded = null;
        if (hasRefreshToken) {
            unrecorded = revokeJwtRecording(refreshToken, unrecorded);
        }
        if (accessToken != null && !accessToken.isBlank()) {
            unrecorded = revokeJwtRecording(accessToken, unrecorded);
        }
        if (unrecorded != null) {
            throw unrecorded;
        }
    }

    /**
     * 登出所有设备（FR-26）：作废该用户全部 refresh 令牌，并记下用户级吊销水位，此前签发的 access 令牌全部失效、
     * 已建立的 WebSocket 会话断开。MySQL 更新与 Redis 水位写入解耦，水位写不进时 refresh 令牌照常作废，再以 503 如实告知。
     */
    public void logoutAll(Long userId) {
        requireNoTransaction();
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
        jwtRevocationService.requireAvailable();
    }

    private static void requireNoTransaction() {
        // 无事务的 @Transactional 传播仍可能启用同步并绑定查询连接，故由入口显式拒绝。
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalTransactionStateException("Authentication must run outside database transactions");
        }
    }

    private void revokeJwt(String token) {
        if (token == null || token.isBlank()) {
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

    private RefreshToken refreshToken(Long userId, String token, LocalDateTime expiresAt) {
        String tokenHash = hashRefreshToken(token);
        return RefreshToken.builder()
                .userId(userId)
                .token(tokenHash)
                .expiresAt(expiresAt)
                .revoked(0)
                .createdAt(DateTimeUtil.nowUtc())
                .updatedAt(DateTimeUtil.nowUtc())
                .build();
    }

    private void persistRefreshToken(RefreshToken entity) {
        if (refreshTokenMapper.insert(entity) != 1) {
            throw new IllegalStateException("Refresh token persistence failed");
        }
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
