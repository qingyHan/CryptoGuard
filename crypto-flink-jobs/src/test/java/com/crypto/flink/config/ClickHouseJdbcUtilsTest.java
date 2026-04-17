package com.crypto.flink.config;

import org.junit.jupiter.api.Test;

import java.sql.Driver;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ClickHouseJdbcUtilsTest {

    @Test
    void ensureDriverLoadedShouldRegisterClickHouseDriver() throws Exception {
        ClickHouseJdbcUtils.ensureDriverLoaded();

        Driver driver = DriverManager.getDriver("jdbc:clickhouse://localhost:8123/crypto_data");
        assertNotNull(driver);
        assertEquals(ClickHouseJdbcUtils.CLICKHOUSE_DRIVER_CLASS, driver.getClass().getName());
    }
}
