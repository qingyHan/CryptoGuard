package com.crypto.cognition.caselib;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(6)
class PostgresReadSocketFactoryTest {

    @Test
    void closesTheTcpSocketWhenTheSameDeadlineExpiresAfterARead() throws Exception {
        var address = InetAddress.getLoopbackAddress();
        try (var listener = new ServerSocket(0, 1, address);
             var socket = new PostgresReadSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(address, listener.getLocalPort()));
            try (var peer = listener.accept(); var input = socket.getInputStream()) {
                peer.getOutputStream().write(42);
                PostgresReadSocketFactory.limitReadUntil(System.nanoTime() + Duration.ofSeconds(1).toNanos());
                try {
                    assertEquals(42, input.read());
                    assertFalse(socket.isClosed());
                    assertEquals(0, socket.getSoTimeout());
                    var expired = assertThrows(SocketException.class, input::read);
                    assertInstanceOf(SocketTimeoutException.class, expired.getCause());
                    assertTrue(socket.isClosed());
                } finally {
                    PostgresReadSocketFactory.clearReadDeadline();
                }
            }
        }
    }

    @Test
    void preservesShorterSocketTimeoutWithoutClosingOrLeakingTheDeadline() throws Exception {
        var address = InetAddress.getLoopbackAddress();
        try (var listener = new ServerSocket(0, 1, address);
             var socket = new PostgresReadSocketFactory().createSocket()) {
            socket.connect(new InetSocketAddress(address, listener.getLocalPort()));
            try (var peer = listener.accept(); var input = socket.getInputStream()) {
                socket.setSoTimeout(25);
                PostgresReadSocketFactory.limitReadUntil(System.nanoTime() + Duration.ofSeconds(3).toNanos());
                try {
                    assertThrows(SocketTimeoutException.class, input::read);
                    assertFalse(socket.isClosed());
                    assertEquals(25, socket.getSoTimeout());
                } finally {
                    PostgresReadSocketFactory.clearReadDeadline();
                }
                peer.getOutputStream().write(7);
                assertEquals(7, input.read());
            }
        }
    }
}
