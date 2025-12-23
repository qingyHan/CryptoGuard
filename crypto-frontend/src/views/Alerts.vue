<template>
  <div class="alerts-view">
    <!-- 预警统计栏 -->
    <div class="alert-stats-bar">
      <div class="stat-item">
        <span class="live-dot active"></span>
        <span class="stat-label">预警监控</span>
        <span class="stat-value live">LIVE</span>
      </div>
      <div class="stat-item">
        <span class="stat-label">总预警</span>
        <span class="stat-value">{{ pagination.total }}</span>
      </div>
      <div class="stat-item">
        <span class="stat-label">未读</span>
        <span class="stat-value warning">{{ unreadCount }}</span>
      </div>
      <div class="stat-item">
        <span class="stat-label">今日新增</span>
        <span class="stat-value highlight">{{ todayAlerts }}</span>
      </div>
      <div class="stat-item severity-stat">
        <span class="severity-tag critical">严重 {{ severityCounts.CRITICAL }}</span>
        <span class="severity-tag high">高 {{ severityCounts.HIGH }}</span>
        <span class="severity-tag medium">中 {{ severityCounts.MEDIUM }}</span>
        <span class="severity-tag low">低 {{ severityCounts.LOW }}</span>
      </div>
    </div>

    <el-card>
      <template #header>
        <div class="card-header">
          <span>预警管理</span>
          <div class="controls">
            <el-button @click="markAllRead" :disabled="selectedAlerts.length === 0">
              批量标记已读 ({{ selectedAlerts.length }})
            </el-button>
            <el-button type="primary" @click="loadAlerts" :loading="loading">
              <el-icon><Refresh /></el-icon>
              刷新
            </el-button>
          </div>
        </div>
      </template>

      <!-- 筛选条件 -->
      <el-form :inline="true" :model="queryForm" class="filter-form">
        <el-form-item label="交易对">
          <el-select v-model="queryForm.symbol" placeholder="全部" clearable style="width: 130px">
            <el-option label="BTCUSDT" value="BTCUSDT" />
            <el-option label="ETHUSDT" value="ETHUSDT" />
            <el-option label="BNBUSDT" value="BNBUSDT" />
            <el-option label="SOLUSDT" value="SOLUSDT" />
          </el-select>
        </el-form-item>

        <el-form-item label="预警类型">
          <el-select v-model="queryForm.alertType" placeholder="全部" clearable style="width: 130px">
            <el-option label="价格暴涨" value="PRICE_SPIKE" />
            <el-option label="价格暴跌" value="PRICE_DROP" />
            <el-option label="交易量异常" value="VOLUME_ANOMALY" />
            <el-option label="巨鲸交易" value="WHALE_TRADE" />
          </el-select>
        </el-form-item>

        <el-form-item label="严重程度">
          <el-select v-model="queryForm.severity" placeholder="全部" clearable style="width: 100px">
            <el-option label="严重" value="CRITICAL" />
            <el-option label="高" value="HIGH" />
            <el-option label="中" value="MEDIUM" />
            <el-option label="低" value="LOW" />
          </el-select>
        </el-form-item>

        <el-form-item label="阅读状态">
          <el-select v-model="queryForm.isRead" placeholder="全部" clearable style="width: 100px">
            <el-option label="未读" :value="false" />
            <el-option label="已读" :value="true" />
          </el-select>
        </el-form-item>

        <el-form-item>
          <el-button type="primary" @click="handleQuery">查询</el-button>
          <el-button @click="resetQuery">重置</el-button>
        </el-form-item>
      </el-form>

      <!-- 当前筛选条件显示 -->
      <div class="active-filters" v-if="hasActiveFilters">
        <span class="filter-label">当前筛选:</span>
        <el-tag
          v-if="queryForm.symbol"
          closable
          @close="queryForm.symbol = ''; handleQuery()"
        >
          交易对: {{ queryForm.symbol }}
        </el-tag>
        <el-tag
          v-if="queryForm.alertType"
          closable
          @close="queryForm.alertType = ''; handleQuery()"
          type="success"
        >
          类型: {{ getAlertTypeName(queryForm.alertType) }}
        </el-tag>
        <el-tag
          v-if="queryForm.severity"
          closable
          @close="queryForm.severity = ''; handleQuery()"
          :type="getSeverityTagType(queryForm.severity)"
        >
          严重程度: {{ getSeverityName(queryForm.severity) }}
        </el-tag>
        <el-tag
          v-if="queryForm.isRead !== ''"
          closable
          @close="queryForm.isRead = ''; handleQuery()"
          type="info"
        >
          状态: {{ queryForm.isRead ? '已读' : '未读' }}
        </el-tag>
        <el-button size="small" type="text" @click="resetQuery">清空所有筛选</el-button>
      </div>

      <!-- 预警表格 -->
      <el-table
        :data="alertList"
        stripe
        style="width: 100%"
        :row-class-name="getRowClassName"
        @selection-change="handleSelectionChange"
      >
        <el-table-column type="selection" width="55" />
        <el-table-column prop="symbol" label="交易对" width="120">
          <template #default="{ row }">
            <el-tag>{{ row.symbol }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="alertType" label="预警类型" width="140">
          <template #default="{ row }">
            <el-tag :type="getAlertTypeTag(row.alertType)" size="small">
              {{ getAlertTypeName(row.alertType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="message" label="预警信息" show-overflow-tooltip />
        <el-table-column prop="severity" label="严重程度" width="100">
          <template #default="{ row }">
            <el-tag :type="getSeverityType(row.severity)" effect="dark">
              {{ getSeverityName(row.severity) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="currentPrice" label="当前价格" width="120">
          <template #default="{ row }">
            ${{ formatPrice(row.currentPrice) }}
          </template>
        </el-table-column>
        <el-table-column prop="changePercent" label="涨跌幅" width="100">
          <template #default="{ row }">
            <span :class="row.changePercent >= 0 ? 'price-up' : 'price-down'">
              {{ row.changePercent >= 0 ? '+' : '' }}{{ row.changePercent }}%
            </span>
          </template>
        </el-table-column>
        <el-table-column prop="triggerTime" label="触发时间" width="180">
          <template #default="{ row }">
            {{ formatTime(row.triggerTime) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <el-button v-if="!row.isRead" link type="primary" @click="markAsRead(row.id)">
              标记已读
            </el-button>
            <el-button link type="info" @click="viewDetail(row)">
              详情
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <!-- 分页 -->
      <el-pagination
        v-model:current-page="pagination.page"
        v-model:page-size="pagination.size"
        :page-sizes="[20, 50, 100, 200]"
        :total="pagination.total"
        layout="total, sizes, prev, pager, next, jumper"
        @size-change="handleSizeChange"
        @current-change="handlePageChange"
        style="margin-top: 20px; justify-content: flex-end"
      />
    </el-card>

    <!-- 预警详情对话框 -->
    <el-dialog v-model="detailDialogVisible" title="预警详情" width="600px">
      <el-descriptions :column="2" border v-if="currentAlert">
        <el-descriptions-item label="交易对">{{ currentAlert.symbol }}</el-descriptions-item>
        <el-descriptions-item label="预警类型">
          <el-tag :type="getAlertTypeTag(currentAlert.alertType)">
            {{ getAlertTypeName(currentAlert.alertType) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="严重程度">
          <el-tag :type="getSeverityType(currentAlert.severity)" effect="dark">
            {{ getSeverityName(currentAlert.severity) }}
          </el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="当前价格">${{ formatPrice(currentAlert.currentPrice) }}</el-descriptions-item>
        <el-descriptions-item label="涨跌幅">
          <span :class="currentAlert.changePercent >= 0 ? 'price-up' : 'price-down'">
            {{ currentAlert.changePercent >= 0 ? '+' : '' }}{{ currentAlert.changePercent }}%
          </span>
        </el-descriptions-item>
        <el-descriptions-item label="触发时间">{{ formatTime(currentAlert.triggerTime) }}</el-descriptions-item>
        <el-descriptions-item label="预警信息" :span="2">{{ currentAlert.message }}</el-descriptions-item>
        <el-descriptions-item label="元数据" :span="2" v-if="currentAlert.metadata">
          <pre>{{ JSON.stringify(currentAlert.metadata, null, 2) }}</pre>
        </el-descriptions-item>
      </el-descriptions>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { getAlerts, markAlertAsRead, batchMarkAsRead } from '@/api/alert'
import { ElMessage } from 'element-plus'
import { Refresh } from '@element-plus/icons-vue'

// 查询表单
const queryForm = reactive({
  symbol: '',
  alertType: '',
  severity: '',
  isRead: ''
})

// 列表数据
const alertList = ref([])
const selectedAlerts = ref([])
const loading = ref(false)

// 分页
const pagination = reactive({
  page: 1,
  size: 20,
  total: 0
})

// 统计数据
const unreadCount = ref(0)
const todayAlerts = ref(0)
const severityCounts = reactive({
  CRITICAL: 0,
  HIGH: 0,
  MEDIUM: 0,
  LOW: 0
})

// 详情对话框
const detailDialogVisible = ref(false)
const currentAlert = ref(null)

// 是否有激活的筛选条件
const hasActiveFilters = computed(() => {
  return queryForm.symbol || queryForm.alertType || queryForm.severity || queryForm.isRead !== ''
})

// 加载预警列表
const loadAlerts = async () => {
  loading.value = true
  try {
    const params = {
      current: pagination.page,  // 后端期期current
      size: pagination.size,
      ...queryForm,
      orderBy: 'trigger_time',  // 后端期期orderBy
      orderDirection: 'desc'     // 后端期期orderDirection
    }
    
    // 清除空值参数
    Object.keys(params).forEach(key => {
      if (params[key] === '' || params[key] === null || params[key] === undefined) {
        delete params[key]
      }
    })
    
    const res = await getAlerts(params)
    if (res) {
      alertList.value = res.records || []
      pagination.total = res.total || 0
      
      // 更新统计
      updateStats(alertList.value)
    }
  } catch (error) {
    console.error('加载预警失败:', error)
    ElMessage.error('加载预警数据失败')
  } finally {
    loading.value = false
  }
}

// 更新统计数据
const updateStats = (alerts) => {
  unreadCount.value = alerts.filter(a => !a.isRead).length
  
  // 计算今日预警
  const today = new Date().setHours(0, 0, 0, 0)
  todayAlerts.value = alerts.filter(a => {
    const alertDate = new Date(a.triggerTime).setHours(0, 0, 0, 0)
    return alertDate === today
  }).length
  
  // 严重程度统计
  severityCounts.CRITICAL = alerts.filter(a => a.severity === 'CRITICAL').length
  severityCounts.HIGH = alerts.filter(a => a.severity === 'HIGH').length
  severityCounts.MEDIUM = alerts.filter(a => a.severity === 'MEDIUM').length
  severityCounts.LOW = alerts.filter(a => a.severity === 'LOW').length
}

// 查询
const handleQuery = () => {
  pagination.page = 1
  loadAlerts()
}

// 重置查询
const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.alertType = ''
  queryForm.severity = ''
  queryForm.isRead = ''
  handleQuery()
}

// 分页处理
const handleSizeChange = (size) => {
  pagination.size = size
  loadAlerts()
}

const handlePageChange = (page) => {
  pagination.page = page
  loadAlerts()
}

// 选择处理
const handleSelectionChange = (selection) => {
  selectedAlerts.value = selection
}

// 标记已读
const markAsRead = async (id) => {
  try {
    await markAlertAsRead(id)
    ElMessage.success('标记成功')
    loadAlerts()
  } catch (error) {
    console.error('标记失败:', error)
    ElMessage.error('标记失败')
  }
}

// 批量标记已读
const markAllRead = async () => {
  if (selectedAlerts.value.length === 0) {
    return
  }
  
  try {
    const ids = selectedAlerts.value.map(a => a.id)
    await batchMarkAsRead(ids)
    ElMessage.success(`成功标记 ${ids.length} 条预警为已读`)
    loadAlerts()
  } catch (error) {
    console.error('批量标记失败:', error)
    ElMessage.error('批量标记失败')
  }
}

// 查看详情
const viewDetail = (alert) => {
  currentAlert.value = alert
  detailDialogVisible.value = true
}

// 工具函数
const getRowClassName = ({ row }) => {
  return !row.isRead ? 'unread-row' : ''
}

const getAlertTypeName = (type) => {
  const types = {
    'PRICE_SPIKE': '价格暴涨',
    'PRICE_DROP': '价格暴跌',
    'VOLUME_ANOMALY': '交易量异常',
    'WHALE_TRADE': '巨鲸交易'
  }
  return types[type] || type
}

const getAlertTypeTag = (type) => {
  const tags = {
    'PRICE_SPIKE': 'danger',
    'PRICE_DROP': 'warning',
    'VOLUME_ANOMALY': 'success',
    'WHALE_TRADE': 'info'
  }
  return tags[type] || ''
}

const getSeverityName = (severity) => {
  const names = {
    'CRITICAL': '严重',
    'HIGH': '高',
    'MEDIUM': '中',
    'LOW': '低'
  }
  return names[severity] || severity
}

const getSeverityType = (severity) => {
  const types = {
    'CRITICAL': 'danger',
    'HIGH': 'warning',
    'MEDIUM': 'info',
    'LOW': 'success'
  }
  return types[severity] || ''
}

const getSeverityTagType = (severity) => {
  return getSeverityType(severity)
}

const formatPrice = (price) => {
  if (!price) return '0.00'
  return Number(price).toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}

const formatTime = (time) => {
  if (!time) return '-'
  return new Date(time).toLocaleString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit'
  })
}

// 初始化
onMounted(() => {
  loadAlerts()
})
</script>

<style scoped lang="scss">
.alerts-view {
  padding: 20px;
  
  .alert-stats-bar {
    display: flex;
    align-items: center;
    gap: 30px;
    padding: 15px 20px;
    background: linear-gradient(135deg, #667eea 0%, #764ba2 100%);
    border-radius: 8px;
    margin-bottom: 20px;
    color: white;
    
    .stat-item {
      display: flex;
      align-items: center;
      gap: 8px;
      
      .live-dot {
        width: 8px;
        height: 8px;
        border-radius: 50%;
        background: #52c41a;
        
        &.active {
          animation: pulse 2s infinite;
        }
      }
      
      .stat-label {
        opacity: 0.9;
        font-size: 14px;
      }
      
      .stat-value {
        font-size: 20px;
        font-weight: bold;
        
        &.live {
          color: #52c41a;
        }
        
        &.warning {
          color: #faad14;
        }
        
        &.highlight {
          color: #ffd666;
        }
      }
      
      &.severity-stat {
        margin-left: auto;
        gap: 12px;
        
        .severity-tag {
          padding: 4px 12px;
          border-radius: 12px;
          font-size: 12px;
          font-weight: 500;
          
          &.critical {
            background: rgba(245, 34, 45, 0.2);
            color: #fff;
          }
          
          &.high {
            background: rgba(250, 173, 20, 0.2);
            color: #fff;
          }
          
          &.medium {
            background: rgba(24, 144, 255, 0.2);
            color: #fff;
          }
          
          &.low {
            background: rgba(82, 196, 26, 0.2);
            color: #fff;
          }
        }
      }
    }
  }
  
  @keyframes pulse {
    0%, 100% {
      opacity: 1;
      box-shadow: 0 0 8px rgba(82, 196, 26, 0.8);
    }
    50% {
      opacity: 0.6;
      box-shadow: 0 0 16px rgba(82, 196, 26, 1);
    }
  }
  
  .card-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    
    .controls {
      display: flex;
      gap: 10px;
    }
  }
  
  .filter-form {
    margin-bottom: 20px;
    padding: 15px;
    background: #fafafa;
    border-radius: 4px;
  }
  
  .active-filters {
    margin-bottom: 20px;
    padding: 12px;
    background: #e6f7ff;
    border-radius: 4px;
    display: flex;
    align-items: center;
    gap: 10px;
    flex-wrap: wrap;
    
    .filter-label {
      font-weight: 500;
      color: #1890ff;
    }
  }
  
  .price-up {
    color: #52c41a;
    font-weight: 500;
  }
  
  .price-down {
    color: #f5222d;
    font-weight: 500;
  }
  
  :deep(.unread-row) {
    background-color: #e6f7ff !important;
    font-weight: 500;
  }
  
  pre {
    background: #f5f5f5;
    padding: 10px;
    border-radius: 4px;
    font-size: 12px;
    max-height: 300px;
    overflow: auto;
  }
}
</style>
