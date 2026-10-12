package com.crypto.api.service.kpi;

import com.crypto.cognition.logging.CognitionKpiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 查询 Agent 对话与告警简报质量指标。 */
@Slf4j
@Component
public class AgentExperienceKpiQuery {

    private final JdbcTemplate clickHouseJdbcTemplate;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "JdbcTemplate 是由 Spring 管理并按设计共享的线程安全查询依赖")
    public AgentExperienceKpiQuery(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public CognitionKpiResponse queryAgentChat() {
        return queryAgentChatKpi();
    }

    public CognitionKpiResponse queryAlertBrief() {
        return queryAlertBriefKpi();
    }

    private CognitionKpiResponse queryAgentChatKpi() {
        String sql = "SELECT " +
                "    countIf(event_type = 'agent_chat_response') as agent_chat_count, " +
                "    countIf(event_type = 'agent_chat_response' AND JSONExtractBool(extra_json, 'grounded')) " +
                "      as agent_grounded_count, " +
                "    countIf(event_type = 'agent_chat_response' AND NOT JSONExtractBool(extra_json, 'grounded')) " +
                "      as agent_missing_evidence_count, " +
                "    if(countIf(event_type = 'agent_chat_response') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_response' AND JSONExtractBool(extra_json, 'grounded'))) / " +
                "      countIf(event_type = 'agent_chat_response')) as agent_grounded_rate " +
                "  , countIf(event_type = 'agent_chat_response' " +
                "      AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "      AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0) as agent_traceable_count " +
                "  , if(countIf(event_type = 'agent_chat_response') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_response' " +
                "        AND JSONExtractString(extra_json, 'decisionTraceId') != '' " +
                "        AND JSONExtractInt(extra_json, 'decisionTriggerTimestamp') > 0)) / " +
                "      countIf(event_type = 'agent_chat_response')) as agent_traceable_rate " +
                "  , countIf(event_type = 'agent_chat_feedback') as agent_feedback_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'HELPFUL') as agent_helpful_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'MISLEADING') as agent_misleading_count " +
                "  , if(countIf(event_type = 'agent_chat_feedback') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_feedback' " +
                "        AND JSONExtractString(extra_json, 'feedback') = 'HELPFUL')) / " +
                "      countIf(event_type = 'agent_chat_feedback')) as agent_helpful_rate " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') as agent_adopted_count " +
                "  , countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED') as agent_ignored_count " +
                "  , if((countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') + " +
                "      countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED')) = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'agent_chat_feedback' " +
                "        AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED')) / " +
                "      (countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'ADOPTED') + " +
                "      countIf(event_type = 'agent_chat_feedback' " +
                "      AND JSONExtractString(extra_json, 'feedback') = 'IGNORED'))) as agent_adoption_rate " +
                "  FROM cog_kpi_event "
                        + "WHERE event_type IN ('agent_chat_response', 'agent_chat_feedback') "
                        + "AND JSONExtractString(extra_json, 'source') = 'SERVER_AGENT'";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .agentChatCount(rs.getLong("agent_chat_count"))
                            .agentGroundedCount(rs.getLong("agent_grounded_count"))
                            .agentMissingEvidenceCount(rs.getLong("agent_missing_evidence_count"))
                            .agentGroundedRate(rs.getDouble("agent_grounded_rate"))
                            .agentTraceableCount(rs.getLong("agent_traceable_count"))
                            .agentTraceableRate(rs.getDouble("agent_traceable_rate"))
                            .agentFeedbackCount(rs.getLong("agent_feedback_count"))
                            .agentHelpfulCount(rs.getLong("agent_helpful_count"))
                            .agentMisleadingCount(rs.getLong("agent_misleading_count"))
                            .agentHelpfulRate(rs.getDouble("agent_helpful_rate"))
                            .agentAdoptedCount(rs.getLong("agent_adopted_count"))
                            .agentIgnoredCount(rs.getLong("agent_ignored_count"))
                            .agentAdoptionRate(rs.getDouble("agent_adoption_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询 Agent Chat KPI 指标失败，保留反馈 KPI 并将 Agent 指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
    }

    private CognitionKpiResponse queryAlertBriefKpi() {
        String sql = "SELECT " +
                "    countIf(event_type = 'alert_brief_generated') as alert_brief_count, " +
                "    countIf(event_type = 'alert_brief_generated' " +
                "      AND JSONExtractBool(extra_json, 'hasProvenanceWarning')) " +
                "      as alert_brief_provenance_warning_count, " +
                "    if(countIf(event_type = 'alert_brief_generated') = 0, 0.0, " +
                "      toFloat64(countIf(event_type = 'alert_brief_generated' " +
                "        AND JSONExtractBool(extra_json, 'hasProvenanceWarning'))) / " +
                "      countIf(event_type = 'alert_brief_generated')) " +
                "      as alert_brief_provenance_warning_rate " +
                "  FROM cog_kpi_event "
                        + "WHERE event_type = 'alert_brief_generated' "
                        + "AND JSONExtractString(extra_json, 'source') = 'SERVER_AGENT'";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .alertBriefCount(rs.getLong("alert_brief_count"))
                            .alertBriefProvenanceWarningCount(
                                    rs.getLong("alert_brief_provenance_warning_count"))
                            .alertBriefProvenanceWarningRate(
                                    rs.getDouble("alert_brief_provenance_warning_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.info("从 ClickHouse 查询告警简报 provenance KPI 失败，保留其他 KPI 并将简报 provenance 指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
    }


    private static CognitionKpiResponse emptyCognitionKpi() {
        return CognitionKpiResponse.builder()
                .agentChatCount(0)
                .agentGroundedCount(0)
                .agentMissingEvidenceCount(0)
                .agentGroundedRate(0.0)
                .agentTraceableCount(0)
                .agentTraceableRate(0.0)
                .agentFeedbackCount(0)
                .agentHelpfulCount(0)
                .agentMisleadingCount(0)
                .agentHelpfulRate(0.0)
                .agentAdoptedCount(0)
                .agentIgnoredCount(0)
                .agentAdoptionRate(0.0)
                .alertBriefCount(0)
                .alertBriefProvenanceWarningCount(0)
                .alertBriefProvenanceWarningRate(0.0)
                .build();
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
