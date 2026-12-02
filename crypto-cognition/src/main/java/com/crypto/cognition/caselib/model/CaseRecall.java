package com.crypto.cognition.caselib.model;

import java.util.List;
import java.util.Map;

/** 已保存表征的召回资格；不可读取与真实零匹配分别表达。 */
public record CaseRecall(boolean available, List<Map<String, Object>> cases) {
    public static final String CONTRACT_VERSION = "case-recall-v3";
    public static final String UNAVAILABLE_ERROR = "case_representation_unavailable";

    public CaseRecall {
        cases = List.copyOf(cases);
    }
}
