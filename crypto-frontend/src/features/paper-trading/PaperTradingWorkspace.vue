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
              <span class="card-title">实时 Bar</span>
              <el-tag size="small" :type="accountId ? 'success' : 'info'">
                {{ accountId ? 'RUNNING' : 'IDLE' }}
              </el-tag>
            </div>
          </template>

          <el-form label-position="top" :model="barForm">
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
import { reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { PageShell } from '@/components/layout'
import SymbolSelector from '@/components/SymbolSelector.vue'
import BacktestResultPanel from '@/features/backtest/components/BacktestResultPanel.vue'
import { feedPaperTradingBar, startPaperTradingAccount } from '@/api/paperTrading'

const signalOptions = ['BUY', 'HOLD', 'SELL']

const starting = ref(false)
const submitting = ref(false)
const accountId = ref('')
const snapshot = ref(null)

const accountForm = reactive({
  symbol: 'BTC-USDT',
  strategyType: 'MANUAL',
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

const submitBar = async () => {
  if (!accountId.value) {
    ElMessage.warning('请先启动模拟盘')
    return
  }
  submitting.value = true
  try {
    const response = await feedPaperTradingBar(accountId.value, {
      timestamp: Date.now(),
      open: barForm.open,
      close: barForm.close,
      signal: barForm.signal,
      signalLabel: `MANUAL ${barForm.signal}`
    })
    snapshot.value = response?.data || response
    ElMessage.success('Bar 已写入')
  } catch (error) {
    ElMessage.error(error?.message || 'Bar 写入失败')
  } finally {
    submitting.value = false
  }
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
