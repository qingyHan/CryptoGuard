<template>
  <PageShell :data-state="backtestDataState.state" :aria-busy="loading">
    <div v-if="strategyLoadWarning" class="strategy-load-warning" role="status">
      <el-alert :title="strategyLoadWarning" type="warning" :closable="false" show-icon />
      <el-button plain @click="loadStrategies">重新读取策略目录</el-button>
    </div>

    <el-row :gutter="16">
      <el-col :xs="24" :lg="8">
        <BacktestConfigPanel
          ref="configPanelRef"
          :form="backtestForm"
          :rules="formRules"
          :strategies="strategies"
          :loading="loading"
          @run="runBacktest"
        />
      </el-col>

      <el-col :xs="24" :lg="16">
        <BacktestResultPanel
          :result="backtestResult"
          :data-state="backtestDataState"
          :current-run-id="currentRunId"
          :initial-capital="resultInitialCapital"
          :creating-paper-account="creatingPaperAccount"
          @continue-paper-trading="continueInPaperTrading"
        />
      </el-col>
    </el-row>

    <div class="run-history-section">
      <BacktestRunHistoryPanel />
    </div>
  </PageShell>
</template>

<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { createDataState, DATA_STATES } from '@/utils/dataState'
import {
  createBacktestRun,
  createPaperTradingAccountFromBacktest,
  getBacktestRun,
  getAvailableStrategies
} from '@/api/backtest'
import { parsePaperTradingAccountResponse } from '@/contracts/paperTrading'
import { PageShell } from '@/components/layout'
import { devError, devWarn } from '@/utils/devLog'
import BacktestRunHistoryPanel from '@/features/backtest/components/BacktestRunHistoryPanel.vue'
import BacktestConfigPanel from './components/BacktestConfigPanel.vue'
import BacktestResultPanel from './components/BacktestResultPanel.vue'

const strategies = ref([
  { label: 'MACD 策略', value: 'MACD', disabled: false },
  { label: 'RSI 策略', value: 'RSI', disabled: false },
  { label: '布林带策略', value: 'BOLLINGER', disabled: false },
  { label: 'KDJ 策略', value: 'KDJ', disabled: false }
])

const configPanelRef = ref(null)
const router = useRouter()
const loading = ref(false)
const creatingPaperAccount = ref(false)
const strategyLoadWarning = ref('')
const backtestForm = reactive({
  strategy: 'MACD',
  symbol: 'BTC-USDT',
  startTime: new Date(Date.now() - 24 * 60 * 60 * 1000),
  endTime: new Date(),
  dataSource: 'KLINE',
  engineMode: 'BAR',
  interval: '1m',
  initialCapital: 10000,
  feeRate: 0.001,
  slippageBps: 5,
  positionSize: 0.95,
  fastPeriod: 12,
  slowPeriod: 26,
  signalPeriod: 9,
  rsiPeriod: 14,
  oversoldThreshold: 30,
  overboughtThreshold: 70
})

const formRules = {
  strategy: [{ required: true, message: '请选择策略', trigger: 'change' }],
  symbol: [{ required: true, message: '请选择交易对', trigger: 'change' }],
  startTime: [{ required: true, message: '请选择开始时间', trigger: 'change' }],
  endTime: [{ required: true, message: '请选择结束时间', trigger: 'change' }],
  dataSource: [{ required: true, message: '请选择数据源', trigger: 'change' }],
  engineMode: [{ required: true, message: '请选择引擎模式', trigger: 'change' }],
  interval: [{ required: true, message: '请选择K线周期', trigger: 'change' }],
  initialCapital: [{ required: true, message: '请输入初始资金', trigger: 'blur' }]
}

const backtestResult = ref(null)
const resultInitialCapital = ref(backtestForm.initialCapital)
const currentRunId = ref('')
const backtestError = ref(false)
let backtestRunSequence = 0
let disposed = false
onBeforeUnmount(() => {
  disposed = true
  backtestRunSequence += 1
})
const backtestDataState = computed(() =>
  createDataState({
    state: loading.value
      ? DATA_STATES.LOADING
      : backtestError.value
        ? DATA_STATES.ERROR
        : backtestResult.value
          ? DATA_STATES.SUCCESS
          : DATA_STATES.EMPTY,
    data: backtestResult.value,
    errorCode: backtestError.value ? 'backtest_run_unavailable' : null,
    retryable: backtestError.value
  })
)

