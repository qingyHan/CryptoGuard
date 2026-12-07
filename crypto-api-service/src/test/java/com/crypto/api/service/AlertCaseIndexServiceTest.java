package com.crypto.api.service;

import com.crypto.api.entity.AlertRecordPO;
import com.crypto.common.enums.AlertType;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 告警解决自动归档旁路的边界契约。
 */
@DisplayName("AlertCaseIndexService — 异步归档旁路")
@ExtendWith(MockitoExtension.class)
class AlertCaseIndexServiceTest {

    @Mock
    private CaseLibraryService caseLibraryService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private AlertCaseIndexService service(boolean enabled) {
        // 直接执行的 executor：测试里同步跑完异步体
        return new AlertCaseIndexService(caseLibraryService, Runnable::run, objectMapper, enabled);
    }

    @Test
    @DisplayName("告警标识、归属和持久版本完整传入案例建档")
    void shouldMapThePersistentAlertFactIdentity() {
        when(caseLibraryService.indexEvent(any())).thenReturn(true);

        service(true).indexResolvedAlertAsync(alert());

        ArgumentCaptor<MarketEvent> captor = ArgumentCaptor.forClass(MarketEvent.class);
        verify(caseLibraryService).indexEvent(captor.capture());
        MarketEvent event = captor.getValue();
        assertThat(event.getEventId()).isEqualTo("alert-abc-1");
        assertThat(event.getEventType()).isEqualTo("PRICE_SPIKE");
        assertThat(event.getSymbol()).isEqualTo("BTC-USDT");
        assertThat(event.getTriggerTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 10, 0));
        assertThat(event.getMessage()).isEqualTo("surge!");
        assertThat(event.getPayloadJson()).contains("\"score\":95");
        assertThat(event.getCaseReference().tenantId()).isEqualTo(1);
        assertThat(event.getCaseReference().eventId()).isEqualTo("alert-abc-1");
        assertThat(event.getCaseReference().eventRevision()).isEqualTo(3);
        assertThat(event.getCaseOwnerId()).isEqualTo(7);
    }

    @Test
    @DisplayName("索引抛异常必须被吞掉——旁路失败不得外溢到解除主流程")
    void shouldSwallowIndexFailures() {
        when(caseLibraryService.indexEvent(any())).thenThrow(new IllegalStateException("pg down"));

        assertThatCode(() -> service(true).indexResolvedAlertAsync(alert()))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("开关关闭 / 入参为 null 时零动作")
    void shouldDoNothingWhenDisabledOrNull() {
        service(false).indexResolvedAlertAsync(alert());
        service(true).indexResolvedAlertAsync(null);

        verifyNoInteractions(caseLibraryService);
    }

    @Test
    @DisplayName("缺少原告警标识、版本或触发时间时，不猜造案例身份")
    void shouldRejectMissingPersistentFactsWithoutAffectingResolve() {
        AlertRecordPO noAlertId = alert();
        noAlertId.setAlertId(null);
        noAlertId.setId(77L);

        service(true).indexResolvedAlertAsync(noAlertId);

        AlertRecordPO noTime = alert();
        noTime.setTriggerTime(null);
        service(true).indexResolvedAlertAsync(noTime);
        AlertRecordPO noVersion = alert();
        noVersion.setDedupCount(null);
        service(true).indexResolvedAlertAsync(noVersion);
        verifyNoInteractions(caseLibraryService);
    }

    @Test
    void queuedIndexOwnsTheSnapshotCapturedBeforeDispatch() {
        var queued = new AtomicReference<Runnable>();
        var service = new AlertCaseIndexService(caseLibraryService, queued::set, objectMapper, true);
        var record = alert();
        service.indexResolvedAlertAsync(record);
        record.setDedupCount(4);
        record.setUserId(99L);
        record.setTriggerTime(record.getTriggerTime().plusMinutes(2));
        record.setMetadata(Map.of("score", 1));
        when(caseLibraryService.indexEvent(any())).thenReturn(true);
        queued.get().run();
        var event = ArgumentCaptor.forClass(MarketEvent.class);
        verify(caseLibraryService).indexEvent(event.capture());
        assertThat(event.getValue().getCaseReference().eventRevision()).isEqualTo(3);
        assertThat(event.getValue().getCaseOwnerId()).isEqualTo(7);
        assertThat(event.getValue().getTriggerTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 10, 0));
        assertThat(event.getValue().getPayloadJson()).contains("\"score\":95");
    }

    private AlertRecordPO alert() {
        AlertRecordPO po = new AlertRecordPO();
        po.setId(1L);
        po.setAlertId("alert-abc-1");
        po.setTenantId(1L);
        po.setUserId(7L);
        po.setDedupCount(3);
        po.setAlertType(AlertType.PRICE_SPIKE);
        po.setSymbol("BTC-USDT");
        po.setTriggerTime(LocalDateTime.of(2026, 7, 26, 10, 0));
        po.setMessage("surge!");
        po.setMetadata(Map.of("score", 95));
        return po;
    }
}
