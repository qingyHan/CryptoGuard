package com.crypto.flink.job;

import com.crypto.common.cep.CepMetricObservation;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.cep.CepConditionEvidence;
import com.crypto.common.entity.KlineData;
import com.crypto.common.entity.AlertRecord;
import com.crypto.common.enums.AlertType;
import com.crypto.common.utils.JsonUtil;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.flink.cep.CepKlineEvent;
import org.apache.flink.api.common.ExecutionConfig;
import org.apache.flink.api.common.typeinfo.TypeInformation;
import org.apache.flink.api.common.typeinfo.Types;
import org.apache.flink.api.java.typeutils.PojoTypeInfo;
import org.apache.flink.core.memory.DataInputDeserializer;
import org.apache.flink.core.memory.DataOutputSerializer;
import org.apache.flink.cep.functions.PatternProcessFunction;
import org.apache.flink.cep.nfa.aftermatch.AfterMatchSkipStrategy;
import org.apache.flink.cep.nfa.compiler.NFACompiler;
import org.apache.flink.cep.operator.CepOperator;
import org.apache.flink.streaming.api.operators.KeyedProcessOperator;
import org.apache.flink.streaming.api.watermark.Watermark;
import org.apache.flink.streaming.util.KeyedOneInputStreamOperatorTestHarness;
import org.apache.flink.util.Collector;
import org.apache.flink.util.ParameterTool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CepRuleRuntimeJobTest {
    private static final LocalDateTime BASE = LocalDateTime.parse("2026-11-14T10:00:00");
    private static final String PRICE = metric("PRICE_ABOVE", "100", null);
    private static final String VOLUME = metric("VOLUME_ANOMALY", "1.9", 1);

    @Test
    void deploymentBindsExactRuleFileAndRejectsChangesAfterSubmission(@TempDir Path directory) throws Exception {
        Path file = directory.resolve("rule.json");
        String json = """
                {"schemaVersion":2,"ruleName":"price","symbol":"BTC-USDT","interval":"1m",
                 "steps":[{"patternName":"trigger","conditions":[
                   {"conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"100"}]}]}
                """;
        Files.writeString(file,json);
        var initial = CepRuleRuntimeJob.loadRule(ParameterTool.fromMap(Map.of("cep.rule.json","","cep.rule.file",file.toString())));
        assertEquals(64,initial.fileHash().length());
        assertEquals("CEP Rule Runtime v2 " + initial.fileHash().substring(0,16) + " ",CepRuleRuntimeJob.deploymentName(initial.fileHash()));
        var pinned = ParameterTool.fromMap(Map.of("cep.rule.json","","cep.rule.file",file.toString(),"cep.rule.sha256",initial.fileHash()));
        assertEquals(initial,CepRuleRuntimeJob.loadRule(pinned));
        Files.writeString(file,json.replace("\"100\"","\"101\""));
        assertThrows(IllegalArgumentException.class,()->CepRuleRuntimeJob.loadRule(pinned));
        var changed = CepRuleRuntimeJob.loadRule(ParameterTool.fromMap(Map.of("cep.rule.json","","cep.rule.file",file.toString())));
        assertNotEquals(CepRuleRuntimeJob.deploymentName(initial.fileHash()),CepRuleRuntimeJob.deploymentName(changed.fileHash()));
        Files.writeString(file," ".repeat(CepRuleDefinition.MAX_RULE_BYTES + 1));
        assertThrows(IllegalArgumentException.class,()->CepRuleRuntimeJob.loadRule(pinned));
    }

    @Test
    void checkpointTypesUseExplicitPojoSerializersIncludingNestedObservations() {
        assertInstanceOf(PojoTypeInfo.class, TypeInformation.of(CepKlineEvent.class));
        assertInstanceOf(PojoTypeInfo.class, TypeInformation.of(CepMetricObservation.class));
    }

    @Test
    void enrichmentOrdersEventsAndLateCorrectionsCannotRewriteBaseline() throws Exception {
        var rule = rule(step("volume", VOLUME), null);
        try (var harness = enricher(rule)) {
            harness.open();
            KlineData later = bar(1,"100","100","20");
            KlineData earlier = bar(0,"100","100","10");
            harness.processElement(later, end(later));
            harness.processElement(earlier, end(earlier));
            harness.processWatermark(new Watermark(end(later)));
            var output = harness.extractOutputStreamRecords();
            assertEquals(2, output.size());
            assertEquals(new BigDecimal("10"), output.getFirst().getValue().getVolume());
            assertEquals(new BigDecimal("10"), output.getLast().getValue().getObservations()[0].getDenominator());
            KlineData late = bar(0,"100","100","999");
            harness.processElement(late,end(late));
            KlineData next = bar(2,"100","100","30");
            harness.processElement(next,end(next));
            harness.processWatermark(new Watermark(end(next)));
            assertEquals(new BigDecimal("20"),harness.extractOutputStreamRecords().getLast().getValue().getObservations()[0].getDenominator());
        }
    }

    @Test
    void checkpointRestoresLatestPendingVersionAndItsWindowHistory() throws Exception {
        var rule = rule(step("volume", VOLUME),null);
        org.apache.flink.runtime.checkpoint.OperatorSubtaskState snapshot;
        KlineData old = bar(0,"100","100","10");
        old.setSourceVersion(10L);
        KlineData newer = bar(0,"100","100","20");
        newer.setSourceVersion(20L);
        try (var harness = enricher(rule)) {
            harness.open();
            harness.processElement(newer,end(newer));
            harness.processElement(old,end(old));
            snapshot = harness.snapshot(1,1);
        }
        try (var restored = enricher(rule)) {
            restored.initializeState(snapshot);
            restored.open();
            restored.processWatermark(new Watermark(end(newer)));
            assertEquals(new BigDecimal("20"),restored.extractOutputStreamRecords().getFirst().getValue().getVolume());
            snapshot = restored.snapshot(2,2);
        }
        try (var restored = enricher(rule)) {
            restored.initializeState(snapshot);
            restored.open();
            KlineData next = bar(1,"100","100","60");
            restored.processElement(next,end(next));
            restored.processWatermark(new Watermark(end(next)));
            assertEquals(new BigDecimal("20"),restored.extractOutputStreamRecords().getLast().getValue().getObservations()[0].getDenominator());
        }
    }

    @Test
    void wireSourceRevisionsSurviveCheckpointAndRejectOlderArrival() throws Exception {
        var rule = rule(step("volume", VOLUME), null);
        var encoder = com.crypto.flink.sink.KeyedJsonRecordSerializer.klines(
                com.crypto.common.constants.KafkaTopics.CRYPTO_KLINE);
        KlineData earlier = bar(0, "100", "100", "10");
        KlineData later = bar(0, "100", "100", "20");
        earlier.setInsertTime(BASE.plusMinutes(1).withNano(100_000_000));
        later.setInsertTime(BASE.plusMinutes(1).withNano(900_000_000));
        earlier.setSourceVersion(9_007_199_254_740_993L);
        later.setSourceVersion(9_007_199_254_740_994L);
        var firstRecord = encoder.serialize(earlier, null, end(earlier));
        var secondRecord = encoder.serialize(later, null, end(later));
        assertArrayEquals(firstRecord.key(), secondRecord.key());
        KlineData first = JsonUtil.fromJson(new String(firstRecord.value(), java.nio.charset.StandardCharsets.UTF_8), KlineData.class);
        KlineData second = JsonUtil.fromJson(new String(secondRecord.value(), java.nio.charset.StandardCharsets.UTF_8), KlineData.class);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(first.getInsertTime(), second.getInsertTime());
        assertEquals(later.getSourceVersion(), second.getSourceVersion());
        org.apache.flink.runtime.checkpoint.OperatorSubtaskState snapshot;
        try (var harness = enricher(rule)) {
            harness.open();
            harness.processElement(first, end(first));
            harness.processElement(second, end(second));
            harness.processElement(first, end(first));
            snapshot = harness.snapshot(1, 1);
        }
        try (var restored = enricher(rule)) {
            restored.initializeState(snapshot);
            restored.open();
            restored.processWatermark(new Watermark(end(second)));
            assertEquals(new BigDecimal("20"), restored.extractOutputStreamRecords().getLast().getValue().getVolume());
            KlineData next = bar(1, "100", "100", "40");
            restored.processElement(next, end(next));
            restored.processWatermark(new Watermark(end(next)));
            assertEquals(new BigDecimal("20"), restored.extractOutputStreamRecords().getLast().getValue()
                    .getObservations()[0].getDenominator());
        }
    }

    @Test
    void hourlyBarsUseCompleteAdjacentDailyWindowsAfterHistoryPruning() throws Exception {
        var rule = rule(step("volume",metric("VOLUME_ANOMALY","1.9",1440)),null,"1h");
        try (var harness = enricher(rule)) {
            harness.open();
            for (int hour = 0; hour <= 50; hour++) {
                KlineData bar = bar(hour * 60,"100","100",hour < 24 ? "1" : "2");
                bar.setInterval("1h");
                bar.setSourceRevisions(Map.of(DateTimeUtil.utcDateTimeToTimestamp(bar.getOpenTime()), bar.getSourceVersion()));
                bar.setCloseTime(bar.getOpenTime().plusHours(1).minusSeconds(1));
                long time = CepRuleRuntimeJob.eventTimeMillis(bar);
                harness.processElement(bar,time);
                harness.processWatermark(new Watermark(time));
            }
            var output = harness.extractOutputStreamRecords();
            assertEquals(CepMetricObservation.Status.INSUFFICIENT_HISTORY,output.get(46).getValue().getObservations()[0].getStatus());
            assertEquals(new BigDecimal("24"),output.get(47).getValue().getObservations()[0].getDenominator());
            assertEquals(new BigDecimal("48"),output.get(47).getValue().getObservations()[0].getNumerator());
            assertEquals(new BigDecimal("27"),output.getLast().getValue().getObservations()[0].getDenominator());
            assertEquals(new BigDecimal("48"),output.getLast().getValue().getObservations()[0].getNumerator());
        }
    }

    @Test
    void realNfaMatchesCumulativeFiveMinutesAndPrecisePrice() throws Exception {
        var cumulative = rule(step("rise",metric("PRICE_SPIKE","1",5)),null);
        assertEquals(List.of(end(bar(4,"1","1","1"))), run(cumulative,List.of(
                bar(0,"100","100.4","10"),bar(1,"100.4","100.8","10"),bar(2,"100.8","101.2","10"),
                bar(3,"101.2","101.6","10"),bar(4,"101.6","102","10"))));
        var price = rule(step("price",metric("PRICE_ABOVE","100.000000000000000001",null)),null);
        assertEquals(1,run(price,List.of(bar(0,"100","100.000000000000000002","1"))).size());
    }

    @Test
    void realNfaDistinguishesSimultaneousAndFromOrderedThen() throws Exception {
        var simultaneous = rule(step("both",PRICE+","+VOLUME),null);
        var sequence = rule(step("price",PRICE)+","+step("volume",VOLUME),5);
        var same = List.of(bar(0,"99","99","10"),bar(1,"101","101","20"));
        var simultaneousAlert = runAlerts(simultaneous,same).getFirst();
        assertEquals(AlertType.CEP_RULE_MATCH, simultaneousAlert.getAlertType());
        var simultaneousFacts = (List<?>) simultaneousAlert.getMetadata().get("matchedConditions");
        assertEquals(2, simultaneousFacts.size());
        assertEquals(((CepConditionEvidence) simultaneousFacts.getFirst()).matchedAtMs(),
                ((CepConditionEvidence) simultaneousFacts.getLast()).matchedAtMs());
        assertEquals(0,run(sequence,same).size());
        var ordered = List.of(bar(0,"101","101","10"),bar(1,"99","99","20"));
        assertEquals(0,run(simultaneous,ordered).size());
        var sequentialFacts = (List<?>) runAlerts(sequence,ordered).getFirst().getMetadata().get("matchedConditions");
        var first = (CepConditionEvidence) sequentialFacts.getFirst();
        var second = (CepConditionEvidence) sequentialFacts.getLast();
        assertEquals(0, first.stepIndex());
        assertEquals(1, second.stepIndex());
        assertEquals(end(ordered.getFirst()), first.matchedAtMs());
        assertEquals(end(ordered.getLast()), second.matchedAtMs());
        assertEquals("101", first.numerator());
        assertEquals("20", second.numerator());
        assertEquals("10", second.denominator());
    }

    @Test
    void realNfaUsesExclusiveTimeBoundaryAndSkipPastLastEvent() throws Exception {
        var sequence = rule(step("first",PRICE)+","+step("second",PRICE),5);
        assertEquals(List.of(end(bar(1,"1","1","1")),end(bar(3,"1","1","1"))),run(sequence,List.of(
                bar(0,"101","101","1"),bar(1,"101","101","1"),bar(2,"101","101","1"),bar(3,"101","101","1"))));
        assertEquals(0,run(sequence,List.of(bar(0,"101","101","1"),bar(5,"101","101","1"))).size());
        assertEquals(1,run(sequence,List.of(bar(0,"101","101","1"),bar(4,"101","101","1"))).size());
    }

    @Test
    void gapsAndZeroBaselinesDoNotProduceVolumeMatches() throws Exception {
        var rule = rule(step("volume",VOLUME),null);
        assertEquals(0,run(rule,List.of(bar(0,"100","100","1"),bar(2,"100","100","10"))).size());
        assertEquals(0,run(rule,List.of(bar(0,"100","100","0"),bar(1,"100","100","10"))).size());
        KlineData differentInterval = bar(0,"100","100","1");
        differentInterval.setInterval("5m");
        assertFalse(CepRuleRuntimeJob.matchesRuleScope(differentInterval,rule));
    }

    @Test
    void emittedAlertPreservesWindowFactsThroughFlinkAndKafkaSerialization() throws Exception {
        var rule = rule(step("rise", metric("PRICE_SPIKE", "1", 5)), null);
        var bars = new java.util.ArrayList<KlineData>();
        for (int minute = 0; minute < 5; minute++) {
            bars.add(bar(minute, BigDecimal.valueOf(100).add(BigDecimal.valueOf(minute * 4L, 1)).toPlainString(),
                    BigDecimal.valueOf(100).add(BigDecimal.valueOf((minute + 1) * 4L, 1)).toPlainString(), "10"));
        }
        AlertRecord alert = runAlerts(rule, bars).getFirst();
        assertEquals(AlertType.CEP_RULE_MATCH, alert.getAlertType());
        assertNull(alert.getChangePercent());
        var serializer = TypeInformation.of(AlertRecord.class).createSerializer(new ExecutionConfig().getSerializerConfig());
        var bytes = new DataOutputSerializer(1024);
        serializer.serialize(alert, bytes);
        var restored = serializer.deserialize(new DataInputDeserializer(bytes.getCopyOfBuffer()));
        var json = new com.fasterxml.jackson.databind.ObjectMapper().readTree(JsonUtil.toJson(restored));
        assertEquals("CEP_RULE_MATCH", json.path("alertType").asText());
        var fact = json.path("metadata").path("matchedConditions").get(0);
        assertEquals("PRICE_SPIKE", fact.path("conditionType").asText());
        assertEquals(5, fact.path("observationWindowMinutes").asInt());
        assertEquals(0, new BigDecimal(fact.path("numerator").asText()).compareTo(new BigDecimal("200")));
        assertEquals(0, new BigDecimal(fact.path("denominator").asText()).compareTo(new BigDecimal("100")));
        assertEquals(0, fact.path("stepIndex").asInt());
        assertEquals(end(bars.getLast()), fact.path("matchedAtMs").asLong());
        assertFalse(json.has("changePercent"));
    }

    private static KeyedOneInputStreamOperatorTestHarness<String,KlineData,CepKlineEvent> enricher(CepRuleDefinition rule) throws Exception {
        return new KeyedOneInputStreamOperatorTestHarness<>(new KeyedProcessOperator<>(new CepRuleRuntimeJob.ObservationEnricher(rule)),KlineData::getSymbol,Types.STRING);
    }

    private static List<Long> run(CepRuleDefinition rule,List<KlineData> bars) throws Exception {
        return runAlerts(rule, bars).stream()
                .map(alert -> DateTimeUtil.utcDateTimeToInstant(alert.getTriggerTime()).toEpochMilli()).toList();
    }

    private static List<AlertRecord> runAlerts(CepRuleDefinition rule,List<KlineData> bars) throws Exception {
        try (var enrichment=enricher(rule)) {
            enrichment.open();
            for (KlineData bar:bars) enrichment.processElement(bar,end(bar));
            enrichment.processWatermark(new Watermark(Long.MAX_VALUE));
            var operator=new CepOperator<CepKlineEvent,String,AlertRecord>(
                    TypeInformation.of(CepKlineEvent.class).createSerializer(new ExecutionConfig().getSerializerConfig()),false,
                    NFACompiler.compileFactory(CepRuleRuntimeJob.buildPattern(rule),false),null,
                    AfterMatchSkipStrategy.skipPastLastEvent(),new MatchAlert(rule),null);
            try (var nfa=new KeyedOneInputStreamOperatorTestHarness<>(operator,CepKlineEvent::getSymbol,Types.STRING)) {
                nfa.open();
                for (var event:enrichment.extractOutputStreamRecords()) nfa.processElement(event.getValue(),event.getTimestamp());
                nfa.processWatermark(new Watermark(Long.MAX_VALUE));
                List<AlertRecord> matches = new java.util.ArrayList<>();
                for (var record : nfa.extractOutputStreamRecords()) matches.add(record.getValue());
                return List.copyOf(matches);
            }
        }
    }

    private static final class MatchAlert extends PatternProcessFunction<CepKlineEvent,AlertRecord> {
        private final CepRuleDefinition rule;
        private MatchAlert(CepRuleDefinition rule) { this.rule=rule; }
        @Override
        public void processMatch(Map<String,List<CepKlineEvent>> match,Context context,Collector<AlertRecord> out) throws Exception {
            out.collect(new CepRuleRuntimeJob.CepAlertSelector(rule).select(match));
        }
    }

    private static CepRuleDefinition rule(String steps,Integer sequence) {
        return rule(steps,sequence,"1m");
    }
    private static CepRuleDefinition rule(String steps,Integer sequence,String interval) {
        return CepRuleDefinition.parse("{\"schemaVersion\":2,\"ruleName\":\"test\",\"symbol\":\"BTC-USDT\",\"interval\":\""+interval+"\",\"steps\":["+steps+"]"+(sequence==null?"":",\"sequenceWindowMinutes\":"+sequence)+"}");
    }
    private static String step(String name,String conditions) {
        return "{\"patternName\":\""+name+"\",\"conditions\":["+conditions+"]}";
    }
    private static String metric(String kind,String value,Integer window) {
        return "{\"conditionType\":\""+kind+"\",\"operator\":\"GREATER_THAN\",\"value\":\""+value+"\""+(window==null?"":",\"observationWindowMinutes\":"+window)+"}";
    }
    private static KlineData bar(int minute,String open,String close,String volume) {
        BigDecimal start=new BigDecimal(open),finish=new BigDecimal(close);
        return KlineData.builder().symbol("BTC-USDT").interval("1m").openTime(BASE.plusMinutes(minute))
                .closeTime(BASE.plusMinutes(minute+1).minusSeconds(1)).open(start).high(start.max(finish)).low(start.min(finish)).close(finish)
                .volume(new BigDecimal(volume)).quoteVolume(new BigDecimal(volume).multiply(finish))
                .trades(1).sourceVersion(minute + 1L).build();
    }
    private static long end(KlineData bar) { return DateTimeUtil.utcDateTimeToInstant(bar.getOpenTime().plusMinutes(1)).toEpochMilli(); }
}
