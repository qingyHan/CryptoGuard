package com.crypto.common.lineage;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import java.io.IOException;

/** 来源修订以十进制标识跨越 JSON 边界，避免数值精度损失。 */
public final class SourceRevision {

    private static final String INVALID_REVISION = "Source revision must be a positive decimal identifier";
    private static final int MAX_DECIMAL_LENGTH = Long.toString(Long.MAX_VALUE).length();

    private SourceRevision() {
    }

    public static long requirePositive(Long revision) {
        if (revision == null || revision <= 0) {
            throw new IllegalArgumentException(INVALID_REVISION);
        }
        return revision;
    }

    /** 重放保持相同位移；主题身份和分区路由须另行绑定。 */
    public static long fromKafkaOffset(long offset) {
        if (offset < 0 || offset == Long.MAX_VALUE) {
            throw new IllegalArgumentException("Kafka offset exceeds the source revision range");
        }
        return offset + 1;
    }

    public static long parse(String value) {
        if (value == null || value.isEmpty() || value.length() > MAX_DECIMAL_LENGTH
                || value.charAt(0) < '1' || value.charAt(0) > '9') {
            throw new IllegalArgumentException(INVALID_REVISION);
        }
        for (int index = 1; index < value.length(); index++) {
            char digit = value.charAt(index);
            if (digit < '0' || digit > '9') {
                throw new IllegalArgumentException(INVALID_REVISION);
            }
        }
        try {
            return requirePositive(Long.parseLong(value));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException(INVALID_REVISION);
        }
    }

    /** 拒绝数值 JSON token，防止舍入或类型强制转换改变来源身份。 */
    public static final class Deserializer extends StdDeserializer<Long> {
        private static final long serialVersionUID = 1L;

        public Deserializer() {
            super(Long.class);
        }

        @Override
        public Long deserialize(JsonParser parser, DeserializationContext context) throws IOException {
            if (!parser.hasToken(JsonToken.VALUE_STRING)) {
                throw JsonMappingException.from(parser, INVALID_REVISION);
            }
            try {
                return parse(parser.getText());
            } catch (IllegalArgumentException failure) {
                throw JsonMappingException.from(parser, INVALID_REVISION);
            }
        }

        @Override
        public Long getNullValue(DeserializationContext context) throws JsonMappingException {
            return context.reportInputMismatch(Long.class, INVALID_REVISION);
        }
    }
}
