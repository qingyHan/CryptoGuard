package com.crypto.cognition.report;

import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.port.outbound.NarrativeReportStore;
import com.crypto.cognition.port.outbound.ScheduledTaskCoordinator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class NarrativeReportSchedulerTest {
    private final NarrativeReportService reports = mock(NarrativeReportService.class);
    private final NarrativeReportStore store = mock(NarrativeReportStore.class);
    private final JavaMailSender mail = mock(JavaMailSender.class);
    private final CognitionProperties properties = new CognitionProperties();
    private final ScheduledTaskCoordinator coordinator = (task, action) -> { action.run(); return true; };
    private final NarrativeReportStore.Subscriber first = new NarrativeReportStore.Subscriber(new CaseReader(1, 7, false), "first@example.test");
    private final NarrativeReportStore.Subscriber second = new NarrativeReportStore.Subscriber(new CaseReader(2, 8, true), "second@example.test");

    @Test
    void eachRecipientReceivesOnlyTheReportBuiltForItsOwnScopeUsingTheConfiguredSender() {
        subscribe();
        var scheduler = scheduler(mail, "reports@example.test");
        scheduler.generateDailyReport();
        var budgets = ArgumentCaptor.forClass(CognitionRequestBudget.class);
        verify(reports, times(2)).generateReport(eq(NarrativeReportType.DAILY), any(), budgets.capture());
        assertSame(budgets.getAllValues().get(0), budgets.getAllValues().get(1));
        var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail, times(2)).send(sent.capture());
        assertArrayEquals(new String[]{first.email()}, sent.getAllValues().get(0).getTo());
        assertEquals("tenant-one", sent.getAllValues().get(0).getText());
        assertArrayEquals(new String[]{second.email()}, sent.getAllValues().get(1).getTo());
        assertEquals("tenant-two", sent.getAllValues().get(1).getText());
        assertTrue(sent.getAllValues().stream().allMatch(message -> "reports@example.test".equals(message.getFrom())));
    }

    @Test
    void aRecipientFailureDoesNotPreventOthersButTheCoordinatedTaskFails() {
        subscribe();
        when(reports.generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any()))
                .thenThrow(new DataAccessResourceFailureException("synthetic scoped failure"));
        assertThrows(IllegalStateException.class, () -> scheduler(mail, "reports@example.test").generateDailyReport());
        var sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mail).send(sent.capture());
        assertArrayEquals(new String[]{second.email()}, sent.getValue().getTo());
    }

    @Test
    void smtpFailureAndPermissionChangesAreNotReportedAsSuccessfulDelivery() {
        subscribe();
        doThrow(new MailSendException("synthetic SMTP outage")).when(mail).send(any(SimpleMailMessage.class));
        assertThrows(IllegalStateException.class, () -> scheduler(mail, "reports@example.test").generateDailyReport());
        reset(mail);
        when(store.isCurrentSubscriber(first, NarrativeReportType.DAILY)).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> scheduler(mail, "reports@example.test").generateDailyReport());
        verify(mail).send(argThat((SimpleMailMessage message) -> second.email().equals(message.getTo()[0])));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void missingTransportOrSenderCannotSimulateSuccessfulSending(boolean missingTransport) {
        when(store.findSubscribers(NarrativeReportType.DAILY)).thenReturn(List.of(first));
        assertThrows(IllegalStateException.class, () -> scheduler(missingTransport ? null : mail,
                missingTransport ? "reports@example.test" : " ").generateDailyReport());
        verifyNoInteractions(reports, mail);
    }

    @Test
    void subscriptionReadFailureReachesTheCoordinatorWhileEmptyAndDisabledRunsDoNoWork() {
        when(store.findSubscribers(NarrativeReportType.WEEKLY)).thenThrow(new DataAccessResourceFailureException("synthetic subscriber outage"));
        assertThrows(DataAccessResourceFailureException.class, () -> scheduler(mail, "reports@example.test").generateWeeklyReport());
        reset(store);
        when(store.findSubscribers(NarrativeReportType.WEEKLY)).thenReturn(List.of());
        scheduler(mail, "reports@example.test").generateWeeklyReport();
        reset(store);
        properties.setEnabled(false);
        scheduler(mail, "reports@example.test").generateWeeklyReport();
        verifyNoInteractions(store, reports, mail);
    }

    @Test
    void expiryDuringFirstReportPreventsDeliveryAndNextSubscriber() {
        subscribe();
        when(reports.generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any()))
                .thenAnswer(invocation -> {
                    CognitionRequestBudget budget = invocation.getArgument(2);
                    Thread.sleep(Duration.ofNanos(budget.remainingNanos()).plusMillis(2));
                    return report("late");
                });
        var scheduler = new NarrativeReportScheduler(reports, store, mail, coordinator, properties,
                "reports@example.test", 500L);
        assertThrows(CognitionRequestBudget.Expired.class, scheduler::generateDailyReport);
        verify(reports).generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any());
        verify(reports, never()).generateReport(eq(NarrativeReportType.DAILY), eq(second.reader()), any());
        verify(store, never()).isCurrentSubscriber(any(), any());
        verifyNoInteractions(mail);
    }

    @Test
    void anUnconfirmedArchiveStopsTheBatchBeforeDeliveryAndTheNextSubscriber() {
        subscribe();
        when(reports.generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any()))
                .thenThrow(new NarrativeReportStore.ArchiveOutcomeUnknown());

        var scheduler = scheduler(mail, "reports@example.test");
        assertThrows(NarrativeReportStore.ArchiveOutcomeUnknown.class, scheduler::generateDailyReport);
        verify(reports).generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any());
        verify(reports, never()).generateReport(eq(NarrativeReportType.DAILY), eq(second.reader()), any());
        verify(store, never()).isCurrentSubscriber(any(), any());
        verifyNoInteractions(mail);
    }

    private void subscribe() {
        when(store.findSubscribers(NarrativeReportType.DAILY)).thenReturn(List.of(first, second));
        when(store.isCurrentSubscriber(any(), eq(NarrativeReportType.DAILY))).thenReturn(true);
        when(reports.generateReport(eq(NarrativeReportType.DAILY), eq(first.reader()), any())).thenReturn(report("tenant-one"));
        when(reports.generateReport(eq(NarrativeReportType.DAILY), eq(second.reader()), any())).thenReturn(report("tenant-two"));
    }

    private NarrativeReportScheduler scheduler(JavaMailSender sender, String from) {
        return new NarrativeReportScheduler(reports, store, sender, coordinator, properties, from, 5_000L);
    }

    private static NarrativeReportResult report(String content) {
        return NarrativeReportResult.builder().reportId("synthetic-report").title("Scoped report").content(content).build();
    }
}
