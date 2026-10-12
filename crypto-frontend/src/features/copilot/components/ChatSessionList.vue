<template>
  <div class="session-sidebar">
    <div class="sidebar-header">
      <el-button type="primary" :icon="Plus" class="new-session-btn" @click="$emit('create')">
        开启新对话
      </el-button>
    </div>

    <el-scrollbar class="session-list-scroll">
      <div class="session-list">
        <div
          v-for="session in sessions"
          :key="session.sessionId"
          class="session-item"
          :class="{ 'is-active': activeSessionId === session.sessionId }"
        >
          <button
            type="button"
            class="session-item-body session-select-button"
            :aria-current="activeSessionId === session.sessionId ? 'true' : undefined"
            @click="$emit('select', session.sessionId)"
          >
            <div class="session-item-title">
              <el-icon class="icon"><ChatLineRound /></el-icon>
              <span class="session-title-text">{{
                session.title || session.symbol || 'BTC-USDT'
              }}</span>
            </div>
            <div class="session-item-meta">
              <span class="symbol-badge font-mono">{{ session.symbol || 'BTC-USDT' }}</span>
              <span v-if="session.messageCount" class="msg-count"
                >{{ session.messageCount }} 条</span
              >
              <span class="session-item-time">{{
                formatDateTime(session.updatedAt || session.createdAt)
              }}</span>
            </div>
          </button>
          <el-button
            link
            :icon="Delete"
            class="delete-session-btn"
            :aria-label="`删除会话 ${session.title || session.symbol || 'BTC-USDT'}`"
            @click.stop="$emit('delete', session.sessionId)"
          />
        </div>
        <div v-if="dataState?.state === 'error'" class="empty-sessions" role="alert">
          历史会话加载失败，<button type="button" @click="$emit('retry')">重新加载</button>
        </div>
        <div v-else-if="sessions.length === 0" class="empty-sessions">暂无历史会话</div>
      </div>
    </el-scrollbar>
  </div>
</template>

<script setup>
import dayjs from 'dayjs'
import { Plus, Delete, ChatLineRound } from '@element-plus/icons-vue'

defineProps({
  sessions: {
    type: Array,
    default: () => []
  },
  activeSessionId: {
    type: String,
    default: ''
  },
  dataState: {
    type: Object,
    default: null
  }
})

defineEmits(['create', 'select', 'delete', 'retry'])

const formatDateTime = (timestamp) => {
  if (!timestamp) return '—'
  const date = dayjs(timestamp)
  return date.isValid() ? date.format('MM-DD HH:mm') : '—'
}
</script>

<style scoped lang="scss">
.session-sidebar {
  background: var(--color-bg-card);
  border-right: 1px solid var(--color-border-light);
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;

  .sidebar-header {
    padding: 16px;
    border-bottom: 1px solid var(--color-border-light);

    .new-session-btn {
      width: 100%;
      background: var(--color-cognition-solid);
      border: none;
      font-weight: 700;

      &:hover {
        opacity: 0.9;
      }
    }
  }

  .session-list-scroll {
    flex: 1;
    min-height: 0;
  }

  .session-list {
    padding: 8px;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }

  .session-item {
    display: flex;
    justify-content: space-between;
    align-items: center;
    padding: 10px 12px;
    border-radius: var(--radius-lg);
    background: var(--color-bg-card);
    border: 1px solid var(--color-border-light);
    transition: all var(--duration-base) ease;

    &:hover {
      background: var(--color-bg-hover);
      border-color: var(--color-cognition-border);
    }

    &.is-active {
      background: var(--color-cognition-bg);
      border-color: var(--color-cognition-border);

      .symbol-badge {
        color: var(--color-cognition);
      }
    }

    .session-item-body {
      display: flex;
      flex-direction: column;
      gap: 4px;
      flex: 1;
      overflow: hidden;

      .session-item-title {
        display: flex;
        align-items: center;
        gap: 6px;
        color: var(--color-text-primary);

        .icon {
          font-size: 14px;
          flex-shrink: 0;
        }

        .session-title-text {
          font-size: 12px;
          font-weight: 600;
          white-space: nowrap;
          overflow: hidden;
          text-overflow: ellipsis;
        }
      }

      .session-item-meta {
        display: flex;
        align-items: center;
        gap: 8px;
        flex-wrap: wrap;

        .symbol-badge {
          font-size: 10px;
          font-weight: 700;
          color: var(--color-cognition);
        }

        .msg-count {
          font-size: 10px;
          color: var(--color-text-secondary);
        }

        .session-item-time {
          font-size: 10px;
          color: var(--color-text-secondary);
          font-family: var(--font-mono);
        }
      }
    }

    .session-select-button {
      padding: 0;
      border: 0;
      background: transparent;
      color: inherit;
      font: inherit;
      text-align: left;
      cursor: pointer;
    }

    .delete-session-btn {
      color: var(--color-text-secondary);
      padding: 4px;
      display: none;

      &:hover {
        color: var(--color-danger);
      }
    }

    &:hover .delete-session-btn,
    &:focus-within .delete-session-btn {
      display: inline-block;
    }
  }

  .empty-sessions {
    text-align: center;
    font-size: 11px;
    color: var(--color-text-secondary);
    padding-top: 32px;
  }
}
</style>
