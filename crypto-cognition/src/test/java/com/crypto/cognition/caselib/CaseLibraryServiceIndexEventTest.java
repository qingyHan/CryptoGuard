package com.crypto.cognition.caselib;

import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.caselib.model.CaseRecall;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.KlineSource;
import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.LocalDateTime;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 事件建档、重复召回与存储故障必须共享已保存的事实。 */
@ExtendWith(MockitoExtension.class)
class CaseLibraryServiceIndexEventTest {
    @Mock private PgvectorClient repository;
    @Mock private FeatureVectorizer vectorizer;
    @Mock private KlineSource klines;
    private CognitionProperties properties;
    private CaseLibraryService service;
    private final CaseReader reader = new CaseReader(1, 7, false);
    private final MarketEvent event = MarketEvent.builder().eventId("alert-case-1").symbol("BTC-USDT")
            .caseReference(new CaseReference(1, "alert-case-1", 1)).caseOwnerId(7L).caseReader(reader)
            .eventType("PRICE_SURGE").triggerTime(LocalDateTime.of(2026, 7, 26, 12, 0)).build();
    private final CaseAnchor anchor = new CaseAnchor(event.getCaseReference(), 7L, event.getSymbol(), event.getTriggerTime(), event.getEventType(), event.getMessage(), true);

    @BeforeEach
    void setUp() {
        properties = new CognitionProperties();
        properties.setEnabled(true);
        properties.getCaselib().setEnabled(true);
        service = new CaseLibraryService(repository, vectorizer, klines, properties, (task, action) -> false);
    }

