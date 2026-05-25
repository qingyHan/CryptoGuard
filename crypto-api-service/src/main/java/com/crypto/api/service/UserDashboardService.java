package com.crypto.api.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.api.repository.UserDashboardMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 动态看板 (Living Dashboard) 持久化与共享控制服务
 *
 * <p>提供动态看板的 DSL 规范保存、加载提取、基于高抗碰撞 SHA-256 共享校验码的公开授权、
 * 以及公共看板共享广场检索服务。</p>
 *
 * @author Qingyang Han
 * @since 3.6.0
 */
@Slf4j
@Service
public class UserDashboardService {

    private final UserDashboardMapper dashboardMapper;

    @Autowired
    public UserDashboardService(UserDashboardMapper dashboardMapper) {
        this.dashboardMapper = dashboardMapper;
    }

    /**
     * 保存或更新用户自定义看板
     *
     * @param id 看板ID (若为空则自动生成UUID)
     * @param userId 用户ID
     * @param title 看板标题
     * @param viewSpec 看板 DSL JSON配置规格
     * @return 保存成功后的看板实体
     */
    @Transactional(rollbackFor = Exception.class)
    public UserDashboardEntity save(String id, Long userId, String title, String viewSpec) {
        if (userId == null) {
            throw new IllegalArgumentException("User ID cannot be null");
        }
        if (title == null || title.isBlank()) {
            throw new IllegalArgumentException("Dashboard title cannot be empty");
        }
        if (viewSpec == null || viewSpec.isBlank()) {
            throw new IllegalArgumentException("Dashboard view specification cannot be empty");
        }

        LocalDateTime now = LocalDateTime.now();
        String safeId = (id == null || id.isBlank()) ? UUID.randomUUID().toString() : id.trim();

        UserDashboardEntity existing = dashboardMapper.selectById(safeId);
        if (existing != null) {
            // 权限校验：只能更新属于自己的看板
            if (!existing.getUserId().equals(userId)) {
                throw new IllegalStateException("Unauthorized update for dashboard: " + safeId);
            }
            existing.setTitle(title.trim());
            existing.setViewSpec(viewSpec.trim());
            existing.setUpdatedAt(now);
            dashboardMapper.updateById(existing);
            log.info("Successfully updated user dashboard: {} for user {}", safeId, userId);
            return existing;
        } else {
            UserDashboardEntity entity = UserDashboardEntity.builder()
                    .id(safeId)
                    .userId(userId)
                    .title(title.trim())
                    .viewSpec(viewSpec.trim())
                    .isShared(false)
                    .shareCode(null)
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
            dashboardMapper.insert(entity);
            log.info("Successfully created new user dashboard: {} for user {}", safeId, userId);
            return entity;
        }
    }

    /**
     * 加载看板配置详情
     *
     * @param id 看板ID
     * @return 看板配置详情
     */
    public Optional<UserDashboardEntity> load(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(dashboardMapper.selectById(id.trim()));
    }

    /**
     * 生成高抗碰撞共享编码以公开看板
     *
     * @param id 看板ID
     * @param userId 拥有者用户ID
     * @return 看板的公开共享提取编码 (SHA-256)
     */
    @Transactional(rollbackFor = Exception.class)
    public String share(String id, Long userId) {
        if (id == null || id.isBlank() || userId == null) {
            throw new IllegalArgumentException("Dashboard ID and User ID are required for sharing");
        }

        UserDashboardEntity entity = dashboardMapper.selectById(id.trim());
        if (entity == null) {
            throw new IllegalArgumentException("Dashboard not found: " + id);
        }
        if (!entity.getUserId().equals(userId)) {
            throw new IllegalStateException("Unauthorized sharing request for dashboard: " + id);
        }

        if (entity.getIsShared() && entity.getShareCode() != null) {
            return entity.getShareCode();
        }

        try {
            // 生成高抗碰撞 SHA-256 共享提取码
            String rawStr = id + ":" + userId + ":" + System.nanoTime() + ":" + UUID.randomUUID();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawStr.getBytes(StandardCharsets.UTF_8));
            StringBuilder hexString = new StringBuilder();
            for (byte b : hash) {
                String hex = Integer.toHexString(0xff & b);
                if (hex.length() == 1) hexString.append('0');
                hexString.append(hex);
            }
            String shareCode = hexString.toString();

            entity.setIsShared(true);
            entity.setShareCode(shareCode);
            entity.setUpdatedAt(LocalDateTime.now());
            dashboardMapper.updateById(entity);

            log.info("Dashboard {} successfully published to gallery under share code {}", id, shareCode);
            return shareCode;
        } catch (Exception e) {
            log.error("Failed to generate secure share code for dashboard {}: {}", id, e.getMessage());
            throw new RuntimeException("Secure share code generation failed", e);
        }
    }

    /**
     * 通过公开共享提取码拉取看板详情
     *
     * @param shareCode 共享码 (SHA-256)
     * @return 共享看板实体
     */
    public Optional<UserDashboardEntity> loadByShareCode(String shareCode) {
        if (shareCode == null || shareCode.isBlank()) {
            return Optional.empty();
        }
        UserDashboardEntity entity = dashboardMapper.selectOne(
                new QueryWrapper<UserDashboardEntity>()
                        .eq("share_code", shareCode.trim())
                        .eq("is_shared", true)
                        .last("LIMIT 1"));
        return Optional.ofNullable(entity);
    }

    /**
     * 加载共享广场公开看板列表
     *
     * @return 所有被公开共享的看板实体列表 (按更新时间倒序)
     */
    public List<UserDashboardEntity> getPublicGallery() {
        return dashboardMapper.selectList(
                new QueryWrapper<UserDashboardEntity>()
                        .eq("is_shared", true)
                        .orderByDesc("updated_at"));
    }
}
