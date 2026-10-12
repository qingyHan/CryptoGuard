-- 仅供已核验 20260807 旧库的人工接管使用，不属于自动 Flyway 迁移。
-- 前置条件：停止写入、验证备份与完整 schema、核对并迁移例程级 EXECUTE 授权。
-- 由管理员释放这三个旧对象，再由 schema-only 迁移主体执行正常迁移重建。
-- 不删除业务表或记录；若后续迁移失败，保持维护状态并按备份恢复，不自动 repair。
DROP VIEW IF EXISTS v_unread_alerts_summary;
DROP PROCEDURE IF EXISTS sp_cleanup_old_alerts;
DROP PROCEDURE IF EXISTS sp_cleanup_storage_data;
