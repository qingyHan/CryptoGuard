package com.crypto.api.exception;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;

/**
 * ClickHouse 查询失败边界；保留固定业务键与原始异常链，按异常类型表达失败原因。
 */
public class ClickHouseQueryException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final String sqlKey;

    public ClickHouseQueryException(String sqlKey, String message, Throwable cause) {
        super(message, cause);
        this.sqlKey = sqlKey;
    }

    public ClickHouseQueryException(String sqlKey, Throwable cause) {
        super("ClickHouse query [" + sqlKey + "] failed: " + failureReason(cause), cause);
        this.sqlKey = sqlKey;
    }

    private static String failureReason(Throwable cause) {
        return cause == null ? "UnknownCause" : cause.getClass().getSimpleName();
    }

    public String getSqlKey() {
        return sqlKey;
    }

    public FailureKind failureKind() {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean unavailable = false;
        Throwable cause = getCause();
        while (cause != null && visited.add(cause)) {
            if (cause instanceof QueryTimeoutException || cause instanceof SQLTimeoutException
                    || cause instanceof SocketTimeoutException || cause instanceof TimeoutException) {
                return FailureKind.TIMEOUT;
            }
            unavailable |= cause instanceof DataAccessResourceFailureException
                    || cause instanceof SQLTransientConnectionException
                    || cause instanceof ConnectException || cause instanceof UnknownHostException;
            cause = cause.getCause();
        }
        return unavailable ? FailureKind.UNAVAILABLE : FailureKind.QUERY_FAILED;
    }

    public enum FailureKind {
        TIMEOUT, UNAVAILABLE, QUERY_FAILED
    }
}
