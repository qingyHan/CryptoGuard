package com.crypto.api.testsupport;

import com.crypto.common.control.DqRemediationMeasure;
import java.util.ArrayList;
import java.util.List;

public final class DqMeasureFixtures {
    private DqMeasureFixtures() {}

    public static List<DqRemediationMeasure> measures(String exchange, List<String> symbols,
            boolean reduceLoad, boolean pause, long issuedAt, long expireAt) {
        List<DqRemediationMeasure> measures = new ArrayList<>();
        if (!symbols.isEmpty()) measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.SUPPRESS_SYMBOLS,
                exchange, symbols, issuedAt, expireAt));
        if (reduceLoad) measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.REDUCE_LOAD,
                "", List.of(), issuedAt, expireAt));
        if (pause) measures.add(new DqRemediationMeasure(DqRemediationMeasure.Kind.PAUSE_EXCHANGE,
                exchange, List.of(), issuedAt, expireAt));
        return List.copyOf(measures);
    }
}
