package com.crypto.cognition.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 智能体多轮会话 Session 实体。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatSession {

    /**
     * 会话唯一 ID
     */
    private String sessionId;

    /**
     * 会话关联的交易对 Symbol
     */
    private String symbol;

    /**
     * 会话创建时刻
     */
    private LocalDateTime createdAt;

    /**
     * 最近更新时刻
     */
    private LocalDateTime updatedAt;
}
