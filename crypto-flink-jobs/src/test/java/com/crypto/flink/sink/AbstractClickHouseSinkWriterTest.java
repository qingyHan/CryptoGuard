package com.crypto.flink.sink;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AbstractClickHouseSinkWriterTest {

    @Test
    void closeShouldReleaseJdbcResourcesEvenWhenFinalFlushFails() throws Exception {
        FailingFlushWriter writer = new FailingFlushWriter();
        PreparedStatement statement = mock(PreparedStatement.class);
        Connection connection = mock(Connection.class);
        setField(writer, "stmt", statement);
        setField(writer, "connection", connection);

        assertThrows(IOException.class, writer::close);

        verify(statement).close();
        verify(connection).close();
    }

    @Test
    void secondaryProjectionFailureShouldPropagateWithoutClearingBuffer() throws Exception {
        FailingSecondaryWriter writer = new FailingSecondaryWriter();
        PreparedStatement statement = mock(PreparedStatement.class);
        Connection connection = mock(Connection.class);
        when(connection.isClosed()).thenReturn(false);
        setField(writer, "stmt", statement);
        setField(writer, "connection", connection);

        assertThrows(IllegalStateException.class, () -> writer.write("payload", null));

        verify(statement).executeBatch();
        assertEquals(1, ((java.util.List<?>) getField(writer, "buffer")).size());
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = AbstractClickHouseSinkWriter.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = AbstractClickHouseSinkWriter.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static final class FailingFlushWriter extends AbstractClickHouseSinkWriter<String> {

        private FailingFlushWriter() {
            super("jdbc:clickhouse://unused", "unused", 1);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO unused VALUES (?)";
        }

        @Override
        protected void bindRow(PreparedStatement statement, String value) {
            // 本测试只验证 close 的失败清理路径。
        }

        @Override
        protected void flush() throws IOException {
            throw new IOException("simulated final flush failure");
        }
    }

    private static final class FailingSecondaryWriter extends AbstractClickHouseSinkWriter<String> {

        private FailingSecondaryWriter() {
            super("jdbc:clickhouse://unused", "unused", 1);
        }

        @Override
        protected String getInsertSql() {
            return "INSERT INTO unused VALUES (?)";
        }

        @Override
        protected void bindRow(PreparedStatement statement, String value) throws java.sql.SQLException {
            statement.setString(1, value);
        }

        @Override
        protected void writeSecondaryProjection(java.sql.Connection connection, java.util.List<String> committedRows) {
            throw new IllegalStateException("simulated projection failure");
        }
    }
}
