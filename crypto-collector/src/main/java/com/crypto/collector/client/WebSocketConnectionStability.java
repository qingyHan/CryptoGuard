package com.crypto.collector.client;

import org.java_websocket.client.WebSocketClient;

import java.util.concurrent.TimeUnit;

/**
 * 等待 WebSocket 在握手后经过一个短暂稳定窗口。
 * 主要用于识别“握手刚成功就被远端立即关闭”的假成功场景。
 */
public final class WebSocketConnectionStability {

    private static final long DEFAULT_STABILITY_WINDOW_MS = 150L;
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
