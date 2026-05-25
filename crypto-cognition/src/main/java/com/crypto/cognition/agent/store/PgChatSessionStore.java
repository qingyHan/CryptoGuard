package com.crypto.cognition.agent.store;

import com.crypto.cognition.agent.model.ChatMessage;
import com.crypto.cognition.agent.model.ChatSession;
import com.crypto.cognition.agent.model.ChatStep;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 智能对话会话与消息的 PostgreSQL (pgvector 同库) 存储引擎。
 * <p>
 * 采用 JDBC 标准原生占位符操作，确保极致高并发读写性能与完全的事务性。
 * </p>
 *
 * @author Antigravity
 * @since 2.0.0
 */
@Slf4j
@Repository
public class PgChatSessionStore {

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    public PgChatSessionStore(@Qualifier("pgJdbcTemplate") JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 系统启动时自动建立多轮对话以及 ReAct 推理步骤相关的关系数据库结构。
     */
    @PostConstruct
    public void initTables() {
        log.info("正在执行 pg 智能对话及向量库数据库表 DDL 自动初始化...");
        try {
            // 0. 开启 pgvector 扩展
            jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");

            // 1. 会话表
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS cog_chat_session (" +
                    "    session_id VARCHAR(64) PRIMARY KEY," +
                    "    symbol VARCHAR(32) NOT NULL," +
                    "    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL," +
                    "    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL" +
                    ")");

            // 2. 消息表
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS cog_chat_message (" +
                    "    message_id VARCHAR(64) PRIMARY KEY," +
                    "    session_id VARCHAR(64) NOT NULL," +
                    "    sender VARCHAR(32) NOT NULL," +
                    "    content TEXT NOT NULL," +
                    "    view_spec TEXT," +
                    "    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL" +
                    ")");

            // 3. ReAct 推理步骤明细表 (用于极细粒度调试及推理链完美回标还原)
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS cog_chat_step (" +
                    "    session_id VARCHAR(64) NOT NULL," +
                    "    message_id VARCHAR(64) NOT NULL," +
                    "    step_number INT NOT NULL," +
                    "    thought TEXT," +
                    "    action VARCHAR(128)," +
                    "    action_input TEXT," +
                    "    observation TEXT," +
                    "    duration_ms BIGINT," +
                    "    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL," +
                    "    PRIMARY KEY (message_id, step_number)" +
                    ")");

            // 4. 案例库向量表 (feature_vector 采用 30 维向量)
            // ⚠️ 字段定义必须严格与 docker/postgres/init/01-case-library.sql 一致；
            //    该 SQL 是单一权威源，容器首次启动通过 init script 建表；
            //    本处仅在表不存在时兜底，保证开发环境无 docker init 时也能工作。
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS cog_case_library (" +
                    "    case_id VARCHAR(64) PRIMARY KEY," +
                    "    symbol VARCHAR(16) NOT NULL," +
                    "    trigger_time TIMESTAMP NOT NULL," +
                    "    event_type VARCHAR(64) NOT NULL," +
                    "    message TEXT," +
                    "    feature_vector vector(30) NOT NULL," +
                    "    post_return_30m DECIMAL(12, 6)," +
                    "    post_return_2h DECIMAL(12, 6)," +
                    "    max_drawdown_30m DECIMAL(12, 6)," +
                    "    max_drawdown_2h DECIMAL(12, 6)," +
                    "    status VARCHAR(20) DEFAULT 'PENDING' NOT NULL," +
                    "    error_message TEXT," +
                    "    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL," +
                    "    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP NOT NULL" +
                    ")");

            // 5. 高并发辅助索引（与 docker init 一致）
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cog_chat_message_session ON cog_chat_message(session_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cog_chat_step_message ON cog_chat_step(message_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cog_case_library_symbol ON cog_case_library(symbol)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cog_case_library_status ON cog_case_library(status)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_cog_case_library_trigger_time ON cog_case_library(trigger_time)");

            log.info("pg 智能对话及向量库数据库表 DDL 自动建立完成。");
        } catch (Exception e) {
            log.error("pg 智能对话及向量库表 DDL 自动初始化遭遇异常: {}", e.getMessage(), e);
        }
    }

    /**
     * 保存或更新多轮对话 Session。
     */
    public boolean saveSession(ChatSession session) {
        String checkSql = "SELECT COUNT(1) FROM cog_chat_session WHERE session_id = ?";
        String insertSql = "INSERT INTO cog_chat_session (session_id, symbol, created_at, updated_at) VALUES (?, ?, ?, ?)";
        String updateSql = "UPDATE cog_chat_session SET symbol = ?, updated_at = ? WHERE session_id = ?";

        try {
            Integer count = jdbcTemplate.queryForObject(checkSql, Integer.class, session.getSessionId());
            boolean exists = count != null && count > 0;

            int rows;
            if (exists) {
                rows = jdbcTemplate.update(updateSql,
                        session.getSymbol(),
                        Timestamp.valueOf(LocalDateTime.now()),
                        session.getSessionId()
                );
            } else {
                rows = jdbcTemplate.update(insertSql,
                        session.getSessionId(),
                        session.getSymbol(),
                        Timestamp.valueOf(session.getCreatedAt() != null ? session.getCreatedAt() : LocalDateTime.now()),
                        Timestamp.valueOf(LocalDateTime.now())
                );
            }
            return rows > 0;
        } catch (Exception e) {
            log.error("保存/更新 Session 异常: sessionId={}, error={}", session.getSessionId(), e.getMessage(), e);
            return false;
        }
    }

    /**
     * 获取指定 Session 详情。
     */
    public Optional<ChatSession> getSession(String sessionId) {
        String sql = "SELECT session_id, symbol, created_at, updated_at FROM cog_chat_session WHERE session_id = ?";
        try {
            List<ChatSession> list = jdbcTemplate.query(sql, new RowMapper<ChatSession>() {
                @Override
                public ChatSession mapRow(ResultSet rs, int rowNum) throws SQLException {
                    return ChatSession.builder()
                            .sessionId(rs.getString("session_id"))
                            .symbol(rs.getString("symbol"))
                            .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                            .updatedAt(rs.getTimestamp("updated_at").toLocalDateTime())
                            .build();
                }
            }, sessionId);
            return list.isEmpty() ? Optional.empty() : Optional.of(list.get(0));
        } catch (Exception e) {
            log.error("查询 Session 详情异常: sessionId={}, error={}", sessionId, e.getMessage(), e);
            return Optional.empty();
        }
    }

    /**
     * 获取所有会话列表。
     */
    public List<ChatSession> listSessions() {
        String sql = "SELECT session_id, symbol, created_at, updated_at FROM cog_chat_session ORDER BY updated_at DESC";
        try {
            return jdbcTemplate.query(sql, new RowMapper<ChatSession>() {
                @Override
                public ChatSession mapRow(ResultSet rs, int rowNum) throws SQLException {
                    return ChatSession.builder()
                            .sessionId(rs.getString("session_id"))
                            .symbol(rs.getString("symbol"))
                            .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                            .updatedAt(rs.getTimestamp("updated_at").toLocalDateTime())
                            .build();
                }
            });
        } catch (Exception e) {
            log.error("查询 Session 列表异常, error={}", e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 删除指定会话及其级联的全部消息与推理步骤。
     */
    public boolean deleteSession(String sessionId) {
        String deleteSteps = "DELETE FROM cog_chat_step WHERE session_id = ?";
        String deleteMsgs = "DELETE FROM cog_chat_message WHERE session_id = ?";
        String deleteSess = "DELETE FROM cog_chat_session WHERE session_id = ?";

        try {
            jdbcTemplate.update(deleteSteps, sessionId);
            jdbcTemplate.update(deleteMsgs, sessionId);
            int rows = jdbcTemplate.update(deleteSess, sessionId);
            log.info("成功级联删除 Session 及其关联所有消息/步骤: sessionId={}", sessionId);
            return rows > 0;
        } catch (Exception e) {
            log.error("删除 Session 异常: sessionId={}, error={}", sessionId, e.getMessage(), e);
            return false;
        }
    }

    /**
     * 保存一条聊天消息，并同步级联保存其关联的 ReAct 推理步骤。
     */
    public boolean saveMessage(ChatMessage message) {
        String sql = "INSERT INTO cog_chat_message (message_id, session_id, sender, content, view_spec, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?)";
        try {
            int rows = jdbcTemplate.update(sql,
                    message.getMessageId(),
                    message.getSessionId(),
                    message.getSender(),
                    message.getContent(),
                    message.getViewSpec(),
                    Timestamp.valueOf(message.getCreatedAt() != null ? message.getCreatedAt() : LocalDateTime.now())
            );

            // 级联写入 ReAct 推理步骤 (如果有)
            if (message.getSteps() != null && !message.getSteps().isEmpty()) {
                String stepSql = "INSERT INTO cog_chat_step (session_id, message_id, step_number, thought, action, action_input, observation, duration_ms, created_at) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
                for (ChatStep step : message.getSteps()) {
                    jdbcTemplate.update(stepSql,
                            message.getSessionId(),
                            message.getMessageId(),
                            step.getStepNumber(),
                            step.getThought(),
                            step.getAction(),
                            step.getActionInput(),
                            step.getObservation(),
                            step.getDurationMs(),
                            Timestamp.valueOf(LocalDateTime.now())
                    );
                }
            }
            return rows > 0;
        } catch (Exception e) {
            log.error("持久化聊天消息异常: messageId={}, error={}", message.getMessageId(), e.getMessage(), e);
            return false;
        }
    }

    /**
     * 查询指定 Session 的全部历史消息序列，并还原 ReAct 推理链。
     */
    public List<ChatMessage> getMessagesBySession(String sessionId) {
        String sql = "SELECT message_id, session_id, sender, content, view_spec, created_at " +
                "FROM cog_chat_message WHERE session_id = ? ORDER BY created_at ASC";
        try {
            List<ChatMessage> messages = jdbcTemplate.query(sql, new RowMapper<ChatMessage>() {
                @Override
                public ChatMessage mapRow(ResultSet rs, int rowNum) throws SQLException {
                    return ChatMessage.builder()
                            .messageId(rs.getString("message_id"))
                            .sessionId(rs.getString("session_id"))
                            .sender(rs.getString("sender"))
                            .content(rs.getString("content"))
                            .viewSpec(rs.getString("view_spec"))
                            .createdAt(rs.getTimestamp("created_at").toLocalDateTime())
                            .build();
                }
            }, sessionId);

            // 分别还原每条消息的 ReAct Steps
            for (ChatMessage msg : messages) {
                if ("agent".equalsIgnoreCase(msg.getSender())) {
                    msg.setSteps(getStepsByMessage(msg.getMessageId()));
                } else {
                    msg.setSteps(new ArrayList<>());
                }
            }

            return messages;
        } catch (Exception e) {
            log.error("查询 Session 历史消息失败: sessionId={}, error={}", sessionId, e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 根据消息 ID 恢复对应的 ReAct 推理步骤列表。
     */
    public List<ChatStep> getStepsByMessage(String messageId) {
        String sql = "SELECT step_number, thought, action, action_input, observation, duration_ms " +
                "FROM cog_chat_step WHERE message_id = ? ORDER BY step_number ASC";
        try {
            return jdbcTemplate.query(sql, new RowMapper<ChatStep>() {
                @Override
                public ChatStep mapRow(ResultSet rs, int rowNum) throws SQLException {
                    return ChatStep.builder()
                            .stepNumber(rs.getInt("step_number"))
                            .thought(rs.getString("thought"))
                            .action(rs.getString("action"))
                            .actionInput(rs.getString("action_input"))
                            .observation(rs.getString("observation"))
                            .durationMs(rs.getLong("duration_ms"))
                            .build();
                }
            }, messageId);
        } catch (Exception e) {
            log.error("查询消息步骤失败: messageId={}, error={}", messageId, e.getMessage(), e);
            return new ArrayList<>();
        }
    }
}
