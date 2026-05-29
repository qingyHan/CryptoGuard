package com.crypto.collector.client;

import javax.net.ssl.SSLException;
import java.net.SocketException;
import java.net.UnknownHostException;

/**
 * WebSocket 错误分类器（[B2] 日志降噪）。
 * <p>
 * 区分「连接性错误」（交易所不可达 / 握手被拒 / 连接重置 / 超时——多为环境或网络因素，
 * dev 无外网时高频发生）与「真实代码错误」。前者应以 WARN 且不打堆栈记录，
 * 后者保留 ERROR + 堆栈以便排查。三家交易所 WS 客户端共用此判定，避免逻辑重复。
 * </p>
 */
public final class WebSocketErrorClassifier {

    private WebSocketErrorClassifier() {
    }

    /**
     * 判断异常是否属于「连接性 / 网络可达性」类（预期内、可恢复、无需堆栈）。
     */
    public static boolean isConnectivityError(Throwable ex) {
        if (ex == null) {
            return false;
        }
        if (ex instanceof SocketException
                || ex instanceof UnknownHostException
                || ex instanceof SSLException) {
            return true;
        }
        String msg = ex.getMessage() == null ? "" : ex.getMessage();
        return msg.contains("handshake")
                || msg.contains("Connection reset")
                || msg.contains("Connection refused")
                || msg.contains("Connection not stable")
                || msg.contains("timed out")
                || msg.contains("timeout");
    }
}
