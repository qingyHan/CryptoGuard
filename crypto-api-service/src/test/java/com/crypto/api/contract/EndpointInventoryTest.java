package com.crypto.api.contract;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FR-32：控制器端点清单。前端 {@code scripts/contracts/check-endpoints.ts} 读这份清单，确认它声明的每个端点
 * 后端都有；清单由本测试从控制器注解算出，与提交的文件不一致即失败。端点有增删时以
 * {@code UPDATE_ENDPOINT_INVENTORY=true} 运行本测试重新生成。
 */
@DisplayName("控制器端点清单（FR-32）")
class EndpointInventoryTest {

    static final Path INVENTORY = Path.of("..", "crypto-frontend", "contracts", "backend-endpoints.json")
            .toAbsolutePath().normalize();
    private static final String API_PREFIX = "/api";

    /** 全部 /api 端点，形如「GET /alerts/{}」：路径相对 /api、路径参数一律写作 {}，与前端声明同一写法。 */
    static TreeSet<String> scan() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Controller.class));
        TreeSet<String> endpoints = new TreeSet<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("com.crypto")) {
            Class<?> type = Class.forName(definition.getBeanClassName());
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(type, RequestMapping.class);
            String[] prefixes = base == null || base.path().length == 0 ? new String[] {""} : base.path();
            for (Method method : type.getMethods()) {
                RequestMapping mapping = AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class);
                if (mapping == null) {
                    continue;
                }
                String[] paths = mapping.path().length == 0 ? new String[] {""} : mapping.path();
                List<String> verbs = new ArrayList<>();
                for (RequestMethod verb : mapping.method()) {
                    verbs.add(verb.name());
                }
                if (verbs.isEmpty()) {
                    verbs.add("ANY");
                }
                for (String prefix : prefixes) {
                    for (String path : paths) {
                        String full = normalise(prefix + "/" + path);
                        if (!full.equals(API_PREFIX) && !full.startsWith(API_PREFIX + "/")) {
                            continue;
                        }
                        String relative = full.substring(API_PREFIX.length());
                        for (String verb : verbs) {
                            endpoints.add(verb + " " + (relative.isEmpty() ? "/" : relative));
                        }
                    }
                }
            }
        }
        return endpoints;
    }

    private static String normalise(String path) {
        String collapsed = path.replaceAll("/+", "/").replaceAll("\\{[^}]*}", "{}");
        return collapsed.length() > 1 && collapsed.endsWith("/")
                ? collapsed.substring(0, collapsed.length() - 1)
                : collapsed;
    }

    /** 两空格缩进、一行一个端点：与前端 Prettier 的 JSON 格式一致，format:check 不必另行处理。 */
    private static String render(TreeSet<String> endpoints) throws Exception {
        ObjectMapper json = new ObjectMapper();
        StringBuilder out = new StringBuilder("{\n");
        out.append("  \"description\": ").append(json.writeValueAsString(
                "Every /api endpoint of crypto-api-service, read from its controller annotations by "
                        + "EndpointInventoryTest (paths relative to /api, path parameters as {}). Regenerate with "
                        + "UPDATE_ENDPOINT_INVENTORY=true when endpoints change.")).append(",\n");
        out.append("  \"count\": ").append(endpoints.size()).append(",\n");
        out.append("  \"endpoints\": [\n");
        int index = 0;
        for (String endpoint : endpoints) {
            int space = endpoint.indexOf(' ');
            out.append("    { \"method\": ").append(json.writeValueAsString(endpoint.substring(0, space)))
                    .append(", \"path\": ").append(json.writeValueAsString(endpoint.substring(space + 1))).append(" }")
                    .append(++index < endpoints.size() ? ",\n" : "\n");
        }
        return out.append("  ]\n}\n").toString();
    }

    @Test
    @DisplayName("提交的清单与控制器一致")
    void inventoryMatchesTheControllers() throws Exception {
        String expected = render(scan());
        if ("true".equals(System.getenv("UPDATE_ENDPOINT_INVENTORY"))) {
            Files.writeString(INVENTORY, expected, StandardCharsets.UTF_8);
        }
        assertThat(Files.exists(INVENTORY)).as("清单不存在：以 UPDATE_ENDPOINT_INVENTORY=true 运行本测试生成").isTrue();
        assertThat(Files.readString(INVENTORY, StandardCharsets.UTF_8).replace("\r\n", "\n"))
                .as("控制器端点有变化：以 UPDATE_ENDPOINT_INVENTORY=true 运行本测试重新生成 %s", INVENTORY)
                .isEqualTo(expected);
    }

    @Test
    @DisplayName("清单按前端的写法：相对 /api、路径参数为 {}")
    void inventoryIsWrittenTheWayTheFrontendDeclaresEndpoints() throws Exception {
        TreeSet<String> endpoints = scan();
        assertThat(endpoints).contains("PUT /alerts/batch-resolve", "GET /backtests/runs/{}/tags",
                "POST /auth/logout-all", "GET /market/price");
        assertThat(endpoints).noneMatch(endpoint -> endpoint.contains(" /api/") || endpoint.matches(".*\\{[^}]+}.*"));
    }
}
