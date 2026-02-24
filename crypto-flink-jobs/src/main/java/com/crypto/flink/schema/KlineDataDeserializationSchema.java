package com.crypto.flink.schema;

import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.serialization.DeserializationSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * K线数据反序列化Schema
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class KlineDataDeserializationSchema implements DeserializationSchema<KlineData> {

    private static final long serialVersionUID = 1L;
    private static final int MAX_LOGGED_PAYLOAD = 128;

    @Override
    public KlineData deserialize(byte[] message) throws IOException {
        if (message == null || message.length == 0) {
            return null;
        }

        String payload = new String(message, StandardCharsets.UTF_8).trim();
        if (payload.isEmpty()) {
            return null;
        }

        if (payload.charAt(0) != '{') {
            if (log.isDebugEnabled()) {
                log.debug("Skip non-json kline payload: {}", abbreviate(payload));
            }
            return null;
        }

        try {
            return JsonUtil.getObjectMapper().readValue(payload, KlineData.class);
        } catch (Exception ex) {
            if (log.isDebugEnabled()) {
                log.debug("Skip malformed kline payload: {}", abbreviate(payload));
            }
            return null;
        }
    }

    @Override
    public boolean isEndOfStream(KlineData nextElement) {
        return false;
    }

    @Override
    public TypeInformation<KlineData> getProducedType() {
        return TypeInformation.of(KlineData.class);
    }

    private String abbreviate(String payload) {
        if (payload == null) {
            return "";
        }
        if (payload.length() <= MAX_LOGGED_PAYLOAD) {
            return payload;
        }
        return payload.substring(0, MAX_LOGGED_PAYLOAD) + "...";
    }
}
