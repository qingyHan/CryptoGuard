package com.crypto.collector.client;

import org.java_websocket.client.WebSocketClient;

import java.util.concurrent.TimeUnit;

/**
 * 等待 WebSocket 在握手后经过一个短暂稳定窗口。
 * 主要用于识别“握手刚成功就被远端立即关闭”的假成功场景。
 */
public final class WebSocketConnectionStability {

    // [M-C1] 提升默认稳定窗口到 500ms：生产网络抖动（NAT/防火墙）经常在 200-500ms 后才 RST，
    // 150ms 无法识别。可通过 -Dcollector.ws.stability.windowMs 覆盖。
    private static final long DEFAULT_STABILITY_WINDOW_MS = Long.getLong(
            "collector.ws.stability.windowMs", 500L);
    private static final long POLL_INTERVAL_MS = 10L;

    private WebSocketConnectionStability() {
    }

    public static boolean remainsOpen(WebSocketClient client) throws InterruptedException {
        return remainsOpen(client, DEFAULT_STABILITY_WINDOW_MS);
    }

    public static boolean remainsOpen(WebSocketClient client, long stabilityWindowMs) throws InterruptedException {
        if (client == null || !client.isOpen()) {
            return false;
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, stabilityWindowMs));
        while (System.nanoTime() < deadline) {
            if (!client.isOpen()) {
                return false;
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
        return client.isOpen();
    }
}
