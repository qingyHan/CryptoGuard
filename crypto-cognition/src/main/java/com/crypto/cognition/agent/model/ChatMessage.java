package com.crypto.cognition.agent.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 智能体多轮会话的消息结构 (ChatMessage)。
 * 完美支持多轮对话隔离、Thought 链还原与 ViewSpec 看板渲染。
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatMessage {

    /**
     * 消息唯一 ID
     */
    private String messageId;

    /**
     * 会话 ID
     */
    private String sessionId;

    /**
     * 发送方角色: user (用户), agent (智能体决策大脑), system (系统级通知)
     */
    private String sender;

    /**
     * 消息正文 (通常为 Markdown 文本)
     */
    private String content;

    /**
     * 消息附带的动态 spec DSL JSON 字符串 (如盘口图表、K线图表等配置)。
     * 允许为空。
     */
    private String viewSpec;

    /**
     * 推理过程中的 ReAct 循环步骤快照列表 (只在 agent 角色发送消息时富化)。
     */
    private List<ChatStep> steps;

    /**
     * 消息创建时刻
     */
    private LocalDateTime createdAt;
}
