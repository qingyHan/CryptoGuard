package com.crypto.common.utils;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

/**
 * TimeSyncValidator 单元测试
 *
 * @author Qingyang Han
 * @since 3.0.0
 */
public class TimeSyncValidatorTest {

    @Test
    public void testTimestampConversion() {
        long originalMillis = System.currentTimeMillis();
        byte[] buffer = new byte[48];
        
        // 写入时间戳
        TimeSyncValidator.writeTimestamp(buffer, 40, originalMillis);
        
        // 读取并比对
        long decodedMillis = TimeSyncValidator.readTimestamp(buffer, 40);
        
        // 允许 +-1ms 的转换误差 (由于分数的精度计算)
        assertTrue(Math.abs(originalMillis - decodedMillis) <= 1, 
                "时间戳转换误差大于 1ms: original=" + originalMillis + ", decoded=" + decodedMillis);
    }

    @Test
    public void testInvalidTimestamp() {
        byte[] buffer = new byte[48]; // 全为 0
        long decoded = TimeSyncValidator.readTimestamp(buffer, 24);
        assertEquals(0L, decoded, "未初始化的时间戳应该被解析为 0");
    }

    @Test
    public void testSyncFallbackAndGracefulFailure() {
        // 使用一个完全不可达的本地域名，测试超时与优雅失败/fallback 逻辑
        boolean result = TimeSyncValidator.sync(Collections.singletonList("invalid-ntp-server.crypto-test-domain.local"));
        assertFalse(result, "对不可用的服务器进行同步应该返回 false，而不是抛出异常");
        
        // 默认情况下如果同步失败，isClockAligned 也应保持宽松 (或者使用上一次的对齐状态)
        assertNotNull(TimeSyncValidator.getOffset());
    }

    @Test
    public void testCurrentTimeMillisCorrectness() {
        long systemTime = System.currentTimeMillis();
        long ntpTime = TimeSyncValidator.getCurrentTimeMillis();
        
        // 默认偏移为 0 时，或者在正常运行时，两者应该非常接近
        long diff = Math.abs(ntpTime - systemTime);
        assertTrue(diff < 2000, "NTP 调整的时间与本地时间偏差不应在测试环境下过大");
    }
}