const runBacktest = async () => {
  if (disposed) return
  const valid = await configPanelRef.value?.validate?.()
  if (disposed || !valid) return

  if (backtestForm.startTime >= backtestForm.endTime) {
    ElMessage.warning('开始时间必须早于结束时间')
    return
  }

  const sequence = ++backtestRunSequence
  loading.value = true
  backtestError.value = false
  backtestResult.value = null
  currentRunId.value = ''
  try {
    const params = {
      strategyType: backtestForm.strategy,
      symbol: backtestForm.symbol,
      startTime: backtestForm.startTime.getTime(),
      endTime: backtestForm.endTime.getTime(),
      interval: backtestForm.interval,
      dataSource: backtestForm.dataSource,
      engineMode: backtestForm.engineMode,
      initialCash: backtestForm.initialCapital,
      feeRate: backtestForm.feeRate,
      slippageBps: backtestForm.slippageBps,
      positionSize: backtestForm.positionSize,
      strategyParams: {}
    }

    if (backtestForm.strategy === 'MACD') {
      params.strategyParams = {
        fastPeriod: backtestForm.fastPeriod,
        slowPeriod: backtestForm.slowPeriod,
        signalPeriod: backtestForm.signalPeriod
      }
    } else if (backtestForm.strategy === 'RSI') {
      params.strategyParams = {
        rsiPeriod: backtestForm.rsiPeriod,
        oversoldThreshold: backtestForm.oversoldThreshold,
        overboughtThreshold: backtestForm.overboughtThreshold
      }
    }

    const runResp = await createBacktestRun(params)
    if (disposed || sequence !== backtestRunSequence) return
    const runId = runResp?.runId || runResp?.data?.runId
    if (!runId) {
      backtestError.value = true
      ElMessage.error(runResp?.message || '回测创建失败')
      return
    }

    const detailResp = await getBacktestRun(runId)
    if (disposed || sequence !== backtestRunSequence) return
    const result = normalizeBacktestResponse(detailResp)
    if (!result) {
      backtestError.value = true
      ElMessage.error(detailResp?.message || '回测失败')
      return
    }

    backtestResult.value = result
    resultInitialCapital.value = params.initialCash
    currentRunId.value = runId
    ElMessage.success('回测完成')
  } catch (error) {
    if (disposed || sequence !== backtestRunSequence) return
    backtestError.value = true
    devError('回测错误:', error)
    ElMessage.error('回测请求失败: ' + (error.message || '未知错误'))
  } finally {
    if (!disposed && sequence === backtestRunSequence) loading.value = false
  }
}

const continueInPaperTrading = async (runId) => {
  if (disposed || creatingPaperAccount.value) return
  if (!/^[a-f0-9]{32}$/.test(runId || '')) {
    ElMessage.warning('当前回测运行不可用于创建模拟盘')
    return
  }
  creatingPaperAccount.value = true
  try {
    const response = await createPaperTradingAccountFromBacktest(runId)
    if (disposed) return
    const snapshot = parsePaperTradingAccountResponse(response)
    await router.push({ name: 'PaperTrading', query: { accountId: snapshot.accountId } })
  } catch (error) {
    if (disposed) return
    devError('从回测创建模拟盘失败:', error)
    ElMessage.error(error?.response?.data?.message || error?.message || '模拟盘账户创建失败')
  } finally {
    if (!disposed) creatingPaperAccount.value = false
  }
}

const normalizeBacktestResponse = (response) => {
  if (!response) return null
  if (response.success && (response.result || response.data)) {
    return response.result || response.data
  }
  if (response.totalReturn !== undefined || response.equityCurve || response.trades) {
    return response
  }
  if (response.data && (response.data.totalReturn !== undefined || response.data.equityCurve)) {
    return response.data
  }
  return null
}

let strategyRequestSequence = 0
const loadStrategies = async () => {
  if (disposed) return
  const sequence = ++strategyRequestSequence
  strategyLoadWarning.value = ''
  try {
    const res = await getAvailableStrategies()
    if (disposed || sequence !== strategyRequestSequence) return
    const strategyList = res

    if (Array.isArray(strategyList) && strategyList.length > 0) {
      strategies.value = strategyList
        .map((s) => {
          if (typeof s === 'string') {
            return {
              label: s,
              value: s.toUpperCase(),
              disabled: false
            }
          }
          const value = String(s?.id || s?.code || s?.name || '').toUpperCase()
          if (!value) {
            return null
          }
          return {
            label: s?.name || value,
            value,
            disabled: s?.description?.includes('开发中') || false
          }
        })
        .filter(Boolean)
    }
  } catch (error) {
    if (disposed || sequence !== strategyRequestSequence) return
    devWarn('加载策略列表失败，使用默认列表:', error)
    strategyLoadWarning.value = '策略目录暂不可用，当前使用内置策略清单；回测参数与结果不受影响。'
  }
}

onMounted(() => {
  loadStrategies()
})
</script>

<style scoped>
/* 顶部由 PageShell 统一；本页只保留栅格响应式 */

.strategy-load-warning {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}

.strategy-load-warning .el-alert {
  flex: 1;
}

.run-history-section {
  margin-top: var(--space-4);
}

@media (max-width: 1024px) {
  .el-col:first-child {
    margin-bottom: var(--space-4);
  }
}
</style>
