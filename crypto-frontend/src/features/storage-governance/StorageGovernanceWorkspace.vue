<template>
  <!--
    迁移至 PageShell（统一布局）：
    - title / eyebrow / description 全部由 router/meta 提供
    - 顶部操作（刷新 / 演练 / 执行）移入 #actions 槽
    - 不再自造 .header-row CSS
  -->
  <PageShell>
    <template #actions>
      <el-button
        :icon="Refresh"
        :loading="loading"
        @click="refreshAll"
      >
        刷新
      </el-button>
      <el-button
        type="warning"
        :icon="VideoPlay"
        :loading="runningJob"
        @click="runCleanup(true)"
      >
        演练模式
      </el-button>
      <el-button
        type="danger"
        :icon="Delete"
        :loading="runningJob"
        @click="runCleanup(false)"
      >
        执行清理
      </el-button>
    </template>

    <el-row
      :gutter="16"
      class="metrics-row"
    >
      <el-col
        v-for="item in metricCards"
        :key="item.label"
        :xs="12"
        :sm="8"
        :md="6"
      >
        <el-card
          shadow="hover"
          class="metric-card"
        >
          <div class="metric-label">
            {{ item.label }}
          </div>
          <div class="metric-value">
            {{ formatBytes(item.value) }}
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-card
      shadow="never"
      class="risk-card"
    >
      <div class="risk-header">
        <div class="risk-copy">
          <div class="panel-title">
            {{ storageRisk.title }}
          </div>
          <p class="risk-description">
            {{ storageRisk.description }}
          </p>
        </div>
        <el-tag
          :type="storageRisk.tagType"
          size="large"
          effect="dark"
        >
          {{ storageRisk.levelLabel }}
        </el-tag>
      </div>

      <div class="risk-metrics">
        <div class="risk-metric">
          <span>审计状态</span>
          <strong>{{ storageRisk.auditStatus }}</strong>
        </div>
        <div class="risk-metric">
          <span>数据卷磁盘占用</span>
          <strong>{{ formatStorageUsage(storageRisk.usedBytes, storageRisk.totalBytes) }}</strong>
        </div>
        <div class="risk-metric">
          <span>当前使用率</span>
          <strong>{{ formatPercent(storageRisk.usageRate) }}</strong>
        </div>
        <div class="risk-metric">
          <span>阈值</span>
          <strong>{{ formatPercent(storageRisk.warnRate) }} / {{ formatPercent(storageRisk.criticalRate) }}</strong>
        </div>
      </div>
    </el-card>

    <el-row
      :gutter="16"
      class="panel-row"
    >
      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="never">
          <template #header>
            <div class="panel-title">
              策略列表
            </div>
          </template>
          <el-table
            :data="policies"
            border
            size="small"
          >
            <el-table-column
              prop="layer"
              label="Layer"
              min-width="160"
            />
            <el-table-column
              prop="ttlDays"
              label="TTL(天)"
              width="75"
              align="center"
            />
            <el-table-column
              prop="compressCodec"
              label="压缩"
              width="70"
              align="center"
            />
            <el-table-column
              label="归档"
              width="60"
              align="center"
            >
              <template #default="{ row }">
                <el-tag
                  size="small"
                  :type="row.archiveEnabled === 1 ? 'success' : 'info'"
                >
                  {{ row.archiveEnabled === 1 ? '是' : '否' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              label="启用"
              width="60"
              align="center"
            >
              <template #default="{ row }">
                <el-tag
                  size="small"
                  :type="row.enabled === 1 ? 'success' : 'danger'"
                >
                  {{ row.enabled === 1 ? '是' : '否' }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              label="操作"
              width="65"
              align="center"
            >
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  @click="openEditor(row)"
                >
                  编辑
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </el-card>
      </el-col>

      <el-col
        :xs="24"
        :lg="12"
      >
        <el-card shadow="never">
          <template #header>
            <div class="panel-title">
              分层存储用量趋势
            </div>
          </template>
          <v-chart
            v-if="trendHasData"
            class="trend-chart"
            :option="trendChartOption"
            autoresize
          />
          <div
            v-else
            class="trend-empty"
          >
            数据采集中……趋势按 5 分钟采样持久化，运行一段时间后回看本图。
          </div>
        </el-card>
      </el-col>
    </el-row>

    <el-card
      shadow="never"
      class="job-card"
    >
      <template #header>
        <div class="panel-title">
          最新作业
        </div>
      </template>
      <el-descriptions
        :column="4"
        border
        size="small"
      >
        <el-descriptions-item label="Job ID">
          {{ latestJob.jobId || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="状态">
          <el-tag :type="jobStatusType(latestJob.status)">
            {{ latestJob.status || 'N/A' }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="触发模式">
          {{ latestJob.triggerMode || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="释放空间">
          {{ formatBytes(latestJob.reclaimedBytes || 0) }}
        </el-descriptions-item>
        <el-descriptions-item label="开始时间">
          {{ formatDateTimeText(latestJob.startAt) }}
        </el-descriptions-item>
        <el-descriptions-item label="结束时间">
          {{ formatDateTimeText(latestJob.endAt) }}
        </el-descriptions-item>
        <el-descriptions-item label="作业类型">
          {{ latestJob.jobType || '-' }}
        </el-descriptions-item>
        <el-descriptions-item label="错误">
          {{ latestJob.errorSummary || '-' }}
        </el-descriptions-item>
      </el-descriptions>
    </el-card>

    <el-dialog
      v-model="editorVisible"
      title="编辑生命周期策略"
      width="460px"
    >
      <el-form
        :model="editorForm"
        label-width="110px"
      >
        <el-form-item label="Layer">
          <el-input
            v-model="editorForm.layer"
            disabled
          />
        </el-form-item>
        <el-form-item label="TTL(天)">
          <el-input-number
            v-model="editorForm.ttlDays"
            :min="1"
            :max="3650"
          />
        </el-form-item>
        <el-form-item label="压缩编码">
          <el-input v-model="editorForm.compressCodec" />
        </el-form-item>
        <el-form-item label="执行窗口">
          <el-input
            v-model="editorForm.activeWindow"
            placeholder="02:00-04:00"
          />
        </el-form-item>
        <el-form-item label="归档">
          <el-switch v-model="editorForm.archiveEnabled" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editorForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editorVisible = false">
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="savingPolicy"
          @click="savePolicy"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
  </PageShell>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Refresh, VideoPlay, Delete } from '@element-plus/icons-vue'
import VChart from 'vue-echarts'
import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { LineChart } from 'echarts/charts'
import { GridComponent, TooltipComponent, LegendComponent, DataZoomComponent } from 'echarts/components'
import { PageShell } from '@/components/layout'
import { formatDateTime } from '@/utils/datetime'
import { normalizeStorageRisk } from '@/utils/storageRisk'

use([CanvasRenderer, LineChart, GridComponent, TooltipComponent, LegendComponent, DataZoomComponent])

// 趋势图分层（不含「数据卷磁盘」——整盘容量与表级用量量级悬殊且语义不同，归属风险卡而非分层趋势）。
const TREND_LAYERS = [
  { name: 'MySQL', key: 'mysqlBytes', color: '#3b82f6' },
  { name: 'ClickHouse', key: 'clickhouseBytes', color: '#10b981' },
  { name: 'Kafka', key: 'kafkaBytes', color: '#f59e0b' },
  { name: 'Lakehouse', key: 'lakehouseBytes', color: '#8b5cf6' }
]
import {
  getLifecyclePolicies,
  getStorageOverview,
  getStorageUsageTrend,
  runLifecycleJob,
  updateLifecyclePolicy
} from '@/api/storageAdmin'

const loading = ref(false)
const runningJob = ref(false)
const savingPolicy = ref(false)

const overview = ref({})
const policies = ref([])
const trendRows = ref([])
const latestJob = ref({})

const editorVisible = ref(false)
const editorForm = reactive({
  id: null,
  layer: '',
  ttlDays: 30,
  compressCodec: 'zstd',
  activeWindow: '02:00-04:00',
  archiveEnabled: true,
  enabled: true
})

const metricCards = computed(() => [
  { label: 'MySQL', value: overview.value.mysqlBytes || 0 },
  { label: 'ClickHouse', value: overview.value.clickhouseBytes || 0 },
  // 数据卷磁盘占用（跨平台真实值）取代原 Kafka 卡——Kafka 字节在 api 侧不便携，常驻 0。
  { label: '数据卷磁盘', value: overview.value.dockerWslBytes || 0 },
  { label: 'Lakehouse', value: overview.value.lakehouseBytes || 0 }
])
const storageRisk = computed(() =>
  normalizeStorageRisk(overview.value.storageRisk || {}, overview.value || {})
)

const trendHasData = computed(() => trendRows.value.length >= 2)

const trendChartOption = computed(() => {
  const rows = trendRows.value
  const times = rows.map(row => formatDateTimeText(row.ts))
  return {
    tooltip: {
      trigger: 'axis',
      formatter: (params) => {
        if (!Array.isArray(params) || params.length === 0) return ''
        const header = `<strong>${params[0].axisValue}</strong>`
        const lines = params.map(p => `${p.marker}${p.seriesName}: ${formatBytes(p.value)}`)
        return [header, ...lines].join('<br/>')
      }
    },
    legend: { data: TREND_LAYERS.map(l => l.name), top: 0 },
    grid: { left: 64, right: 16, top: 36, bottom: 52 },
    xAxis: {
      type: 'category',
      boundaryGap: false,
      data: times,
      axisLabel: { fontSize: 10, hideOverlap: true }
    },
    yAxis: {
      type: 'value',
      axisLabel: { formatter: value => formatBytes(value) }
    },
    dataZoom: [
      { type: 'inside' },
      { type: 'slider', height: 16, bottom: 8 }
    ],
    series: TREND_LAYERS.map(layer => ({
      name: layer.name,
      type: 'line',
      stack: 'usage',
      smooth: true,
      showSymbol: false,
      areaStyle: { opacity: 0.25 },
      lineStyle: { width: 1.5 },
      itemStyle: { color: layer.color },
      data: rows.map(row => Number(row[layer.key] || 0))
    }))
  }
})

const formatBytes = (value) => {
  const bytes = Number(value || 0)
  if (bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let size = bytes
  let idx = 0
  while (size >= 1024 && idx < units.length - 1) {
    size /= 1024
    idx += 1
  }
  return `${size.toFixed(size >= 100 ? 0 : 2)} ${units[idx]}`
}

const formatPercent = (value) => `${(Number(value || 0) * 100).toFixed(2)}%`

const formatStorageUsage = (usedBytes, totalBytes) => {
  if (!Number(totalBytes)) {
    return formatBytes(usedBytes)
  }
  return `${formatBytes(usedBytes)} / ${formatBytes(totalBytes)}`
}

const formatDateTimeText = (value) =>
  formatDateTime(value, { showDate: true, showSeconds: true })

const jobStatusType = (status) => {
  const normalized = String(status || '').toUpperCase()
  if (normalized === 'SUCCESS') return 'success'
  if (normalized === 'RUNNING') return 'warning'
  if (normalized === 'FAILED') return 'danger'
  return 'info'
}

const refreshAll = async () => {
  loading.value = true
  try {
    const [overviewRes, policyRes, trendRes] = await Promise.all([
      getStorageOverview(),
      getLifecyclePolicies(),
      getStorageUsageTrend(7)
    ])
    overview.value = overviewRes || {}
    policies.value = Array.isArray(policyRes) ? policyRes : []
    // 保持时间升序（折线图按时间从左到右），取最近 60 个采样点。
    trendRows.value = Array.isArray(trendRes) ? trendRes.slice(-60) : []
    latestJob.value = overview.value.latestJob || {}
  } catch (error) {
    ElMessage.error(error?.message || '加载存储治理数据失败')
  } finally {
    loading.value = false
  }
}

const runCleanup = async (dryRun) => {
  if (!dryRun) {
    try {
      await ElMessageBox.confirm(
        '确定要执行数据清理吗？此操作不可撤销，将按照当前策略删除过期数据。',
        '执行确认',
        { confirmButtonText: '确定执行', cancelButtonText: '取消', type: 'warning' }
      )
    } catch {
      return // 用户取消
    }
  }
  runningJob.value = true
  try {
    const runResult = await runLifecycleJob({
      jobType: 'RETENTION_CYCLE',
      force: true,
      dryRun
    })
    latestJob.value = runResult || {}
    ElMessage.success(dryRun ? '演练任务已执行' : '清理任务已触发')
    await refreshAll()
  } catch (error) {
    ElMessage.error(error?.message || '作业执行失败')
  } finally {
    runningJob.value = false
  }
}

const openEditor = (row) => {
  editorForm.id = row.id
  editorForm.layer = row.layer
  editorForm.ttlDays = row.ttlDays
  editorForm.compressCodec = row.compressCodec
  editorForm.activeWindow = row.activeWindow
  editorForm.archiveEnabled = row.archiveEnabled === 1
  editorForm.enabled = row.enabled === 1
  editorVisible.value = true
}

const savePolicy = async () => {
  if (!editorForm.id) return
  savingPolicy.value = true
  try {
    await updateLifecyclePolicy(editorForm.id, {
      ttlDays: editorForm.ttlDays,
      compressCodec: editorForm.compressCodec,
      activeWindow: editorForm.activeWindow,
      archiveEnabled: editorForm.archiveEnabled,
      enabled: editorForm.enabled
    })
    ElMessage.success('策略更新成功')
    editorVisible.value = false
    await refreshAll()
  } catch (error) {
    ElMessage.error(error?.message || '策略更新失败')
  } finally {
    savingPolicy.value = false
  }
}

onMounted(() => {
  refreshAll()
})
</script>

<style scoped>
/* 顶部 header / actions 已交由 PageShell + slot 处理，此处不再自定义 */

.metrics-row {
  width: 100%;
}

.trend-chart {
  width: 100%;
  height: 280px;
}

.trend-empty {
  height: 280px;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 0 24px;
  color: #94a3b8;
  font-size: 13px;
  line-height: 1.6;
}

.metric-card {
  min-height: 110px;
}

.risk-card {
  border: 1px solid #dbe3ec;
}

.risk-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
}

.risk-copy {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.risk-description {
  margin: 0;
  color: #4b5563;
  line-height: 1.6;
}

.risk-metrics {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}

.risk-metric {
  padding: 14px 16px;
  border-radius: 12px;
  background: linear-gradient(135deg, #f8fafc, #eef2ff);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.risk-metric span {
  font-size: 12px;
  color: #6b7280;
}

.risk-metric strong {
  font-size: 15px;
  color: #111827;
}

.metric-label {
  color: #6b7280;
  font-size: 13px;
  margin-bottom: 10px;
}

.metric-value {
  font-size: 20px;
  color: #111827;
  font-weight: 600;
}

.panel-row {
  width: 100%;
}

.panel-title {
  font-size: 15px;
  font-weight: 600;
  color: #374151;
}

.job-card {
  width: 100%;
}

@media (max-width: 1200px) {
  .risk-header {
    flex-direction: column;
  }

  .risk-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 768px) {
  .header-actions {
    width: 100%;
  }

  .risk-metrics {
    grid-template-columns: 1fr;
  }
}
</style>
