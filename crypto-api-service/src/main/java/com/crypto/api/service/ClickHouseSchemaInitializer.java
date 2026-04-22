package com.crypto.api.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * ClickHouse schema bootstrap for existing volumes.
 * Ensures required ODS/DWD/DWS/ADS tables exist when API starts.
 */
@Slf4j
@Service
public class ClickHouseSchemaInitializer {

    static final String SHARED_SCHEMA_RESOURCE_PATH = "db/clickhouse/20-layered-schema.sql";

    private final JdbcTemplate clickHouseJdbcTemplate;
    private final Resource sharedSchemaResource;

    public ClickHouseSchemaInitializer(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this(clickHouseJdbcTemplate, new ClassPathResource(SHARED_SCHEMA_RESOURCE_PATH));
    }

    ClickHouseSchemaInitializer(JdbcTemplate clickHouseJdbcTemplate, Resource sharedSchemaResource) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.sharedSchemaResource = sharedSchemaResource;
    }

    @PostConstruct
    @SuppressWarnings("null")
    public void ensureTables() {
        List<String> ddls = loadBootstrapStatements();

        int successCount = 0;
        for (String ddl : ddls) {
            try {
                clickHouseJdbcTemplate.execute(ddl); // NOSONAR ddl is non-null from List
                successCount++;
            } catch (Exception ex) {
                log.warn("ClickHouse ensure table failed: {}", ex.getMessage());
            }
        }
        log.info("ClickHouse schema initializer finished from {}: {}/{} statements applied",
                sharedSchemaResource.getDescription(),
                successCount,
                ddls.size());
    }

    List<String> loadBootstrapStatements() {
        String sqlContent = readSharedSchemaSql();
        return parseStatements(sqlContent).stream()
                .filter(statement -> !shouldSkipBootstrapStatement(statement))
                .toList();
    }

    private String readSharedSchemaSql() {
        if (!sharedSchemaResource.exists()) {
            throw new IllegalStateException("Missing shared ClickHouse schema resource: " + SHARED_SCHEMA_RESOURCE_PATH);
        }
        try (var inputStream = sharedSchemaResource.getInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read shared ClickHouse schema resource: "
                    + sharedSchemaResource.getDescription(), ex);
        }
    }

    static List<String> parseStatements(String sqlContent) {
        String sanitizedSql = Arrays.stream(sqlContent.split("\\R"))
                .filter(line -> !line.stripLeading().startsWith("--"))
                .collect(Collectors.joining("\n"));
        return Arrays.stream(sanitizedSql.split(";"))
                .map(String::trim)
                .filter(StringUtils::hasText)
                .toList();
    }

    private boolean shouldSkipBootstrapStatement(String statement) {
        String normalized = statement.stripLeading().toUpperCase(Locale.ROOT);
        return normalized.startsWith("CREATE DATABASE")
                || normalized.startsWith("USE ");
    }
}
