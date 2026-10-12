<template>
  <PageShell
    :data-state="starting ? DATA_STATES.LOADING : accountDataState.state"
    :aria-busy="starting"
  >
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
              <el-select
                v-model="accountForm.strategyType"
                aria-label="模拟盘策略"
                style="width: 100%"
              >
                <el-option label="手动信号" value="MANUAL" />
                <el-option label="MACD" value="MACD" />
                <el-option label="RSI" value="RSI" />
              </el-select>
            </el-form-item>

            <el-form-item label="实时周期">
              <el-select
                v-model="accountForm.interval"
                aria-label="模拟盘实时周期"
                style="width: 100%"
              >
                <el-option label="1m" value="1m" />
                <el-option label="5m" value="5m" />
                <el-option label="15m" value="15m" />
              </el-select>
            </el-form-item>

            <div class="form-row">
              <el-form-item label="初始资金">
                <el-input-number
                  v-model="accountForm.initialCash"
                  aria-label="模拟盘初始资金"
                  :min="1"
                  :step="1000"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="仓位比例">
                <el-input-number
                  v-model="accountForm.positionSize"
                  aria-label="模拟盘仓位比例"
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
                  aria-label="模拟盘手续费率"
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
                  aria-label="模拟盘滑点基点"
                  :min="0"
                  :step="1"
                  style="width: 100%"
                />
              </el-form-item>
            </div>

            <el-button type="primary" :loading="starting" style="width: 100%" @click="startAccount">
              {{ accountId ? '按当前配置重新启动' : '启动模拟盘' }}
            </el-button>
          </el-form>

          <el-alert
            v-if="accountDataState.state === 'error'"
            title="来源模拟盘账户读取失败"
            description="请重试，或直接使用当前配置启动新的模拟盘会话。"
            type="warning"
            show-icon
            :closable="false"
            class="account-load-alert"
          >
            <template #default>
              <el-button link type="primary" @click="loadAccountFromRoute">重新读取</el-button>
            </template>
          </el-alert>

          <div v-if="accountId" class="session-strip">
            <span>Account</span>
            <strong>{{ accountId.slice(0, 12) }}</strong>
            <span>当前会话固定使用 {{ activeAccountConfig?.symbol }}</span>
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
              <strong>{{ activeAccountConfig?.interval || accountForm.interval }}</strong>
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
                <el-input-number
                  v-model="barForm.open"
                  aria-label="手动行情开盘价"
                  :min="0"
                  :step="10"
                  style="width: 100%"
                />
              </el-form-item>
              <el-form-item label="收盘价">
                <el-input-number
                  v-model="barForm.close"
                  aria-label="手动行情收盘价"
                  :min="0"
                  :step="10"
                  style="width: 100%"
                />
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
        <el-card
          v-if="snapshot?.sourceBacktestRunId"
          shadow="never"
          class="source-disclosure"
          role="note"
        >
          <strong>来源回测 {{ snapshot.sourceBacktestRunId.slice(0, 12) }}</strong>
          <span
            >策略 {{ snapshot.strategyType }} · {{ snapshot.symbol }} ·
            {{ snapshot.interval }}</span
          >
          <span>数据版本 {{ snapshot.sourceDataVersion || 'UNKNOWN' }}</span>
          <span>仅模拟；历史回测不代表未来表现；不会发送真实交易指令。</span>
        </el-card>
        <BacktestResultPanel
          :result="snapshot?.result || null"
          :current-run-id="accountId"
          :can-continue-in-paper-trading="false"
          :initial-capital="activeAccountConfig?.initialCash || accountForm.initialCash"
          title="模拟盘绩效"
          empty-description="启动模拟盘后等待实时 Bar"
        />
      </section>
    </div>
  </PageShell>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { PageShell } from '@/components/layout'
import SymbolSelector from '@/components/SymbolSelector.vue'
import BacktestResultPanel from '@/features/backtest/components/BacktestResultPanel.vue'
import {
  feedPaperTradingBar,
  feedPaperTradingRealtimeBar,
  getPaperTradingAccount,
  startPaperTradingAccount
} from '@/api/paperTrading'
import { trackKpiEvent } from '@/api/cognition'
import { formatDateTime } from '@/utils/datetime'
import { devWarn } from '@/utils/devLog'
import { createDataState, DATA_STATES } from '@/utils/dataState'

