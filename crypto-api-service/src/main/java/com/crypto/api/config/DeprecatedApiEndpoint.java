package com.crypto.api.config;

import org.springframework.http.HttpMethod;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Registry entry for an API endpoint that remains available during a migration window.
 */
public record DeprecatedApiEndpoint(
        HttpMethod method,
        String legacyPath,
        String targetPath,
        ZonedDateTime sunsetAt,
        String reason,
        String owner) {

    public String sunsetHeaderValue() {
        return DateTimeFormatter.RFC_1123_DATE_TIME.withLocale(Locale.US).format(sunsetAt);
    }

    public String linkHeaderValue() {
        return "<" + targetPath + ">; rel=\"successor-version\"";
    }
}
