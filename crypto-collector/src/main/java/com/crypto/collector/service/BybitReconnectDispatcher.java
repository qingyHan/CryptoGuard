package com.crypto.collector.service;

import java.util.concurrent.atomic.AtomicBoolean;

final class BybitReconnectDispatcher {

    private final AtomicBoolean inFlight = new AtomicBoolean(false);

    boolean submit(Runnable reconnect) {
        if (!inFlight.compareAndSet(false, true)) {
            return false;
        }
        try {
            Thread.ofVirtual().name("Bybit-Fast-Reconnect").start(() -> {
                try {
                    reconnect.run();
                } finally {
                    inFlight.set(false);
                }
            });
            return true;
        } catch (RuntimeException e) {
            inFlight.set(false);
            throw e;
        }
    }

    boolean isInFlight() {
        return inFlight.get();
    }
}
