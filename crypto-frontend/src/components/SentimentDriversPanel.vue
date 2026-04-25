<template>
  <el-card shadow="hover" class="drivers-card">
    <template #header>
      <div class="card-header">
        <span class="card-title">🎯 情绪驱动因子</span>
        <div class="header-right">
          <el-tag :type="scoreTagType" size="small" effect="dark">
            {{ score }}/100
          </el-tag>
          <el-tag :type="sentimentTagType" size="small">
            {{ sentimentLabel }}
          </el-tag>
        </div>
      </div>
    </template>

    <!-- 评分仪表盘 -->
    <div class="gauge-section">
      <div class="gauge-ring" :style="gaugeStyle">
        <div class="gauge-inner">
          <div class="gauge-score">{{ score }}</div>
          <div class="gauge-label">{{ sentimentLabel }}</div>
        </div>
      </div>
      <div class="gauge-signal">{{ signal }}</div>
    </div>

    <!-- 驱动因子条形图 -->
    <div v-if="driverList.length > 0" class="drivers-list">
      <div v-for="d in driverList" :key="d.name" class="driver-row">
        <div class="driver-name">{{ d.name }}</div>
        <div class="driver-bar-track">
          <div
            class="driver-bar-fill"
            :style="{ width: barWidth(d.contribution) + '%', background: barColor(d.direction) }"
          />
        </div>
        <div class="driver-value" :class="directionClass(d.direction)">
          {{ formatContribution(d.contribution) }}
        </div>
        <el-tag :type="directionTagType(d.direction)" size="small" class="driver-tag">
          {{ directionIcon(d.direction) }}
        </el-tag>
      </div>
    </div>

    <el-empty v-else description="暂无驱动因子数据" :image-size="60" />
  </el-card>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  sentiment: { type: Object, default: () => ({}) }
})

const score = computed(() => props.sentiment?.score ?? 50)
const sentimentLabel = computed(() => props.sentiment?.sentiment || '中性')
const signal = computed(() => props.sentiment?.signal || '等待突破')
const driverList = computed(() => props.sentiment?.drivers || [])

// ── 仪表盘环形进度
const gaugeStyle = computed(() => {
  const pct = Math.max(0, Math.min(100, score.value))
  const deg = (pct / 100) * 360
  const color = pct >= 60 ? '#10b981' : pct <= 40 ? '#ef4444' : '#f59e0b'
  return {
    background: `conic-gradient(${color} ${deg}deg, #e2e8f0 ${deg}deg)`
  }
})

// ── 标签颜色
const scoreTagType = computed(() => {
  const s = score.value
  if (s >= 60) return 'success'
  if (s <= 40) return 'danger'
  return 'warning'
})

const sentimentTagType = computed(() => {
  const s = sentimentLabel.value
  if (s === '乐观' || s === '极度贪婪') return 'success'
  if (s === '悲观' || s === '极度恐慌') return 'danger'
  return 'warning'
})

// ── 条形图工具
const maxContribution = computed(() => {
  const contributions = driverList.value.map(d => Number(d.contribution || 0))
  return Math.max(...contributions, 1)
})

const barWidth = (contribution) => {
  return (Number(contribution || 0) / maxContribution.value) * 100
}

const barColor = (direction) => {
  if (direction === 'BULLISH') return 'linear-gradient(90deg, #34d399, #10b981)'
  if (direction === 'BEARISH') return 'linear-gradient(90deg, #fca5a5, #ef4444)'
  return 'linear-gradient(90deg, #cbd5e1, #94a3b8)'
}

const directionClass = (direction) => {
  if (direction === 'BULLISH') return 'bullish'
  if (direction === 'BEARISH') return 'bearish'
  return 'neutral'
}

const directionTagType = (direction) => {
  if (direction === 'BULLISH') return 'success'
  if (direction === 'BEARISH') return 'danger'
  return 'info'
}

const directionIcon = (direction) => {
  if (direction === 'BULLISH') return '▲'
  if (direction === 'BEARISH') return '▼'
  return '●'
}

const formatContribution = (val) => {
  return Number(val || 0).toFixed(1)
}
</script>

<style scoped>
.drivers-card {
  height: 100%;
}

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

/* 仪表盘 */
.gauge-section {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-bottom: 20px;
}

.gauge-ring {
  width: 100px;
  height: 100px;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  transition: background 0.6s ease;
}

.gauge-inner {
  width: 76px;
  height: 76px;
  border-radius: 50%;
  background: #fff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
}

.gauge-score {
  font-size: 26px;
  font-weight: 800;
  color: #0f172a;
  line-height: 1;
}

.gauge-label {
  font-size: 11px;
  color: #64748b;
  margin-top: 2px;
}

.gauge-signal {
  margin-top: 8px;
  font-size: 13px;
  color: #475569;
  font-weight: 500;
}

/* 驱动因子列表 */
.drivers-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.driver-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.driver-name {
  width: 50px;
  font-size: 13px;
  font-weight: 600;
  color: #475569;
  flex-shrink: 0;
}

.driver-bar-track {
  flex: 1;
  height: 8px;
  background: #f1f5f9;
  border-radius: 4px;
  overflow: hidden;
}

.driver-bar-fill {
  height: 100%;
  border-radius: 4px;
  transition: width 0.5s ease;
}

.driver-value {
  width: 40px;
  text-align: right;
  font-size: 13px;
  font-weight: 600;
  font-family: 'Menlo', 'Consolas', monospace;
  flex-shrink: 0;
}

.driver-value.bullish { color: #10b981; }
.driver-value.bearish { color: #ef4444; }
.driver-value.neutral { color: #94a3b8; }

.driver-tag {
  width: 24px;
  text-align: center;
  flex-shrink: 0;
}
</style>
