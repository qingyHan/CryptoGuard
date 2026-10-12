-- Shared replay likes are unique per authenticated user.  The counter remains
-- denormalized on shared_replays for efficient gallery sorting; the unique
-- relation is the source of truth for idempotence.
ALTER TABLE shared_replays
    CHANGE COLUMN original_user_id_hash anonymous_contributor_id VARCHAR(64) NOT NULL;

CREATE TABLE IF NOT EXISTS shared_replay_likes (
    replay_id VARCHAR(64) NOT NULL,
    user_id BIGINT NOT NULL,
    created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (replay_id, user_id),
    KEY idx_shared_replay_likes_user (user_id, created_at),
    CONSTRAINT fk_shared_replay_likes_replay
        FOREIGN KEY (replay_id) REFERENCES shared_replays (id)
        ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='每个认证用户对共享回放的唯一点赞记录';
