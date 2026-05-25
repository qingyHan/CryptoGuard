package com.crypto.api.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 用户动态看板实体类
 *
 * <p>持久化存储用户定制的动态看板 DSL 配置，支持共享编码的防碰撞生成与数据大屏持久化。</p>
 *
 * @author Qingyang Han
 * @since 3.6.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName("user_dashboards")
public class UserDashboardEntity implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 看板唯一标识ID (UUID 或短哈希) */
    @TableId(value = "id", type = IdType.INPUT)
    private String id;

    /** 归属用户唯一ID */
    @TableField("user_id")
    private Long userId;

    /** 看板标题 */
    @TableField("title")
    private String title;

    /** 看板 DSL 展现形式 (JSON 序列化配置) */
    @TableField("view_spec")
    private String viewSpec;

    /** 是否公开共享 */
    @TableField("is_shared")
    private Boolean isShared;

    /** 共享唯一提取编码 (高抗碰撞 SHA-256) */
    @TableField("share_code")
    private String shareCode;

    /** 创建时间 */
    @TableField("created_at")
    private LocalDateTime createdAt;

    /** 更新时间 */
    @TableField("updated_at")
    private LocalDateTime updatedAt;
}
