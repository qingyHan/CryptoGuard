package com.crypto.api.repository;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.crypto.api.entity.ModelTrainingRunEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Options;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import org.springframework.stereotype.Repository;

/**
 * 受控训练运行记录存储。
 */
@Repository
public interface ModelTrainingRunMapper extends BaseMapper<ModelTrainingRunEntity> {

    @Update("""
            UPDATE model_training_runs
            SET status = 'FAILED',
                failure_code = CASE
                    WHEN lifecycle_deadline_at IS NULL OR lifecycle_deadline_at <= NOW(3)
                        THEN 'TRAINING_TIMEOUT'
                    ELSE 'TRAINING_LEASE_EXPIRED'
                END,
                failure_reason = CASE
                    WHEN lifecycle_deadline_at IS NULL OR lifecycle_deadline_at <= NOW(3)
                        THEN 'controlled training full lifecycle deadline expired'
                    ELSE 'controlled training owner lease expired'
                END,
                completed_at = NOW(3), updated_at = NOW(3)
            WHERE status = 'RUNNING'
              AND (lifecycle_deadline_at IS NULL OR lifecycle_deadline_at <= NOW(3)
                   OR lease_expires_at IS NULL OR lease_expires_at <= NOW(3))
            """)
    int failExpiredRunning();

    @Insert("""
            INSERT INTO model_training_runs (
                run_id, operator, status, lease_token, heartbeat_at, lease_expires_at,
                lifecycle_deadline_at, request_json, model_name, model_version, created_at, updated_at
            ) VALUES (
                #{run.runId}, #{run.operator}, 'RUNNING', #{run.leaseToken}, NOW(3),
                TIMESTAMPADD(MICROSECOND, #{leaseDurationMicros}, NOW(3)),
                TIMESTAMPADD(MICROSECOND, #{lifecycleTimeoutMicros}, NOW(3)),
                #{run.requestJson}, #{run.modelName}, #{run.modelVersion}, NOW(3), NOW(3)
            )
            """)
    int insertLeasedRunning(@Param("run") ModelTrainingRunEntity run,
            @Param("leaseDurationMicros") long leaseDurationMicros,
            @Param("lifecycleTimeoutMicros") long lifecycleTimeoutMicros);

    @Select("""
            SELECT GREATEST(TIMESTAMPDIFF(MICROSECOND, NOW(3), lease_expires_at), 0)
                       AS leaseRemainingMicros,
                   GREATEST(TIMESTAMPDIFF(MICROSECOND, NOW(3), lifecycle_deadline_at), 0)
                       AS lifecycleRemainingMicros
            FROM model_training_runs
            WHERE run_id = #{runId} AND status = 'RUNNING' AND lease_token = #{leaseToken}
            """)
    TrainingLeaseTiming selectOwnedTiming(@Param("runId") String runId, @Param("leaseToken") String leaseToken);

    @Options(timeout = 5)
    @Update("""
            UPDATE model_training_runs
            SET heartbeat_at = NOW(3),
                lease_expires_at = TIMESTAMPADD(MICROSECOND, #{leaseDurationMicros}, NOW(3)),
                updated_at = NOW(3)
            WHERE run_id = #{runId} AND status = 'RUNNING' AND lease_token = #{leaseToken}
              AND lease_expires_at > NOW(3) AND lifecycle_deadline_at > NOW(3)
            """)
    int renewLease(@Param("runId") String runId, @Param("leaseToken") String leaseToken,
            @Param("leaseDurationMicros") long leaseDurationMicros);

    @Update("""
            UPDATE model_training_runs
            SET status = 'FAILED', failure_code = #{failureCode}, failure_reason = #{failureReason},
                completed_at = NOW(3), updated_at = NOW(3)
            WHERE run_id = #{runId} AND status = 'RUNNING' AND lease_token = #{leaseToken}
              AND lease_expires_at > NOW(3)
            """)
    int failOwned(@Param("runId") String runId, @Param("leaseToken") String leaseToken,
            @Param("failureCode") String failureCode, @Param("failureReason") String failureReason);

    @Update("""
            UPDATE model_training_runs
            SET status = 'REGISTERED_CANDIDATE', dataset_snapshot_json = #{run.datasetSnapshotJson},
                training_dataset = #{run.trainingDataset}, training_window = #{run.trainingWindow},
                feature_version = #{run.featureVersion}, sample_count = #{run.sampleCount},
                artifact_uri = #{run.artifactUri}, artifact_sha256 = #{run.artifactSha256},
                scorecard_json = #{run.scorecardJson}, completed_at = NOW(3), updated_at = NOW(3)
            WHERE run_id = #{run.runId} AND status = 'RUNNING' AND lease_token = #{run.leaseToken}
              AND lease_expires_at > NOW(3) AND lifecycle_deadline_at > NOW(3)
            """)
    int completeOwnedCandidate(@Param("run") ModelTrainingRunEntity run);

    class TrainingLeaseTiming {
        private long leaseRemainingMicros;
        private long lifecycleRemainingMicros;

        public long getLeaseRemainingMicros() {
            return leaseRemainingMicros;
        }

        public void setLeaseRemainingMicros(long leaseRemainingMicros) {
            this.leaseRemainingMicros = leaseRemainingMicros;
        }

        public long getLifecycleRemainingMicros() {
            return lifecycleRemainingMicros;
        }

        public void setLifecycleRemainingMicros(long lifecycleRemainingMicros) {
            this.lifecycleRemainingMicros = lifecycleRemainingMicros;
        }
    }
}
