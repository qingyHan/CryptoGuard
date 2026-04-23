package com.crypto.common.utils;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@DisplayName("DateTimeUtil")
class DateTimeUtilTest {

    @Test
    @DisplayName("timestampToUtcDateTime uses UTC instead of local JVM timezone")
    void timestampToUtcDateTime_usesUtc() {
        LocalDateTime actual = DateTimeUtil.timestampToUtcDateTime(0L);
        assertEquals(LocalDateTime.of(1970, 1, 1, 0, 0), actual);
    }

    @Test
    @DisplayName("utcDateTimeToTimestamp round-trips consistently")
    void utcDateTimeToTimestamp_roundTrips() {
        LocalDateTime time = LocalDateTime.of(2025, 1, 1, 12, 34, 56);
        long timestamp = DateTimeUtil.utcDateTimeToTimestamp(time);

        assertEquals(time, DateTimeUtil.timestampToUtcDateTime(timestamp));
        assertEquals(Instant.parse("2025-01-01T12:34:56Z").toEpochMilli(), timestamp);
    }

    @Test
    @DisplayName("getUtcMinuteStart floors to minute boundary")
    void getUtcMinuteStart_floorsCorrectly() {
        long timestamp = Instant.parse("2025-03-03T08:09:10.123Z").toEpochMilli();
        LocalDateTime actual = DateTimeUtil.getUtcMinuteStart(timestamp);

        assertEquals(LocalDateTime.of(2025, 3, 3, 8, 9), actual);
    }

    @Test
    @DisplayName("timestampToUtcString formats UTC date time")
    void timestampToUtcString_formatsUtc() {
        long timestamp = Instant.parse("2025-01-01T00:00:00Z").toEpochMilli();
        assertEquals("2025-01-01 00:00:00", DateTimeUtil.timestampToUtcString(timestamp));
    }

    @Test
    @DisplayName("formatUtcInstant uses explicit Z suffix")
    void formatUtcInstant_usesExplicitZuluOffset() {
        LocalDateTime time = LocalDateTime.of(2026, 4, 22, 12, 30, 45);
        assertEquals("2026-04-22T12:30:45Z", DateTimeUtil.formatUtcInstant(time));
        assertEquals("2026-04-22T12:30:45Z", DateTimeUtil.formatUtcInstant(Instant.parse("2026-04-22T12:30:45Z")));
    }

    @Test
    @DisplayName("parseUtcDateTimeFlexible supports explicit UTC instant")
    void parseUtcDateTimeFlexible_supportsInstantInput() {
        assertEquals(
                LocalDateTime.of(2026, 4, 22, 12, 30, 45),
                DateTimeUtil.parseUtcDateTimeFlexible("2026-04-22T12:30:45Z"));
    }

    @Test
    @DisplayName("parseUtcDateTimeFlexible normalizes offset input to UTC")
    void parseUtcDateTimeFlexible_normalizesOffsetInput() {
        assertEquals(
                LocalDateTime.of(2026, 4, 22, 12, 30, 45),
                DateTimeUtil.parseUtcDateTimeFlexible("2026-04-22T20:30:45+08:00"));
    }

    @Test
    @DisplayName("nowUtcInstant returns a non-null instant")
    void nowUtcInstant_returnsInstant() {
        assertNotNull(DateTimeUtil.nowUtcInstant());
    }
}
