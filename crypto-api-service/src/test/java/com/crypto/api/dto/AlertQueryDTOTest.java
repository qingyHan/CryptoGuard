package com.crypto.api.dto;

import com.crypto.api.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AlertQueryDTO 时间参数（N-08）")
class AlertQueryDTOTest {

    @Test
    @DisplayName("格式错误的 startTime / endTime 为 400 并指明参数，不是 500")
    void malformedTimesAreBadRequestsNamingTheParameter() {
        AlertQueryDTO query = new AlertQueryDTO();
        query.setStartTime("bad");
        assertThatThrownBy(query::getParsedStartTime)
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("startTime")
                .extracting(ex -> ((BusinessException) ex).getHttpStatus().value()).isEqualTo(400);
        assertThatThrownBy(query::isValidTimeRange).isInstanceOf(BusinessException.class);

        AlertQueryDTO end = new AlertQueryDTO();
        end.setEndTime("2026-13-45");
        assertThatThrownBy(end::getParsedEndTime).hasMessageContaining("endTime");
    }

    @Test
    @DisplayName("ISO-8601 与无值照常")
    void wellFormedAndMissingTimesStillWork() {
        AlertQueryDTO query = new AlertQueryDTO();
        query.setStartTime("2026-11-04T08:00:00Z");
        assertThat(query.getParsedStartTime()).isEqualTo(LocalDateTime.of(2026, 11, 4, 8, 0));
        assertThat(query.getParsedEndTime()).isNull();
        assertThat(query.isValidTimeRange()).isTrue();
    }
}
