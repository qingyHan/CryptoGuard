package com.crypto.api.exception;

/**
 * [H-A4] ClickHouse 查询专属异常，保留 SQL 业务键与原始异常链。
 * <p>
 * 此前 Repository 一律抛 {@code RuntimeException("Failed to query…")}，丢失了
 * SQLState、超时信息与堆栈，致使 GlobalExceptionHandler 只能笼统返回 500，
 * 难以区分"查询超时（504）"、"参数错误（400）"等不同语义。
 * </p>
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
}
