package com.crypto.cognition.port.outbound;

import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.cognition.report.NarrativeReportType;

import java.time.LocalDateTime;
import java.util.List;

/** 定时报表的事实与归档边界；订阅身份由服务端存储确认，不能使用全局默认身份。 */
public interface NarrativeReportStore {
    record Subscriber(CaseReader reader, String email) {
        public Subscriber {
            if (reader == null || email == null || email.isBlank()) {
                throw new IllegalArgumentException("report_subscriber_required");
            }
            email = email.trim();
        }
    }

    record AlertWindow(List<MarketEvent> events, boolean truncated) {
        public AlertWindow {
            events = List.copyOf(events);
        }
    }

    List<Subscriber> findSubscribers(NarrativeReportType type);

    boolean isCurrentSubscriber(Subscriber subscriber, NarrativeReportType type);

    AlertWindow readAlerts(CaseReader reader, LocalDateTime fromInclusive, LocalDateTime untilExclusive, int limit);

    void save(NarrativeReportResult report, CognitionRequestBudget budget);

    /** The archive may have committed. Stop this batch without retrying or sending mail. */
    final class ArchiveOutcomeUnknown extends RuntimeException {
        public ArchiveOutcomeUnknown() {
            super("report_archive_outcome_unknown");
        }
    }
}
