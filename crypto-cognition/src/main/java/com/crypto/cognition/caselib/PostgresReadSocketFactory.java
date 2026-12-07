package com.crypto.cognition.caselib;

import javax.net.SocketFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;

/** 为案例库连接提供可按本次借用期限中止的底层 TCP 读取。 */
public final class PostgresReadSocketFactory extends SocketFactory {

    private static final ThreadLocal<Long> READ_DEADLINE = new ThreadLocal<>();
    private final SocketFactory standard = SocketFactory.getDefault();

    static void limitReadUntil(long deadlineNanos) {
        READ_DEADLINE.set(deadlineNanos);
    }

    static void clearReadDeadline() {
        READ_DEADLINE.remove();
    }

    @Override
    public Socket createSocket() {
        return new ReadSocket();
    }

    @Override
    public Socket createSocket(String host, int port) throws IOException {
        return standard.createSocket(host, port);
    }

    @Override
    public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
        return standard.createSocket(host, port, localHost, localPort);
    }

    @Override
    public Socket createSocket(InetAddress host, int port) throws IOException {
        return standard.createSocket(host, port);
    }

    @Override
    public Socket createSocket(InetAddress host, int port, InetAddress localHost, int localPort) throws IOException {
        return standard.createSocket(host, port, localHost, localPort);
    }

    private static final class ReadSocket extends Socket {
        @Override
        public InputStream getInputStream() throws IOException {
            InputStream input = super.getInputStream();
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    return readBeforeDeadline(input::read);
                }

                @Override
                public int read(byte[] destination, int offset, int length) throws IOException {
                    if (length == 0) {
                        return input.read(destination, offset, length);
                    }
                    return readBeforeDeadline(() -> input.read(destination, offset, length));
                }

                @Override
                public int available() throws IOException {
                    return input.available();
                }

                @Override
                public void close() throws IOException {
                    input.close();
                }
            };
        }

        private int readBeforeDeadline(Read operation) throws IOException {
            Long deadline = READ_DEADLINE.get();
            if (deadline == null) {
                return operation.read();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw closeOnTimeout(new SocketTimeoutException());
            }
            int limit = (int) Math.min(Integer.MAX_VALUE,
                    Math.ceilDiv(remaining, TimeUnit.MILLISECONDS.toNanos(1)));
            int timeout = getSoTimeout();
            boolean boundedByDeadline = timeout == 0 || limit <= timeout;
            boolean changed = boundedByDeadline && limit != timeout;
            if (changed) {
                setSoTimeout(limit);
            }
            IOException failure = null;
            try {
                return operation.read();
            } catch (SocketTimeoutException expired) {
                // 关闭 TLS 下层的 TCP socket，避免驱动关闭 TLS 时再次等待对端。
                failure = boundedByDeadline || deadline - System.nanoTime() <= 0 ? closeOnTimeout(expired) : expired;
                throw failure;
            } catch (IOException broken) {
                failure = broken;
                throw broken;
            } finally {
                if (changed && !isClosed()) {
                    try {
                        setSoTimeout(timeout);
                    } catch (IOException restoreFailure) {
                        if (failure == null) {
                            throw restoreFailure;
                        }
                        failure.addSuppressed(restoreFailure);
                    }
                }
            }
        }

        private SocketException closeOnTimeout(SocketTimeoutException timeout) {
            var closed = new SocketException("PostgreSQL case read transport deadline exceeded");
            closed.initCause(timeout);
            try {
                close();
            } catch (IOException closeFailure) {
                closed.addSuppressed(closeFailure);
            }
            return closed;
        }

        @FunctionalInterface
        private interface Read {
            int read() throws IOException;
        }
    }
}
