package com.crypto.api.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 守卫测试 —— 防止 /api/v1、/api/v2 等版本化路径回流。
 * <p>
 * 项目已彻底去除接口版本号前缀，统一为无版本的 /api/{resource} 风格。本测试扫描
 * api-service 主源码，一旦发现带引号的版本化路由字面量（如 {@code "/api/v2/...")}）即失败，
 * 把"不要再出现 v1/v2"固化为可执行的约束，而不只是约定。
 * </p>
 */
class NoVersionedApiPathsTest {

    /** 仅匹配字符串字面量里的版本化路径，避免误伤注释中的说明性文字。 */
    private static final Pattern VERSIONED_LITERAL = Pattern.compile("\"/api/v[0-9]+/");

    @Test
    void mainSourcesMustNotContainVersionedApiPathLiterals() throws IOException {
        Path root = Path.of("src", "main", "java");
        List<String> offenders = new ArrayList<>();

        try (Stream<Path> files = Files.walk(root)) {
            files.filter(p -> p.toString().endsWith(".java"))
                    .forEach(p -> {
                        try {
                            if (VERSIONED_LITERAL.matcher(Files.readString(p)).find()) {
                                offenders.add(root.relativize(p).toString());
                            }
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
        }

        assertTrue(offenders.isEmpty(),
                "发现版本化 API 路径字面量（应统一为无版本 /api/{resource}）: " + offenders);
    }
}
