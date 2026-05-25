package com.crypto.common.utils;

import lombok.extern.slf4j.Slf4j;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;

/**
 * 高精度 NTP 时钟同步验证器 (RFC 2030 SNTP 实现)
 * <p>
 * 提供与物理/网络时钟源进行标准时钟同步的功能，防止流数据采集及分析由于系统时钟偏离而产生异常。
 * 偏离阈值默认 50 毫秒 (50ms)。
 * </p>
 *
 * @author Qingyang Han
 * @since 3.0.0
 */
@Slf4j
public class TimeSyncValidator {

    private static final int NTP_PORT = 123;
    private static final int NTP_PACKET_SIZE = 48;
    private static final int SOCKET_TIMEOUT_MS = 2000;

    // NTP Epoch: 1900-01-01, Unix Epoch: 1970-01-01. Offset is 2208988800 seconds.
    private static final long NTP_UNIX_OFFSET_SECONDS = 2208988800L;

    /** 默认时钟源列表 */
    private static final List<String> DEFAULT_SERVERS = Arrays.asList(
            "pool.ntp.org",
            "time.apple.com",
            "time.windows.com",
            "time.google.com"
    );

    /** 触发告警的时钟偏移阈值 (毫秒) */
    private static final long OFFSET_THRESHOLD_MS = 50L;

    /** 缓存的时钟偏移 (毫秒)，volatile 保证多线程可见性 */
    private static volatile long currentOffsetMs = 0L;
    private static volatile long lastSyncTimeMs = 0L;
    private static volatile boolean lastSyncSuccessful = false;

    /**
     * 执行时钟同步，依次尝试多个 NTP 时钟源。
     *
     * @return 同步是否成功
     */
    public static synchronized boolean sync() {
        return sync(DEFAULT_SERVERS);
    }

    /**
     * 使用指定的 NTP 服务器列表执行时钟同步。
     *
     * @param servers NTP 服务器列表
     * @return 同步是否成功
     */
    public static synchronized boolean sync(List<String> servers) {
        long t3;
        for (String server : servers) {
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setSoTimeout(SOCKET_TIMEOUT_MS);
                InetAddress address = InetAddress.getByName(server);

                byte[] buffer = new byte[NTP_PACKET_SIZE];
                // Mode = 3 (Client), Version = 4
                buffer[0] = 0x23; 

                // 写入 T0 (Originate Timestamp / Local Transmit Timestamp)
                long t0 = System.currentTimeMillis();
                writeTimestamp(buffer, 40, t0);

                DatagramPacket packet = new DatagramPacket(buffer, buffer.length, address, NTP_PORT);
                socket.send(packet);

                DatagramPacket response = new DatagramPacket(buffer, buffer.length);
                socket.receive(response);
                t3 = System.currentTimeMillis();

                // 解析时间戳
                long parsedT0 = readTimestamp(buffer, 24); // Originate (来自我们发送的 T0)
                long t1 = readTimestamp(buffer, 32);       // Receive (服务器接收时间)
                long t2 = readTimestamp(buffer, 40);       // Transmit (服务器发送时间)

                // 容错：如果解析出来的 parsedT0 为 0，使用我们本地记录的 t0
                long baseT0 = parsedT0 > 0 ? parsedT0 : t0;

                // 依据 RFC 2030 计算时钟偏移与往返延迟
                // Offset = ((T1 - T0) + (T2 - T3)) / 2
                long offset = ((t1 - baseT0) + (t2 - t3)) / 2;
                long delay = (t3 - baseT0) - (t2 - t1);

                currentOffsetMs = offset;
                lastSyncTimeMs = System.currentTimeMillis();
                lastSyncSuccessful = true;

                log.info("NTP 时钟同步成功! 服务器: {}, 往返时延: {} ms, 本地时钟偏移: {} ms", server, delay, offset);

                // 检查是否超出阈值
                if (Math.abs(offset) > OFFSET_THRESHOLD_MS) {
                    log.error("🔴 [CRITICAL_TIME_SKEW] 本地系统时钟偏离标准时钟源已达 {} ms，超出最大安全允许阈值（{} ms）！系统时间不准确，可能会干扰分布式数据收集时序！", 
                            offset, OFFSET_THRESHOLD_MS);
                }

                return true;
            } catch (Exception e) {
                log.warn("NTP 尝试与服务器同步失败: {}, 错误: {}", server, e.getMessage());
            }
        }

        lastSyncSuccessful = false;
        log.error("🔴 [NTP_SYNC_FAILED] 全部的 NTP 时钟源同步尝试均已失败！当前系统仅依靠本地时钟，偏移预警可能失准。");
        return false;
    }

    /**
     * 获取考虑了 NTP 偏移后的当前绝对时间戳（毫秒）
     *
     * @return 当前绝对时间戳
     */
    public static long getCurrentTimeMillis() {
        return System.currentTimeMillis() + currentOffsetMs;
    }

    /**
     * 获取当前的时钟偏移（毫秒）
     *
     * @return 当前时钟偏移毫秒数
     */
    public static long getOffset() {
        return currentOffsetMs;
    }

    /**
     * 获取上一次成功同步的时间戳
     *
     * @return 上一次成功同步的时间戳
     */
    public static long getLastSyncTime() {
        return lastSyncTimeMs;
    }

    /**
     * 校验当前时钟偏离是否在安全阈值（50ms）内
     *
     * @return true 代表时钟安全，false 代表有严重时钟偏离风险
     */
    public static boolean isClockAligned() {
        return !lastSyncSuccessful || Math.abs(currentOffsetMs) <= OFFSET_THRESHOLD_MS;
    }

    /**
     * 辅助方法：读取 buffer 中的 8 字节 NTP 时间戳并转化为 Unix 时间戳（毫秒）
     */
    static long readTimestamp(byte[] buffer, int offset) {
        long seconds = 0;
        for (int i = 0; i < 4; i++) {
            seconds = (seconds << 8) | (buffer[offset + i] & 0xff);
        }
        long fraction = 0;
        for (int i = 0; i < 4; i++) {
            fraction = (fraction << 8) | (buffer[offset + 4 + i] & 0xff);
        }
        // 当秒数为 0 时，说明是非法时间戳，直接返回 0
        if (seconds == 0) {
            return 0L;
        }
        return (seconds - NTP_UNIX_OFFSET_SECONDS) * 1000 + (fraction * 1000) / 0x100000000L;
    }

    /**
     * 辅助方法：将 Unix 时间戳（毫秒）写入为 8 字节 NTP 时间戳
     */
    static void writeTimestamp(byte[] buffer, int offset, long unixMillis) {
        long seconds = (unixMillis / 1000) + NTP_UNIX_OFFSET_SECONDS;
        long fraction = ((unixMillis % 1000) * 0x100000000L) / 1000;

        for (int i = 3; i >= 0; i--) {
            buffer[offset + i] = (byte) (seconds & 0xff);
            seconds >>>= 8;
        }
        for (int i = 7; i >= 4; i--) {
            buffer[offset + i] = (byte) (fraction & 0xff);
            fraction >>>= 8;
        }
    }
}
