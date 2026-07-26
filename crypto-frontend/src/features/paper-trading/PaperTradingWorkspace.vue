<template>
  <PageShell>
    <div class="paper-trading-grid">
      <section class="control-column">
        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">模拟盘会话</span>
              <el-tag v-if="snapshot?.advisoryOnly" size="small" type="info">只读模拟</el-tag>
            </div>
          </template>

          <el-form label-position="top" :model="accountForm">
            <el-form-item label="交易对">
              <SymbolSelector v-model="accountForm.symbol" />
            </el-form-item>

            <el-form-item label="策略">
              <el-select v-model="accountForm.strategyType" style="width: 100%">
                <el-option label="手动信号" value="MANUAL" />
                <el-option label="MACD" value="MACD" />
                <el-option label="RSI" value="RSI" />
              </el-select>
            </el-form-item>

            <el-form-item label="实时周期">
              <el-select v-model="accountForm.interval" style="width: 100%">
                <el-option label="1m" value="1m" />
                <el-option label="5m" value="5m" />
                <el-option label="15m" value="15m" />
              </el-select>
            </el-form-item>

            <div class="form-row">
              <el-form-item label="初始资金">
                <el-input-number
                  v-model="accountForm.initialCash"
                  :min="1"
                  :step="1000"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="仓位比例">
                <el-input-number
                  v-model="accountForm.positionSize"
                  :min="0.01"
                  :max="1"
                  :step="0.05"
                  style="width: 100%"
                />
              </el-form-item>
            </div>

            <div class="form-row">
              <el-form-item label="手续费率">
                <el-input-number
                  v-model="accountForm.feeRate"
                  :min="0"
                  :max="0.1"
                  :step="0.0005"
                  :precision="4"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="滑点 bps">
                <el-input-number
                  v-model="accountForm.slippageBps"
                  :min="0"
                  :step="1"
                  style="width: 100%"
                />
              </el-form-item>
            </div>

            <el-button type="primary" :loading="starting" style="width: 100%" @click="startAccount">
              启动模拟盘
            </el-button>
          </el-form>

          <div v-if="accountId" class="session-strip">
            <span>Account</span>
            <strong>{{ accountId.slice(0, 12) }}</strong>
          </div>
        </el-card>

        <el-card shadow="hover">
          <template #header>
            <div class="card-header">
              <span class="card-title">实时喂数状态</span>
              <el-tag size="small" :type="accountId ? 'success' : 'info'">
                {{ accountId ? 'RUNNING' : 'IDLE' }}
              </el-tag>
            </div>
          </template>

          <div class="feed-mode-switch">
            <el-button
              :type="feedMode === 'REALTIME' ? 'primary' : ''"
              size="small"
              @click="feedMode = 'REALTIME'"
            >
              实时模式
            </el-button>
            <el-button
              :type="feedMode === 'MANUAL_DEBUG' ? 'warning' : ''"
              size="small"
              @click="feedMode = 'MANUAL_DEBUG'"
            >
              调试模式
            </el-button>
          </div>

          <div class="feed-status-grid">
            <div class="feed-status-item">
              <span>模式</span>
              <strong>{{ feedModeLabel }}</strong>
            </div>
            <div class="feed-status-item">
              <span>周期</span>
              <strong>{{ accountForm.interval }}</strong>
            </div>
            <div class="feed-status-item">
              <span>数据新鲜度</span>
              <strong>{{ freshnessLabel }}</strong>
            </div>
            <div class="feed-status-item">
              <span>信号来源</span>
              <strong>{{ signalSourceLabel }}</strong>
            </div>
            <div class="feed-status-item">
              <span>行情来源</span>
              <strong>{{ dataSourceLabel }}</strong>
            </div>
            <div class="feed-status-item">
              <span>最新 Bar</span>
              <strong>{{ lastBarLabel }}</strong>
            </div>
          </div>

          <div v-if="feedMode === 'REALTIME'" class="feed-action">
            <el-button
              type="success"
              :loading="realtimeSubmitting"
              :disabled="!accountId"
              style="width: 100%"
              @click="feedRealtimeBar"
            >
              拉取最新实时 Bar
            </el-button>
          </div>

          <el-form v-else label-position="top" :model="barForm">
            <div class="form-row">
              <el-form-item label="开盘价">
                <el-input-number v-model="barForm.open" :min="0" :step="10" style="width: 100%" />
              </el-form-item>
              <el-form-item label="收盘价">
                <el-input-number v-model="barForm.close" :min="0" :step="10" style="width: 100%" />
              </el-form-item>
            </div>

            <el-form-item label="信号">
              <el-segmented v-model="barForm.signal" :options="signalOptions" style="width: 100%" />
            </el-form-item>

            <el-button
              type="success"
              :loading="submitting"
              :disabled="!accountId"
              style="width: 100%"
              @click="submitBar"
            >
              写入 Bar
            </el-button>
          </el-form>
        </el-card>
      </section>

      <section class="performance-column">
        <BacktestResultPanel
          :result="snapshot?.result || null"
          :current-run-id="accountId"
          :initial-capital="accountForm.initialCash"
          title="模拟盘绩效"
          empty-description="启动模拟盘后等待实时 Bar"
        />
      </section>
    </div>
  </PageShell>
