<template>
  <div class="backtest-view">
    <div class="page-header">
      <div class="header-left">
        <h2>策略回测</h2>
        <el-tag type="info" size="small">
          基于历史数据验证交易策略
        </el-tag>
      </div>
    </div>

    <el-row :gutter="20">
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
          :current-run-id="currentRunId"
          :initial-capital="backtestForm.initialCapital"
        />
      </el-col>
    </el-row>

    <div style="margin-top: 16px">
      <BacktestRunHistoryPanel />
    </div>
  </div>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import { createBacktestRunV2, getBacktestRunV2, getAvailableStrategies } from '@/api/backtest'
import BacktestRunHistoryPanel from '@/components/BacktestRunHistoryPanel.vue'
import BacktestConfigPanel from './components/BacktestConfigPanel.vue'
import BacktestResultPanel from './components/BacktestResultPanel.vue'

const strategies = ref([
  { label: 'MACD 策略', value: 'MACD', disabled: false },
  { label: 'RSI 策略', value: 'RSI', disabled: false },
  { label: '布林带策略', value: 'BOLLINGER', disabled: false },
  { label: 'KDJ 策略', value: 'KDJ', disabled: false }
])

const configPanelRef = ref(null)
const loading = ref(false)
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
const currentRunId = ref('')

const runBacktest = async () => {
  const valid = await configPanelRef.value?.validate?.()
  if (!valid) return

  if (backtestForm.startTime >= backtestForm.endTime) {
    ElMessage.warning('开始时间必须早于结束时间')
    return
  }

  loading.value = true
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

    const runResp = await createBacktestRunV2(params)
    const runId = runResp?.runId || runResp?.data?.runId
    if (!runId) {
      ElMessage.error(runResp?.message || '回测创建失败')
      return
    }

    currentRunId.value = runId
    const detailResp = await getBacktestRunV2(runId)
    const result = normalizeBacktestResponse(detailResp)
    if (!result) {
      ElMessage.error(detailResp?.message || '回测失败')
      return
    }

    backtestResult.value = result
    ElMessage.success('回测完成')
  } catch (error) {
    console.error('回测错误:', error)
    ElMessage.error('回测请求失败: ' + (error.message || '未知错误'))
  } finally {
    loading.value = false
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

const loadStrategies = async () => {
  try {
    const res = await getAvailableStrategies()
    const strategyList = Array.isArray(res) ? res : (res?.data || [])

    if (Array.isArray(strategyList) && strategyList.length > 0) {
      strategies.value = strategyList
        .map(s => {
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
    console.warn('加载策略列表失败，使用默认列表:', error)
  }
}

onMounted(() => {
  loadStrategies()
})
</script>

<style scoped>
.backtest-view {
  padding: 0;
}

.page-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 20px;
  padding: 16px 20px;
  background: #fff;
  border-radius: 8px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.05);
}

.header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.header-left h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  color: #1e293b;
}

@media (max-width: 992px) {
  .el-col:first-child {
    margin-bottom: 16px;
  }
}

@media (max-width: 768px) {
  .page-header {
    flex-direction: column;
    align-items: flex-start;
    gap: 10px;
  }

  .header-left {
    width: 100%;
  }
}
</style>
