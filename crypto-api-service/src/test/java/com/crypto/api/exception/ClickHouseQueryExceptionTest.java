package com.crypto.api.exception;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClickHouseQueryExceptionTest {

    @Test
    void constructorShouldNotExposeCauseMessageContainingSqlOrPayload() {
        RuntimeException cause = new RuntimeException(
                "SELECT * FROM cog_kpi_event WHERE token='must-not-log' AND payload='{secret}'"
        );

        ClickHouseQueryException exception = new ClickHouseQueryException("queryDecisionQuality", cause);

        assertEquals("queryDecisionQuality", exception.getSqlKey());
        assertSame(cause, exception.getCause());
        assertTrue(exception.getMessage().contains("queryDecisionQuality"));
        assertFalse(exception.getMessage().contains("must-not-log"));
        assertFalse(exception.getMessage().contains("payload"));
        assertFalse(exception.getMessage().contains("SELECT *"));
        assertTrue(exception.getMessage().contains("RuntimeException"));
    }
}
