package com.crypto.cognition.caselib.model;

import com.crypto.cognition.evidence.model.CaseReference;
import java.time.LocalDateTime;

/** 已建档事件的身份与表征资格；向量本身不交给调用者重算或替换。 */
public record CaseAnchor(CaseReference reference, Long ownerId, String symbol, LocalDateTime triggerTime,
                         String eventType, String message, boolean representationReady) {
}
