package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.crypto.api.entity.Role;
import com.crypto.api.entity.Tenant;
import com.crypto.api.entity.User;
import com.crypto.api.entity.UserRole;
import com.crypto.api.repository.RoleMapper;
import com.crypto.api.repository.TenantMapper;
import com.crypto.api.repository.UserMapper;
import com.crypto.api.repository.UserRoleMapper;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.env.Environment;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 启动时初始化默认租户/角色/管理员账号
 */
@Slf4j
@Component
public class AuthBootstrapInitializer implements CommandLineRunner {

    private static final List<String> PRODUCTION_PROFILES = List.of("prod", "production");
    private static final List<String> WEAK_ADMIN_PASSWORD_PATTERNS = List.of(
            "admin123456",
            "changeme",
            "replace_with",
            "local-placeholder",
            "local-dev",
            "local_dev",
            "default"
    );

    private final TenantMapper tenantMapper;
    private final RoleMapper roleMapper;
    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final PasswordEncoder passwordEncoder;
    private final Environment environment;

    @Value("${app-config.bootstrap.admin.username:admin}")
    private String adminUsername;

    @Value("${app-config.bootstrap.admin.password:#{null}}")
    private String adminPassword;

    @Value("${app-config.bootstrap.admin.email:admin@crypto.local}")
    private String adminEmail;

    @Value("${app-config.bootstrap.admin.reset-password:false}")
    private boolean resetExistingAdminPassword;

    public AuthBootstrapInitializer(TenantMapper tenantMapper,
            RoleMapper roleMapper,
            UserMapper userMapper,
            UserRoleMapper userRoleMapper,
            PasswordEncoder passwordEncoder,
            Environment environment) {
        this.tenantMapper = tenantMapper;
        this.roleMapper = roleMapper;
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.passwordEncoder = passwordEncoder;
        this.environment = environment;
    }

    @Override
    @Transactional
    public void run(String... args) {
        validateAdminBootstrapConfigForStartup(
                environment == null ? List.of() : Arrays.asList(environment.getActiveProfiles()),
                adminPassword);
        if (adminPassword == null || adminPassword.isBlank()) {
            log.warn("app-config.bootstrap.admin.password not set — skipping admin bootstrap. "
                    + "Set the environment variable to enable auto-provisioning.");
            return;
        }
        try {
            Tenant tenant = ensureDefaultTenant();
            Role adminRole = ensureRole("ROLE_ADMIN", "管理员");
            ensureRole("ROLE_OPS", "运维人员");
            ensureRole("ROLE_USER", "普通用户");
            User admin = ensureAdminUser(tenant.getId());
            ensureUserRole(admin.getId(), adminRole.getId());
        } catch (Exception ex) {
            log.warn("Auth bootstrap skipped: {}", ex.getMessage());
        }
    }

    private Tenant ensureDefaultTenant() {
        LambdaQueryWrapper<Tenant> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Tenant::getTenantCode, "default").last("LIMIT 1");
        Tenant existed = tenantMapper.selectOne(wrapper);
        if (existed != null) {
            return existed;
        }

        LocalDateTime now = DateTimeUtil.nowUtc();
        Tenant tenant = Tenant.builder()
                .tenantCode("default")
                .tenantName("Default Tenant")
                .status(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
        tenantMapper.insert(tenant);
        log.info("Created default tenant");
        return tenant;
    }

    private Role ensureRole(String roleCode, String roleName) {
        LambdaQueryWrapper<Role> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Role::getRoleCode, roleCode).last("LIMIT 1");
        Role existed = roleMapper.selectOne(wrapper);
        if (existed != null) {
            return existed;
        }
        LocalDateTime now = DateTimeUtil.nowUtc();
        Role role = Role.builder()
                .roleCode(roleCode)
                .roleName(roleName)
                .description(roleName)
                .createdAt(now)
                .updatedAt(now)
                .build();
        roleMapper.insert(role);
        log.info("Created role {}", roleCode);
        return role;
    }

    private User ensureAdminUser(Long tenantId) {
        LambdaQueryWrapper<User> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(User::getUsername, adminUsername).last("LIMIT 1");
        User existed = userMapper.selectOne(wrapper);
        if (existed != null) {
            if (resetExistingAdminPassword && !passwordEncoder.matches(adminPassword, existed.getPasswordHash())) {
                existed.setPasswordHash(passwordEncoder.encode(adminPassword));
                existed.setUpdatedAt(DateTimeUtil.nowUtc());
                userMapper.updateById(existed);
                log.info("Synchronized bootstrap admin password for existing user: {}", adminUsername);
            }
            return existed;
        }

        LocalDateTime now = DateTimeUtil.nowUtc();
        User admin = User.builder()
                .tenantId(tenantId)
                .username(adminUsername)
                .passwordHash(passwordEncoder.encode(adminPassword))
                .displayName("System Admin")
                .email(adminEmail)
                .status(1)
                .createdAt(now)
                .updatedAt(now)
                .build();
        userMapper.insert(admin);
        log.info("Created default admin user: {}", adminUsername);
        return admin;
    }

    private void ensureUserRole(Long userId, Long roleId) {
        LambdaQueryWrapper<UserRole> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(UserRole::getUserId, userId).eq(UserRole::getRoleId, roleId).last("LIMIT 1");
        if (userRoleMapper.selectOne(wrapper) != null) {
            return;
        }
        UserRole userRole = UserRole.builder()
                .userId(userId)
                .roleId(roleId)
                .createdAt(DateTimeUtil.nowUtc())
                .build();
        userRoleMapper.insert(userRole);
        log.info("Bound role {} to user {}", roleId, userId);
    }

    static void validateAdminBootstrapConfigForStartup(List<String> activeProfiles, String adminPassword) {
        boolean production = activeProfiles != null && activeProfiles.stream()
                .filter(profile -> profile != null && !profile.isBlank())
                .map(profile -> profile.trim().toLowerCase(Locale.ROOT))
                .anyMatch(PRODUCTION_PROFILES::contains);
        if (!production || adminPassword == null || adminPassword.isBlank()) {
            return;
        }

        String lowered = adminPassword.toLowerCase(Locale.ROOT);
        boolean weak = WEAK_ADMIN_PASSWORD_PATTERNS.stream().anyMatch(lowered::contains);
        if (weak) {
            throw new IllegalStateException(
                    "APP_CONFIG_BOOTSTRAP_ADMIN_PASSWORD must not use local default or placeholder values in production");
        }
    }
}
