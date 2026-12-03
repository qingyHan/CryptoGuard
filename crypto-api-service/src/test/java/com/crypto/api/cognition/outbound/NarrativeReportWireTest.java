package com.crypto.api.cognition.outbound;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.cognition.report.NarrativeReportScheduler;
import com.crypto.cognition.report.NarrativeReportService;
import com.crypto.cognition.report.NarrativeReportType;
import com.crypto.cognition.why.model.WhyResponse;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NarrativeReportWireTest {
    @Test
    void springAssemblesTheSchedulerWithoutMailAndFailsAnEnabledSubscriptionHonestly() {
        var store = mock(NarrativeReportStore.class);
        when(store.findSubscribers(NarrativeReportType.DAILY)).thenReturn(List.of(
                new NarrativeReportStore.Subscriber(new CaseReader(3, 7, false), "reader@example.test")));
        new ApplicationContextRunner().withUserConfiguration(NarrativeReportScheduler.class)
                .withBean(NarrativeReportService.class, () -> mock(NarrativeReportService.class))
                .withBean(NarrativeReportStore.class, () -> store)
                .withBean(CognitionProperties.class, CognitionProperties::new)
                .withBean(ScheduledTaskCoordinator.class, () -> (task, action) -> { action.run(); return true; })
                .withPropertyValues("cognition.reports.mail-from=reports@example.test")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertThrows(IllegalStateException.class, context.getBean(NarrativeReportScheduler.class)::generateDailyReport);
                    verifyNoInteractions(context.getBean(NarrativeReportService.class));
                });
    }

    @Test
    void actualSidecarWireUsesTheSharedQualifiedReportContract() throws Exception {
        var mapper = new ObjectMapper().registerModule(new JavaTimeModule());
        var gateway = new CognitionPyClient(mapper, "http://127.0.0.1:9", false, 1000, "", new SimpleMeterRegistry());
        var fixture = mapper.readTree(Files.readString(Path.of("..", "tests", "fixtures", "narrative-report.json")));
        WhyResponse analysis = mapper.treeToValue(fixture.get("request").get("analyses").get(0), WhyResponse.class);
        var analyses = new ArrayList<>(List.of(analysis));
        var request = new NarrativeReportService.ReportAggregateRequestDto(NarrativeReportResult.CONTRACT_VERSION,
                "DAILY", analyses, fixture.get("request").get("severityDistributionJson").asText(),
                LocalDateTime.of(2026, 12, 1, 12, 0), LocalDateTime.of(2026, 12, 2, 12, 0), false);
        analyses.clear();
        assertEquals(1, request.analyses().size());
        assertThrows(UnsupportedOperationException.class, () -> request.analyses().clear());
        var wire = gateway.wireObjectMapper().valueToTree(request);
        for (String field : List.of("contractVersion", "reportType", "severityDistributionJson", "truncated")) {
            assertEquals(fixture.get("request").get(field), wire.get(field), field);
        }
        assertEquals(fixture.get("request").get("windowStart"), wire.get("windowStart"));
        assertEquals(fixture.get("request").get("windowEnd"), wire.get("windowEnd"));
        var analysisFields = fixture.get("request").get("analyses").get(0).fields();
        while (analysisFields.hasNext()) {
            var field = analysisFields.next();
            assertEquals(field.getValue(), wire.get("analyses").get(0).get(field.getKey()), field.getKey());
        }

        analysis.setExecutionPath("DETERMINISTIC_FALLBACK");
        analysis.setDegradedReason("synthetic_reason");
        var sidecarAnalysis = gateway.wireObjectMapper().valueToTree(request).path("analyses").get(0);
        assertEquals("DETERMINISTIC_FALLBACK", sidecarAnalysis.path("execution_path").asText());
        assertEquals("synthetic_reason", sidecarAnalysis.path("degraded_reason").asText());

        var response = mapper.treeToValue(fixture.get("response"), NarrativeReportService.ReportAggregateResponseDto.class);
        assertEquals(NarrativeReportResult.CONTRACT_VERSION, response.contractVersion());
        assertEquals(NarrativeReportResult.AggregationMode.SIDECAR, response.aggregationMode());
    }
}
