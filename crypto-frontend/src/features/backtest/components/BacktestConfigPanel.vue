<template>
  <el-card shadow="hover">
    <template #header>
      <div class="card-header">
        <span class="card-title">回测参数配置</span>
      </div>
    </template>

    <el-form ref="formRef" :model="form" :rules="rules" label-width="100px">
      <el-form-item label="回测策略" prop="strategy">
        <el-select
          v-model="form.strategy"
          aria-label="回测策略"
          placeholder="选择策略"
          style="width: 100%"
        >
          <el-option
            v-for="s in strategies"
            :key="s.value"
            :label="s.label"
            :value="s.value"
            :disabled="s.disabled"
          >
            <span>{{ s.label }}</span>
            <el-tag v-if="s.disabled" size="small" type="info" style="margin-left: 8px">
              开发中
            </el-tag>
          </el-option>
        </el-select>
      </el-form-item>

      <el-form-item label="交易对" prop="symbol">
        <SymbolSelector v-model="form.symbol" size="default" width="100%" />
      </el-form-item>

      <el-form-item label="开始时间" prop="startTime">
        <el-date-picker
          v-model="form.startTime"
          type="datetime"
          placeholder="选择开始时间"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item label="结束时间" prop="endTime">
        <el-date-picker
          v-model="form.endTime"
          type="datetime"
          placeholder="选择结束时间"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item label="数据源" prop="dataSource">
        <el-select v-model="form.dataSource" aria-label="回测数据源" style="width: 100%">
          <el-option label="K线数据" value="KLINE" />
          <el-option label="成交明细(Tick)" value="TRADE" />
        </el-select>
      </el-form-item>

      <el-form-item label="引擎模式" prop="engineMode">
        <el-select v-model="form.engineMode" aria-label="回测引擎模式" style="width: 100%">
          <el-option label="BAR" value="BAR" />
          <el-option label="TICK" value="TICK" />
        </el-select>
      </el-form-item>

      <el-form-item label="K线周期" prop="interval">
        <el-select
          v-model="form.interval"
          aria-label="K 线周期"
          style="width: 100%"
          :disabled="form.engineMode === 'TICK'"
        >
          <el-option label="1分钟" value="1m" />
          <el-option label="5分钟" value="5m" />
          <el-option label="15分钟" value="15m" />
          <el-option label="1小时" value="1h" />
        </el-select>
      </el-form-item>

      <el-form-item label="初始资金" prop="initialCapital">
        <el-input-number
          v-model="form.initialCapital"
          aria-label="初始资金"
          :min="1000"
          :max="10000000"
          :step="1000"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item label="手续费率">
        <el-input-number
          v-model="form.feeRate"
          aria-label="手续费率"
          :min="0"
          :max="0.01"
          :step="0.0001"
          :precision="4"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item label="滑点(bps)">
        <el-input-number
          v-model="form.slippageBps"
          aria-label="滑点基点"
          :min="0"
          :max="50"
          :step="1"
          style="width: 100%"
        />
      </el-form-item>

      <el-form-item label="仓位比例">
        <el-input-number
          v-model="form.positionSize"
          aria-label="仓位比例"
          :min="0.1"
          :max="1"
          :step="0.05"
          :precision="2"
          style="width: 100%"
        />
      </el-form-item>

      <template v-if="form.strategy === 'MACD'">
        <el-divider>MACD 参数</el-divider>
        <el-form-item label="快线周期">
          <el-input-number
            v-model="form.fastPeriod"
            aria-label="MACD 快线周期"
            :min="5"
            :max="20"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="慢线周期">
          <el-input-number
            v-model="form.slowPeriod"
            aria-label="MACD 慢线周期"
            :min="20"
            :max="50"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="信号线周期">
          <el-input-number
            v-model="form.signalPeriod"
            aria-label="MACD 信号周期"
            :min="5"
            :max="15"
            style="width: 100%"
          />
        </el-form-item>
      </template>

      <template v-if="form.strategy === 'RSI'">
        <el-divider>RSI 参数</el-divider>
        <el-form-item label="RSI周期">
          <el-input-number
            v-model="form.rsiPeriod"
            aria-label="RSI 周期"
            :min="5"
            :max="30"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="超卖阈值">
          <el-input-number
            v-model="form.oversoldThreshold"
            aria-label="RSI 超卖阈值"
            :min="10"
            :max="40"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="超买阈值">
          <el-input-number
            v-model="form.overboughtThreshold"
            aria-label="RSI 超买阈值"
            :min="60"
            :max="90"
            style="width: 100%"
          />
        </el-form-item>
      </template>

      <el-form-item>
        <el-button type="primary" :loading="loading" style="width: 100%" @click="$emit('run')">
          <el-icon><VideoPlay /></el-icon>
          开始回测
        </el-button>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<script setup>
import { ref } from 'vue'
import { VideoPlay } from '@element-plus/icons-vue'
import SymbolSelector from '@/components/SymbolSelector.vue'

defineProps({
  form: {
    type: Object,
    required: true
  },
  rules: {
    type: Object,
    required: true
  },
  strategies: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  }
})

defineEmits(['run'])

const formRef = ref(null)

const validate = () => {
  return formRef.value?.validate?.().catch(() => false)
}

defineExpose({ validate })
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.card-title {
  font-size: var(--text-md);
  font-weight: var(--font-weight-semibold);
  color: var(--color-text-primary);
}
</style>
