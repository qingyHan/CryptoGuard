package com.crypto.api.service;

import com.crypto.api.entity.UserDashboardEntity;
import com.crypto.api.repository.UserDashboardMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * UserDashboardService 单元测试类
 *
 * @author Qingyang Han
 * @since 3.6.0
 */
public class UserDashboardServiceTest {

    @Mock
    private UserDashboardMapper dashboardMapper;

    private UserDashboardService userDashboardService;

    @BeforeEach
    public void setUp() {
        MockitoAnnotations.openMocks(this);
        userDashboardService = new UserDashboardService(dashboardMapper);
    }

    @Test
    public void save_新建看板_插入数据库并成功返回() {
        // Arrange
        String id = null; // 为空自动生成
        Long userId = 42L;
        String title = "我的风控大屏";
        String viewSpec = "{\"widgets\":[]}";

        when(dashboardMapper.selectById(any(String.class))).thenReturn(null);

        // Act
        UserDashboardEntity saved = userDashboardService.save(id, userId, title, viewSpec);

        // Assert
        assertNotNull(saved);
        assertNotNull(saved.getId());
        assertEquals(userId, saved.getUserId());
        assertEquals(title, saved.getTitle());
        assertEquals(viewSpec, saved.getViewSpec());
        assertFalse(saved.getIsShared());
        assertNull(saved.getShareCode());

        verify(dashboardMapper, times(1)).insert(any(UserDashboardEntity.class));
    }

    @Test
    public void save_更新属于本人的看板_成功修改数据库记录() {
        // Arrange
        String id = "dash-1234";
        Long userId = 42L;
        String title = "更新后的风控大屏";
        String viewSpec = "{\"widgets\":[{\"type\":\"chart\"}]}";

        UserDashboardEntity existing = UserDashboardEntity.builder()
                .id(id)
                .userId(userId)
                .title("旧标题")
                .viewSpec("{}")
                .isShared(false)
                .createdAt(LocalDateTime.now().minusDays(1))
                .build();

        when(dashboardMapper.selectById(id)).thenReturn(existing);

        // Act
        UserDashboardEntity updated = userDashboardService.save(id, userId, title, viewSpec);

        // Assert
        assertNotNull(updated);
        assertEquals(id, updated.getId());
        assertEquals(title, updated.getTitle());
        assertEquals(viewSpec, updated.getViewSpec());

        verify(dashboardMapper, times(1)).updateById(existing);
    }

    @Test
    public void save_更新非本人看板_拒绝并抛出安全异常() {
        // Arrange
        String id = "dash-1234";
        Long userId = 42L; // 当前操作用户
        String title = "更新后的风控大屏";
        String viewSpec = "{\"widgets\":[]}";

        UserDashboardEntity existing = UserDashboardEntity.builder()
                .id(id)
                .userId(99L) // 看板实际所有者是用户 99
                .title("别人的大屏")
                .viewSpec("{}")
                .isShared(false)
                .build();

        when(dashboardMapper.selectById(id)).thenReturn(existing);

        // Act & Assert
        assertThrows(IllegalStateException.class, () -> {
            userDashboardService.save(id, userId, title, viewSpec);
        });

        verify(dashboardMapper, never()).updateById(any());
    }

    @Test
    public void share_本人授权公开分享_生成高抗碰撞SHA256共享码() {
        // Arrange
        String id = "dash-1234";
        Long userId = 42L;

        UserDashboardEntity existing = UserDashboardEntity.builder()
                .id(id)
                .userId(userId)
                .title("看板")
                .viewSpec("{}")
                .isShared(false)
                .shareCode(null)
                .build();

        when(dashboardMapper.selectById(id)).thenReturn(existing);

        // Act
        String shareCode = userDashboardService.share(id, userId);

        // Assert
        assertNotNull(shareCode);
        assertEquals(64, shareCode.length()); // SHA-256 为 64 个十六进制字符
        assertTrue(existing.getIsShared());
        assertEquals(shareCode, existing.getShareCode());

        verify(dashboardMapper, times(1)).updateById(existing);
    }

    @Test
    public void loadByShareCode_共享不存在_返回空Optional() {
        // Arrange
        String shareCode = "non-existent-code";
        when(dashboardMapper.selectOne(any())).thenReturn(null);

        // Act
        Optional<UserDashboardEntity> result = userDashboardService.loadByShareCode(shareCode);

        // Assert
        assertFalse(result.isPresent());
    }
}
