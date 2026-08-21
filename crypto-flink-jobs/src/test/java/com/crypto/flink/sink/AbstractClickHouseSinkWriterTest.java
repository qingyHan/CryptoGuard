package com.crypto.flink.sink;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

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

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = AbstractClickHouseSinkWriter.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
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
}
