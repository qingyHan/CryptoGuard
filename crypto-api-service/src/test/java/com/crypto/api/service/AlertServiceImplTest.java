package com.crypto.api.service;

import com.crypto.api.repository.AlertRecordMapper;
import com.crypto.api.service.impl.AlertServiceImpl;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertSeverity;
import com.crypto.common.enums.AlertType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AlertServiceImplTest {

    @Mock
    private AlertRecordMapper alertRecordMapper;

    @InjectMocks
    private AlertServiceImpl alertService;

    @Test
    void saveAlertShouldReturnFalseWhenDuplicateKey() {
        AlertRecord alert = buildAlert("alert-dup-1");
        when(alertRecordMapper.insert(any(AlertRecord.class)))
                .thenThrow(new DuplicateKeyException("Duplicate entry"));

        boolean saved = alertService.saveAlert(alert);

        assertFalse(saved);
    }

    @Test
    void saveAlertShouldReturnTrueWhenInserted() {
        AlertRecord alert = buildAlert("alert-ok-1");
        when(alertRecordMapper.insert(any(AlertRecord.class))).thenReturn(1);

        boolean saved = alertService.saveAlert(alert);

        assertTrue(saved);
    }

    private AlertRecord buildAlert(String alertId) {
        return AlertRecord.builder()
                .alertId(alertId)
                .alertType(AlertType.PRICE_SPIKE)
                .severity(AlertSeverity.HIGH)
                .symbol("BTC-USDT")
                .currentPrice(BigDecimal.valueOf(50000))
                .changePercent(BigDecimal.valueOf(1.2))
                .triggerTime(LocalDateTime.now())
                .message("unit test")
                .build();
    }
}
