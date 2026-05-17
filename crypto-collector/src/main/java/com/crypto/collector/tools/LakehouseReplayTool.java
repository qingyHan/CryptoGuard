package com.crypto.collector.tools;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Lakehouse 回放工具（从ODS文件回放到Kafka）
 *
 * [L-A1] CLI 入口；System.out.println 是预期行为，详见 ReplayValidationTool 的说明。
 */
public class LakehouseReplayTool {

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.out.println("Usage: java LakehouseReplayTool <filePath> <bootstrapServers> <topic> [throttleMs]");
            return;
        }

        String filePath = args[0];
        String bootstrap = args[1];
        String topic = args[2];
        long throttleMs = args.length >= 4 ? Long.parseLong(args[3]) : 0L;

        Properties props = new Properties();
        props.put("bootstrap.servers", bootstrap);
        props.put("key.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        props.put("value.serializer", "org.apache.kafka.common.serialization.StringSerializer");
        props.put("acks", "all");
        props.put("retries", "3");

        KafkaProducer<String, String> producer = new KafkaProducer<>(props);

        try (BufferedReader reader = Files.newBufferedReader(Path.of(filePath), StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                producer.send(new ProducerRecord<>(topic, line));
                if (throttleMs > 0) {
                    Thread.sleep(throttleMs);
                }
            }
        } finally {
            producer.flush();
            producer.close();
        }
    }
}
