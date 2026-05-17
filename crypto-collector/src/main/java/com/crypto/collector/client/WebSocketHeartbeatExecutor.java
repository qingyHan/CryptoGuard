package com.crypto.collector.client;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * [H-C6] 全局共享的 WebSocket 心跳调度器。
 * <p>
 * 历史问题：每个 WebSocket client 自建 {@code Executors.newSingleThreadScheduledExecutor}，
 * 在频繁重连场景下，若客户端实例未及时关闭，会持续累积线程造成泄漏。
 * </p>
 * <p>
 * 修复方案：所有 OKX/Binance/Bybit 客户端共用本静态线程池（固定 4 线程，守护态）。
 * 客户端只持有自己的 {@link java.util.concurrent.ScheduledFuture}，停止时仅 cancel 任务，
 * 不再 shutdown 全局池；进程退出时由 JVM 自动回收（线程已 setDaemon(true)）。
 * </p>
 */
final class WebSocketHeartbeatExecutor {

    private static final int POOL_SIZE = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);

    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(0);

    private static final ScheduledExecutorService SHARED = Executors.newScheduledThreadPool(POOL_SIZE, r -> {
        Thread t = new Thread(r, "ws-heartbeat-" + THREAD_SEQ.incrementAndGet());
        t.setDaemon(true);
        return t;
    });

    private WebSocketHeartbeatExecutor() {
        throw new UnsupportedOperationException("Utility class");
    }

    static ScheduledExecutorService shared() {
        return SHARED;
    }
}
