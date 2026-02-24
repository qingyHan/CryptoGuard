package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.InstrumentDim;
import org.springframework.stereotype.Repository;

/**
 * 交易所符号映射 Mapper
 */
@Repository
public interface InstrumentDimMapper extends BaseMapper<InstrumentDim> {
}
