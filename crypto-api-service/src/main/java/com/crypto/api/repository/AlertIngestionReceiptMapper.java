package com.crypto.api.repository;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.stereotype.Repository;

/** 输入事件身份记录，与告警及通知任务共同提交或回滚。 */
@Repository
public interface AlertIngestionReceiptMapper {
    @Insert("INSERT IGNORE INTO alert_ingestion_receipts(event_key) VALUES(#{key})")
    int claim(@Param("key") String key);

    @Select("SELECT alert_record_id FROM alert_ingestion_receipts WHERE event_key = #{key} FOR UPDATE")
    Long findAlertId(@Param("key") String key);

    @Update("UPDATE alert_ingestion_receipts SET alert_record_id = #{id} WHERE event_key = #{key}")
    int complete(@Param("key") String key, @Param("id") Long id);
}
