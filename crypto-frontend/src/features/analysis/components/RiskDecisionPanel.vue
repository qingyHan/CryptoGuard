<template>
  <el-card shadow="hover" class="risk-card">
    <template #header>
      <div class="card-header">
        <div>
          <span class="card-title">实时风控决策</span>
          <span class="card-subtitle">{{ data?.symbol || '-' }}</span>
        </div>
        <div class="header-tags">
          <el-tag :type="statusType" size="small">{{ statusText }}</el-tag>
          <el-tag :type="riskType" size="small">{{ riskText }}</el-tag>
        </div>
      </div>
    </template>

    <div class="risk-hero">
      <div class="intent-block">
        <span>执行意图</span>
        <strong>{{ actionText }}</strong>
        <small>{{ sideText }}</small>
      </div>
      <div class="confidence-block">
        <span>信号置信度</span>
        <el-progress
          aria-label="风险决策信号置信度"
          :percentage="confidence"
          :stroke-width="8"
          :color="confidenceColor"
        />
      </div>
    </div>

    <div class="order-grid">
      <div class="order-metric">
        <span>建议名义本金</span>
        <strong>{{ formatMoney(orderIntent.positionNotional) }}</strong>
      </div>
      <div class="order-metric">
        <span>数量</span>
        <strong>{{ formatQuantity(orderIntent.positionSize) }}</strong>
      </div>
      <div class="order-metric">
        <span>最大亏损</span>
        <strong class="loss">{{ formatMoney(orderIntent.maxLossAmount) }}</strong>
      </div>
      <div class="order-metric">
        <span>风险预算</span>
        <strong>{{ formatPct(profile.riskPct) }}</strong>
      </div>
    </div>

    <div class="price-ladder">
      <div class="ladder-point stop">
        <span>止损</span>
        <strong>{{ formatPrice(orderIntent.stopLossPrice) }}</strong>
      </div>
      <div class="ladder-line" />
      <div class="ladder-point entry">
        <span>入场参考</span>
        <strong>{{ formatPrice(orderIntent.entryPrice) }}</strong>
      </div>
      <div class="ladder-line" />
      <div class="ladder-point target">
        <span>止盈</span>
        <strong>{{ formatPrice(orderIntent.takeProfitPrice) }}</strong>
      </div>
    </div>

    <div class="profile-row">
      <div>
        <span>账户权益</span>
        <strong>{{ formatMoney(profile.accountEquity) }}</strong>
      </div>
      <div>
        <span>止损距离</span>
        <strong>{{ formatBps(profile.stopDistanceBps) }}</strong>
      </div>
      <div>
        <span>盈亏比</span>
        <strong>{{ formatRatio(profile.rewardRiskRatio) }}</strong>
      </div>
      <div>
        <span>名义本金上限</span>
        <strong>{{ formatMoney(profile.maxNotional) }}</strong>
      </div>
    </div>

    <div class="config-row">
      <div>
        <span>配置版本</span>
        <strong>{{ riskConfig.configVersion || 'risk-default' }}</strong>
      </div>
      <div>
        <span>配置来源</span>
        <strong>{{ riskConfig.source || 'DEFAULTS' }}</strong>
      </div>
      <div>
        <span>账户适配器</span>
        <strong>{{
          accountSnapshot.provider || riskConfig.accountProvider || 'CONFIG_FALLBACK'
        }}</strong>
      </div>
      <div>
        <span>账户快照</span>
        <el-tag :type="accountSnapshot.available ? 'success' : 'info'" size="small">
          {{ accountSnapshot.available ? '已接入' : '未接入' }}
        </el-tag>
      </div>
    </div>

    <div class="portfolio-row">
      <div class="portfolio-metric gate">
        <span>预交易门禁</span>
        <el-tag :type="gateType" size="small">{{ gateText }}</el-tag>
      </div>
      <div class="portfolio-metric">
        <span>组合敞口</span>
        <strong>{{ formatPctValue(portfolioRisk.projectedExposurePct) }}</strong>
      </div>
      <div class="portfolio-metric">
        <span>VaR 95</span>
        <strong>{{ formatMoney(portfolioRisk.valueAtRisk95) }}</strong>
      </div>
      <div class="portfolio-metric">
        <span>ES 95</span>
        <strong>{{ formatMoney(portfolioRisk.expectedShortfall95) }}</strong>
      </div>
    </div>

    <div v-if="reasons.length" class="reason-row">
      <el-tag v-for="reason in reasons" :key="reason" size="small" type="warning">
        {{ reason }}
      </el-tag>
    </div>
  </el-card>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  data: { type: Object, default: () => ({}) }
})

