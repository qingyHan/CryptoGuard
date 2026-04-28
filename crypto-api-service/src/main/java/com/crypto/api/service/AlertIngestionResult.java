package com.crypto.api.service;

import com.crypto.common.entity.AlertRecord;

/**
 * 预警摄入结果，区分新建、重复收敛和升级推送。
 */
public record AlertIngestionResult(Status status, AlertRecord alertRecord) {

    public enum Status {
        CREATED,
        DEDUPED,
        ESCALATED,
        INVALID
    }

    public static AlertIngestionResult created(AlertRecord alertRecord) {
        return new AlertIngestionResult(Status.CREATED, alertRecord);
    }

    public static AlertIngestionResult deduped(AlertRecord alertRecord) {
        return new AlertIngestionResult(Status.DEDUPED, alertRecord);
    }

    public static AlertIngestionResult escalated(AlertRecord alertRecord) {
        return new AlertIngestionResult(Status.ESCALATED, alertRecord);
    }

    public static AlertIngestionResult invalid() {
        return new AlertIngestionResult(Status.INVALID, null);
    }

    public boolean persisted() {
        return status != Status.INVALID;
    }

    public boolean shouldNotify() {
        return status == Status.CREATED || status == Status.ESCALATED;
    }
}