</template>

<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { PageShell } from '@/components/layout'
import SymbolSelector from '@/components/SymbolSelector.vue'
import BacktestResultPanel from '@/features/backtest/components/BacktestResultPanel.vue'
import {
  feedPaperTradingBar,
  feedPaperTradingRealtimeBar,
  startPaperTradingAccount
} from '@/api/paperTrading'
import { trackKpiEvent } from '@/api/cognition'
import { formatDateTime } from '@/utils/datetime'

const signalOptions = ['BUY', 'HOLD', 'SELL']

const starting = ref(false)
const submitting = ref(false)
const realtimeSubmitting = ref(false)
const accountId = ref('')
const snapshot = ref(null)
const feedMode = ref('REALTIME')

const accountForm = reactive({
  symbol: 'BTC-USDT',
  strategyType: 'MANUAL',
  interval: '1m',
  initialCash: 10000,
  feeRate: 0.001,
  slippageBps: 5,
  positionSize: 0.95
})

const barForm = reactive({
  open: 100,
  close: 100,
  signal: 'HOLD'
})

const feedModeLabel = computed(() => (feedMode.value === 'REALTIME' ? '实时模式' : '调试模式'))
const freshnessLabel = computed(() => formatFreshness(snapshot.value?.dataFreshnessMs))
const signalSourceLabel = computed(() => snapshot.value?.signalSource || defaultSignalSource())
const dataSourceLabel = computed(
  () => snapshot.value?.dataSource || (feedMode.value === 'REALTIME' ? '-' : 'MANUAL')
)
const lastBarLabel = computed(() => {
  const timestamp = snapshot.value?.lastBarTimestamp
  return timestamp ? formatDateTime(timestamp, { showDate: true, showSeconds: true }) : '-'
})

const startAccount = async () => {
  starting.value = true
  try {
    const response = await startPaperTradingAccount({ ...accountForm })
    const data = response?.data || response
    if (!data?.accountId) {
      ElMessage.error(response?.message || '模拟盘启动失败')
      return
    }
    accountId.value = data.accountId
    snapshot.value = data
    ElMessage.success('模拟盘已启动')
  } catch (error) {
    ElMessage.error(error?.message || '模拟盘启动失败')
  } finally {
    starting.value = false
  }
}

const feedRealtimeBar = async () => {
  if (!accountId.value) {
    ElMessage.warning('请先启动模拟盘')
    return
  }
  realtimeSubmitting.value = true
  const startedAt = Date.now()
  try {
    const response = await feedPaperTradingRealtimeBar(accountId.value, {
      interval: accountForm.interval,
      signalSource: defaultSignalSource()
    })
    const nextSnapshot = response?.data || response
    snapshot.value = nextSnapshot
    recordPaperTradingKpi(nextSnapshot, Date.now() - startedAt, {
      feedMode: 'REALTIME',
      signalSource: defaultSignalSource(),
      interval: accountForm.interval
    })
    ElMessage.success('实时 Bar 已写入')
  } catch (error) {
    ElMessage.error(error?.message || '实时 Bar 写入失败')
  } finally {
    realtimeSubmitting.value = false
  }
}

const submitBar = async () => {
  if (!accountId.value) {
    ElMessage.warning('请先启动模拟盘')
    return
  }
  submitting.value = true
  const startedAt = Date.now()
  const barTimestamp = Date.now()
  try {
    const response = await feedPaperTradingBar(accountId.value, {
      timestamp: barTimestamp,
      open: barForm.open,
      close: barForm.close,
      signal: barForm.signal,
      signalLabel: `MANUAL ${barForm.signal}`,
      feedMode: 'MANUAL_DEBUG',
      interval: accountForm.interval,
      signalSource: 'MANUAL',
      dataSource: 'MANUAL',
      dataFreshnessMs: 0
    })
    const nextSnapshot = response?.data || response
    snapshot.value = nextSnapshot
    recordPaperTradingKpi(nextSnapshot, Date.now() - startedAt, {
      feedMode: 'MANUAL_DEBUG',
      signal: barForm.signal,
      signalSource: 'MANUAL',
      dataSource: 'MANUAL',
      dataFreshnessMs: 0,
      interval: accountForm.interval,
      decisionTriggerTimestamp: barTimestamp
    })
    ElMessage.success('Bar 已写入')
  } catch (error) {
    ElMessage.error(error?.message || 'Bar 写入失败')
  } finally {
    submitting.value = false
  }
}

