package com.crypto.api.cognition.outbound;

import com.crypto.api.cognition.AlertCaseEvent;
import com.crypto.api.entity.AlertRecordPO;
import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.security.AuthContext;
import com.crypto.api.security.RoleCodes;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.cognition.report.NarrativeReportType;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.utils.DateTimeUtil;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

/** 使用当前用户归属和角色投影订阅权限；不持有邮件、HTTP 或模型事务。 */
@Repository
public class JdbcNarrativeReportStore implements NarrativeReportStore {
    private static final String SUBSCRIBERS_SQL = """
            SELECT u.tenant_id, u.id AS user_id, s.email,
                   COALESCE((SELECT JSON_ARRAYAGG(r.role_code) FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                             WHERE ur.user_id = u.id), JSON_ARRAY()) AS role_codes
            FROM user_report_subscriptions s JOIN users u ON u.id = s.user_id
            JOIN tenants t ON t.id = u.tenant_id
            WHERE s.report_type = ? AND s.enabled = true AND u.status = 1 AND t.status = 1
            """;

    private final JdbcTemplate mysql;
    private final JdbcTemplate clickHouse;
    private final AlertRecordMapper alerts;
    private final ObjectMapper mapper;

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "JDBC 与 MyBatis 端口由 API 容器持有并共享；适配器不配置或向外暴露这些引用")
    public JdbcNarrativeReportStore(@Qualifier("mysqlJdbcTemplate") JdbcTemplate mysql,
                                    @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouse,
                                    AlertRecordMapper alerts, ObjectMapper mapper) {
        this.mysql = mysql;
        this.clickHouse = clickHouse;
        this.alerts = alerts;
        this.mapper = mapper.copy();
    }

    @Override
    public List<Subscriber> findSubscribers(NarrativeReportType type) {
        return mysql.query(SUBSCRIBERS_SQL + " ORDER BY u.id", (rs, row) -> new Subscriber(
                new CaseReader(rs.getLong("tenant_id"), rs.getLong("user_id"), isAdmin(rs.getString("role_codes"))),
                rs.getString("email")), type.name());
    }

    @Override
    public boolean isCurrentSubscriber(Subscriber subscriber, NarrativeReportType type) {
        return mysql.query(SUBSCRIBERS_SQL + " AND u.id = ?", (rs, row) -> new Subscriber(
                new CaseReader(rs.getLong("tenant_id"), rs.getLong("user_id"), isAdmin(rs.getString("role_codes"))),
                rs.getString("email")), type.name(), subscriber.reader().userId()).contains(subscriber);
    }

    @Override
    public AlertWindow readAlerts(CaseReader reader, LocalDateTime fromInclusive, LocalDateTime untilExclusive, int limit) {
        if (reader == null || fromInclusive == null || untilExclusive == null || !fromInclusive.isBefore(untilExclusive)
                || limit < 1 || limit > NarrativeReportResult.MAX_ALERTS) throw new IllegalArgumentException("report_window_invalid");
        var query = new LambdaQueryWrapper<AlertRecordPO>()
                .eq(AlertRecordPO::getTenantId, reader.tenantId())
                .in(AlertRecordPO::getSeverity, AlertSeverity.HIGH, AlertSeverity.CRITICAL)
                .ge(AlertRecordPO::getTriggerTime, fromInclusive).lt(AlertRecordPO::getTriggerTime, untilExclusive)
                .orderByDesc(AlertRecordPO::getTriggerTime).orderByDesc(AlertRecordPO::getId);
        if (!reader.admin()) query.and(scope -> scope.isNull(AlertRecordPO::getUserId).or()
                .eq(AlertRecordPO::getUserId, reader.userId()));
        // LIMIT 仅由上方校验的整数生成；多取一行，用于披露截断，其他输入全部参数绑定。
        query.last("LIMIT " + (limit + 1));
        List<AlertRecordPO> rows = alerts.selectList(query);
        var events = rows.stream().limit(limit).map(row -> AlertCaseEvent.from(row.toDTO(), mapper, reader)).toList();
        return new AlertWindow(events, rows.size() > limit);
    }

    @Override
    public void save(NarrativeReportResult report) {
        String sql = """
                INSERT INTO cog_narrative_reports
                (report_id, tenant_id, user_id, tenant_admin, report_type, window_start, window_end,
                 alert_count, truncated, aggregation_mode, title, content, summary, severity_distribution, generated_at)
                VALUES (?, ?, ?, ?, ?, parseDateTime64BestEffort(?, 3, 'UTC'), parseDateTime64BestEffort(?, 3, 'UTC'),
                        ?, ?, ?, ?, ?, ?, ?, parseDateTime64BestEffort(?, 3, 'UTC'))
                """;
        clickHouse.update(sql, report.getReportId(), report.getReader().tenantId(), report.getReader().userId(),
                report.getReader().admin() ? 1 : 0, report.getReportType().name(),
                DateTimeUtil.formatUtcInstant(report.getWindowStart()), DateTimeUtil.formatUtcInstant(report.getWindowEnd()),
                report.getAlertCount(), report.isTruncated() ? 1 : 0, report.getAggregationMode().name(),
                report.getTitle(), report.getContent(), report.getSummary(), report.getSeverityDistributionJson(),
                DateTimeUtil.formatUtcInstant(report.getGeneratedAt()));
    }

    private boolean isAdmin(String roleCodesJson) {
        try {
            List<String> codes = mapper.readValue(roleCodesJson, new TypeReference<>() { });
            var context = AuthContext.builder().roles(codes.stream().map(RoleCodes::normalize).toList()).build();
            return context.hasRole("ADMIN");
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("report_subscriber_roles_invalid", failure);
        }
    }
}
