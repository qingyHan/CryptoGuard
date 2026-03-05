<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">🧭 回测归因分析</span>
        <div class="header-right">
          <el-input
            v-model="runId"
            size="small"
            placeholder="输入回测 Run ID"
            style="width: 220px; margin-right: 8px"
          />
          <el-button size="small" type="primary" :loading="loading" @click="emit('load', runId)">
            加载归因
          </el-button>
        </div>
      </div>
    </template>

    <div v-if="data">
      <el-row :gutter="16">
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">总收益率</div>
            <div class="stat-value" :class="data.totalReturn >= 0 ? 'up' : 'down'">
              {{ formatPct(data.totalReturn) }}
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">最大回撤</div>
            <div class="stat-value down">{{ formatPct(data.maxDrawdown) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">胜率</div>
            <div class="stat-value">{{ formatPct(data.winRate) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">Profit Factor</div>
            <div class="stat-value">{{ formatNumber(data.profitFactor) }}</div>
          </div>
        </el-col>
      </el-row>

      <el-row :gutter="16" style="margin-top: 12px">
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">交易次数</div>
            <div class="stat-value">{{ data.tradeCount }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">总手续费</div>
            <div class="stat-value">{{ formatNumber(data.totalFees) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">总滑点成本</div>
            <div class="stat-value">{{ formatNumber(data.totalSlippage) }}</div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div class="stat-card">
            <div class="stat-label">Sharpe</div>
            <div class="stat-value">{{ formatNumber(data.sharpeRatio) }}</div>
          </div>
        </el-col>
      </el-row>

      <el-row :gutter="16" style="margin-top: 12px">
        <!-- 盈亏分布 -->
        <el-col :xs="24" :sm="12">
          <el-card shadow="never" class="inner-card">
            <template #header>
              <div class="card-header"><span class="card-title">盈亏分布</span></div>
            </template>
            <div class="pnl-grid">
              <div v-for="(label, key) in pnlKeys" :key="key" class="pnl-item">
                <span class="label">{{ label }}</span>
                <span class="value">{{ formatNumber(data.pnlStats?.[key]) }}</span>
              </div>
            </div>
          </el-card>
        </el-col>
        <!-- 信号贡献 -->
        <el-col :xs="24" :sm="12">
          <el-card shadow="never" class="inner-card">
            <template #header>
              <div class="card-header"><span class="card-title">信号贡献</span></div>
            </template>
            <el-table :data="data.profitBySignal || []" height="220" stripe>
              <el-table-column prop="signal"  label="信号"  min-width="140" />
              <el-table-column prop="count"   label="次数"  width="80" />
              <el-table-column prop="profit"  label="利润"  min-width="120">
                <template #default="{ row }">
                  <span :class="row.profit >= 0 ? 'text-success' : 'text-danger'">
                    {{ formatNumber(row.profit) }}
                  </span>
                </template>
              </el-table-column>
              <el-table-column prop="winRate" label="胜率"  width="100">
                <template #default="{ row }">{{ formatPct(row.winRate) }}</template>
              </el-table-column>
            </el-table>
          </el-card>
        </el-col>
      </el-row>
    </div>

    <el-empty v-else description="输入回测 Run ID 获取归因分析" />
  </el-card>
</template>

<script setup>
import { ref } from 'vue'
import { formatNumber } from '@/utils/formatters'

const props = defineProps({
  data:    { type: Object, default: null },
  loading: { type: Boolean, default: false }
})

const emit = defineEmits(['load'])

const runId = ref('')

const pnlKeys = { p50: 'P50', p90: 'P90', min: '最小', max: '最大' }

const formatPct = (val) => {
  if (val === null || val === undefined) return '-'
  return Number(val).toFixed(2) + '%'
}
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.card-title {
  font-size: 16px;
  font-weight: 600;
  color: #1e293b;
}

.header-right {
  display: flex;
  align-items: center;
}

.stat-card {
  text-align: center;
  padding: 14px;
  background: #f8fafc;
  border-radius: 8px;
}

.stat-label {
  font-size: 13px;
  color: #64748b;
  margin-bottom: 6px;
}

.stat-value {
  font-size: 22px;
  font-weight: 700;
  color: #1e293b;
}

.stat-value.up   { color: #10b981; }
.stat-value.down { color: #ef4444; }

.inner-card {
  background: #f8fafc;
  border: 1px solid #eef2f7;
}

.pnl-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.pnl-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 10px;
  border-radius: 6px;
  background: #fff;
  border: 1px solid #e2e8f0;
  font-size: 12px;
}

.pnl-item .label { color: #64748b; }
.pnl-item .value { font-weight: 600; color: #1e293b; }

.text-success { color: #10b981; }
.text-danger  { color: #ef4444; }
</style>
