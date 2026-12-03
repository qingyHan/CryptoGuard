package com.crypto.cognition.cep;

import com.crypto.cognition.port.outbound.CepHistoryReader;
import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.exception.InvalidRequestParameterException;
import com.crypto.common.utils.DateTimeUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CepRuleDryRunServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-14T10:10:30Z");
    private static final LocalDateTime BASE = LocalDateTime.parse("2026-11-14T10:00:00");
    private CepHistoryReader reader;
    private CepRuleDryRunService service;

    @BeforeEach
    void setUp() {
        reader = mock(CepHistoryReader.class);
        service = new CepRuleDryRunService(reader, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void cumulativeFiveMinuteRiseIsNotFiveIndependentSingleBarChanges() {
        when(reader.read(any(), any(), any())).thenReturn(List.of(
                bar(0,"100","100.4","10"), bar(1,"100.4","100.8","10"),
                bar(2,"100.8","101.2","10"), bar(3,"101.2","101.6","10"), bar(4,"101.6","102","10")));
        var result = service.dryRun(rule(step("first", metric("PRICE_SPIKE","1",5)), null));
        assertEquals(1, result.getTotalTriggers());
        assertEquals(List.of("2026-11-14 10:05:00"), result.getMatchedTimes());
        assertEquals(4, result.getUnknownBars());
        assertEquals(CepRuleDryRunService.ReplayStatus.INCOMPLETE_DATA, result.getStatus());
        assertNull(result.getTriggerFrequencyPerDay());
        assertEquals(4, result.getUnknownReasons().get(CepMetricObservation.Status.INSUFFICIENT_HISTORY));
    }

    @Test
    void andMatchesSameBarWhileThenRequiresStrictlyLaterEvent() {
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"99","99","10"), bar(1,"101","101","20")));
        String price = metric("PRICE_ABOVE","100",null);
        String volume = metric("VOLUME_ANOMALY","1.9",1);
        assertEquals(1, service.dryRun(rule(step("both",price+","+volume),null)).getTotalTriggers());
        assertEquals(0, service.dryRun(rule(step("price",price)+","+step("volume",volume),5)).getTotalTriggers());
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"101","101","10"),bar(1,"99","99","20")));
        assertEquals(0, service.dryRun(rule(step("both",price+","+volume),null)).getTotalTriggers());
        assertEquals(1, service.dryRun(rule(step("price",price)+","+step("volume",volume),5)).getTotalTriggers());
    }

    @Test
    void sequenceUsesTimeDeadlineAndSkipPastLastEventWithoutOverlappingMatches() {
        String both = step("a",metric("PRICE_ABOVE","100",null))+","+step("b",metric("PRICE_ABOVE","100",null));
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"101","101","1"),bar(1,"101","101","1"),bar(2,"101","101","1"),bar(3,"101","101","1")));
        var result = service.dryRun(rule(both,5));
        assertEquals(List.of("2026-11-14 10:02:00","2026-11-14 10:04:00"),result.getMatchedTimes());
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"101","101","1"),bar(5,"101","101","1")));
        assertEquals(0, service.dryRun(rule(both,5)).getTotalTriggers());
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"101","101","1"),bar(4,"101","101","1")));
        assertEquals(1, service.dryRun(rule(both,5)).getTotalTriggers());
    }

    @Test
    void preciseDecimalPriceDoesNotRoundToDouble() {
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"100","100.000000000000000002","1")));
        assertEquals(1, service.dryRun(rule(step("price",metric("PRICE_ABOVE","100.000000000000000001",null)),null)).getTotalTriggers());
    }

    @Test
    void unknownVolumeBaselineIsNotAnHonestZeroMatch() {
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(0,"100","100","0"),bar(1,"100","100","2")));
        var result = service.dryRun(rule(step("volume",metric("VOLUME_ANOMALY","1",1)),null));
        assertEquals(0,result.getTotalTriggers());
        assertEquals(2,result.getUnknownBars());
        assertEquals(CepRuleDryRunService.ReplayStatus.INCOMPLETE_DATA,result.getStatus());
        assertEquals(1,result.getUnknownReasons().get(CepMetricObservation.Status.ZERO_BASELINE));
    }

    @Test
    void emptySuccessAndReadFailureAreDifferent() {
        when(reader.read(any(),any(),any())).thenReturn(List.of());
        var rule = rule(step("price",metric("PRICE_ABOVE","100",null)),null);
        assertEquals(CepRuleDryRunService.ReplayStatus.INSUFFICIENT_DATA,service.dryRun(rule).getStatus());
        when(reader.read(any(),any(),any())).thenThrow(new DataAccessResourceFailureException("synthetic database offline"));
        assertThrows(DataAccessResourceFailureException.class,()->service.dryRun(rule));
    }

    @Test
    void requestFreezesClosedBoundaryAndIncludesSeparateWarmup() {
        when(reader.read(any(),any(),any())).thenReturn(List.of());
        service.dryRun(rule(step("volume",metric("VOLUME_ANOMALY","2",60)),null));
        var from = ArgumentCaptor.forClass(LocalDateTime.class);
        var until = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(reader).read(any(),from.capture(),until.capture());
        assertEquals(LocalDateTime.parse("2026-11-14T10:10:00"),until.getValue());
        assertEquals(until.getValue().minusDays(30).minusMinutes(120),from.getValue());
    }

    @Test
    void invalidRulesNeverReachStorageAndFormingReaderRowsAreNotAccepted() {
        assertThrows(InvalidRequestParameterException.class, () -> service.dryRun("{}"));
        verifyNoInteractions(reader);
        when(reader.read(any(),any(),any())).thenReturn(List.of(bar(10,"100","101","1")));
        assertThrows(IllegalStateException.class,()->service.dryRun(rule(step("price",metric("PRICE_ABOVE","100",null)),null)));
    }

    @Test
    void historyReaderArgumentFailurePropagatesUnchanged() {
        var failure = new IllegalArgumentException("invalid stored history");
        when(reader.read(any(), any(), any())).thenThrow(failure);
        var rule = rule(step("price", metric("PRICE_ABOVE", "100", null)), null);

        assertSame(failure, assertThrows(IllegalArgumentException.class, () -> service.dryRun(rule)));
    }

    private static String rule(String steps, Integer sequence) {
        return "{\"schemaVersion\":2,\"ruleName\":\"test\",\"symbol\":\"BTC-USDT\",\"interval\":\"1m\",\"steps\":["+steps+"]"+(sequence==null?"":",\"sequenceWindowMinutes\":"+sequence)+"}";
    }
    private static String step(String name,String conditions) {
        return "{\"patternName\":\""+name+"\",\"conditions\":["+conditions+"]}";
    }
    private static String metric(String kind,String value,Integer window) {
        return "{\"conditionType\":\""+kind+"\",\"operator\":\"GREATER_THAN\",\"value\":\""+value+"\""+(window==null?"":",\"observationWindowMinutes\":"+window)+"}";
    }
    private static CepMetricSeries.Bar bar(int minute,String open,String close,String volume) {
        BigDecimal start=new BigDecimal(open),end=new BigDecimal(close);
        return new CepMetricSeries.Bar(DateTimeUtil.utcDateTimeToInstant(BASE.plusMinutes(minute)).toEpochMilli(),start,start.max(end),start.min(end),end,new BigDecimal(volume));
    }
}
