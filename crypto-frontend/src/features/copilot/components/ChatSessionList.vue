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
          @click="$emit('select', session.sessionId)"
        >
          <div class="session-item-body">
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
          </div>
          <el-button
            type="text"
            :icon="Delete"
            class="delete-session-btn"
            @click.stop="$emit('delete', session.sessionId)"
          />
        </div>
        <div v-if="sessions.length === 0" class="empty-sessions">暂无历史会话</div>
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
  }
})

defineEmits(['create', 'select', 'delete'])

const formatDateTime = (timestamp) => {
  if (!timestamp) return '—'
  const date = dayjs(timestamp)
  return date.isValid() ? date.format('MM-DD HH:mm') : '—'
}
</script>

<style scoped lang="scss">
.session-sidebar {
  background: rgba(15, 23, 42, 0.65);
  border-right: 1px solid rgba(255, 255, 255, 0.05);
  display: flex;
  flex-direction: column;
  height: 100%;

  .sidebar-header {
    padding: 16px;
    border-bottom: 1px solid rgba(255, 255, 255, 0.04);

    .new-session-btn {
      width: 100%;
      background: linear-gradient(135deg, #8b5cf6, #c084fc);
      border: none;
      font-weight: 700;

      &:hover {
        opacity: 0.9;
        box-shadow: 0 0 12px rgba(139, 92, 246, 0.4);
      }
    }
  }

  .session-list-scroll {
    flex: 1;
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
    border-radius: 8px;
    background: rgba(255, 255, 255, 0.02);
    border: 1px solid rgba(255, 255, 255, 0.03);
    cursor: pointer;
    transition: all 0.2s ease;

    &:hover {
      background: rgba(255, 255, 255, 0.05);
      border-color: rgba(139, 92, 246, 0.2);
    }

    &.is-active {
      background: rgba(139, 92, 246, 0.12);
      border-color: rgba(139, 92, 246, 0.4);
      box-shadow: 0 0 10px rgba(139, 92, 246, 0.15);

      .symbol-badge {
        color: #e879f9;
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
        color: #e2e8f0;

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
          color: #a78bfa;
        }

        .msg-count {
          font-size: 10px;
          color: #64748b;
        }

        .session-item-time {
          font-size: 10px;
          color: #64748b;
          font-family: monospace;
        }
      }
    }

    .delete-session-btn {
      color: #64748b;
      padding: 4px;
      display: none;

      &:hover {
        color: #ef4444;
      }
    }

    &:hover .delete-session-btn {
      display: inline-block;
    }
  }

  .empty-sessions {
    text-align: center;
    font-size: 11px;
    color: #64748b;
    padding-top: 32px;
  }
}
</style>
