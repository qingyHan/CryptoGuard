package com.crypto.api.service;

import com.crypto.api.config.NotificationProperties;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** C-09：通知投递与输入回执此前没有保留策略，无限增长。 */
@DisplayName("通知保留策略（C-09）")
class AlertNotificationRetentionJobTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 8, 3, 0);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ScheduledJobCoordinator coordinator = (name, action) -> {
        action.run();
        return true;
    };

    @Test
    @DisplayName("只删已结束的投递（不含待发与失败）与过期回执，按批删除直到删完")
    void deletesOnlyFinishedDeliveriesAndOldReceiptsInBatches() {
        List<String> statements = new ArrayList<>();
        List<Object> arguments = new ArrayList<>();
        when(jdbc.update(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String sql = invocation.getArgument(0);
            statements.add(sql);
            arguments.add(invocation.getArgument(1, Object.class));
            // 投递第一批删满、第二批删 3 条；回执一批 10 条
            if (sql.contains("alert_notification_deliveries")) {
                return statements.stream().filter(each -> each.contains("alert_notification_deliveries")).count() == 1
                        ? AlertNotificationRetentionJob.BATCH : 3;
            }
            return 10;
        });
        NotificationProperties properties = new NotificationProperties();

        AlertNotificationRetentionJob.Outcome outcome =
                new AlertNotificationRetentionJob(jdbc, properties, coordinator, () -> NOW).purgeNow();

        assertThat(outcome.deliveries()).isEqualTo(AlertNotificationRetentionJob.BATCH + 3);
        assertThat(outcome.receipts()).isEqualTo(10);
        String deliveries = statements.get(0);
        assertThat(deliveries).contains("delivery_status IN ('DELIVERED', 'READ', 'SKIPPED', 'DEAD_LETTER')")
                .doesNotContain("'FAILED'").doesNotContain("'PENDING'").contains("LIMIT");
        assertThat(arguments.get(0)).isEqualTo(NOW.minusDays(properties.getRetentionDays()));
        assertThat(arguments.get(2)).isEqualTo(NOW.minusDays(properties.getReceiptRetentionDays()));
    }

    @Test
    @DisplayName("数据库故障上抛，不当作删完")
    void aDatabaseFailureIsNotSwallowed() {
        when(jdbc.update(anyString(), any(Object[].class))).thenThrow(new DataAccessResourceFailureException("down"));

        assertThatThrownBy(() -> new AlertNotificationRetentionJob(jdbc, new NotificationProperties(), coordinator,
                () -> NOW).purgeNow()).isInstanceOf(DataAccessResourceFailureException.class);
    }
}