    @Test
    void newEventIsVectorizedAndSavedPendingBeforeItIsConfirmed() {
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.empty(), Optional.of(anchor));
        when(klines.windowAround(event, 60, 0)).thenReturn(List.of(closedBar()));
        when(vectorizer.vectorize(any())).thenReturn(new double[30]);
        assertTrue(service.indexEvent(event));
        var record = ArgumentCaptor.forClass(CaseRecord.class);
        verify(repository).saveIfAbsent(record.capture());
        assertEquals(event.getCaseReference().caseId(), record.getValue().getCaseId());
        assertEquals(event.getCaseReference(), record.getValue().getReference());
        assertEquals(7L, record.getValue().getOwnerId());
        assertEquals("PENDING", record.getValue().getStatus());
        assertEquals(event.getSymbol(), record.getValue().getSymbol());
        assertEquals(event.getEventType(), record.getValue().getEventType());
        verify(repository, times(2)).findAnchor(event.getCaseReference());
    }

    @Test
    void alreadyIndexedEventIsReusedWithoutReadingRevisedKlines() {
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.of(anchor));
        assertTrue(service.indexEvent(event));
        verify(repository, never()).saveIfAbsent(any());
        verifyNoInteractions(klines, vectorizer);
    }

    @ParameterizedTest
    @CsvSource({"0,1,0", "30,10,1", "59,1,1000"})
    void missingFinalCompleteMinuteCannotBeSavedOrReportedAsZeroMatches(int second, int missingMinutes, long closeOffsetMillis) {
        MarketEvent trigger = MarketEvent.builder().eventId(event.getEventId()).symbol(event.getSymbol())
                .eventType(event.getEventType()).triggerTime(event.getTriggerTime().plusSeconds(second))
                .caseReference(event.getCaseReference()).caseOwnerId(7L).caseReader(reader).build();
        List<KlineData> incomplete = new ArrayList<>();
        for (int index = 0; index < 60 - missingMinutes; index++) {
            LocalDateTime open = event.getTriggerTime().minusMinutes(60).plusMinutes(index);
            incomplete.add(KlineData.builder().openTime(open)
                    .closeTime(open.plusMinutes(1).minusNanos(closeOffsetMillis * 1_000_000)).build());
        }
        when(repository.findAnchor(trigger.getCaseReference())).thenReturn(Optional.empty());
        when(klines.windowAround(trigger, 60, 0)).thenReturn(List.copyOf(incomplete));
        assertFalse(service.indexEvent(trigger));
        assertEquals(CaseRecall.UNAVAILABLE_ERROR,
                assertThrows(IllegalStateException.class, () -> service.recallTop(trigger, 5)).getMessage());
        verify(repository, never()).saveIfAbsent(any());
        verify(repository, never()).findSimilarForCase(any(), any(), anyInt());
        verifyNoInteractions(vectorizer);
    }

    @Test
    void recallAfterResolveAndRepeatedRecallUseTheSavedAnchor() {
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.of(anchor));
        when(repository.findSimilarForCase(event.getCaseReference(), reader, 5)).thenReturn(Optional.of(List.of()));
        assertTrue(service.recallTop(event, 5).isEmpty());
        assertTrue(service.recallTop(event, 5).isEmpty());
        verify(repository, times(2)).findSimilarForCase(event.getCaseReference(), reader, 5);
        verify(repository, never()).saveIfAbsent(any());
        verifyNoInteractions(klines, vectorizer);
    }

    @Test
    void disabledLibraryNeverReadsOrIndexes() {
        properties.getCaselib().setEnabled(false);
        assertFalse(service.indexEvent(event));
        assertThrows(IllegalStateException.class, () -> service.recallSaved(event.getEventId(), 1, reader, 5));
        verifyNoInteractions(repository, klines, vectorizer);
    }

    @Test
    void incompleteTriggerNeverReachesStorage() {
        assertFalse(service.indexEvent(null));
        assertFalse(service.indexEvent(MarketEvent.builder().eventId(" ").build()));
        assertFalse(service.indexEvent(MarketEvent.builder().eventId("x").build()));
        assertThrows(IllegalArgumentException.class, () -> service.recallTop(null, 5));
        verifyNoInteractions(repository, klines, vectorizer);
    }

    @Test
    void saveFailureCannotContinueAsSuccessfulEmptyRecall() {
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.empty());
        when(klines.windowAround(event, 60, 0)).thenReturn(List.of(closedBar()));
        when(vectorizer.vectorize(any())).thenReturn(new double[30]);
        doThrow(new DataAccessResourceFailureException("synthetic write outage"))
                .when(repository).saveIfAbsent(any());
        assertFalse(service.indexEvent(event));
        assertThrows(DataAccessResourceFailureException.class, () -> service.recallTop(event, 5));
        verify(repository, never()).findSimilarForCase(any(), any(), anyInt());
    }

    @Test
    void readFailureCannotBeTreatedAsAnAbsentAnchor() {
        when(repository.findAnchor(event.getCaseReference())).thenThrow(new DataAccessResourceFailureException("synthetic read outage"));
        assertFalse(service.indexEvent(event));
        assertThrows(DataAccessResourceFailureException.class, () -> service.recallTop(event, 5));
        verify(repository, never()).saveIfAbsent(any());
        verifyNoInteractions(klines, vectorizer);
    }

    @Test
    void missingConfirmationAndIncompatibleIdentityCannotMasqueradeAsIndexed() {
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.empty());
        when(klines.windowAround(event, 60, 0)).thenReturn(List.of(closedBar()));
        when(vectorizer.vectorize(any())).thenReturn(new double[30]);
        assertFalse(service.indexEvent(event));
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.of(new CaseAnchor(event.getCaseReference(), 7L, "ETH-USDT", event.getTriggerTime(), event.getEventType(), event.getMessage(), true)));
        assertThrows(IllegalStateException.class, () -> service.recallTop(event, 5));
        verify(repository, never()).findSimilarForCase(any(), any(), anyInt());
    }

    @Test
    void missingRepresentationDiffersFromZeroMatchesAndStorageFailure() {
        when(repository.findSimilarForCase(event.getCaseReference(), reader, 5)).thenReturn(Optional.empty(), Optional.of(List.of()));
        assertFalse(service.recallSaved(event.getEventId(), 1, reader, 5).available());
        assertTrue(service.recallSaved(event.getEventId(), 1, reader, 5).available());
        when(repository.findSimilarForCase(event.getCaseReference(), reader, 5))
                .thenThrow(new DataAccessResourceFailureException("synthetic recall outage"));
        assertThrows(DataAccessResourceFailureException.class, () -> service.recallSaved(event.getEventId(), 1, reader, 5));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 30_000, 59_999})
    void descendingWindowIsCopiedAndTheTriggerMinuteCannotEnterItsOwnRepresentation(int milliseconds) {
        LocalDateTime minute = event.getTriggerTime();
        MarketEvent trigger = MarketEvent.builder().eventId(event.getEventId()).symbol(event.getSymbol())
                .eventType(event.getEventType()).triggerTime(minute.plusNanos(milliseconds * 1_000_000L))
                .caseReference(event.getCaseReference()).caseOwnerId(7L).caseReader(reader).build();
        var closed = new ArrayList<KlineData>();
        var returned = new ArrayList<KlineData>();
        for (int index = milliseconds == 0 ? 0 : 1; index <= 60; index++) {
            LocalDateTime open = minute.minusMinutes(60L - index);
            BigDecimal price = BigDecimal.valueOf(index == 60 ? 10_000 : 100 + index);
            var bar = KlineData.builder().symbol(trigger.getSymbol()).interval("1m")
                    .openTime(open).closeTime(open.plusMinutes(1).minusNanos(1_000_000))
                    .open(price).high(price).low(price).close(price)
                    .volume(BigDecimal.TEN).trades(5).build();
            returned.add(bar);
            if (index < 60) closed.add(bar);
        }
        Collections.reverse(returned);
        when(klines.windowAround(trigger, 60, 0)).thenReturn(List.copyOf(returned));
        when(repository.findAnchor(trigger.getCaseReference())).thenReturn(Optional.empty(), Optional.of(
                new CaseAnchor(trigger.getCaseReference(), 7L, trigger.getSymbol(), trigger.getTriggerTime(), trigger.getEventType(), trigger.getMessage(), true)));
        var vectorizer = new FeatureVectorizer();
        var realService = new CaseLibraryService(repository, vectorizer, klines, properties, (task, action) -> false);
        assertTrue(realService.indexEvent(trigger));
        var saved = ArgumentCaptor.forClass(CaseRecord.class);
        verify(repository).saveIfAbsent(saved.capture());
        assertArrayEquals(vectorizer.vectorize(closed), saved.getValue().getFeatureVector(), 1e-12);
        assertEquals(Math.tanh((1d / 158) / 0.20), saved.getValue().getFeatureVector()[0], 1e-12);
        assertEquals(0d, saved.getValue().getFeatureVector()[6], 1e-12);
    }

    @Test
    void aNewFactRevisionAppendsAnAnchorWhileRetriesKeepBothSavedRepresentations() {
        var revised = MarketEvent.builder().eventId(event.getEventId()).symbol(event.getSymbol())
                .eventType(event.getEventType()).message("revised alert facts")
                .triggerTime(event.getTriggerTime().plusMinutes(2))
                .caseReference(new CaseReference(reader.tenantId(), event.getEventId(), 2))
                .caseOwnerId(7L).caseReader(reader).build();
        var revisedAnchor = new CaseAnchor(revised.getCaseReference(), 7L, revised.getSymbol(), revised.getTriggerTime(),
                revised.getEventType(), revised.getMessage(), true);
        when(repository.findAnchor(event.getCaseReference())).thenReturn(Optional.empty(), Optional.of(anchor));
        when(repository.findAnchor(revised.getCaseReference())).thenReturn(Optional.empty(), Optional.of(revisedAnchor));
        when(repository.findSimilarForCase(event.getCaseReference(), reader, 5)).thenReturn(Optional.of(List.of()));
        when(repository.findSimilarForCase(revised.getCaseReference(), reader, 5)).thenReturn(Optional.of(List.of()));
        when(klines.windowAround(any(), eq(60), eq(0))).thenAnswer(call -> {
            MarketEvent trigger = call.getArgument(0);
            return List.of(KlineData.builder().openTime(trigger.getTriggerTime().minusMinutes(1))
                    .closeTime(trigger.getTriggerTime()).build());
        });
        double[] first = new double[30]; first[0] = 0.1;
        double[] second = new double[30]; second[0] = 0.2;
        when(vectorizer.vectorize(any())).thenReturn(first, second);
        assertTrue(service.recallTop(event, 5).isEmpty());
        assertTrue(service.recallTop(revised, 5).isEmpty());
        assertTrue(service.recallTop(event, 5).isEmpty());
        assertTrue(service.recallSaved(event.getEventId(), 1, reader, 5).available());
        assertTrue(service.recallSaved(event.getEventId(), 2, reader, 5).available());
        var saved = ArgumentCaptor.forClass(CaseRecord.class);
        verify(repository, times(2)).saveIfAbsent(saved.capture());
        assertEquals(event.getCaseReference().caseId(), saved.getAllValues().get(0).getCaseId());
        assertEquals(revised.getCaseReference().caseId(), saved.getAllValues().get(1).getCaseId());
        assertNotEquals(saved.getAllValues().get(0).getCaseId(), saved.getAllValues().get(1).getCaseId());
        assertArrayEquals(first, saved.getAllValues().get(0).getFeatureVector());
        assertArrayEquals(second, saved.getAllValues().get(1).getFeatureVector());
        verify(vectorizer, times(2)).vectorize(any());
    }

    private KlineData closedBar() {
        return KlineData.builder().openTime(event.getTriggerTime().minusMinutes(1))
                .closeTime(event.getTriggerTime()).build();
    }
}
