package com.crypto.flink.config;

import com.crypto.common.entity.KlineData;
import org.apache.kafka.common.Uuid;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CanonicalSourceBindingTest {

    private final CanonicalSourceBinding binding = new CanonicalSourceBinding("dwd-trades",
            Uuid.randomUuid().toString(), 12, KlineData.SCHEMA_ID);

    @Test
    void retainedBindingRejectsTopicRecreationRepartitioningAndContractChanges() throws Exception {
        try (var connection = registered(binding)) {
            binding.register(connection, 7);
            verify(connection, never()).createStatement();
            assertThrows(IllegalStateException.class, () -> new CanonicalSourceBinding(binding.topic(),
                    binding.topicId(), 24, binding.contract()).register(connection, 7));
            assertThrows(IllegalStateException.class, () -> new CanonicalSourceBinding(binding.topic(),
                    Uuid.randomUuid().toString(), 12, binding.contract()).register(connection, 7));
            assertThrows(IllegalStateException.class, () -> new CanonicalSourceBinding(binding.topic(),
                    binding.topicId(), 12, "another-contract").register(connection, 7));
        }
    }

    @Test
    void unboundRetainedDataCannotBeAdoptedAsANewNamespace() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement read = mock(PreparedStatement.class);
        when(connection.prepareStatement(CanonicalSourceBinding.SELECT_SQL)).thenReturn(read);
        ResultSet none = mock(ResultSet.class);
        when(read.executeQuery()).thenReturn(none);
        Statement inspect = mock(Statement.class);
        when(connection.createStatement()).thenReturn(inspect);
        ResultSet present = mock(ResultSet.class);
        when(inspect.executeQuery(CanonicalSourceBinding.NONEMPTY_DATA_SQL)).thenReturn(present);
        when(present.next()).thenReturn(true);
        when(present.getLong(1)).thenReturn(1L);
        assertThrows(IllegalStateException.class, () -> binding.register(connection, 7));
        verify(connection, times(1)).prepareStatement(anyString());
        verify(inspect).setQueryTimeout(7);
    }

    @Test
    void emptyDataCanBeRegisteredOnlyAfterTheInsertedBindingIsReadBack() throws Exception {
        Connection connection = registered(binding);
        PreparedStatement read = connection.prepareStatement(CanonicalSourceBinding.SELECT_SQL);
        ResultSet none = mock(ResultSet.class);
        ResultSet saved = read.executeQuery();
        when(read.executeQuery()).thenReturn(none, saved);
        Statement inspect = mock(Statement.class);
        ResultSet empty = mock(ResultSet.class);
        when(connection.createStatement()).thenReturn(inspect);
        when(inspect.executeQuery(CanonicalSourceBinding.NONEMPTY_DATA_SQL)).thenReturn(empty);
        when(empty.next()).thenReturn(true, false);
        when(empty.getLong(1)).thenReturn(0L);
        PreparedStatement insert = mock(PreparedStatement.class);
        when(connection.prepareStatement(startsWith("INSERT INTO"))).thenReturn(insert);
        binding.register(connection, 7);
        verify(insert).setString(3, binding.topicId());
        verify(insert).executeUpdate();
        verify(read, times(3)).executeQuery();
    }

    @Test
    void missingOrAmbiguousRegistrationIsAnError() throws Exception {
        Connection connection = registered(binding);
        PreparedStatement statement = connection.prepareStatement(CanonicalSourceBinding.SELECT_SQL);
        ResultSet result = statement.executeQuery();
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> binding.requireRegistered(connection, 7));
        when(result.next()).thenReturn(true);
        assertThrows(IllegalStateException.class, () -> binding.requireRegistered(connection, 7));
        assertThrows(IllegalArgumentException.class, () -> binding.requireRegistered(connection, 0));
    }

    private static Connection registered(CanonicalSourceBinding binding) throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(connection.prepareStatement(CanonicalSourceBinding.SELECT_SQL)).thenReturn(statement);
        when(statement.executeQuery()).thenAnswer(invocation -> {
            ResultSet row = mock(ResultSet.class);
            when(row.next()).thenReturn(true, false);
            when(row.getString(1)).thenReturn(binding.topic());
            when(row.getString(2)).thenReturn(binding.topicId());
            when(row.getInt(3)).thenReturn(binding.partitions());
            when(row.getString(4)).thenReturn(binding.contract());
            return row;
        });
        return connection;
    }
}
