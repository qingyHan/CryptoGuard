package com.crypto.api.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 配置层级与绑定的回归测试（N-04 / FR-44）。
 *
 * <p>{@code application.yml} 曾把 security、storage、model、notification、scheduler、funding-history
 * 挂在 {@code cognition:} 下，而绑定类读取 {@code crypto.*}，于是 compose 注入的环境变量全部不生效、
 * 运行值退回 Java 默认值，且没有任何报错。这里两类测试：</p>
 * <ul>
 *   <li>环境变量经 yml 占位符真正到达绑定方；</li>
 *   <li>守卫：yml 中 {@code crypto.*}、{@code cognition.*} 的每个叶子键都必须有消费者
 *       （{@code @ConfigurationProperties} 的可绑定属性或 {@code @Value} 引用），否则即为挂错层级或死配置。</li>
 * </ul>
 */
class ApplicationConfigBindingTest {

    private static final Pattern VALUE_REF = Pattern.compile("\\$\\{([A-Za-z0-9._\\-\\[\\]]+)");
    private static final List<Path> SOURCE_ROOTS = List.of(
            Path.of("src", "main", "java"),
            Path.of("..", "crypto-cognition", "src", "main", "java"));

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer());

    @Test
    void environmentVariablesReachTheCryptoBindings() {
        contextRunner
                .withPropertyValues(
                        "FUNDING_HISTORY_ENABLED=true",
                        "SECURITY_TRUSTED_PROXIES=10.1.0.0/16",
                        "ALERT_WEBHOOK_ENABLED=true",
                        "STORAGE_AUTO_CRON=0 30 3 * * *",
                        "MODEL_BUY_THRESHOLD=0.7",
                        "MODEL_FEATURE_PROCESSING_DELAY_MS=45000",
                        "SCHEDULED_JOB_COORDINATOR_MODE=local",
                        "COGNITION_ORDERBOOK_FRESHNESS_MS=4321",
                        "COGNITION_REPORT_MAIL_FROM=reports@example.test")
                .run(context -> {
                    Binder binder = Binder.get(context.getEnvironment());
                    assertThat(binder.bind("crypto.funding-history", FundingRateProperties.class)
                            .get().isEnabled()).isTrue();
                    assertThat(binder.bind("crypto.notification", NotificationProperties.class)
                            .get().getWebhook().isEnabled()).isTrue();
                    assertThat(binder.bind("crypto.storage", StorageGovernanceProperties.class)
                            .get().getAutoCron()).isEqualTo("0 30 3 * * *");
                    assertThat(binder.bind("crypto.model", ModelProperties.class)
                            .get().getSignal().getBuyThreshold()).isEqualTo(0.7);
                    assertThat(binder.bind("crypto.model", ModelProperties.class)
                            .get().getFeatureProcessingDelayMs()).isEqualTo(45000L);
                    assertThat(context.getEnvironment().getProperty("crypto.security.trusted-proxies"))
                            .isEqualTo("10.1.0.0/16");
                    assertThat(context.getEnvironment().getProperty("crypto.scheduler.coordinator.mode"))
                            .isEqualTo("local");
                    assertThat(context.getEnvironment().getProperty("cognition.orderbook.freshness-ms"))
                            .isEqualTo("4321");
                    assertThat(context.getEnvironment().getProperty("cognition.reports.mail-from"))
                            .isEqualTo("reports@example.test");
                });
    }

    @Test
    void everyCryptoAndCognitionKeyInApplicationYamlHasAConsumer() throws Exception {
        Set<String> valueRefs = valueReferences();
        List<String> boundPrefixes = bindablePaths();

        Set<String> orphans = new TreeSet<>();
        for (String yamlFile : List.of("application.yml", "application-cognition.yml")) {
            for (String key : yamlKeys(yamlFile)) {
                if (!key.startsWith("crypto.") && !key.startsWith("cognition.")) {
                    continue;
                }
                String normalized = normalize(key);
                boolean byValue = valueRefs.contains(normalized);
                boolean byBinding = boundPrefixes.stream()
                        .anyMatch(p -> normalized.equals(p) || normalized.startsWith(p + "."));
                if (!byValue && !byBinding) {
                    orphans.add(yamlFile + ": " + key);
                }
            }
        }

        assertThat(orphans)
                .as("这些配置键没有任何 @ConfigurationProperties 属性或 @Value 读取，"
                        + "多半是挂错层级（例如放进了 cognition: 下）或已成为死配置")
                .isEmpty();
    }

    private static List<String> yamlKeys(String resource) throws IOException {
        List<String> keys = new ArrayList<>();
        for (PropertySource<?> source : new YamlPropertySourceLoader().load(resource, new ClassPathResource(resource))) {
            if (source instanceof EnumerablePropertySource<?> enumerable) {
                keys.addAll(List.of(enumerable.getPropertyNames()));
            }
        }
        return keys;
    }

    private static Set<String> valueReferences() throws IOException {
        Set<String> refs = new HashSet<>();
        for (Path root : SOURCE_ROOTS) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    Matcher m = VALUE_REF.matcher(Files.readString(file, StandardCharsets.UTF_8));
                    while (m.find()) {
                        refs.add(normalize(m.group(1)));
                    }
                }
            }
        }
        return refs;
    }

    /** 所有 {@code @ConfigurationProperties} 类可绑定的属性路径（集合与映射视为可接受任意子键）。 */
    private static List<String> bindablePaths() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(ConfigurationProperties.class));
        List<String> paths = new ArrayList<>();
        for (var candidate : scanner.findCandidateComponents("com.crypto")) {
            Class<?> type = Class.forName(candidate.getBeanClassName());
            ConfigurationProperties annotation = type.getAnnotation(ConfigurationProperties.class);
            String prefix = annotation.prefix().isEmpty() ? annotation.value() : annotation.prefix();
            collect(normalize(prefix), type, paths, 0);
        }
        return paths;
    }

    private static void collect(String path, Class<?> type, List<String> out, int depth) {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                    continue;
                }
                String child = path + "." + normalize(field.getName());
                Class<?> ft = field.getType();
                if (isLeaf(ft) || depth > 4) {
                    out.add(child);
                } else {
                    collect(child, ft, out, depth + 1);
                }
            }
        }
    }

    private static boolean isLeaf(Class<?> t) {
        return t.isPrimitive() || t.isEnum() || t.isArray()
                || CharSequence.class.isAssignableFrom(t) || Number.class.isAssignableFrom(t)
                || Boolean.class == t || BigDecimal.class == t || Duration.class == t
                || Collection.class.isAssignableFrom(t) || Map.class.isAssignableFrom(t)
                || t.getName().startsWith("java.");
    }

    /** Spring relaxed binding：忽略大小写、连字符与下划线。 */
    private static String normalize(String key) {
        return key.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT).replaceAll("\\[\\d+]", "");
    }
}
