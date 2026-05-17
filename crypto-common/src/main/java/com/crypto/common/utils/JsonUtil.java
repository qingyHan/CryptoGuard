package com.crypto.common.utils;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * JSON处理工具类
 * <p>
 * 基于 Jackson 封装，提供线程安全的单例 {@link ObjectMapper}。
 * 默认配置了对 Java 8 时间类型的支持及容错策略。
 * </p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public final class JsonUtil {
    // ObjectMapper单例，线程安全
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    // 静态代码块，初始化ObjectMapper
    // [H-X1] 配置必须与 crypto-api-service/application.yml 的 spring.jackson 段保持一致：
    //   - default-property-inclusion: non_null
    //   - write-bigdecimal-as-plain: true（强制 BigDecimal 平铺，避免科学计数法）
    //   - time-zone: UTC
    //   - write-dates-as-timestamps: false
    // 否则同一 TradeEvent/AlertRecord 经 API 与 JsonUtil 序列化结果不一致。
    static {
        // 注册Java 8时间模块（支持 LocalDateTime 等新时间类）
        OBJECT_MAPPER.registerModule(new JavaTimeModule());

        // 时区与 Spring 配置一致
        OBJECT_MAPPER.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));

        // 序列化：与 Spring 配置一致
        OBJECT_MAPPER.setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL);
        OBJECT_MAPPER.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        OBJECT_MAPPER.disable(SerializationFeature.FAIL_ON_EMPTY_BEANS);
        OBJECT_MAPPER.enable(com.fasterxml.jackson.core.JsonGenerator.Feature.WRITE_BIGDECIMAL_AS_PLAIN);

        // 反序列化
        OBJECT_MAPPER.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        OBJECT_MAPPER.enable(DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT);
    }

    private JsonUtil() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * 对象转JSON字符串
     *
     * @param obj 对象
     * @return JSON字符串,失败返回null
     */
    public static String toJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return OBJECT_MAPPER.writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.error("Object to JSON failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * 对象转格式化的JSON字符串
     *
     * @param obj 对象
     * @return 格式化的JSON字符串
     */
    public static String toPrettyJson(Object obj) {
        if (obj == null) {
            return null;
        }
        try {
            return OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(obj);
        } catch (JsonProcessingException e) {
            log.error("Object to pretty JSON failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * JSON字符串转对象
     *
     * @param json  JSON字符串
     * @param clazz 目标类
     * @param <T>   泛型类型
     * @return 对象,失败返回null
     */
    public static <T> T fromJson(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            log.error("JSON to Object failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * [M-X1] 严格版反序列化：失败抛 {@link IllegalArgumentException}，让调用方显式处理。
     * 用于"必须有合法 JSON"的关键路径，避免 fromJson 静默返回 null 引发下游 NPE。
     */
    public static <T> T fromJsonOrThrow(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("JSON payload is null or empty (target=" + clazz.getName() + ")");
        }
        try {
            return OBJECT_MAPPER.readValue(json, clazz);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(
                    "Failed to deserialize JSON to " + clazz.getName() + ": " + e.getOriginalMessage(), e);
        }
    }

    public static <T> T fromJsonOrThrow(String json, TypeReference<T> typeRef) {
        if (json == null || json.isEmpty()) {
            throw new IllegalArgumentException("JSON payload is null or empty (type=" + typeRef.getType() + ")");
        }
        try {
            return OBJECT_MAPPER.readValue(json, typeRef);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(
                    "Failed to deserialize JSON to " + typeRef.getType() + ": " + e.getOriginalMessage(), e);
        }
    }

    /**
     * JSON字符串转复杂对象(泛型)
     *
     * @param json         JSON字符串
     * @param valueTypeRef 类型引用
     * @param <T>          泛型类型
     * @return 对象,失败返回null
     */
    public static <T> T fromJson(String json, TypeReference<T> valueTypeRef) {
        if (json == null || json.isEmpty()) {
            return null;
        }
        try {
            return OBJECT_MAPPER.readValue(json, valueTypeRef);
        } catch (JsonProcessingException e) {
            log.error("JSON to Object failed: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * JSON字符串转List
     *
     * @param json  JSON字符串
     * @param clazz 元素类型
     * @param <T>   泛型类型
     * @return List对象,失败返回空列表
     */
    public static <T> List<T> fromJsonToList(String json, Class<T> clazz) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return OBJECT_MAPPER.readValue(json,
                    OBJECT_MAPPER.getTypeFactory().constructCollectionType(List.class, clazz));
        } catch (JsonProcessingException e) {
            log.error("JSON to List failed: {}", e.getMessage(), e);
            return Collections.emptyList();
        }
    }

    /**
     * JSON字符串转Map
     *
     * @param json JSON字符串
     * @return Map对象,失败返回空Map
     */
    public static Map<String, Object> fromJsonToMap(String json) {
        if (json == null || json.isEmpty()) {
            return Collections.emptyMap();
        }
        try {
            return OBJECT_MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {
            });
        } catch (JsonProcessingException e) {
            log.error("JSON to Map failed: {}", e.getMessage(), e);
            return Collections.emptyMap();
        }
    }

    /**
     * 对象转目标对象(通过JSON中转)
     *
     * @param obj   源对象
     * @param clazz 目标类
     * @param <T>   泛型类型
     * @return 目标对象
     */
    public static <T> T convert(Object obj, Class<T> clazz) {
        if (obj == null) {
            return null;
        }
        return OBJECT_MAPPER.convertValue(obj, clazz);
    }

    /**
     * 获取ObjectMapper实例的不可变副本（仅在确实需要直接访问时使用，优先用 toJson/fromJson）。
     *
     * <p>[M-X5] 已弃用：每次 copy() 都有不小开销（克隆所有 module/config），
     * 且调用方一旦修改副本仍会让人误以为是单例，造成隐性配置漂移。
     * 推荐改用更小切面 API：{@link #getReader(Class)} / {@link #getWriter()}。</p>
     */
    @Deprecated(since = "2026-05-17")
    public static ObjectMapper getObjectMapper() {
        return OBJECT_MAPPER.copy();
    }

    /** [M-X5] 返回针对指定类型的 ObjectReader（不可变，可安全共享）。 */
    public static <T> com.fasterxml.jackson.databind.ObjectReader getReader(Class<T> clazz) {
        return OBJECT_MAPPER.readerFor(clazz);
    }

    /** [M-X5] 返回不可变 ObjectWriter。 */
    public static com.fasterxml.jackson.databind.ObjectWriter getWriter() {
        return OBJECT_MAPPER.writer();
    }
}