const signalOptions = ['BUY', 'HOLD', 'SELL']
const route = useRoute()

const starting = ref(false)
const submitting = ref(false)
const realtimeSubmitting = ref(false)
const accountId = ref('')
const snapshot = ref(null)
const activeAccountConfig = ref(null)
const accountLoadError = ref(false)
const accountDataState = computed(() =>
  createDataState({
    state: starting.value
      ? DATA_STATES.LOADING
      : accountLoadError.value
        ? DATA_STATES.ERROR
        : accountId.value
          ? DATA_STATES.SUCCESS
          : DATA_STATES.EMPTY,
    data: activeAccountConfig.value,
    errorCode: accountLoadError.value ? 'paper_trading_account_unavailable' : null,
    retryable: accountLoadError.value
  })
)
const feedMode = ref('REALTIME')
let accountRequestSequence = 0
let disposed = false
onBeforeUnmount(() => {
  disposed = true
  accountRequestSequence += 1
})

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

const loadAccountFromRoute = async () => {
  if (disposed) return
  const requestedAccountId = typeof route.query.accountId === 'string' ? route.query.accountId : ''
  if (!requestedAccountId) return
  const sequence = ++accountRequestSequence
  starting.value = true
  accountLoadError.value = false
  try {
    const response = await getPaperTradingAccount(requestedAccountId)
    if (disposed || sequence !== accountRequestSequence) return
    const data = unwrapSnapshot(response)
    if (!data) {
      accountLoadError.value = true
      ElMessage.error(response?.message || '模拟盘账户不可用')
      return
    }
    accountId.value = data.accountId
    snapshot.value = data
    activeAccountConfig.value = {
      symbol: data.symbol,
      strategyType: data.strategyType,
      interval: data.interval,
      initialCash: data.initialCash
    }
    Object.assign(accountForm, activeAccountConfig.value)
  } catch (error) {
    if (disposed || sequence !== accountRequestSequence) return
    accountLoadError.value = true
    devWarn('读取来源模拟盘账户失败:', error)
    ElMessage.error(error?.response?.data?.message || error?.message || '模拟盘账户不可用')
  } finally {
    if (!disposed && sequence === accountRequestSequence) starting.value = false
  }
}

const unwrapSnapshot = (response) => {
  const data = response?.data ?? response
  if (!data || typeof data !== 'object' || Array.isArray(data) || !data.accountId) {
    throw new Error('模拟盘响应格式无效')
  }
  return data
}

const startAccount = async () => {
  if (disposed) return
  const sequence = ++accountRequestSequence
  starting.value = true
  try {
    const requestedConfig = { ...accountForm }
    const response = await startPaperTradingAccount(requestedConfig)
    if (disposed || sequence !== accountRequestSequence) return
    const data = unwrapSnapshot(response)
    accountId.value = data.accountId
    accountLoadError.value = false
    activeAccountConfig.value = requestedConfig
    snapshot.value = data
    ElMessage.success('模拟盘已启动')
  } catch (error) {
    if (disposed || sequence !== accountRequestSequence) return
    ElMessage.error(error?.message || '模拟盘启动失败')
  } finally {
    if (!disposed && sequence === accountRequestSequence) starting.value = false
  }
}

const feedRealtimeBar = async () => {
  if (disposed || starting.value || submitting.value || realtimeSubmitting.value) return
  if (!accountId.value) {
    ElMessage.warning('请先启动模拟盘')
    return
  }
  realtimeSubmitting.value = true
  const startedAt = Date.now()
  const sessionConfig = activeAccountConfig.value || accountForm
  const requestedAccountId = accountId.value
  try {
    const response = await feedPaperTradingRealtimeBar(requestedAccountId, {
      interval: sessionConfig.interval,
      signalSource: defaultSignalSource()
    })
    if (disposed || requestedAccountId !== accountId.value) return
    const nextSnapshot = unwrapSnapshot(response)
    snapshot.value = nextSnapshot
    recordPaperTradingKpi(nextSnapshot, Date.now() - startedAt, {
      feedMode: 'REALTIME',
      signalSource: defaultSignalSource(),
      interval: sessionConfig.interval
    })
    if (!disposed) ElMessage.success('实时 Bar 已写入')
  } catch (error) {
    if (!disposed && requestedAccountId === accountId.value) {
      ElMessage.error(error?.message || '实时 Bar 写入失败')
    }
  } finally {
    if (!disposed) realtimeSubmitting.value = false
  }
}

