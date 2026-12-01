package com.crypto.flink.config;

import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.entity.KlineData;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.Uuid;

import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/** 为保留的正式行情事实绑定不可变的 Kafka 来源命名空间。 */
public record CanonicalSourceBinding(String topic, String topicId, int partitions, String contract)
        implements Serializable {

    private static final long serialVersionUID = 1L;
    static final String PIPELINE = "canonical-market-data";
    static final String TABLE = MarketDataTables.SOURCE_BINDING;
    static final String SELECT_SQL = "SELECT topic, topic_id, partitions, contract_version FROM " + TABLE
            + " WHERE pipeline = ?";
    static final String NONEMPTY_DATA_SQL = "SELECT count() FROM (" +
            java.util.stream.Stream.concat(MarketDataTables.canonicalKlineTables().stream(),
                    java.util.stream.Stream.of(MarketDataTables.LEGACY_KLINES, MarketDataTables.FEATURE_FACTS,
                            MarketDataTables.FEATURE_PUBLICATIONS))
                    .sorted().map(table -> "(SELECT 1 FROM " + table + " LIMIT 1)")
                    .collect(Collectors.joining(" UNION ALL ")) + ")";

    public CanonicalSourceBinding {
        if (topic == null || topic.isBlank() || topicId == null || Uuid.fromString(topicId).equals(Uuid.ZERO_UUID)
                || partitions <= 0 || contract == null || contract.isBlank()) {
            throw new IllegalArgumentException("Canonical source binding is incomplete");
        }
    }

    public static CanonicalSourceBinding inspect(String servers, String topic, int timeoutSeconds) throws Exception {
        if (servers == null || servers.isBlank() || topic == null || topic.isBlank() || timeoutSeconds <= 0) {
            throw new IllegalArgumentException("Canonical source inspection configuration is invalid");
        }
        Properties config = new Properties();
        config.setProperty(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, servers);
        config.setProperty(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG,
                Long.toString(Duration.ofSeconds(timeoutSeconds).toMillis()));
        config.setProperty(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG,
                Long.toString(Duration.ofSeconds(timeoutSeconds).toMillis()));
        try (AdminClient admin = AdminClient.create(config)) {
            TopicDescription description = admin.describeTopics(List.of(topic),
                    new DescribeTopicsOptions().timeoutMs(Math.toIntExact(Duration.ofSeconds(timeoutSeconds).toMillis())))
                    .allTopicNames().get(timeoutSeconds, TimeUnit.SECONDS).get(topic);
            if (description == null || description.partitions().isEmpty()) {
                throw new IllegalStateException("Canonical source topic metadata is unavailable");
            }
            var partitions = description.partitions().stream().map(org.apache.kafka.common.TopicPartitionInfo::partition)
                    .sorted().toList();
            for (int partition = 0; partition < partitions.size(); partition++) {
                if (partitions.get(partition) != partition) {
                    throw new IllegalStateException("Canonical source partitions are not contiguous");
                }
            }
            return new CanonicalSourceBinding(topic, description.topicId().toString(),
                    description.partitions().size(), KlineData.SCHEMA_ID);
        }
    }

    public void requireSameSource(CanonicalSourceBinding candidate) {
        if (!equals(candidate)) {
            throw new IllegalStateException("Canonical source changed; reset affected data and Flink state together");
        }
    }

    public void register(Connection connection, int timeoutSeconds) throws SQLException {
        CanonicalSourceBinding existing = read(connection, timeoutSeconds);
        if (existing != null) {
            requireSameSource(existing);
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(timeoutSeconds);
            try (ResultSet result = statement.executeQuery(NONEMPTY_DATA_SQL)) {
                if (!result.next() || result.getLong(1) != 0 || result.next()) {
                    throw new IllegalStateException("Unbound canonical data must be cleared before collection starts");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + TABLE
                + " (pipeline, topic, topic_id, partitions, contract_version) VALUES (?, ?, ?, ?, ?)")) {
            statement.setQueryTimeout(timeoutSeconds);
            statement.setString(1, PIPELINE);
            statement.setString(2, topic);
            statement.setString(3, topicId);
            statement.setInt(4, partitions);
            statement.setString(5, contract);
            statement.executeUpdate();
        }
        requireRegistered(connection, timeoutSeconds);
    }

    public void requireRegistered(Connection connection, int timeoutSeconds) throws SQLException {
        requireSameSource(read(connection, timeoutSeconds));
    }

    private static CanonicalSourceBinding read(Connection connection, int timeoutSeconds) throws SQLException {
        if (timeoutSeconds <= 0) throw new IllegalArgumentException("Source binding query timeout must be positive");
        try (PreparedStatement statement = connection.prepareStatement(SELECT_SQL)) {
            statement.setQueryTimeout(timeoutSeconds);
            statement.setString(1, PIPELINE);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return null;
                CanonicalSourceBinding binding = new CanonicalSourceBinding(result.getString(1),
                        result.getString(2), result.getInt(3), result.getString(4));
                if (result.next()) {
                    throw new IllegalStateException("Canonical source registration is ambiguous");
                }
                return binding;
            }
        }
    }
}
