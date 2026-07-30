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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * [P5-A5] 告警解决自动归档旁路的边界契约。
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
    @DisplayName("caseId 复用 alertId，字段映射完整（与 Why 召回同源）")
    void shouldMapAlertToMarketEventWithAlertIdAsCaseId() {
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
    @DisplayName("alertId 缺失时回落 alert-{id}；triggerTime 缺失则放弃")
    void shouldFallBackToRowIdAndRejectMissingTriggerTime() {
        when(caseLibraryService.indexEvent(any())).thenReturn(true);
        AlertRecordPO noAlertId = alert();
        noAlertId.setAlertId(null);
        noAlertId.setId(77L);

        service(true).indexResolvedAlertAsync(noAlertId);

        ArgumentCaptor<MarketEvent> captor = ArgumentCaptor.forClass(MarketEvent.class);
        verify(caseLibraryService).indexEvent(captor.capture());
        assertThat(captor.getValue().getEventId()).isEqualTo("alert-77");

        AlertRecordPO noTime = alert();
        noTime.setTriggerTime(null);
        service(true).indexResolvedAlertAsync(noTime);
        // 仍只有上面那一次调用
        verify(caseLibraryService).indexEvent(any());
    }

    private AlertRecordPO alert() {
        AlertRecordPO po = new AlertRecordPO();
        po.setId(1L);
        po.setAlertId("alert-abc-1");
        po.setAlertType(AlertType.PRICE_SPIKE);
        po.setSymbol("BTC-USDT");
        po.setTriggerTime(LocalDateTime.of(2026, 7, 26, 10, 0));
        po.setMessage("surge!");
        po.setMetadata(Map.of("score", 95));
        return po;
    }
}
