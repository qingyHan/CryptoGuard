package com.crypto.api.support;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * N-17：ResultSet#getTimestamp 按 JVM 默认时区解释库里的 UTC 时间，非 UTC 的 JVM 上读出的时间整体偏移
 * （FR-01 已在两处修过）。时间列一律经 {@link JdbcTimes} 以 LocalDateTime 读取。
 */
@DisplayName("不按 JVM 时区读库中时间（N-17）")
class NoJdbcTimestampReadsTest {

    @Test
    void sourcesDoNotReadTimesThroughGetTimestamp() throws IOException {
        Path root = Path.of("src", "main", "java");
        List<String> offenders;
        try (Stream<Path> files = Files.walk(root)) {
            offenders = files.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> {
                        try {
                            return Files.readString(path).contains("rs.getTimestamp(");
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .map(path -> root.relativize(path).toString())
                    .toList();
        }
        assertThat(offenders).as("这些文件仍用 rs.getTimestamp 读取时间").isEmpty();
    }
}
