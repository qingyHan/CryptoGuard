package com.crypto.cognition.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 认知反事实回放匿名共享画廊服务 (ReplayShareService)。
 * <p>
 * 主要负责将用户私有的反事实 What-If 回放进行结构化脱敏（递归剥离用户 ID、订单标识与凭据字段），
 * 为每条分享生成不可回推用户身份的随机贡献者标识，并保存至 MySQL 公共画廊表 `shared_replays` 中。
 * 此外还提供了公共回放画廊的高效检索、排序（点赞量、时间维度）以及点赞交互服务。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
@Service
public class ReplayShareService {

    private static final int MAX_GALLERY_LIMIT = 100;
    private static final java.util.Set<String> SENSITIVE_FIELDS = java.util.Set.of(
            "userid", "username", "email", "apikey", "secret", "token", "accesstoken",
            "refreshtoken", "authorization", "password",
            "uuid", "orderid", "clientorderid", "ip", "ipaddress");
    
    private final JdbcTemplate mysqlJdbcTemplate;
    private final ObjectMapper objectMapper;

    @Autowired
    public ReplayShareService(JdbcTemplate mysqlJdbcTemplate, ObjectMapper objectMapper) {
        this.mysqlJdbcTemplate = mysqlJdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 脱敏并匿名分享一条反事实回放数据至公共画廊。
     *
     * @param title                分享标题
     * @param description          分享背景说明
     * @param symbol               交易对
     * @param eventTime            事件发生时刻
     * @param rawMutationSpec      原始回放变量 JSON
     * @param postOutcomeAnalysis  后市冲击诊断文本/Markdown
     * @return 分享成功的记录 ID
     */
    public String shareReplay(String title, String description, String symbol,
                              LocalDateTime eventTime, String rawMutationSpec, String postOutcomeAnalysis) {
        if (title == null || title.isBlank() || title.length() > 128) {
            throw new IllegalArgumentException("分享标题必须为 1–128 个字符");
        }
        if (symbol == null || symbol.isBlank() || symbol.length() > 16) {
            throw new IllegalArgumentException("交易对必须为 1–16 个字符");
        }
        if (eventTime == null) {
            throw new IllegalArgumentException("事件时间不能为空");
        }
        log.info("启动反事实回跑脱敏分享: symbol={}, title={}", symbol, title);

        // 每条分享使用独立随机贡献者标识，不使用可枚举用户 ID 与仓库内固定盐生成稳定指纹。
        String anonymousContributorId = UUID.randomUUID().toString().replace("-", "");

        // 2. 强力脱敏：解析并剥离 mutationSpec 中任何可能泄露个人私有订单或密钥的敏感字段
        String anonymizedMutationSpec = anonymizeMutationSpec(rawMutationSpec);

        String id = "rep-share-" + UUID.randomUUID().toString();

        String sql = "INSERT INTO shared_replays " +
                "(id, title, description, original_user_id_hash, event_time, symbol, mutation_spec, post_outcome_analysis, likes, downloads, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, 0, CURRENT_TIMESTAMP)";

        try {
            mysqlJdbcTemplate.update(sql,
                    id,
                    title,
                    description,
                    anonymousContributorId,
                    Timestamp.valueOf(eventTime),
                    symbol,
                    anonymizedMutationSpec,
                    postOutcomeAnalysis
            );
            log.info("成功匿名持久化反事实回放至 MySQL 画廊: id={}", id);
            return id;
        } catch (Exception e) {
            log.error("保存共享回放到 MySQL 失败: {}", e.getMessage(), e);
            throw new RuntimeException("共享回放持久化失败", e);
        }
    }

    /**
     * 拉取匿名共享画廊列表。
     *
     * @param symbol 过滤交易对 (可选，传 null 或空则不限)
     * @param sortBy 排序字段，"LIKES" (点赞数降序) 或 "CREATED" (时间降序)
     * @param limit  分页上限
     * @return 脱敏后的共享记录列表
     */
    public List<SharedReplayDto> listSharedReplays(String symbol, String sortBy, int limit) {
        log.info("拉取公共回放画廊列表: symbol={}, sortBy={}, limit={}", symbol, sortBy, limit);

        StringBuilder sql = new StringBuilder(
                "SELECT id, title, description, event_time, symbol, mutation_spec, post_outcome_analysis, likes, downloads, created_at " +
                "FROM shared_replays "
        );

        List<Object> params = new ArrayList<>();
        if (symbol != null && !symbol.trim().isEmpty()) {
            sql.append("WHERE symbol = ? ");
            params.add(symbol.trim());
        }

        if ("LIKES".equalsIgnoreCase(sortBy)) {
            sql.append("ORDER BY likes DESC, created_at DESC ");
        } else {
            sql.append("ORDER BY created_at DESC ");
        }

        sql.append("LIMIT ?");
        params.add(Math.max(1, Math.min(limit, MAX_GALLERY_LIMIT)));

        try {
            return mysqlJdbcTemplate.query(sql.toString(), new SharedReplayRowMapper(), params.toArray());
        } catch (Exception e) {
            log.error("从 MySQL 查询公共画廊列表失败: {}", e.getMessage(), e);
            return List.of();
        }
    }

    /**
     * 对画廊中的某条匿名分享进行点赞，热度值 +1。
     *
     * @param id 共享记录 ID
     * @return 是否点赞成功
     */
    public boolean likeReplay(String id) {
        String sql = "UPDATE shared_replays SET likes = likes + 1 WHERE id = ?";
        try {
            int rows = mysqlJdbcTemplate.update(sql, id);
            return rows > 0;
        } catch (Exception e) {
            log.error("对回放画廊记录点赞失败: id={}", id, e);
            return false;
        }
    }

    /**
     * 辅助工具：对 mutationSpec 进行深入 Jackson 解析与匿名净化，移除诸如 user_id, uuid, order_id, secret 等敏感属性。
     */
    private String anonymizeMutationSpec(String json) {
        if (json == null || json.trim().isEmpty()) {
            return "{}";
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            removeSensitiveFields(root);
            return objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            log.warn("mutationSpec 格式化或脱敏失败，返回基础安全降级载荷: {}", e.getMessage());
            return "{\"anonymized\":true}";
        }
    }

    private void removeSensitiveFields(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            List<String> toRemove = new ArrayList<>();
            object.fields().forEachRemaining(entry -> {
                String normalized = entry.getKey().replace("_", "").replace("-", "")
                        .toLowerCase(java.util.Locale.ROOT);
                if (SENSITIVE_FIELDS.contains(normalized)) {
                    toRemove.add(entry.getKey());
                } else {
                    removeSensitiveFields(entry.getValue());
                }
            });
            object.remove(toRemove);
            return;
        }
        if (node.isArray()) {
            node.forEach(this::removeSensitiveFields);
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class SharedReplayDto {
        private String id;
        private String title;
        private String description;
        private LocalDateTime eventTime;
        private String symbol;
        private String mutationSpec;
        private String postOutcomeAnalysis;
        private int likes;
        private int downloads;
        private LocalDateTime createdAt;
    }

    private static class SharedReplayRowMapper implements RowMapper<SharedReplayDto> {
        @Override
        public SharedReplayDto mapRow(ResultSet rs, int rowNum) throws SQLException {
            Timestamp eventTimeTs = rs.getTimestamp("event_time");
            Timestamp createdAtTs = rs.getTimestamp("created_at");

            return SharedReplayDto.builder()
                    .id(rs.getString("id"))
                    .title(rs.getString("title"))
                    .description(rs.getString("description"))
                    .eventTime(eventTimeTs != null ? eventTimeTs.toLocalDateTime() : null)
                    .symbol(rs.getString("symbol"))
                    .mutationSpec(rs.getString("mutation_spec"))
                    .postOutcomeAnalysis(rs.getString("post_outcome_analysis"))
                    .likes(rs.getInt("likes"))
                    .downloads(rs.getInt("downloads"))
                    .createdAt(createdAtTs != null ? createdAtTs.toLocalDateTime() : null)
                    .build();
        }
    }
}
