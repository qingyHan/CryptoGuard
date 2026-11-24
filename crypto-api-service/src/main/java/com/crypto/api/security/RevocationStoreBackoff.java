package com.crypto.api.security;

import org.springframework.stereotype.Component;

import java.util.function.LongSupplier;

/**
 * 吊销存储（Redis）的失败退避（审查 R-02），吊销检查与登录限流共用。
 * <p>
 * 存储一次访问失败后，本实例在 {@link #BACKOFF_MS} 内不再访问它：读取类检查直接按「存储不可用」处理（fail-closed，
 * 503），不再让每个请求先等满命令超时。此前 Redis 停机时，每个带令牌的请求、每次登录都要等 3 秒以上才得到 503，
 * 已登录流量会占满请求线程。退避期过后的下一个请求重新探测，存储恢复即照常工作。与 N-10 行情读的退避同一做法。
 * </p>
 */
@Component
public class RevocationStoreBackoff {

    static final long BACKOFF_MS = 15_000L;

    private final LongSupplier clock;
    private volatile long unavailableUntil;

    public RevocationStoreBackoff() {
        this(System::currentTimeMillis);
    }

    RevocationStoreBackoff(LongSupplier clock) {
        this.clock = clock;
    }

    /** 仍在退避期：不要访问存储，按不可用处理。 */
    boolean inBackoff() {
        return clock.getAsLong() < unavailableUntil;
    }

    /** 记下一次访问失败，开始（或重新开始）退避。 */
    void storeFailed() {
        unavailableUntil = clock.getAsLong() + BACKOFF_MS;
    }
}
