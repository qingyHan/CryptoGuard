<template>
  <PageShell>
    <template #actions>
      <el-button :icon="Upload" @click="openBatchImportDialog"> 候选池管理 </el-button>
      <el-button :icon="Refresh" :loading="syncLoading" @click="handleSyncCatalog">
        同步目录
      </el-button>
      <el-button type="primary" :icon="Plus" @click="openAddDialog"> 新增交易对 </el-button>
    </template>

    <div v-if="loadError" class="workspace-load-error" role="alert">
      <el-alert :title="loadError" type="error" :closable="false" show-icon />
      <el-button type="primary" plain @click="loadSymbolConfigs">重新加载</el-button>
    </div>

    <el-card>
      <template #header>
        <div class="card-header">
          <span>交易对列表</span>
          <div class="controls">
            <el-button
              type="danger"
              :disabled="selectedIds.length === 0"
              @click="handleBatchDelete"
            >
              批量删除 ({{ selectedIds.length }})
            </el-button>
            <el-button :loading="loading" @click="loadSymbolConfigs">
              <el-icon><Refresh /></el-icon>
              刷新
            </el-button>
          </div>
        </div>
      </template>

      <!-- 筛选表单 -->
      <el-form :inline="true" :model="queryForm" class="filter-form">
        <el-form-item label="交易对">
          <el-input
            v-model="queryForm.symbol"
            placeholder="搜索交易对"
            clearable
            style="width: 200px"
          >
            <template #prefix>
              <el-icon><Search /></el-icon>
            </template>
          </el-input>
        </el-form-item>

        <el-form-item label="状态">
          <el-select
            v-model="queryForm.isActive"
            aria-label="交易对状态筛选"
            placeholder="全部"
            clearable
            style="width: 120px"
          >
            <el-option label="启用" :value="true" />
            <el-option label="禁用" :value="false" />
          </el-select>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" @click="handleQuery"> 查询 </el-button>
          <el-button @click="resetQuery"> 重置 </el-button>
        </el-form-item>
      </el-form>

      <!-- 表格 -->
      <el-table
        :data="symbolList"
        v-loading="loading"
        empty-text="当前没有交易对配置，可新增或同步交易所目录"
        @selection-change="handleSelectionChange"
      >
        <el-table-column type="selection" width="55" />
        <el-table-column prop="id" label="ID" width="80" />
        <el-table-column prop="symbol" label="交易对" width="150">
          <template #default="{ row }">
            <span class="symbol-tag">{{ row.symbol }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="displayName" label="显示名称" width="150" />
        <el-table-column prop="baseCurrency" label="基础货币" width="100" />
        <el-table-column prop="quoteCurrency" label="计价货币" width="100" />
        <el-table-column prop="isActive" label="状态" width="100">
          <template #default="{ row }">
            <el-switch
              v-model="row.isActive"
              :aria-label="`${row.symbol} 启用状态`"
              :loading="toggleLoading[row.id]"
              @change="handleToggleStatus(row)"
            />
          </template>
        </el-table-column>
        <el-table-column prop="collectEnabled" label="数据采集" width="100">
          <template #default="{ row }">
            <el-tag :type="row.collectEnabled ? 'success' : 'info'" size="small">
              {{ row.collectEnabled ? '是' : '否' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="minPrice" label="最小价格" width="120" align="right">
          <template #default="{ row }">
            {{ row.minPrice ?? '-' }}
          </template>
        </el-table-column>
        <el-table-column prop="maxPrice" label="最大价格" width="120" align="right">
          <template #default="{ row }">
            {{ row.maxPrice ?? '-' }}
          </template>
        </el-table-column>
        <el-table-column prop="pricePrecision" label="价格精度" width="100" align="right" />
        <el-table-column prop="createdAt" label="创建时间" width="180">
          <template #default="{ row }">
            {{ formatTime(row.createdAt) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" fixed="right">
          <template #default="{ row }">
            <div class="action-buttons">
              <el-button
                type="primary"
                size="small"
                class="action-btn"
                @click="openEditDialog(row)"
              >
                <el-icon><Edit /></el-icon>
                编辑
              </el-button>
              <el-button
                type="danger"
                size="small"
                class="action-btn"
                @click="handleDelete(row.id)"
              >
                <el-icon><Delete /></el-icon>
                删除
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-row">
        <el-select
          v-model="pagination.size"
          aria-label="每页交易对条数"
          class="page-size-select"
          @change="handleQuery"
        >
          <el-option
            v-for="size in [10, 20, 50, 100]"
            :key="size"
            :label="`${size} 条/页`"
            :value="size"
          />
        </el-select>
        <el-pagination
          v-model:current-page="pagination.current"
          v-model:page-size="pagination.size"
          :total="pagination.total"
          aria-label="交易对列表分页"
          layout="total, prev, pager, next, jumper"
          @current-change="handlePageChange"
        />
      </div>
    </el-card>

    <!-- 新增/编辑对话框 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'add' ? '新增交易对' : '编辑交易对'"
      width="600px"
    >
      <el-form ref="formRef" :model="formData" :rules="formRules" label-width="100px">
        <el-form-item v-if="dialogMode === 'add'" label="候选交易对">
          <el-select
            v-model="candidateSymbol"
            aria-label="候选交易对"
            filterable
            clearable
            placeholder="从交易所映射中心选择"
            style="width: 100%"
            @change="handleSelectCandidate"
          >
            <el-option
              v-for="item in candidateSymbols"
              :key="item.symbol"
              :label="`${item.symbol} (${(item.exchanges || []).join('/')})`"
              :value="item.symbol"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="交易对符号" prop="symbol">
          <el-input
            v-model="formData.symbol"
            placeholder="例如: BTC-USDT"
            :disabled="dialogMode === 'edit'"
          />
        </el-form-item>
        <el-form-item label="基础货币" prop="baseCurrency">
          <el-input v-model="formData.baseCurrency" placeholder="例如: BTC" />
        </el-form-item>
        <el-form-item label="计价货币" prop="quoteCurrency">
          <el-input v-model="formData.quoteCurrency" placeholder="例如: USDT" />
        </el-form-item>
        <el-form-item label="显示名称" prop="displayName">
          <el-input v-model="formData.displayName" placeholder="例如: Bitcoin" />
        </el-form-item>
        <el-form-item label="启用状态">
          <el-switch v-model="formData.isActive" aria-label="启用交易对" />
        </el-form-item>
        <el-form-item label="数据采集">
          <el-switch v-model="formData.collectEnabled" aria-label="启用数据采集" />
        </el-form-item>
        <el-form-item label="最小价格" prop="minPrice">
          <el-input-number
            v-model="formData.minPrice"
            aria-label="交易对最小价格"
            :precision="2"
            :step="0.01"
            :min="0"
          />
        </el-form-item>
        <el-form-item label="最大价格" prop="maxPrice">
          <el-input-number
            v-model="formData.maxPrice"
            aria-label="交易对最大价格"
            :precision="2"
            :step="0.01"
            :min="0"
          />
        </el-form-item>
        <el-form-item label="价格精度">
          <el-input-number
            v-model="formData.pricePrecision"
            aria-label="交易对价格精度"
            :min="0"
            :max="8"
            :step="1"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false"> 取消 </el-button>
        <el-button type="primary" :loading="submitLoading" @click="handleSubmit"> 确定 </el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchImportDialogVisible" title="候选交易对池管理" width="920px">
      <el-form :inline="true" :model="candidateFilter" class="filter-form">
        <el-form-item label="关键词">
          <el-input
            v-model="candidateFilter.keyword"
            placeholder="symbol/base/quote"
            clearable
            style="width: 180px"
          />
        </el-form-item>
        <el-form-item label="计价货币">
          <el-select
            v-model="candidateFilter.quoteCurrency"
            aria-label="候选计价货币"
            clearable
            placeholder="全部"
            style="width: 140px"
          >
            <el-option
              v-for="item in quoteCurrencyOptions"
              :key="item.quoteCurrency"
              :label="`${item.quoteCurrency} (${item.symbolCount})`"
              :value="item.quoteCurrency"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="最小来源">
          <el-input-number
            v-model="candidateFilter.minExchangeCount"
            aria-label="候选最少交易所数量"
            :min="1"
            :max="5"
            :step="1"
          />
        </el-form-item>
        <el-form-item>
          <el-switch
            v-model="candidateFilter.onlyMissing"
            aria-label="仅展示未入池候选"
            active-text="仅未入池"
            inactive-text="全部候选"
          />
        </el-form-item>
        <el-form-item>
          <el-button :loading="candidateLoading" @click="loadCandidatePoolForBatch">
            刷新候选池
          </el-button>
        </el-form-item>
      </el-form>

      <el-table
        :data="candidatePoolRows"
        stripe
        :loading="candidateLoading"
        max-height="420"
        @selection-change="handleCandidateSelectionChange"
      >
        <el-table-column type="selection" width="50" />
        <el-table-column prop="symbol" label="交易对" width="150" />
        <el-table-column prop="quoteCurrency" label="计价货币" width="100" />
        <el-table-column prop="exchangeCount" label="活跃来源" width="100" align="right" />
        <el-table-column label="交易所" min-width="260">
          <template #default="{ row }">
            <div class="candidate-exchanges">
              <el-tag
                v-for="exchange in row.activeExchanges || row.exchanges || []"
                :key="`${row.symbol}-${exchange}`"
                size="small"
              >
                {{ String(exchange).toUpperCase() }}
              </el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="候选状态" width="120">
          <template #default="{ row }">
            <el-switch
              :model-value="!!row.enabled"
              :aria-label="`${row.symbol || row.stdSymbol} 候选状态`"
              @change="(val) => handleCandidateStatusChange(row, val)"
            />
          </template>
        </el-table-column>
      </el-table>

      <template #footer>
        <el-button @click="batchImportDialogVisible = false"> 关闭 </el-button>
        <el-button
          type="primary"
          :loading="batchImportLoading"
          :disabled="candidateSelectedSymbols.length === 0"
          @click="handleBatchImportCandidates"
        >
          导入选中 ({{ candidateSelectedSymbols.length }})
        </el-button>
      </template>
    </el-dialog>
  </PageShell>
</template>

<script setup>
import { ref, reactive, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, Refresh, Search, Edit, Delete, Upload } from '@element-plus/icons-vue'
import { PageShell } from '@/components/layout'
import { formatDateTime } from '@/utils/datetime'
import { devError, devWarn } from '@/utils/devLog'
import {
  querySymbolConfigs,
  addSymbolConfig,
  updateSymbolConfig,
  deleteSymbolConfig,
  toggleSymbolStatus,
  batchDeleteSymbols,
  getSymbolCandidates,
  getSupportedQuoteCurrencies,
  batchImportSymbolCandidates,
  updateCandidateSymbolStatus,
  syncAdminSymbols
} from '@/api/symbolConfig'

const formatTime = (value) => formatDateTime(value, { showDate: true, showSeconds: true })

const symbolList = ref([])
const selectedIds = ref([])
const loading = ref(false)
const loadError = ref('')
const dialogVisible = ref(false)
const dialogMode = ref('add') // 'add' or 'edit'
const submitLoading = ref(false)
const toggleLoading = reactive({})
const formRef = ref(null)
const candidateSymbol = ref('')
const candidateSymbols = ref([])
const batchImportDialogVisible = ref(false)
const candidatePoolRows = ref([])
const candidateLoading = ref(false)
const batchImportLoading = ref(false)
const syncLoading = ref(false)
const candidateSelectedSymbols = ref([])
const quoteCurrencyOptions = ref([])

const queryForm = reactive({
  symbol: '',
  isActive: null
})

const candidateFilter = reactive({
  keyword: '',
  quoteCurrency: '',
  minExchangeCount: 1,
  onlyMissing: true
})

const pagination = reactive({
  current: 1,
  size: 20,
  total: 0
})

const formData = reactive({
  id: null,
  symbol: '',
  baseCurrency: '',
  quoteCurrency: '',
  displayName: '',
  isActive: true,
  collectEnabled: true,
  minPrice: null,
  maxPrice: null,
  pricePrecision: 2
})

const validatePriceRange = (_rule, _value, callback) => {
  const minPrice = formData.minPrice
  const maxPrice = formData.maxPrice
  if (minPrice != null && maxPrice != null && Number(minPrice) > Number(maxPrice)) {
    callback(new Error('最小价格不能大于最大价格'))
    return
  }
  callback()
}

const formRules = {
  symbol: [{ required: true, message: '请输入交易对符号', trigger: 'blur' }],
  baseCurrency: [{ required: true, message: '请输入基础货币', trigger: 'blur' }],
  quoteCurrency: [{ required: true, message: '请输入计价货币', trigger: 'blur' }],
  minPrice: [{ validator: validatePriceRange, trigger: 'change' }],
  maxPrice: [{ validator: validatePriceRange, trigger: 'change' }]
}

const loadSymbolConfigs = async () => {
  loadError.value = ''
  try {
    loading.value = true
    const params = {
      current: pagination.current,
      size: pagination.size,
      symbol: queryForm.symbol || undefined,
      isActive: queryForm.isActive
    }
    const response = await querySymbolConfigs(params)
    symbolList.value = response.records || []
    pagination.total = response.total || 0
  } catch (error) {
    devError('Failed to load symbol configs:', error)
    loadError.value = error?.message || '交易对配置加载失败，请检查服务状态后重试'
    ElMessage.error('加载失败')
  } finally {
    loading.value = false
  }
}

const handleQuery = () => {
  pagination.current = 1
  loadSymbolConfigs()
}

const handlePageChange = () => {
  loadSymbolConfigs()
}

const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.isActive = null
  handleQuery()
}

const openAddDialog = () => {
  dialogMode.value = 'add'
  resetFormData()
  candidateSymbol.value = ''
  loadSymbolCandidates()
  dialogVisible.value = true
}

const openEditDialog = (row) => {
  dialogMode.value = 'edit'
  Object.assign(formData, {
    id: row.id,
    symbol: row.symbol,
    baseCurrency: row.baseCurrency,
    quoteCurrency: row.quoteCurrency,
    displayName: row.displayName,
    isActive: row.isActive,
    collectEnabled: row.collectEnabled,
    minPrice: row.minPrice,
    maxPrice: row.maxPrice,
    pricePrecision: row.pricePrecision
  })
  dialogVisible.value = true
}

const resetFormData = () => {
  Object.assign(formData, {
    id: null,
    symbol: '',
    baseCurrency: '',
    quoteCurrency: '',
    displayName: '',
    isActive: true,
    collectEnabled: true,
    minPrice: null,
    maxPrice: null,
    pricePrecision: 2
  })
}

const loadSymbolCandidates = async () => {
  try {
    const res = await getSymbolCandidates({
      onlyMissing: true,
      enabledOnly: true,
      minExchangeCount: 1
    })
    candidateSymbols.value = Array.isArray(res) ? res : []
  } catch (error) {
    devWarn('加载候选交易对失败:', error)
    candidateSymbols.value = []
  }
}

const loadQuoteCurrencies = async () => {
  try {
    const res = await getSupportedQuoteCurrencies(false)
    quoteCurrencyOptions.value = Array.isArray(res) ? res : []
  } catch (error) {
    devWarn('加载计价货币列表失败:', error)
    quoteCurrencyOptions.value = []
  }
}

const handleSelectCandidate = (symbol) => {
  if (!symbol) return
  const selected = candidateSymbols.value.find((item) => item.symbol === symbol)
  if (!selected) return
  formData.symbol = selected.symbol
  formData.baseCurrency = selected.baseCurrency || formData.baseCurrency
  formData.quoteCurrency = selected.quoteCurrency || formData.quoteCurrency
  if (!formData.displayName) {
    formData.displayName = selected.displayName || selected.symbol
  }
}

const openBatchImportDialog = async () => {
  batchImportDialogVisible.value = true
  candidateSelectedSymbols.value = []
  await Promise.all([loadQuoteCurrencies(), loadCandidatePoolForBatch()])
}

const loadCandidatePoolForBatch = async () => {
  try {
    candidateLoading.value = true
    const res = await getSymbolCandidates({
      onlyMissing: candidateFilter.onlyMissing,
      enabledOnly: false,
      keyword: candidateFilter.keyword || undefined,
      quoteCurrency: candidateFilter.quoteCurrency || undefined,
      minExchangeCount: candidateFilter.minExchangeCount || 1
    })
    candidatePoolRows.value = Array.isArray(res) ? res : []
  } catch (error) {
    devError('加载候选池失败:', error)
    ElMessage.error('候选池加载失败')
    candidatePoolRows.value = []
  } finally {
    candidateLoading.value = false
  }
}

const handleCandidateSelectionChange = (selection) => {
  candidateSelectedSymbols.value = Array.isArray(selection)
    ? selection.map((item) => item.symbol).filter(Boolean)
    : []
}

const handleBatchImportCandidates = async () => {
  if (candidateSelectedSymbols.value.length === 0) {
    ElMessage.warning('请先选择需要导入的候选交易对')
    return
  }
  try {
    batchImportLoading.value = true
    const result = await batchImportSymbolCandidates(candidateSelectedSymbols.value, {
      isActive: true,
      collectEnabled: true
    })
    const importedCount = Number(result?.importedCount || 0)
    const skippedCount = Number(result?.skippedCount || 0)
    const invalidCount = Number(result?.invalidCount || 0)
    ElMessage.success(`导入完成：新增 ${importedCount}，跳过 ${skippedCount}，失败 ${invalidCount}`)
    candidateSelectedSymbols.value = []
    await Promise.all([loadSymbolConfigs(), loadCandidatePoolForBatch(), loadSymbolCandidates()])
  } catch (error) {
    devError('批量导入失败:', error)
    ElMessage.error(error?.response?.data?.message || '批量导入失败')
  } finally {
    batchImportLoading.value = false
  }
}

const handleCandidateStatusChange = async (row, enabled) => {
  try {
    await updateCandidateSymbolStatus(row.symbol, enabled)
    row.enabled = enabled
    ElMessage.success(enabled ? `已启用 ${row.symbol}` : `已禁用 ${row.symbol}`)
    await Promise.all([loadCandidatePoolForBatch(), loadSymbolCandidates(), loadSymbolConfigs()])
  } catch (error) {
    devError('更新候选状态失败:', error)
    ElMessage.error(error?.response?.data?.message || '更新候选状态失败')
    row.enabled = !enabled
  }
}

const handleSyncCatalog = async () => {
  try {
    syncLoading.value = true
    const result = await syncAdminSymbols({
      exchanges: ['okx', 'binance', 'bybit'],
      quoteCurrencies: ['USDT', 'USDC'],
      limit: 2000
    })
    const inserted = Number(result?.inserted || 0)
    const updated = Number(result?.updated || 0)
    const skipped = Number(result?.skipped || 0)
    ElMessage.success(`目录同步完成：新增 ${inserted}，更新 ${updated}，跳过 ${skipped}`)
    await Promise.all([
      loadCandidatePoolForBatch(),
      loadSymbolCandidates(),
      loadSymbolConfigs(),
      loadQuoteCurrencies()
    ])
  } catch (error) {
    devError('同步交易所目录失败:', error)
    ElMessage.error(error?.message || '同步交易所目录失败')
  } finally {
    syncLoading.value = false
  }
}

const handleSubmit = async () => {
  if (!formRef.value) return

  await formRef.value.validate(async (valid) => {
    if (!valid) return

    try {
      submitLoading.value = true
      if (dialogMode.value === 'add') {
        await addSymbolConfig(formData)
        ElMessage.success('添加成功')
      } else {
        await updateSymbolConfig(formData.id, formData)
        ElMessage.success('更新成功')
      }
      dialogVisible.value = false
      await loadSymbolConfigs()
    } catch (error) {
      devError('保存交易对配置失败:', error)
      ElMessage.error(dialogMode.value === 'add' ? '添加失败' : '更新失败')
    } finally {
      submitLoading.value = false
    }
  })
}

const handleDelete = async (id) => {
  try {
    await ElMessageBox.confirm('确定要删除这个交易对吗？', '警告', {
      confirmButtonText: '确定',
      cancelButtonText: '取消',
      type: 'warning'
    })

    await deleteSymbolConfig(id)
    ElMessage.success('删除成功')
    await loadSymbolConfigs()
  } catch (error) {
    if (error !== 'cancel') {
      devError('删除交易对失败:', error)
      ElMessage.error('删除失败')
    }
  }
}

const handleBatchDelete = async () => {
  if (selectedIds.value.length === 0) {
    ElMessage.warning('请选择要删除的交易对')
    return
  }

  try {
    await ElMessageBox.confirm(
      `确定要删除选中的 ${selectedIds.value.length} 个交易对吗？`,
      '警告',
      {
        confirmButtonText: '确定',
        cancelButtonText: '取消',
        type: 'warning'
      }
    )

    await batchDeleteSymbols(selectedIds.value)
    ElMessage.success('批量删除成功')
    selectedIds.value = []
    await loadSymbolConfigs()
  } catch (error) {
    if (error !== 'cancel') {
      devError('批量删除交易对失败:', error)
      ElMessage.error('批量删除失败')
    }
  }
}

const handleToggleStatus = async (row) => {
  toggleLoading[row.id] = true
  try {
    await toggleSymbolStatus(row.id, row.isActive)
    ElMessage.success(row.isActive ? '已启用' : '已禁用')
  } catch (error) {
    row.isActive = !row.isActive
    devError('切换交易对状态失败:', error)
    ElMessage.error('操作失败')
  } finally {
    toggleLoading[row.id] = false
  }
}

const handleSelectionChange = (selection) => {
  selectedIds.value = selection.map((item) => item.id)
}

onMounted(() => {
  loadSymbolConfigs()
  loadSymbolCandidates()
  loadQuoteCurrencies()
})
</script>

<style scoped>
.workspace-load-error {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
}

.workspace-load-error .el-alert {
  flex: 1;
}

/* 顶部由 PageShell 统一处理 */
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.controls {
  display: flex;
  gap: var(--space-2);
}

.filter-form {
  margin-bottom: 20px;
}

.symbol-tag {
  font-family: var(--font-mono);
  font-weight: var(--font-weight-semibold);
  color: var(--color-brand-600);
  background: color-mix(in srgb, var(--color-brand-500) 10%, var(--color-bg-card));
  padding: 2px 8px;
  border-radius: var(--radius-sm);
}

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

.candidate-exchanges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
}

.pagination-row {
  display: flex;
  justify-content: center;
  align-items: center;
  gap: var(--space-2);
  margin-top: 20px;
}

.page-size-select {
  width: 112px;
}

.el-pagination {
  justify-content: center;
}
</style>
