package com.crypto.flink.schema;

import com.crypto.common.entity.DepthEvent;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.serialization.DeserializationSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Kafka 盘口深度事件反序列化协议。 */
@Slf4j
public class DepthEventDeserializationSchema implements DeserializationSchema<DepthEvent> {

    private static final long serialVersionUID = 1L;
    private static final int MAX_LOGGED_PAYLOAD = 128;

    @Override
    public DepthEvent deserialize(byte[] message) throws IOException {
        if (message == null || message.length == 0) {
            return null;
        }
        String payload = new String(message, StandardCharsets.UTF_8).trim();
        if (payload.isEmpty() || payload.charAt(0) != '{') {
            return null;
        }
        try {
            return JsonUtil.fromJson(payload, DepthEvent.class);
        } catch (Exception ex) {
            log.warn("跳过无法解析的盘口深度消息: payload={}", abbreviate(payload));
            return null;
        }
    }

    @Override
    public boolean isEndOfStream(DepthEvent nextElement) {
        return false;
    }

    @Override
    public TypeInformation<DepthEvent> getProducedType() {
        return TypeInformation.of(DepthEvent.class);
    }

    private String abbreviate(String payload) {
        return payload.length() <= MAX_LOGGED_PAYLOAD
                ? payload
                : payload.substring(0, MAX_LOGGED_PAYLOAD) + "...";
    }
}
