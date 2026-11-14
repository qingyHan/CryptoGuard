package com.crypto.api.serialization;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;

import java.io.IOException;

/** 费用字段只接收可精确表示为 int 的 JSON 数值，避免先截断再通过业务校验。 */
public final class ExactIntegerDeserializer extends StdDeserializer<Integer> {
    private static final long serialVersionUID = 1L;

    public ExactIntegerDeserializer() {
        super(Integer.class);
    }

    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.currentToken().isNumeric()) {
            return (Integer) context.handleUnexpectedToken(Integer.class, parser);
        }
        var value = parser.getDecimalValue();
        try {
            return value.intValueExact();
        } catch (ArithmeticException invalid) {
            return (Integer) context.handleWeirdNumberValue(Integer.class, value, "Expected an exact 32-bit integer");
        }
    }
}
