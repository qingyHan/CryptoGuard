package com.crypto.flink.schema;

import com.crypto.common.entity.KafkaDecodeFailure;
import org.apache.flink.api.common.eventtime.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class KafkaDecodedSourceTest {
    @Test
    @SuppressWarnings("unchecked")
    void onlySuccessfulRecordsAdvancePartitionWatermarks() {
        WatermarkStrategy<String> strategy = mock(WatermarkStrategy.class);
        WatermarkGenerator<String> generator = mock(WatermarkGenerator.class);
        when(strategy.createWatermarkGenerator(any())).thenReturn(generator);
        when(strategy.createTimestampAssigner(any())).thenReturn((event, timestamp) -> 123L);
        var wrapped = new KafkaDecodedSource.DecodedWatermarks<>(strategy);
        var assigner = wrapped.createTimestampAssigner(mock(TimestampAssignerSupplier.Context.class));
        var watermarks = wrapped.createWatermarkGenerator(mock(WatermarkGeneratorSupplier.Context.class));
        var output = mock(WatermarkOutput.class);
        var bad = DecodedKafkaRecord.<String>failure(KafkaDecodeFailure.builder().build());
        var good = DecodedKafkaRecord.success("valid");

        assertEquals(Long.MIN_VALUE, assigner.extractTimestamp(bad, 999L));
        watermarks.onEvent(bad, 999L, output);
        verifyNoInteractions(generator);
        assertEquals(123L, assigner.extractTimestamp(good, 999L));
        watermarks.onEvent(good, 123L, output);
        watermarks.onPeriodicEmit(output);
        verify(generator).onEvent("valid", 123L, output);
        verify(generator).onPeriodicEmit(output);
        verifyNoMoreInteractions(generator);
    }
}
