package com.crypto.cognition.port.outbound;

import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.cep.CepRuleDefinition;

import java.time.LocalDateTime;
import java.util.List;

/** 只读已闭合 canonical 历史；去重并按开盘升序，读取失败必须抛出。 */
public interface CepHistoryReader {
    List<CepMetricSeries.Bar> read(CepRuleDefinition rule, LocalDateTime fromOpenInclusive,
                                   LocalDateTime untilOpenExclusive);
}
