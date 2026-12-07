package com.crypto.common.control;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.type.LogicalType;

/** 持久化 DQ 控制记录的严格合同，不将缺失字段或类型转换成默认控制。 */
public final class DqControlStateJson {
    private static final ObjectMapper MAPPER = JsonMapper.builder()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .withCoercionConfig(LogicalType.Textual, config -> config
                    .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                    .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail))
            .build();

    private DqControlStateJson() {}

    public static <T> T read(String json, Class<T> type) {
        if (json == null || json.isBlank() || !type.isRecord()) {
            throw invalidState();
        }
        try {
            T value = MAPPER.readValue(json, type);
            if (value == null) throw invalidState();
            return value;
        } catch (JsonProcessingException exception) {
            // 解析异常可能携带操作人、原因和原始载荷，不向调用链附带该异常。
            throw invalidState();
        }
    }

    public static String write(Object state) {
        if (state == null) throw invalidState();
        try {
            return MAPPER.writeValueAsString(state);
        } catch (JsonProcessingException exception) {
            throw invalidState();
        }
    }

    private static IllegalArgumentException invalidState() {
        return new IllegalArgumentException("Invalid DQ control state");
    }
}