const orderIntent = computed(() => props.data?.orderIntent || {})
const profile = computed(() => props.data?.riskProfile || {})
const portfolioRisk = computed(() => props.data?.portfolioRisk || {})
const preTradeGate = computed(() => props.data?.preTradeGate || {})
const riskConfig = computed(() => props.data?.riskConfig || {})
const accountSnapshot = computed(() => props.data?.accountSnapshot || {})
const reasons = computed(() => (Array.isArray(props.data?.reasons) ? props.data.reasons : []))
const confidence = computed(() => Math.max(0, Math.min(Number(props.data?.confidence || 0), 100)))

const statusText = computed(() => {
  const status = String(props.data?.decisionStatus || 'WATCH_ONLY')
  return (
    {
      READY: '可执行',
      WATCH_ONLY: '观察',
      BLOCKED: '阻断'
    }[status] || status
  )
})

const riskText = computed(() => {
  const level = String(props.data?.riskLevel || 'UNKNOWN')
  return (
    {
      LOW: '低风险',
      MEDIUM: '中风险',
      HIGH: '高风险',
      CRITICAL: '高危',
      UNKNOWN: '未知'
    }[level] || level
  )
})

const actionText = computed(() => {
  const action = String(props.data?.action || 'NO_TRADE')
  return (
    {
      OPEN_LONG: '开多',
      OPEN_SHORT: '开空',
      NO_TRADE: '不交易'
    }[action] || action
  )
})

const sideText = computed(() => {
  const side = String(props.data?.side || 'FLAT')
  return (
    {
      LONG: 'LONG',
      SHORT: 'SHORT',
      FLAT: 'FLAT'
    }[side] || side
  )
})

const statusType = computed(() => {
  const status = String(props.data?.decisionStatus || '')
  if (status === 'READY') return 'success'
  if (status === 'BLOCKED') return 'danger'
  return 'warning'
})

const riskType = computed(() => {
  const level = String(props.data?.riskLevel || '')
  if (level === 'LOW') return 'success'
  if (level === 'MEDIUM') return 'warning'
  if (level === 'HIGH' || level === 'CRITICAL') return 'danger'
  return 'info'
})

const gateText = computed(() => {
  const status = String(preTradeGate.value?.status || 'PASS')
  return (
    {
      PASS: '通过',
      WARN: '警告',
      BLOCK: '阻断'
    }[status] || status
  )
})

const gateType = computed(() => {
  const status = String(preTradeGate.value?.status || 'PASS')
  if (status === 'PASS') return 'success'
  if (status === 'BLOCK') return 'danger'
  return 'warning'
})

const confidenceColor = computed(() => {
  if (confidence.value >= 70) return 'var(--color-success)'
  if (confidence.value >= 45) return 'var(--color-brand-500)'
  return 'var(--color-warning)'
})

const formatPrice = (value) => {
  const number = Number(value || 0)
  if (!Number.isFinite(number) || number <= 0) return '-'
  return `$${number.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 8 })}`
}

