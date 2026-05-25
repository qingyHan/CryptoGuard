package com.crypto.flink.schema;

import com.crypto.common.entity.DqRejectedTradeEvent;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.flink.api.common.serialization.DeserializationSchema;
import org.apache.flink.api.common.typeinfo.TypeInformation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 隔离数据质量被拒事件反序列化 Schema
 * <p>用于从 Kafka 的 crypto-trades-dq-quarantine 话题中反序列化隔离的交易事件</p>
 *
 * @author Qingyang Han
 * @since 1.0.0
 */
@Slf4j
public class DqRejectedTradeEventDeserializationSchema implements DeserializationSchema<DqRejectedTradeEvent> {

    private static final long serialVersionUID = 1L;
    private static final int MAX_LOGGED_PAYLOAD = 128;

    @Override
    public DqRejectedTradeEvent deserialize(byte[] message) throws IOException {
        if (message == null || message.length == 0) {
            return null;
        }

        String payload = new String(message, StandardCharsets.UTF_8).trim();
        if (payload.isEmpty()) {
            return null;
        }

        if (payload.charAt(0) != '{') {
            if (log.isDebugEnabled()) {
                log.debug("跳过非 JSON 隔离交易数据负载: {}", abbreviate(payload));
            }
            return null;
        }

        try {
            return JsonUtil.fromJson(payload, DqRejectedTradeEvent.class);
        } catch (Exception ex) {
            log.warn("跳过格式损坏的隔离交易数据负载: {}, 异常: {}", abbreviate(payload), ex.getMessage());
            return null;
        }
    }

    @Override
    public boolean isEndOfStream(DqRejectedTradeEvent nextElement) {
        return false;
    }

    @Override
    public TypeInformation<DqRejectedTradeEvent> getProducedType() {
        return TypeInformation.of(DqRejectedTradeEvent.class);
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
