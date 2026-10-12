<template>
  <PageShell :data-state="strategiesDataState.state" :aria-busy="loading">
    <template #actions>
      <el-button
        type="primary"
        :icon="Plus"
        :disabled="permissionDenied"
        @click="openStrategyDialog('create')"
      >
        创建策略
      </el-button>
      <el-button :icon="Refresh" :loading="loading" @click="loadStrategies"> 刷新 </el-button>
    </template>

    <div v-if="strategiesDataState.state === 'error'" class="workspace-load-error" role="alert">
      <el-alert :title="loadError" type="error" :closable="false" show-icon />
      <el-button type="primary" plain @click="loadStrategies">重新加载</el-button>
    </div>

    <LoadErrorPlaceholder v-if="permissionDenied" :data-state="strategiesDataState" />
    <el-card v-else>
      <!-- 策略列表 -->
      <el-table
        :scrollbar-tabindex="0"
        :data="strategies"
        v-loading="loading"
        empty-text="尚未配置策略，请使用右上角“创建策略”开始"
        style="width: 100%"
      >
        <el-table-column prop="strategyName" label="策略名称" width="180">
          <template #default="{ row }">
            <span class="strategy-name">{{ row.strategyName }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="strategyType" label="策略类型" width="120" align="center">
          <template #default="{ row }">
            <el-tag :type="getStrategyTypeTag(row.strategyType)" size="small">
              {{ getStrategyTypeName(row.strategyType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="symbols" label="交易对" width="110" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.symbols === '*'" type="info" size="small"> 全部 </el-tag>
            <el-tag v-else type="primary" size="small">
              {{ row.symbols }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="parameters" label="策略参数" width="180">
          <template #default="{ row }">
            <div class="params-display">
              <template
                v-if="row.strategyType === 'PRICE_SPIKE' || row.strategyType === 'PRICE_DROP'"
              >
                <span class="param-item">阈值: {{ row.parameters?.threshold || 0 }}%</span>
                <span class="param-item">窗口: {{ row.parameters?.timeWindow || 0 }}分钟</span>
              </template>
              <template v-else-if="row.strategyType === 'VOLUME_ANOMALY'">
                <span class="param-item">倍数: {{ row.parameters?.multiplier || 0 }}x</span>
                <span class="param-item">基准: {{ row.parameters?.baseWindow || 0 }}小时</span>
              </template>
              <template v-else-if="row.strategyType === 'WHALE_TRADE'">
                <span class="param-item"
                  >金额: {{ (row.parameters?.minAmount || 0).toLocaleString() }}</span
                >
              </template>
              <template v-else>
                <span class="param-item">{{ JSON.stringify(row.parameters || {}) }}</span>
              </template>
            </div>
          </template>
        </el-table-column>
        <el-table-column prop="enabled" label="状态" width="80" align="center">
          <template #default="{ row }">
            <el-switch
              v-model="row.enabled"
              :aria-label="`${row.strategyName} 启用状态`"
              :active-value="true"
              :inactive-value="false"
              size="small"
              @change="(enabled) => toggleStrategy(row, enabled)"
            />
          </template>
        </el-table-column>
        <el-table-column prop="triggerCount" label="触发" width="70" align="center" />
        <el-table-column prop="lastTriggerTime" label="最后触发" width="100" align="center">
          <template #default="{ row }">
            <span class="time-text">{{
              row.lastTriggerTime ? formatTime(row.lastTriggerTime) : '-'
            }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="description" label="描述" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="desc-text">{{ row.description || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right" align="center">
          <template #default="{ row }">
            <div class="action-buttons">
              <el-button
                type="primary"
                size="small"
                class="action-btn edit-btn"
                @click="openStrategyDialog('edit', row)"
              >
                <el-icon><Edit /></el-icon>
                编辑
              </el-button>
              <el-button
                type="danger"
                size="small"
                class="action-btn delete-btn"
                @click="handleDelete(row)"
              >
                <el-icon><Delete /></el-icon>
                删除
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
    </el-card>

    <!-- 策略编辑对话框 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'create' ? '创建新策略' : '编辑策略'"
      width="600px"
      @close="resetForm"
    >
      <el-form ref="formRef" :model="strategyForm" :rules="formRules" label-width="120px">
        <el-form-item label="策略名称" prop="strategyName">
          <el-input v-model="strategyForm.strategyName" placeholder="请输入策略名称" />
        </el-form-item>

        <el-form-item label="策略类型" prop="strategyType">
          <el-select
            v-model="strategyForm.strategyType"
            aria-label="策略类型"
            placeholder="请选择策略类型"
            @change="onStrategyTypeChange"
          >
            <el-option label="价格暴涨预警" value="PRICE_SPIKE" />
            <el-option label="价格暴跌预警" value="PRICE_DROP" />
            <el-option label="交易量异常预警" value="VOLUME_ANOMALY" />
            <el-option label="巨鲸交易预警" value="WHALE_TRADE" />
          </el-select>
        </el-form-item>

        <el-form-item label="监控交易对" prop="symbols">
          <SymbolSelector
            v-model="strategyForm.symbols"
            placeholder="请选择交易对"
            size="default"
            width="100%"
            :prepend-options="[{ label: '全部交易对', value: '*' }]"
          />
        </el-form-item>

        <!-- 策略参数 - 根据策略类型动态显示 -->
        <div
          v-if="
            strategyForm.strategyType === 'PRICE_SPIKE' ||
            strategyForm.strategyType === 'PRICE_DROP'
          "
        >
          <el-form-item label="阈值(%)" prop="parameters.threshold">
            <el-input-number
              v-model="strategyForm.parameters.threshold"
              aria-label="策略阈值"
              :min="0.1"
              :max="50"
              :step="0.1"
              :precision="1"
            />
            <span class="param-hint">价格变化超过此百分比时触发</span>
          </el-form-item>

          <el-form-item label="时间窗口(分钟)" prop="parameters.timeWindow">
            <el-input-number
              v-model="strategyForm.parameters.timeWindow"
              aria-label="策略时间窗口"
              :min="1"
              :max="1440"
              :step="1"
            />
            <span class="param-hint">检测价格变化的时间范围</span>
          </el-form-item>
        </div>

        <div v-else-if="strategyForm.strategyType === 'VOLUME_ANOMALY'">
          <el-form-item label="倍数" prop="parameters.multiplier">
            <el-input-number
              v-model="strategyForm.parameters.multiplier"
              aria-label="成交量倍数"
              :min="1"
              :max="10"
              :step="0.1"
              :precision="1"
            />
            <span class="param-hint">交易量超过均值的倍数</span>
          </el-form-item>

          <el-form-item label="基准窗口(小时)" prop="parameters.baseWindow">
            <el-input-number
              v-model="strategyForm.parameters.baseWindow"
              aria-label="成交量基准窗口"
              :min="1"
              :max="168"
              :step="1"
            />
            <span class="param-hint">计算交易量均值的时间范围</span>
          </el-form-item>
        </div>

        <div v-else-if="strategyForm.strategyType === 'WHALE_TRADE'">
          <el-form-item label="最小金额(USDT)" prop="parameters.minAmount">
            <el-input-number
              v-model="strategyForm.parameters.minAmount"
              aria-label="巨鲸交易最小金额"
              :min="10000"
              :max="10000000"
              :step="10000"
            />
            <span class="param-hint">单笔交易金额阈值</span>
          </el-form-item>
        </div>

        <el-form-item label="策略描述" prop="description">
          <el-input
            v-model="strategyForm.description"
            type="textarea"
            :rows="3"
            placeholder="请输入策略描述"
          />
        </el-form-item>

        <el-form-item label="启用策略">
          <el-switch v-model="strategyForm.enabled" aria-label="启用策略" />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false"> 取消 </el-button>
        <el-button type="primary" :loading="submitting" @click="handleSubmit">
          {{ dialogMode === 'create' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>
  </PageShell>
</template>

<script setup>
import { ref, reactive, computed, onBeforeUnmount, onMounted } from 'vue'
import {
  getStrategies,
  createStrategy,
  updateStrategy,
  deleteStrategy,
  toggleStrategy as toggleStrategyAPI
} from '@/api/strategy'
import { formatDateTime } from '@/utils/datetime'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Edit, Delete, Refresh } from '@element-plus/icons-vue'
import { PageShell } from '@/components/layout'
import SymbolSelector from '@/components/SymbolSelector.vue'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import { devError, devLog } from '@/utils/devLog'
import { createDataState, DATA_STATES, isPermissionError } from '@/utils/dataState'

// 策略列表
const strategies = ref([])
const loading = ref(false)
const loadError = ref('')
const permissionDenied = ref(false)
const strategiesDataState = computed(() =>
  createDataState({
    state: permissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : loading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? DATA_STATES.ERROR
          : strategies.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
    data: permissionDenied.value ? null : strategies.value,
    errorCode: permissionDenied.value
      ? 'strategies_forbidden'
      : loadError.value
        ? 'strategies_unavailable'
        : null,
    retryable: !permissionDenied.value && Boolean(loadError.value)
  })
)

// 对话框
const dialogVisible = ref(false)
const dialogMode = ref('create') // 'create' | 'edit'
const submitting = ref(false)

// 表单
const formRef = ref(null)
const strategyForm = reactive({
  id: null,
  strategyName: '',
  strategyType: '',
  symbols: '',
  parameters: {},
  description: '',
  enabled: true
})

// 表单验证规则
const formRules = {
  strategyName: [
    { required: true, message: '请输入策略名称', trigger: 'blur' },
    { min: 2, max: 100, message: '长度在 2 到 100 个字符', trigger: 'blur' }
  ],
  strategyType: [{ required: true, message: '请选择策略类型', trigger: 'change' }],
  symbols: [{ required: true, message: '请选择监控交易对', trigger: 'change' }],
  description: [{ max: 500, message: '描述不能超过500个字符', trigger: 'blur' }]
}

// 加载策略列表
let strategiesRequestSequence = 0
let disposed = false
onBeforeUnmount(() => {
  disposed = true
  strategiesRequestSequence += 1
})
const loadStrategies = async () => {
  if (disposed) return
  const sequence = ++strategiesRequestSequence
  loading.value = true
  loadError.value = ''
  try {
    const res = await getStrategies()
    if (disposed || sequence !== strategiesRequestSequence) return
    // API 层已完成响应解包与记录规范化；页面只负责展示。
    permissionDenied.value = false
    strategies.value = res
    if (res.length === 0) {
      devLog('暂无策略配置，请创建新策略')
    }
  } catch (error) {
    if (disposed || sequence !== strategiesRequestSequence) return
    devError('加载策略列表失败:', error)
    // 加载失败时清空列表，不显示默认策略
    strategies.value = []
    if (isPermissionError(error)) {
      permissionDenied.value = true
      dialogVisible.value = false
      resetForm()
      return
    }
    loadError.value = error?.message || '策略列表加载失败，请检查服务状态后重试'
    ElMessage.warning('加载策略列表失败，请检查网络连接')
  } finally {
    if (!disposed && sequence === strategiesRequestSequence) loading.value = false
  }
}

// 打开对话框
const openStrategyDialog = (mode, strategy = null) => {
  if (disposed || permissionDenied.value) return
  dialogMode.value = mode
  if (mode === 'edit' && strategy) {
    strategyForm.id = strategy.id
    strategyForm.strategyName = strategy.strategyName || ''
    strategyForm.strategyType = strategy.strategyType || ''
    strategyForm.symbols = strategy.symbols || ''
    strategyForm.parameters = strategy.parameters ? { ...strategy.parameters } : {}
    strategyForm.description = strategy.description || ''
    strategyForm.enabled = strategy.enabled === 1 || strategy.enabled === true
    // SymbolSelector组件自动管理可用交易对列表，无需手动确保

    // 如果参数为空，根据策略类型初始化
    if (!strategyForm.parameters || Object.keys(strategyForm.parameters).length === 0) {
      onStrategyTypeChange(strategyForm.strategyType)
    }
  } else {
    // 创建模式，重置表单
    resetForm()
  }
  dialogVisible.value = true
}

// 策略类型改变
const onStrategyTypeChange = (type) => {
  // 根据策略类型初始化参数
  if (type === 'PRICE_SPIKE' || type === 'PRICE_DROP') {
    strategyForm.parameters = {
      threshold: 5,
      timeWindow: 60
    }
  } else if (type === 'VOLUME_ANOMALY') {
    strategyForm.parameters = {
      multiplier: 3,
      baseWindow: 24
    }
  } else if (type === 'WHALE_TRADE') {
    strategyForm.parameters = {
      minAmount: 100000
    }
  }
}

// 提交表单
const handleSubmit = async () => {
  if (disposed || permissionDenied.value || !formRef.value) return

  await formRef.value.validate(async (valid) => {
    if (!valid) return

    if (disposed || permissionDenied.value) return
    submitting.value = true
    try {
      // 确保parameters是对象
      let parameters = strategyForm.parameters
      if (!parameters || typeof parameters !== 'object') {
        parameters = {}
      }

      // 转换enabled：前端1/0转后端Boolean
      const enabled = strategyForm.enabled === 1 || strategyForm.enabled === true

      const data = {
        strategyName: strategyForm.strategyName,
        strategyType: strategyForm.strategyType,
        symbols: strategyForm.symbols,
        parameters: parameters,
        description: strategyForm.description || '',
        enabled: enabled
      }

      devLog('提交策略数据:', data)

      if (dialogMode.value === 'create') {
        const result = await createStrategy(data)
        if (disposed || permissionDenied.value) return
        devLog('创建策略结果:', result)
        ElMessage.success('策略创建成功')
      } else {
        const result = await updateStrategy(strategyForm.id, data)
        if (disposed || permissionDenied.value) return
        devLog('更新策略结果:', result)
        ElMessage.success('策略更新成功')
      }

      if (disposed) return
      dialogVisible.value = false
      await loadStrategies()
    } catch (error) {
      devError('保存策略失败:', error)
      if (!disposed) {
        const errorMsg = error.response?.data?.message || error.message || '保存策略失败'
        ElMessage.error(errorMsg)
      }
    } finally {
      if (!disposed) submitting.value = false
    }
  })
}

// 删除策略
const handleDelete = async (strategy) => {
  if (disposed || permissionDenied.value) return
  try {
    await ElMessageBox.confirm(`确定要删除策略"${strategy.strategyName}"吗？`, '删除确认', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    if (disposed || permissionDenied.value) return
    devLog('删除策略:', strategy.id)
    const result = await deleteStrategy(strategy.id)
    devLog('删除策略结果:', result)
    if (disposed) return
    ElMessage.success('策略删除成功')
    await loadStrategies()
  } catch (error) {
    if (disposed) return
    if (error !== 'cancel' && error !== 'close') {
      devError('删除策略失败:', error)
      const errorMsg = error.response?.data?.message || error.message || '删除策略失败'
      ElMessage.error(errorMsg)
    }
  }
}

// 切换策略状态
const toggleStrategy = async (strategy, nextEnabled = strategy.enabled) => {
  if (disposed || permissionDenied.value) return
  const enabled = Boolean(nextEnabled)
  try {
    await toggleStrategyAPI(strategy.id, enabled)
    if (disposed) return
    ElMessage.success(enabled ? '策略已启用' : '策略已禁用')
    await loadStrategies()
  } catch (error) {
    devError('更新策略状态失败:', error)
    const errorMsg = error.response?.data?.message || error.message || '更新策略状态失败'
    if (!disposed) ElMessage.error(errorMsg)
    // el-switch 已先更新 v-model；失败时恢复到请求前的布尔状态。
    if (!disposed) strategy.enabled = !enabled
  }
}

// 重置表单
const resetForm = () => {
  if (formRef.value) {
    formRef.value.resetFields()
  }
  strategyForm.id = null
  strategyForm.strategyName = ''
  strategyForm.strategyType = ''
  strategyForm.symbols = ''
  strategyForm.parameters = {}
  strategyForm.description = ''
  strategyForm.enabled = true
}

// 工具函数
const getStrategyTypeName = (type) => {
  const types = {
    PRICE_SPIKE: '价格暴涨',
    PRICE_DROP: '价格暴跌',
    VOLUME_ANOMALY: '交易量异常',
    WHALE_TRADE: '巨鲸交易'
  }
  return types[type] || type
}

const getStrategyTypeTag = (type) => {
  const tags = {
    PRICE_SPIKE: 'danger',
    PRICE_DROP: 'warning',
    VOLUME_ANOMALY: 'success',
    WHALE_TRADE: 'info'
  }
  return tags[type] || 'info'
}

const formatTime = (time) => {
  return formatDateTime(time, { showDate: true, showSeconds: false })
}

// 初始化
onMounted(() => {
  loadStrategies()
})
</script>

<style scoped lang="scss">
.workspace-load-error {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-4);

  :deep(.el-alert) {
    flex: 1;
  }
}

/* PageShell 统一外边距/背景；标题与操作已移到 PageShell header，故移除本地 header 样式。
   以下规则不再包裹 .strategies-view（根已是 PageShell），直接 scoped 生效。 */
:deep(.el-table.el-table) {
  th.el-table__cell {
    background: var(--color-bg-elevated);
    color: var(--color-text-secondary);
    font-weight: var(--font-weight-semibold);
  }

  .el-table__body tr.el-table__row {
    transition: background-color var(--duration-fast) var(--ease-out);

    &:hover > td.el-table__cell {
      background: var(--color-bg-hover);
    }
  }
}

.strategy-name {
  font-weight: var(--font-weight-medium);
  color: var(--color-text-primary);
}

.time-text {
  font-size: var(--text-xs);
  color: var(--color-text-tertiary);
}

.desc-text {
  font-size: var(--text-sm);
  color: var(--color-text-secondary);
}

.params-display {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 4px 0;

  .param-item {
    font-size: var(--text-xs);
    color: var(--color-text-secondary);
    background: color-mix(in srgb, var(--color-brand-500) 9%, var(--color-bg-card));
    padding: 3px 8px;
    border-radius: var(--radius-sm);
    display: inline-flex;
    align-items: center;
    width: fit-content;
    border-left: 2px solid var(--color-brand-500);
  }
}

.param-hint {
  margin-left: 10px;
  font-size: var(--text-xs);
  color: var(--color-text-tertiary);
}

/* 对话框头部由 global.css 统一为白底 + border-bottom，不再覆盖紫色渐变 */
:deep(.el-dialog) {
  .el-dialog__body {
    padding: 24px;
  }

  .el-dialog__footer {
    padding: 12px 20px;
    background: var(--color-bg-elevated);
    border-radius: 0 0 var(--radius-lg) var(--radius-lg);
  }
}

:deep(.el-form-item__label) {
  font-weight: var(--font-weight-medium);
  color: var(--color-text-primary);
}

:deep(.el-switch.is-checked .el-switch__core) {
  background-color: var(--color-success);
  border-color: var(--color-success);
}

:deep(.el-button--link) {
  padding: 0 8px;

  &.el-button--primary {
    color: var(--color-brand-500);

    &:hover {
      color: var(--color-brand-400);
    }
  }

  &.el-button--danger {
    color: var(--color-danger);

    &:hover {
      color: color-mix(in srgb, var(--color-danger) 70%, white);
    }
  }
}

/* 操作按钮样式 - 与交易对管理统一 */
.action-buttons {
  display: flex;
  gap: 8px;
  justify-content: center;
}

.action-btn.el-button {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 6px 12px;
  border-radius: var(--radius-md);
  font-size: var(--text-sm);
}

.action-btn .el-icon {
  font-size: 14px;
}
</style>
