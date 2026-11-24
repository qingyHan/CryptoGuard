package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.PaperTradingPosition;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;
import org.springframework.stereotype.Repository;

@Repository
public interface PaperTradingPositionMapper extends BaseMapper<PaperTradingPosition> {

    /** 调度尝试不是业务推进；失败也轮转，且不触发 updated_at 的自动更新时间。 */
    @Update("""
            UPDATE paper_trading_position
            SET last_feed_attempt_at = UTC_TIMESTAMP(3), updated_at = updated_at
            WHERE account_id = #{accountId} AND status = 'RUNNING' AND feed_mode = 'REALTIME'
            """)
    int recordRealtimeFeedAttempt(@Param("accountId") String accountId);
}
