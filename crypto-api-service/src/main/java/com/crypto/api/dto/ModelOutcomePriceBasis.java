package com.crypto.api.dto;

/** 后验价格口径；不同口径的样本不能合并用于线上模型晋级。 */
public enum ModelOutcomePriceBasis {
    LEGACY_CLOSE,
    NEXT_OPEN
}
