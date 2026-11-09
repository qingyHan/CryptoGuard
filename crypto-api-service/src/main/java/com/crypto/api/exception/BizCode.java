package com.crypto.api.exception;

import org.springframework.http.HttpStatus;

/**
 * 业务错误码枚举。
 *
 * <ul>
 *   <li>1xxxx — 通用</li>
 *   <li>2xxxx — 认证/授权</li>
 *   <li>3xxxx — 资源</li>
 *   <li>4xxxx — 回测/策略</li>
 *   <li>5xxxx — 数据采集/Flink</li>
 * </ul>
 */
public enum BizCode {

    // General
    INVALID_PARAMETER   (10001, HttpStatus.BAD_REQUEST),
    RESOURCE_NOT_FOUND  (10002, HttpStatus.NOT_FOUND),
    RESOURCE_CONFLICT   (10003, HttpStatus.CONFLICT),
    SERVICE_UNAVAILABLE (10004, HttpStatus.SERVICE_UNAVAILABLE),

    // Auth
    UNAUTHENTICATED     (20001, HttpStatus.UNAUTHORIZED),
    ACCESS_DENIED       (20002, HttpStatus.FORBIDDEN),
    /** 令牌吊销存储不可用：无法确认令牌有效，按 fail-closed 拒绝，但不是「未登录」 */
    AUTH_BACKEND_UNAVAILABLE (20003, HttpStatus.SERVICE_UNAVAILABLE),
    /** 同一账号登录失败次数过多（C-14），窗口过后再试 */
    LOGIN_TOO_MANY_ATTEMPTS (20004, HttpStatus.TOO_MANY_REQUESTS),

    // Market / Symbol
    SYMBOL_NOT_FOUND    (30001, HttpStatus.NOT_FOUND),
    SYMBOL_ALREADY_EXISTS(30002, HttpStatus.CONFLICT),

    // Backtest
    BACKTEST_PARAM_INVALID (40001, HttpStatus.BAD_REQUEST),
    BACKTEST_RUN_NOT_FOUND (40002, HttpStatus.NOT_FOUND),
    BACKTEST_RUN_FORBIDDEN (40003, HttpStatus.FORBIDDEN),
    /** 回测区间内的数据量超过可安全执行的上限，调用方需缩小区间或换用聚合粒度 */
    BACKTEST_DATA_TOO_LARGE (40004, HttpStatus.BAD_REQUEST),
    /** 回测结果超过持久化列容量，不能以截断或丢弃结果的方式完成 */
    BACKTEST_RESULT_TOO_LARGE (40005, HttpStatus.BAD_REQUEST),
    /** 模拟盘账户已停止，不再接受喂数 */
    PAPER_ACCOUNT_STOPPED (40006, HttpStatus.CONFLICT),
    /** 回测任务不存在或无权访问 */
    BACKTEST_JOB_NOT_FOUND (40007, HttpStatus.NOT_FOUND),
    /** 当前用户进行中的回测任务已达上限 */
    BACKTEST_JOB_LIMIT (40008, HttpStatus.TOO_MANY_REQUESTS),
    /** 本实例回测队列已满，稍后再提交 */
    BACKTEST_JOB_QUEUE_FULL (40009, HttpStatus.SERVICE_UNAVAILABLE),
    /** 回测任务已结束，不能再取消 */
    BACKTEST_JOB_FINISHED (40010, HttpStatus.CONFLICT),

    // Collector / Flink
    COLLECTOR_UNAVAILABLE (50001, HttpStatus.SERVICE_UNAVAILABLE),
    FLINK_UNAVAILABLE     (50002, HttpStatus.SERVICE_UNAVAILABLE);

    private final int code;
    private final HttpStatus httpStatus;

    BizCode(int code, HttpStatus httpStatus) {
        this.code       = code;
        this.httpStatus = httpStatus;
    }

    public int       getCode()       { return code;       }
    public HttpStatus getHttpStatus() { return httpStatus; }
}
