package com.crypto.flink.config;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ClickHouse JDBC helper methods for Flink jobs.
 *
 * <p>In the shaded Flink runtime the JDBC service descriptor is not always
 * discovered early enough by the user-code classloader. We explicitly load the
 * driver before opening connections so runtime startup does not intermittently
 * fail with "No suitable driver".</p>
 */
public final class ClickHouseJdbcUtils {

    static final String CLICKHOUSE_DRIVER_CLASS = "com.clickhouse.jdbc.ClickHouseDriver";

    private static final AtomicBoolean DRIVER_LOADED = new AtomicBoolean(false);

    private ClickHouseJdbcUtils() {
    }

    public static void ensureDriverLoaded() throws SQLException {
        if (DRIVER_LOADED.get()) {
            return;
        }
        try {
            Class.forName(CLICKHOUSE_DRIVER_CLASS);
            DRIVER_LOADED.set(true);
        } catch (ClassNotFoundException ex) {
            throw new SQLException("Failed to load ClickHouse JDBC driver: " + CLICKHOUSE_DRIVER_CLASS, ex);
        }
    }

    public static Connection openConnection(String url, String user, String password) throws SQLException {
        ensureDriverLoaded();
        return DriverManager.getConnection(url, user, password);
    }

    public static Connection openConnection(String url, Properties properties) throws SQLException {
        ensureDriverLoaded();
        return DriverManager.getConnection(url, properties);
    }

    public static Properties connectionProperties(String password) {
        Properties properties = new Properties();
        properties.setProperty("user", System.getProperty("clickhouse.user",
                System.getenv().getOrDefault("CLICKHOUSE_USER", "default")));
        if (password != null && !password.isEmpty()) {
            properties.setProperty("password", password);
        }
        return properties;
    }
}
