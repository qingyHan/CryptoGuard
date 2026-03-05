<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">🧠 模型信号与漂移监控</span>
        <div class="header-right">
          <el-tag size="small" type="info">信号</el-tag>
          <el-tag size="small" type="warning">漂移</el-tag>
        </div>
      </div>
    </template>

    <el-row :gutter="16">
      <!-- 模型信号 -->
      <el-col :xs="24" :sm="12">
        <el-card shadow="never" class="inner-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">模型信号</span>
            </div>
          </template>
          <el-table :data="signalRows" height="260" stripe>
            <el-table-column prop="ts" label="时间" min-width="140">
              <template #default="{ row }">{{ formatTime(row.ts || row.timestamp) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" label="模型" width="120">
              <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
            </el-table-column>
            <el-table-column prop="signal" label="信号" width="90">
              <template #default="{ row }">
                <el-tag :type="getSignalTagType(row.signal)">{{ row.signal || '-' }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="score" label="评分" width="100">
              <template #default="{ row }">{{ formatNumber(row.score) }}</template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!signals || signals.length === 0" description="暂无模型信号" />
        </el-card>
      </el-col>

      <!-- 漂移监控 -->
      <el-col :xs="24" :sm="12">
        <el-card shadow="never" class="inner-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">漂移监控</span>
            </div>
          </template>
          <el-table :data="driftRows" height="260" stripe>
            <el-table-column prop="ts" label="时间" min-width="140">
              <template #default="{ row }">{{ formatTime(row.ts || row.timestamp) }}</template>
            </el-table-column>
            <el-table-column prop="model_name" label="模型" width="120">
              <template #default="{ row }">{{ row.model_name || row.modelName || '-' }}</template>
            </el-table-column>
            <el-table-column prop="drift_score" label="漂移分" width="90">
              <template #default="{ row }">{{ formatNumber(row.drift_score || row.driftScore) }}</template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="getDriftTagType(row.status)">{{ row.status || '-' }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
          <el-empty v-if="!drifts || drifts.length === 0" description="暂无漂移数据" />
        </el-card>
      </el-col>
    </el-row>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'
import { formatDateTime } from '@/utils/datetime'
import { formatNumber } from '@/utils/formatters'

const props = defineProps({
  signals: { type: Array, default: () => [] },
  drifts:  { type: Array, default: () => [] }
})

const signalRows = computed(() => (props.signals || []).slice(0, 12))
const driftRows  = computed(() => (props.drifts  || []).slice(0, 12))

const formatTime = (date) => formatDateTime(date, { showDate: true, showSeconds: true })

const getSignalTagType = (signal) => {
  if (signal === 'BUY') return 'success'
  if (signal === 'SELL') return 'danger'
  return 'info'
}

const getDriftTagType = (status) => {
  if (status === 'ALERT') return 'danger'
  if (status === 'WARNING') return 'warning'
  return 'success'
}
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.header-right {
  display: flex;
  gap: 6px;
}

.inner-card {
  background: #f8fafc;
  border: 1px solid #eef2f7;
}
</style>