const formatMoney = (value) => {
  const number = Number(value || 0)
  if (!Number.isFinite(number)) return '-'
  return `$${number.toLocaleString(undefined, { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

const formatQuantity = (value) => {
  const number = Number(value || 0)
  if (!Number.isFinite(number) || number <= 0) return '-'
  return number.toLocaleString(undefined, { minimumFractionDigits: 0, maximumFractionDigits: 8 })
}

const formatPct = (value) => {
  const number = Number(value || 0)
  return `${number.toFixed(2)}%`
}

const formatPctValue = (value) => {
  const number = Number(value || 0)
  if (!Number.isFinite(number)) return '-'
  return `${number.toFixed(2)}%`
}

const formatBps = (value) => {
  const number = Number(value || 0)
  return `${number.toFixed(0)} bps`
}

const formatRatio = (value) => {
  const number = Number(value || 0)
  return number > 0 ? `1:${number.toFixed(1)}` : '-'
}
</script>

<style scoped>
.risk-card {
  border: 1px solid var(--color-border-base);
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text-primary);
}

.card-subtitle {
  margin-left: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.header-tags {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.risk-hero {
  display: grid;
  grid-template-columns: 150px minmax(180px, 1fr);
  gap: 16px;
  align-items: center;
  margin-bottom: 14px;
}

.intent-block {
  min-height: 86px;
  padding: 12px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-hover);
  display: flex;
  flex-direction: column;
  justify-content: center;
}

.intent-block span,
.confidence-block span,
.order-metric span,
.profile-row span,
.ladder-point span {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.intent-block strong {
  margin-top: 4px;
  font-size: 22px;
  color: var(--color-text-primary);
}

.intent-block small {
  margin-top: 2px;
  font-size: 12px;
  /* 使用语义强调文字色；深色主题下主色蓝用于填充按钮，直接作为小字号文字对比度不足。 */
  color: var(--color-accent-text);
  font-weight: 700;
}

.confidence-block {
  min-width: 0;
}

.order-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.order-metric {
  min-width: 0;
  padding: 10px;
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
}

.order-metric strong {
  display: block;
  margin-top: 6px;
  font-size: 15px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  word-break: break-word;
}

.order-metric .loss {
  color: var(--color-down);
}

.price-ladder {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 28px minmax(0, 1fr) 28px minmax(0, 1fr);
  align-items: center;
  margin-bottom: 14px;
}

.ladder-point {
  min-width: 0;
  padding: 10px;
  border-radius: var(--radius-lg);
  border: 1px solid var(--color-border-base);
  background: var(--color-bg-hover);
}

.ladder-point strong {
  display: block;
  margin-top: 4px;
  font-size: 14px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  word-break: break-word;
}

.ladder-point.stop {
  border-color: var(--color-down-border);
  background: var(--color-down-bg);
}

.ladder-point.target {
  border-color: var(--color-up-border);
  background: var(--color-up-bg);
}

.ladder-point.entry {
  border-color: var(--color-border-focus);
  background: color-mix(in srgb, var(--color-brand-500) 10%, var(--color-bg-card));
}

.ladder-line {
  height: 1px;
  background: var(--color-border-strong);
}

.profile-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
}

.profile-row div,
.config-row div {
  min-width: 0;
  padding-top: 8px;
  border-top: 1px solid var(--color-border-light);
}

.profile-row strong,
.config-row strong {
  display: block;
  margin-top: 4px;
  font-size: 13px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  word-break: break-word;
}

.config-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.config-row span {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.portfolio-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-top: 12px;
}

.portfolio-metric {
  min-width: 0;
  padding: 10px;
  border: 1px solid var(--color-border-base);
  border-radius: var(--radius-lg);
  background: var(--color-bg-card);
}

.portfolio-metric span {
  display: block;
  margin-bottom: 5px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.portfolio-metric strong {
  font-size: 14px;
  color: var(--color-text-primary);
  font-family: var(--font-mono);
  word-break: break-word;
}

.portfolio-metric.gate {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.portfolio-metric.gate span {
  margin-bottom: 0;
}

.reason-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 12px;
}

@media (max-width: 1024px) {
  .risk-hero,
  .order-grid,
  .profile-row,
  .portfolio-row {
    grid-template-columns: 1fr 1fr;
  }

  .price-ladder {
    grid-template-columns: 1fr;
    gap: 8px;
  }

  .ladder-line {
    display: none;
  }
}

@media (max-width: 640px) {
  .card-header {
    align-items: flex-start;
    flex-direction: column;
  }

  .risk-hero,
  .order-grid,
  .profile-row,
  .portfolio-row {
    grid-template-columns: 1fr;
  }
}
</style>
