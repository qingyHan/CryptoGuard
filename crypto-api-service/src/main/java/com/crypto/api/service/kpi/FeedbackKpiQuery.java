package com.crypto.api.service.kpi;

import com.crypto.cognition.logging.CognitionKpiResponse;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 查询用户决策反馈指标。 */
@Slf4j
@Component
public class FeedbackKpiQuery {

    private final JdbcTemplate clickHouseJdbcTemplate;

    @SuppressFBWarnings(
            value = "EI_EXPOSE_REP2",
            justification = "JdbcTemplate 是由 Spring 管理并按设计共享的线程安全查询依赖")
    public FeedbackKpiQuery(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    public CognitionKpiResponse query() {
        return queryFeedbackKpi();
    }

    private CognitionKpiResponse queryFeedbackKpi() {
        String sql = "SELECT " +
                "    median(decision_latency_ms) as mttd_ms, " +
                "    count() as total_decisions, " +
                "    countIf(decision_action = 'ACCEPT') as accept_count, " +
                "    countIf(decision_action = 'REJECT') as reject_count, " +
                "    countIf(decision_action = 'UNSURE' OR decision_action = 'HOLD') as unsure_count, " +
                "    if(count() = 0, 0.0, toFloat64(countIf(decision_action = 'ACCEPT')) / count()) " +
                "      as accepted_recommendation_rate " +
                "  FROM cog_feedback_log";

        try {
            return clickHouseJdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    return CognitionKpiResponse.builder()
                            .mttdMs(rs.getLong("mttd_ms"))
                            .totalDecisions(rs.getLong("total_decisions"))
                            .acceptCount(rs.getLong("accept_count"))
                            .rejectCount(rs.getLong("reject_count"))
                            .holdCount(rs.getLong("unsure_count"))
                            .unsureCount(rs.getLong("unsure_count"))
                            .acceptedRecommendationRate(rs.getDouble("accepted_recommendation_rate"))
                            .build();
                }
                return emptyCognitionKpi();
            });
        } catch (Exception e) {
            log.warn("从 ClickHouse 查询追因反馈 KPI 指标失败，反馈指标降级为 0: reason={}",
                    exceptionType(e));
            return emptyCognitionKpi();
        }
    }


    private static CognitionKpiResponse emptyCognitionKpi() {
        return CognitionKpiResponse.builder()
                .mttdMs(0)
                .totalDecisions(0)
                .acceptCount(0)
                .rejectCount(0)
                .holdCount(0)
                .unsureCount(0)
                .acceptedRecommendationRate(0.0)
                .build();
    }

    private static String exceptionType(Throwable failure) {
        return failure == null ? "UnknownFailure" : failure.getClass().getSimpleName();
    }
}