const submitBar = async () => {
  if (disposed || starting.value || submitting.value || realtimeSubmitting.value) return
  if (!accountId.value) {
    ElMessage.warning('请先启动模拟盘')
    return
  }
  submitting.value = true
  const startedAt = Date.now()
  const barTimestamp = Date.now()
  const sessionConfig = activeAccountConfig.value || accountForm
  const requestedAccountId = accountId.value
  const requestedSignal = barForm.signal
  try {
    const response = await feedPaperTradingBar(requestedAccountId, {
      timestamp: barTimestamp,
      open: barForm.open,
      close: barForm.close,
      signal: requestedSignal,
      signalLabel: `MANUAL ${requestedSignal}`,
      feedMode: 'MANUAL_DEBUG',
      interval: sessionConfig.interval,
      signalSource: 'MANUAL',
      dataSource: 'MANUAL',
      dataFreshnessMs: 0
    })
    if (disposed || requestedAccountId !== accountId.value) return
    const nextSnapshot = unwrapSnapshot(response)
    snapshot.value = nextSnapshot
    recordPaperTradingKpi(nextSnapshot, Date.now() - startedAt, {
      feedMode: 'MANUAL_DEBUG',
      signal: requestedSignal,
      signalSource: 'MANUAL',
      dataSource: 'MANUAL',
      dataFreshnessMs: 0,
      interval: sessionConfig.interval,
      decisionTriggerTimestamp: barTimestamp
    })
    if (!disposed) ElMessage.success('Bar 已写入')
  } catch (error) {
    if (!disposed && requestedAccountId === accountId.value) {
      ElMessage.error(error?.message || 'Bar 写入失败')
    }
  } finally {
    if (!disposed) submitting.value = false
  }
}

const recordPaperTradingKpi = (nextSnapshot, latencyMs, fallback = {}) => {
  const eventSnapshot = nextSnapshot || {}
  const result = eventSnapshot.result || {}
  const sessionConfig = activeAccountConfig.value || accountForm
  const signal = eventSnapshot.signal || fallback.signal || null
  const signalSource = eventSnapshot.signalSource || fallback.signalSource || defaultSignalSource()
  const interval = eventSnapshot.interval || fallback.interval || sessionConfig.interval
  const decisionTriggerTimestamp =
    eventSnapshot.lastBarTimestamp ?? fallback.decisionTriggerTimestamp ?? null
  const eventAccountId = eventSnapshot.accountId || accountId.value
  const eventSymbol = eventSnapshot.symbol || sessionConfig.symbol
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
      strategyType: eventSnapshot.strategyType || sessionConfig.strategyType,
      resultTotalReturnPct: toFiniteNumberOrNull(result.totalReturn),
      resultMaxDrawdownPct: toFiniteNumberOrNull(result.maxDrawdown),
      resultWinRatePct: toFiniteNumberOrNull(result.winRate),
      resultTotalTrades: toFiniteNumberOrNull(result.totalTrades),
      resultFinalCapital: toFiniteNumberOrNull(result.finalCapital)
    }
  }).catch((error) => {
    // KPI 旁路失败不能破坏模拟撮合主流程，但应保留可诊断信息。
    devWarn('记录模拟盘 KPI 失败:', error)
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

onMounted(loadAccountFromRoute)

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

.source-disclosure {
  display: grid;
  gap: 6px;
  border-color: var(--color-border-warning);
  color: var(--color-text-secondary);
}

.source-disclosure strong {
  color: var(--color-text-primary);
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: var(--text-md);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
}

.form-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.session-strip {
  margin-top: 16px;
  padding: 10px 12px;
  border: 1px solid var(--color-border-base);
  background: var(--color-bg-elevated);
  border-radius: var(--radius-md);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}

.session-strip strong {
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  font-size: var(--text-sm);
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
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-md);
  background: var(--color-bg-elevated);
  display: flex;
  flex-direction: column;
  justify-content: center;
  gap: 4px;
  min-width: 0;
}

.feed-status-item span {
  color: var(--color-text-secondary);
  font-size: var(--text-xs);
}

.feed-status-item strong {
  color: var(--color-text-primary);
  font-size: var(--text-sm);
  font-weight: var(--font-weight-semibold);
  overflow-wrap: anywhere;
}

.feed-action {
  margin-top: 2px;
}

@media (max-width: 1024px) {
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
