package com.crypto.common.lineage;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.JsonUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceRevisionTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void offsetsHaveStablePositiveRevisionsWithCheckedBounds() {
        assertEquals(1L, SourceRevision.fromKafkaOffset(0));
        assertEquals(43L, SourceRevision.fromKafkaOffset(42));
        assertEquals(Long.MAX_VALUE, SourceRevision.fromKafkaOffset(Long.MAX_VALUE - 1));
        assertThrows(IllegalArgumentException.class, () -> SourceRevision.fromKafkaOffset(-1));
        assertThrows(IllegalArgumentException.class, () -> SourceRevision.fromKafkaOffset(Long.MAX_VALUE));
    }

    @Test
    void aRevisionAboveTheJavascriptSafeIntegerRangeRoundTripsAsAnIdentifier() throws Exception {
        long revision = 9_007_199_254_740_993L;
        KlineData bar = KlineData.builder().sourceVersion(revision).build();
        String encoded = JsonUtil.toJson(bar);
        assertNotNull(encoded);
        JsonNode value = mapper.readTree(encoded).get("sourceVersion");
        assertTrue(value.isTextual());
        assertEquals(Long.toString(revision), value.textValue());
        assertEquals(revision, JsonUtil.fromJsonOrThrow(encoded, KlineData.class).getSourceVersion());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1", "1.5", "1e3", "null", "true", "[]", "{}", "\"0\"", "\"-1\"",
            "\"+1\"", "\"01\"", "\"1.0\"", "\" 1\"", "\"9223372036854775808\""})
    void anInvalidRevisionIsNotCoerced(String token) {
        assertThrows(IllegalArgumentException.class,
                () -> JsonUtil.fromJsonOrThrow("{\"sourceVersion\":" + token + "}", KlineData.class));
    }

    @Test
    void missingProgrammaticProvenanceCannotBecomeZero() {
        assertThrows(IllegalArgumentException.class, () -> SourceRevision.requirePositive(null));
        assertThrows(IllegalArgumentException.class, () -> SourceRevision.requirePositive(0L));
    }

    @Test
    void transportObjectsOwnTheirSourceMetadataAcrossBuildersSettersAndGetters() {
        var revisions = new java.util.HashMap<Long, Long>();
        revisions.put(60_000L, 1L);
        var bar = KlineData.builder().sourceRevisions(revisions).build();
        revisions.put(60_000L, 2L);
        assertEquals(1L, bar.getSourceRevisions().get(60_000L));
        var visible = bar.getSourceRevisions();
        visible.clear();
        assertEquals(1, bar.getSourceRevisions().size());
        bar.setSourceRevisions(revisions);
        revisions.clear();
        assertEquals(2L, bar.getSourceRevisions().get(60_000L));
        assertEquals(bar.getSourceRevisions(), bar.toBuilder().build().getSourceRevisions());

        var position = new SourcePosition("trades", 0, 42L, "key");
        var trade = com.crypto.common.entity.TradeEvent.builder().sourcePosition(position).build();
        position.setOffset(43L);
        assertEquals(42L, trade.getSourcePosition().getOffset());
        trade.getSourcePosition().setOffset(99L);
        assertEquals(42L, trade.getSourcePosition().getOffset());
        trade.setSourcePosition(position);
        position.setOffset(44L);
        assertEquals(43L, trade.getSourcePosition().getOffset());
    }
}