const recordPaperTradingKpi = (nextSnapshot, latencyMs, fallback = {}) => {
  const eventSnapshot = nextSnapshot || {}
  const result = eventSnapshot.result || {}
  const signal = eventSnapshot.signal || fallback.signal || null
  const signalSource = eventSnapshot.signalSource || fallback.signalSource || defaultSignalSource()
  const interval = eventSnapshot.interval || fallback.interval || accountForm.interval
  const decisionTriggerTimestamp =
    eventSnapshot.lastBarTimestamp ?? fallback.decisionTriggerTimestamp ?? null
  const eventAccountId = eventSnapshot.accountId || accountId.value
  const eventSymbol = eventSnapshot.symbol || accountForm.symbol
  void trackKpiEvent({
    eventType: 'paper_trading_signal',
    alertId: null,
    symbol: eventSymbol,
    latencyMs,
    extra: {
      source: 'paper-trading',
      accountId: eventAccountId,
      feedMode: eventSnapshot.feedMode || fallback.feedMode || feedMode.value,
      signal,
      signalSource,
      dataSource: eventSnapshot.dataSource || fallback.dataSource || null,
      dataFreshnessMs: eventSnapshot.dataFreshnessMs ?? fallback.dataFreshnessMs ?? null,
      interval,
      advisoryOnly: eventSnapshot.advisoryOnly === true,
      lastBarTimestamp: eventSnapshot.lastBarTimestamp || null,
      decisionTraceId: buildPaperTradingDecisionTraceId({
        accountId: eventAccountId,
        symbol: eventSymbol,
        interval,
        triggerTimestamp: decisionTriggerTimestamp,
        signalSource,
        signal
      }),
      decisionTriggerTimestamp,
      strategyType: eventSnapshot.strategyType || accountForm.strategyType,
      resultTotalReturnPct: toFiniteNumberOrNull(result.totalReturn),
      resultMaxDrawdownPct: toFiniteNumberOrNull(result.maxDrawdown),
      resultWinRatePct: toFiniteNumberOrNull(result.winRate),
      resultTotalTrades: toFiniteNumberOrNull(result.totalTrades),
      resultFinalCapital: toFiniteNumberOrNull(result.finalCapital)
    }
  })
}

const buildPaperTradingDecisionTraceId = ({
  accountId,
  symbol,
  interval,
  triggerTimestamp,
  signalSource,
  signal
}) => {
  return [
    'paper',
    accountId,
    symbol,
    interval,
    triggerTimestamp,
    signalSource,
    signal || 'UNSPECIFIED'
  ]
    .map(normalizeTracePart)
    .join(':')
}

const normalizeTracePart = (value) => {
  const text = value === null || value === undefined || value === '' ? 'UNSPECIFIED' : String(value)
  return text.trim().replace(/[^A-Za-z0-9_.-]/g, '_') || 'UNSPECIFIED'
}

const defaultSignalSource = () => {
  return 'SYSTEM'
}

const toFiniteNumberOrNull = (value) => {
  const numberValue = Number(value)
  return Number.isFinite(numberValue) ? numberValue : null
}

const formatFreshness = (value) => {
  if (value === null || value === undefined) return '-'
  const ms = Number(value)
  if (!Number.isFinite(ms)) return '-'
  if (ms < 1000) return `${Math.round(ms)} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1)} 秒`
  return `${Math.round(ms / 60_000)} 分钟`
}
</script>

<style scoped>
.paper-trading-grid {
  display: grid;
  grid-template-columns: minmax(280px, 360px) minmax(0, 1fr);
  gap: 20px;
  align-items: start;
}

.control-column,
.performance-column {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 650;
  color: #1e293b;
}

.form-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.session-strip {
  margin-top: 16px;
  padding: 10px 12px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  border-radius: 6px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  color: #64748b;
  font-size: 12px;
}

.session-strip strong {
  color: #0f172a;
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 13px;
}

.feed-mode-switch {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 12px;
}

.feed-status-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 14px;
}

.feed-status-item {
  min-height: 58px;
  padding: 9px 10px;
  border: 1px solid #e2e8f0;
  border-radius: 6px;
  background: #f8fafc;
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 4px;
  min-width: 0;
}

.feed-status-item span {
  color: #64748b;
  font-size: 12px;
}

.feed-status-item strong {
  color: #0f172a;
  font-size: 13px;
  font-weight: 650;
  overflow-wrap: anywhere;
}

.feed-action {
  margin-top: 2px;
}

@media (max-width: 1080px) {
  .paper-trading-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 640px) {
  .form-row {
    grid-template-columns: 1fr;
  }
}
</style>
