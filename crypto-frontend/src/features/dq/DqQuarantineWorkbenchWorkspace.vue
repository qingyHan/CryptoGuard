<template>
  <PageShell
    :data-state="quarantineDataState.state"
    :aria-busy="quarantineDataState.state === DATA_STATES.LOADING"
  >
    <template #actions>
      <el-button v-if="permissionDenied" :loading="loading" @click="loadData"
        >重新检查权限</el-button
      >
      <CopilotLaunchButton
        v-else
        :context="{
          kind: 'DATA_QUALITY',
          symbol: appliedQuery.symbol || 'BTC-USDT',
          sourceRoute: '/dq-quarantine',
          label: `来自质量隔离台 · ${appliedQuery.symbol || appliedQuery.exchange || '全局'}`,
          initialMessage:
            '请结合项目运行态、DQ 可疑事件、相关预警与数据新鲜度，复核当前质量风险并给出只读处置建议。'
        }"
      />
    </template>

    <template v-if="!permissionDenied" #meta>
      <div class="stats-bar">
        <section class="stats-group" aria-labelledby="dq-control-stats-title">
          <h2 id="dq-control-stats-title" class="stats-group-title">链路与处置闭环</h2>
          <div class="stats-group-grid">
            <RealtimeStatusCard
              class="stat-card realtime-link-card"
              :active="wsConnected"
              :connected="fallbackAvailable"
              live-label="推送在线"
              standby-label="定时刷新"
              offline-label="链路离线"
              reconnecting-label="正在重连"
              variant="card"
              compact
            />
            <div class="stat-card" :class="incidentCardClass">
              <div class="stat-label">自动升级态</div>
              <div class="stat-value compact">{{ dqZh(incident.status || 'STARTING') }}</div>
              <div class="incident-meta">{{ incidentStatusText }}</div>
            </div>
            <div class="stat-card" :class="lifecycleCardClass">
              <div class="stat-label">事件生命周期</div>
              <div class="stat-value compact">{{ dqZh(incident.lifecycleStatus || 'OPEN') }}</div>
              <div class="incident-meta">
                {{ incident.operatorActionRequired ? '待确认/处置' : lifecycleReasonText }}
              </div>
            </div>
            <div class="stat-card" :class="remediationCardClass">
              <div class="stat-label">自动处置基线</div>
              <div class="stat-value compact">
                {{ remediation.active ? dqZh(remediation.action) : '无' }}
              </div>
              <div class="incident-meta">
                {{
                  remediation.active
                    ? `${remediation.exchange || '未知'} / ${remediation.suppressedSymbolCount || 0} 对`
                    : remediationReasonText
                }}
              </div>
            </div>
            <div class="stat-card" :class="autonomyCardClass">
              <div class="stat-label">采集执行闭环</div>
              <div class="stat-value compact">{{ dqZh(autonomy.status || 'UNKNOWN') }}</div>
              <div class="incident-meta">
                {{ autonomy.collectorCompliant ? '采集器已执行' : firstAutonomyReason }}
              </div>
            </div>
            <div class="stat-card" :class="manualOverrideCardClass">
              <div class="stat-label">人工接管态</div>
              <div class="stat-value compact">
                {{ manualOverride.active ? dqZh(manualOverride.action) : '自动' }}
              </div>
              <div class="incident-meta">
                {{
                  manualOverride.active
                    ? `${manualOverride.exchange || '全局'} / ${manualOverride.operator || '人工'}`
                    : '未接管'
                }}
              </div>
            </div>
            <div class="stat-card" :class="ackCardClass">
              <div class="stat-label">事件确认态</div>
              <div class="stat-value compact">
                {{ acknowledgement.active ? '已确认' : '待确认' }}
              </div>
              <div class="incident-meta">
                {{
                  acknowledgement.active
                    ? `${acknowledgement.operator || 'ops'} / ${acknowledgement.ticketId || 'no-ticket'}`
                    : '待人工确认'
                }}
              </div>
            </div>
          </div>
        </section>

        <section class="stats-group" aria-labelledby="dq-volume-stats-title">
          <h2 id="dq-volume-stats-title" class="stats-group-title">24 小时质量态势</h2>
          <div class="stats-group-grid">
            <div
              class="stat-card"
              :class="{ warning: toFiniteNumber(suspectSummary.total_events) > 0 }"
            >
              <div class="stat-label">24h 跨源可疑</div>
              <div class="stat-value">
                {{ suspectPermissionDenied ? '—' : formatCount(suspectSummary.total_events) }}
              </div>
              <div v-if="suspectDataState.isStale" class="incident-meta">
                旧快照 · {{ formatTime(suspectUpdatedAt) }}
              </div>
              <div v-else class="incident-meta">
                {{
                  suspectPermissionDenied
                    ? '无权读取跨源可疑数据'
                    : toFiniteNumber(suspectSummary.total_events) > 0
                      ? `峰值 ${formatSigma(suspectSummary.max_deviation_sigma)}`
                      : '暂无交叉证伪告警'
                }}
              </div>
            </div>
            <div class="stat-card warning">
              <div class="stat-label">24h 隔离事件</div>
              <div class="stat-value">{{ formatCount(summary.quarantined_last_24h) }}</div>
            </div>
            <div class="stat-card">
              <div class="stat-label">累计隔离</div>
              <div class="stat-value">{{ formatCount(summary.total_quarantined) }}</div>
            </div>
            <div class="stat-card">
              <div class="stat-label">影响交易对</div>
              <div class="stat-value">{{ formatCount(summary.affected_symbols) }}</div>
            </div>
            <div class="stat-card">
              <div class="stat-label">影响来源</div>
              <div class="stat-value">{{ formatCount(summary.affected_sources) }}</div>
            </div>
            <div class="stat-card highlight">
              <div class="stat-label">平均被拒 DQ</div>
              <div class="stat-value">{{ formatScore(summary.avg_rejected_dq_score) }}</div>
            </div>
            <div class="stat-card subtle">
              <div class="stat-label">最近隔离</div>
              <div class="stat-value compact">{{ formatTime(summary.latest_quarantined_at) }}</div>
            </div>
          </div>
        </section>
      </div>
    </template>

    <LoadErrorPlaceholder v-if="permissionDenied" :data-state="quarantineDataState" />
    <template v-else>
      <div v-if="loadError" class="workspace-load-error" role="alert">
        <el-alert
          :title="
            snapshotUpdatedAt !== null
              ? `刷新失败，保留上次快照（${formatTime(snapshotUpdatedAt)}）；实时事件不代表汇总已更新。${loadError}`
              : loadError
          "
          :type="snapshotUpdatedAt !== null ? 'warning' : 'error'"
          :closable="false"
          show-icon
        />
        <el-button type="primary" plain @click="loadData">重新加载</el-button>
      </div>

      <el-row :gutter="16" class="top-panels">
        <el-col :xs="24" :lg="24">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>Top 隔离原因</span>
                <span class="panel-hint">点击原因可直接筛选明细</span>
              </div>
            </template>
            <div v-if="topReasons.length === 0" class="empty-state">最近窗口内暂无隔离原因统计</div>
            <div v-else class="reason-list">
              <button
                v-for="reason in topReasons"
                :key="reason.reason_code"
                class="reason-chip"
                type="button"
                @click="applyReason(reason.reason_code)"
              >
                <span class="reason-name">{{ reason.reason_code }}</span>
                <span class="reason-meta">{{ reason.rejected_count }} 次</span>
                <span class="reason-meta subtle">{{ reason.affected_symbols }} 对</span>
              </button>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-row :gutter="16" class="top-panels">
        <el-col :xs="24" :lg="24">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>跨源可疑事件</span>
                <span class="panel-hint"
                  >CrossSourceValidator 交叉证伪（≥{{ suspectFilter.minSigma }}σ
                  偏离）；点击源芯片可过滤</span
                >
              </div>
            </template>
            <template v-if="suspectPermissionDenied">
              <LoadErrorPlaceholder :data-state="suspectDataState" />
              <el-button :loading="suspectLoading" @click="loadSuspect"
                >重新检查可疑数据权限</el-button
              >
            </template>
            <div
              v-else-if="suspectLoadFailed && suspectUpdatedAt === null"
              class="empty-state"
              :data-state="suspectDataState.state"
            >
              跨源可疑数据暂不可用（不影响隔离主数据）
            </div>
            <template v-else>
              <el-alert
                v-if="suspectDataState.isStale"
                :title="`可疑数据刷新失败，保留上次快照（${formatTime(suspectUpdatedAt)}）`"
                type="warning"
                :closable="false"
                show-icon
              />
              <div v-if="suspectBySource.length > 0" class="reason-list">
                <button
                  v-for="row in suspectBySource"
                  :key="row.suspect_source"
                  class="reason-chip"
                  :class="{ active: suspectFilter.source === row.suspect_source }"
                  type="button"
                  @click="applySuspectSource(row.suspect_source)"
                >
                  <span class="reason-name">{{ row.suspect_source }}</span>
                  <span class="reason-meta">{{ formatCount(row.event_count) }} 次</span>
                  <span class="reason-meta subtle"
                    >max {{ formatSigma(row.max_deviation_sigma) }}</span
                  >
                </button>
              </div>
              <div v-if="suspectItems.length === 0" class="empty-state">
                最近 24 小时无 ≥{{ suspectFilter.minSigma }}σ 的跨源偏离事件（数据稀疏是常态）
              </div>
              <el-table
                v-else
                :data="suspectItems"
                :scrollbar-tabindex="0"
                size="small"
                class="suspect-table"
                :data-state="suspectDataState.state"
              >
                <el-table-column prop="symbol" label="交易对" width="120" />
                <el-table-column prop="source" label="可疑源" width="110" />
                <el-table-column label="源中位价" min-width="110">
                  <template #default="{ row }">{{ row.source_median }}</template>
                </el-table-column>
                <el-table-column label="共识中位价" min-width="110">
                  <template #default="{ row }">{{ row.consensus_median }}</template>
                </el-table-column>
                <el-table-column label="σ 倍数" width="100">
                  <template #default="{ row }">
                    <span :class="sigmaClass(row.deviation_sigma)">{{
                      formatSigma(row.deviation_sigma)
                    }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="时间" min-width="150">
                  <template #default="{ row }">{{ formatDateTime(row.event_time) }}</template>
                </el-table-column>
              </el-table>
            </template>
          </el-card>
        </el-col>
      </el-row>

      <el-row :gutter="16" class="top-panels">
        <el-col :xs="24" :lg="12">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>人工接管与回切</span>
                <span class="panel-hint">把自动处置升级为可人工指定的执行计划</span>
              </div>
            </template>
            <div class="control-summary">
              <div class="summary-row">
                <span class="summary-label">当前接管</span>
                <span class="summary-value">{{
                  manualOverride.active ? manualOverride.action : '未接管'
                }}</span>
              </div>
              <div class="summary-row">
                <span class="summary-label">接管说明</span>
                <span class="summary-value small">{{
                  manualOverride.active ? manualOverride.note || '-' : '未启用人工接管'
                }}</span>
              </div>
            </div>

            <div class="control-grid">
              <el-input v-model="manualForm.operator" placeholder="操作人，例如 ops-li" />
              <el-input v-model="manualForm.ticketId" placeholder="工单号，可选" />
              <el-select
                v-model="manualForm.exchange"
                aria-label="人工处置交易所"
                placeholder="交易所"
                clearable
              >
                <el-option label="Binance" value="BINANCE" />
                <el-option label="OKX" value="OKX" />
                <el-option label="Bybit" value="BYBIT" />
              </el-select>
              <el-input-number
                v-model="manualForm.holdMinutes"
                aria-label="人工接管保持分钟数"
                :min="1"
                :max="360"
                controls-position="right"
              />
              <el-input
                v-model="manualForm.suppressedSymbolsInput"
                placeholder="抑制交易对，逗号分隔，如 BTC-USDT,ETH-USDT"
              />
              <el-input
                v-model="manualForm.note"
                type="textarea"
                :rows="3"
                placeholder="接管原因 / 回切说明"
              />
            </div>

            <div class="switch-row">
              <div class="switch-item">
                <span>强制降载</span>
                <el-switch v-model="manualForm.forceLoadShedding" aria-label="强制降载" />
              </div>
              <div class="switch-item">
                <span>整所暂停</span>
                <el-switch v-model="manualForm.pauseExchange" aria-label="整所暂停" />
              </div>
            </div>

            <div class="action-row">
              <el-button type="warning" :loading="actionLoading" @click="handleApplyManualOverride">
                人工接管
              </el-button>
              <el-button
                type="danger"
                plain
                :loading="actionLoading"
                :disabled="!manualOverride.active"
                @click="handleReleaseManualOverride"
              >
                释放接管
              </el-button>
            </div>
          </el-card>
        </el-col>

        <el-col :xs="24" :lg="12">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>事件确认与追责</span>
                <span class="panel-hint">为当前 incident 留下确认人与工单锚点</span>
              </div>
            </template>
            <div class="control-summary">
              <div class="summary-row">
                <span class="summary-label">当前确认</span>
                <span class="summary-value">{{
                  acknowledgement.active ? acknowledgement.operator || 'ops' : '未确认'
                }}</span>
              </div>
              <div class="summary-row">
                <span class="summary-label">确认说明</span>
                <span class="summary-value small">{{
                  acknowledgement.active ? acknowledgement.note || '-' : '等待人工确认'
                }}</span>
              </div>
            </div>

            <div class="control-grid">
              <el-input v-model="ackForm.operator" placeholder="确认人，例如 oncall-amy" />
              <el-input v-model="ackForm.ticketId" placeholder="工单号，可选" />
              <el-input-number
                v-model="ackForm.holdMinutes"
                aria-label="事件确认保持分钟数"
                :min="1"
                :max="360"
                controls-position="right"
              />
              <el-input
                v-model="ackForm.note"
                type="textarea"
                :rows="4"
                placeholder="确认说明 / 排障备注"
              />
            </div>

            <div class="action-row">
              <el-button type="primary" :loading="actionLoading" @click="handleAcknowledgeIncident">
                确认事件
              </el-button>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-card class="panel-card">
        <template #header>
          <div class="panel-header">
            <span>自治闭环校验</span>
            <span class="panel-hint">核对 API 处置计划是否已被 collector 消化</span>
          </div>
        </template>
        <div class="autonomy-grid">
          <div class="summary-row">
            <span class="summary-label">预期动作</span>
            <span class="summary-value">{{ autonomy.expectedAction || 'NONE' }}</span>
          </div>
          <div class="summary-row">
            <span class="summary-label">目标交易所</span>
            <span class="summary-value">{{ autonomy.expectedExchange || 'GLOBAL' }}</span>
          </div>
          <div class="summary-row">
            <span class="summary-label">采集角色</span>
            <span class="summary-value">{{ autonomy.collectorRole || 'UNKNOWN' }}</span>
          </div>
          <div class="summary-row">
            <span class="summary-label">命令观测</span>
            <span class="summary-value">{{
              autonomy.collectorCommandObserved ? 'OBSERVED' : 'MISSING'
            }}</span>
          </div>
        </div>
        <div class="symbol-row">
          <span class="summary-label">预期抑制</span>
          <el-tag
            v-for="symbol in autonomy.expectedSuppressedSymbols || []"
            :key="symbol"
            size="small"
            type="warning"
          >
            {{ symbol }}
          </el-tag>
          <span v-if="!(autonomy.expectedSuppressedSymbols || []).length" class="empty-state inline"
            >无</span
          >
        </div>
        <div v-if="(autonomy.reasons || []).length" class="autonomy-reasons">
          <el-tag v-for="reason in autonomy.reasons" :key="reason" type="danger" size="small">
            {{ formatReasonText(reason) }}
          </el-tag>
        </div>
      </el-card>

      <el-card class="panel-card">
        <template #header>
          <div class="panel-header">
            <span>最近生命周期变更</span>
            <span class="panel-hint">区分 open、mitigating、recovering、closed</span>
          </div>
        </template>
        <div v-if="lifecycleHistory.length === 0" class="empty-state">最近暂无生命周期变更</div>
        <div v-else class="reason-list">
          <div
            v-for="(entry, idx) in lifecycleHistory.slice(0, 4)"
            :key="`${entry.updatedAt || idx}-${entry.lifecycleStatus || 'OPEN'}`"
            class="audit-card"
          >
            <div class="audit-header">
              <span class="audit-title">{{ entry.lifecycleStatus || 'OPEN' }}</span>
              <span class="audit-time">{{ formatTime(entry.updatedAt) }}</span>
            </div>
            <div class="audit-main">{{ entry.status || 'UNKNOWN' }}</div>
            <div class="audit-meta">
              {{ entry.previousLifecycleStatus || '-' }} → {{ entry.lifecycleStatus || '-' }}
            </div>
            <div class="audit-meta">{{ formatReasonText(entry.reason) }}</div>
          </div>
        </div>
      </el-card>

      <el-card class="panel-card">
        <template #header>
          <div class="panel-header">
            <span>最近处置审计</span>
            <span class="panel-hint">追踪自动处置的激活、更新与恢复</span>
          </div>
        </template>
        <div v-if="remediationHistory.length === 0" class="empty-state">最近暂无处置变更</div>
        <div v-else class="reason-list">
          <div
            v-for="(entry, idx) in remediationHistory.slice(0, 4)"
            :key="`${entry.updatedAt || idx}-${entry.action || 'NONE'}`"
            class="audit-card"
          >
            <div class="audit-header">
              <span class="audit-title">{{ entry.changeType || 'UPDATED' }}</span>
              <span class="audit-time">{{ formatTime(entry.updatedAt) }}</span>
            </div>
            <div class="audit-main">{{ entry.action || 'NONE' }}</div>
            <div class="audit-meta">
              {{ entry.exchange || 'GLOBAL' }} / {{ entry.scope || 'NONE' }}
            </div>
            <div v-if="entry.triggerType" class="audit-meta">
              来源：{{ formatAuditTrigger(entry.triggerType) }}
            </div>
            <div v-if="hasPreviousPlan(entry)" class="audit-meta">
              前态：{{ formatRemediationTransition(entry) }}
            </div>
            <div v-if="entry.manualOverrideExpired" class="audit-meta">
              恢复原因：人工接管已过期
            </div>
            <div v-if="entry.manualOverrideExpired" class="audit-meta">
              {{ entry.manualOverrideOperator || 'manual' }} /
              {{ entry.manualOverrideTicketId || 'no-ticket' }}
            </div>
            <div class="audit-meta">
              {{ entry.pauseExchange ? '整所暂停' : `抑制 ${entry.suppressedSymbolCount || 0} 对` }}
            </div>
          </div>
        </div>
      </el-card>

      <el-row :gutter="16" class="top-panels">
        <el-col :xs="24" :lg="12">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>人工接管审计</span>
                <span class="panel-hint">追踪谁接管了哪个交易所，以及何时释放</span>
              </div>
            </template>
            <div v-if="manualOverrideHistory.length === 0" class="empty-state">
              最近暂无人工接管变更
            </div>
            <div v-else class="reason-list">
              <div
                v-for="(entry, idx) in manualOverrideHistory.slice(0, 4)"
                :key="`${entry.updatedAt || idx}-${entry.changeType || 'MANUAL'}`"
                class="audit-card"
              >
                <div class="audit-header">
                  <span class="audit-title">{{ entry.changeType || 'MANUAL' }}</span>
                  <span class="audit-time">{{ formatTime(entry.updatedAt) }}</span>
                </div>
                <div class="audit-main">{{ entry.action || 'NONE' }}</div>
                <div class="audit-meta">
                  {{ entry.exchange || 'GLOBAL' }} / {{ entry.operator || 'manual' }}
                </div>
                <div class="audit-meta">{{ entry.ticketId || 'no-ticket' }}</div>
                <div v-if="entry.changeType === 'MANUAL_EXPIRED'" class="audit-meta">自然过期</div>
              </div>
            </div>
          </el-card>
        </el-col>

        <el-col :xs="24" :lg="12">
          <el-card class="panel-card">
            <template #header>
              <div class="panel-header">
                <span>事件确认审计</span>
                <span class="panel-hint">保留 incident 的人工确认链路</span>
              </div>
            </template>
            <div v-if="acknowledgementHistory.length === 0" class="empty-state">
              最近暂无事件确认记录
            </div>
            <div v-else class="reason-list">
              <div
                v-for="(entry, idx) in acknowledgementHistory.slice(0, 4)"
                :key="`${entry.updatedAt || idx}-${entry.operator || 'ack'}`"
                class="audit-card"
              >
                <div class="audit-header">
                  <span class="audit-title">{{ entry.changeType || 'ACKNOWLEDGED' }}</span>
                  <span class="audit-time">{{ formatTime(entry.updatedAt) }}</span>
                </div>
                <div class="audit-main">{{ entry.operator || 'ops' }}</div>
                <div class="audit-meta">{{ entry.ticketId || 'no-ticket' }}</div>
                <div class="audit-meta">
                  {{ formatReasonText(entry.note || entry.incidentReason) }}
                </div>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <el-card class="table-card">
        <template #header>
          <div class="panel-header">
            <span>DQ 隔离工作台</span>
            <div class="header-actions">
              <span class="panel-hint">
                最近实时事件：{{ liveEventAt ? formatTime(liveEventAt) : '暂无' }}
              </span>
              <el-button type="primary" :loading="loading" @click="loadData">刷新</el-button>
            </div>
          </div>
        </template>

        <el-form :inline="true" :model="queryForm" class="filter-form">
          <el-form-item label="交易对">
            <SymbolSelector v-model="queryForm.symbol" width="150px" clearable placeholder="全部" />
          </el-form-item>
          <el-form-item label="交易所">
            <el-select
              v-model="queryForm.exchange"
              aria-label="交易所筛选"
              clearable
              placeholder="全部"
              style="width: 130px"
            >
              <el-option label="Binance" value="Binance" />
              <el-option label="OKX" value="OKX" />
              <el-option label="Bybit" value="Bybit" />
            </el-select>
          </el-form-item>
          <el-form-item label="原因码">
            <el-select
              v-model="queryForm.reasonCode"
              aria-label="原因码筛选"
              clearable
              placeholder="全部"
              style="width: 180px"
            >
              <el-option
                v-for="reason in topReasons"
                :key="reason.reason_code"
                :label="reason.reason_code"
                :value="reason.reason_code"
              />
            </el-select>
          </el-form-item>
          <el-form-item>
            <el-button type="primary" @click="handleQuery">查询</el-button>
            <el-button @click="resetQuery">重置</el-button>
          </el-form-item>
        </el-form>

        <div v-if="hasFilters" class="active-filters">
          <span class="filter-label">当前筛选</span>
          <el-tag v-if="appliedQuery.symbol" closable @close="clearFilter('symbol')">
            {{ appliedQuery.symbol }}
          </el-tag>
          <el-tag
            v-if="appliedQuery.exchange"
            type="success"
            closable
            @close="clearFilter('exchange')"
          >
            {{ appliedQuery.exchange }}
          </el-tag>
          <el-tag
            v-if="appliedQuery.reasonCode"
            type="warning"
            closable
            @close="clearFilter('reasonCode')"
          >
            {{ appliedQuery.reasonCode }}
          </el-tag>
        </div>

        <el-table
          :data="items"
          :scrollbar-tabindex="0"
          :data-state="quarantineDataState.state"
          :aria-busy="quarantineDataState.state === 'loading'"
          v-loading="loading"
          :empty-text="hasFilters ? '当前筛选条件没有匹配的隔离事件' : '最近窗口内暂无隔离事件'"
          style="width: 100%"
        >
          <el-table-column prop="std_symbol" label="交易对" width="130">
            <template #default="{ row }">
              <el-tag>{{ row.std_symbol }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="exchange" label="交易所" width="110" />
          <el-table-column prop="reason_code" label="原因码" min-width="170" />
          <el-table-column prop="dq_score" label="DQ 分" width="100" align="right">
            <template #default="{ row }">
              <span class="score-value">{{ formatScore(row.dq_score) }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="latency_ms" label="延迟" width="100" align="right">
            <template #default="{ row }">
              {{ formatLatency(row.latency_ms) }}
            </template>
          </el-table-column>
          <el-table-column prop="stage" label="阶段" width="120" />
          <el-table-column
            prop="reason_detail"
            label="原因详情"
            min-width="220"
            show-overflow-tooltip
          />
          <el-table-column prop="quarantined_at" label="隔离时间" width="180">
            <template #default="{ row }">
              {{ formatTime(row.quarantined_at) }}
            </template>
          </el-table-column>
        </el-table>
      </el-card>
    </template>
  </PageShell>
</template>

<script setup>
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { PageShell } from '@/components/layout'
import LoadErrorPlaceholder from '@/components/LoadErrorPlaceholder.vue'
import SymbolSelector from '@/components/SymbolSelector.vue'
import RealtimeStatusCard from '@/components/RealtimeStatusCard.vue'
import CopilotLaunchButton from '@/features/copilot/components/CopilotLaunchButton.vue'
import { formatDateTime } from '@/utils/datetime'
import { devError } from '@/utils/devLog'
import { parseDqResponse } from '@/contracts/analysis'
import {
  acknowledgeDqIncident,
  applyManualDqOverride,
  getDqAutonomyStatus,
  getDqQuarantine,
  releaseManualDqOverride
} from '@/api/analysis'
import { getConnectionStatus, offWebSocketEvent, onWebSocketEvent } from '@/utils/websocket'
import { getDqSuspectEvents } from '@/api/monitor'
import { devWarn } from '@/utils/devLog'
import { createDataState, DATA_STATES, isPermissionError } from '@/utils/dataState'

const loading = ref(false)
const loadError = ref('')
const snapshotUpdatedAt = ref(null)
const suspectUpdatedAt = ref(null)
const actionLoading = ref(false)
const permissionDenied = ref(false)
let accessEpoch = 0
const items = ref([])
const quarantineDataState = computed(() =>
  createDataState({
    state: permissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : loading.value
        ? DATA_STATES.LOADING
        : loadError.value
          ? snapshotUpdatedAt.value !== null
            ? DATA_STATES.STALE
            : DATA_STATES.ERROR
          : items.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
    data: permissionDenied.value ? null : items.value,
    updatedAt: snapshotUpdatedAt.value,
    isStale:
      !permissionDenied.value && snapshotUpdatedAt.value !== null && Boolean(loadError.value),
    errorCode: permissionDenied.value
      ? 'forbidden'
      : loadError.value
        ? 'dq_quarantine_unavailable'
        : null,
    retryable: !permissionDenied.value && Boolean(loadError.value)
  })
)
const topReasons = ref([])
// 跨源可疑事件视图状态（独立容错：加载失败不拖垮隔离主数据）
const suspectSummary = ref({})
const suspectBySource = ref([])
const suspectItems = ref([])
const suspectLoading = ref(false)
const suspectLoadFailed = ref(false)
const suspectPermissionDenied = ref(false)
const suspectFilter = reactive({ source: '', minSigma: 3 })
let suspectRequestSequence = 0
let disposed = false
let quarantineRequestSequence = 0
let pendingLiveEvents = []
let pendingIncident = null

const clearPendingEvents = () => {
  pendingLiveEvents = []
  pendingIncident = null
}
const suspectDataState = computed(() =>
  createDataState({
    state: suspectPermissionDenied.value
      ? DATA_STATES.PERMISSION_DENIED
      : suspectLoading.value
        ? DATA_STATES.LOADING
        : suspectLoadFailed.value
          ? suspectUpdatedAt.value !== null
            ? DATA_STATES.STALE
            : DATA_STATES.DEGRADED
          : suspectItems.value.length
            ? DATA_STATES.SUCCESS
            : DATA_STATES.EMPTY,
    data: suspectPermissionDenied.value ? null : suspectItems.value,
    updatedAt: suspectUpdatedAt.value,
    isStale:
      !suspectPermissionDenied.value && suspectUpdatedAt.value !== null && suspectLoadFailed.value,
    errorCode: suspectPermissionDenied.value
      ? 'forbidden'
      : suspectLoadFailed.value
        ? 'dq_suspect_unavailable'
        : null,
    retryable: !suspectPermissionDenied.value && suspectLoadFailed.value
  })
)
/**
 * DQ 状态码 → 中文显示映射。
 * 后端枚举保持英文（与 ClickHouse/接口契约一致），仅在 UI 呈现层翻译，
 * 杜绝中文界面里裸露英文枚举（中英混用）。未命中的码原样回退。
 */
const DQ_STATUS_ZH = {
  STARTING: '启动中',
  HEALTHY: '健康',
  DEGRADED: '退化',
  CRITICAL: '严重',
  WATCH: '观察',
  PASS: '通过',
  FAIL: '失败',
  OPEN: '待处理',
  MITIGATING: '处置中',
  RECOVERING: '恢复中',
  CLOSED: '已关闭',
  ACKNOWLEDGED: '已确认',
  RESOLVED: '已解除',
  ESCALATED: '已升级',
  NONE: '无',
  AUTO: '自动',
  UNKNOWN: '未知',
  PENDING: '等待中',
  COMPLIANT: '已合规',
  NON_COMPLIANT: '未合规',
  THROTTLE: '限流',
  QUARANTINE: '隔离',
  WARN: '告警',
  SUPPRESS: '抑制',
  SUPPRESS_SYMBOLS: '抑制交易对',
  REDUCE_LOAD_AND_SUPPRESS_SYMBOLS: '降载并抑制',
  PAUSE_EXCHANGE_AND_REDUCE_LOAD: '暂停并降载',
  ACTIVE: '生效中'
}
const dqZh = (code) => DQ_STATUS_ZH[code] || code || '—'

const AUDIT_TRIGGER_ZH = {
  SCHEDULED_REFRESH: '定时刷新',
  MANUAL_OVERRIDE_APPLIED: '人工接管',
  MANUAL_OVERRIDE_RELEASED: '释放接管',
  INCIDENT_ACKNOWLEDGED: '事件确认'
}
const formatAuditTrigger = (code) => AUDIT_TRIGGER_ZH[code] || code || '—'
const hasPreviousPlan = (entry = {}) =>
  Boolean(entry.previousAction || entry.previousExchange || entry.previousScope)
const formatRemediationTransition = (entry = {}) => {
  const previousAction = entry.previousAction || 'NONE'
  const previousExchange = entry.previousExchange || 'GLOBAL'
  const currentAction = entry.action || 'NONE'
  const currentExchange = entry.exchange || 'GLOBAL'
  return `${previousAction} / ${previousExchange} → ${currentAction} / ${currentExchange}`
}

const summary = ref({})
const incident = ref({
  status: 'STARTING',
  severity: 'INFO',
  statusReason: 'not-evaluated-yet',
  lifecycleStatus: 'OPEN',
  lifecycleReason: 'not-evaluated-yet',
  operatorActionRequired: false,
  recentQuarantinedEvents: 0,
  sourceHealthStatus: 'STARTING',
  topReasonCode: '',
  topExchange: ''
})
const lifecycleHistory = ref([])
const remediation = ref({
  active: false,
  action: 'NONE',
  exchange: '',
  forceLoadShedding: false,
  suppressedSymbolCount: 0,
  reason: 'not-evaluated-yet'
})
const remediationHistory = ref([])
const autonomy = ref({
  ready: false,
  status: 'UNKNOWN',
  remediationActive: false,
  collectorReachable: false,
  collectorCommandObserved: false,
  collectorCompliant: false,
  collectorRole: 'UNKNOWN',
  expectedAction: 'NONE',
  expectedExchange: '',
  expectedSuppressedSymbols: [],
  observedActiveSymbols: [],
  observedDqRemediation: {},
  reasons: []
})
const manualOverride = ref({
  active: false,
  action: 'NONE',
  exchange: '',
  operator: '',
  ticketId: '',
  note: ''
})
const manualOverrideHistory = ref([])
const acknowledgement = ref({
  active: false,
  operator: '',
  ticketId: '',
  note: '',
  incidentStatus: 'PASS'
})
const acknowledgementHistory = ref([])
const liveEventAt = ref(0)
const wsConnected = ref(getConnectionStatus())
const fallbackAvailable = ref(false)

const queryForm = reactive({
  symbol: '',
  exchange: '',
  reasonCode: ''
})
const appliedQuery = reactive({ ...queryForm })
let loadedQueryKey = ''
let loadedSuspectKey = ''

const manualForm = reactive({
  operator: 'ops-oncall',
  note: '',
  ticketId: '',
  exchange: '',
  suppressedSymbolsInput: '',
  forceLoadShedding: true,
  pauseExchange: false,
  holdMinutes: 60
})

const ackForm = reactive({
  operator: 'ops-oncall',
  note: '',
  ticketId: '',
  holdMinutes: 60
})

const hasFilters = computed(() =>
  Boolean(appliedQuery.symbol || appliedQuery.exchange || appliedQuery.reasonCode)
)

const incidentCardClass = computed(() => ({
  danger: incident.value.status === 'ALERT',
  warning: incident.value.status === 'WATCH',
  subtle: incident.value.status === 'PASS' || incident.value.status === 'STARTING'
}))

const lifecycleCardClass = computed(() => ({
  danger: incident.value.lifecycleStatus === 'OPEN' && incident.value.operatorActionRequired,
  warning: ['OPEN', 'MITIGATING', 'RECOVERING'].includes(incident.value.lifecycleStatus),
  subtle: incident.value.lifecycleStatus === 'CLOSED'
}))

const remediationCardClass = computed(() => ({
  danger: remediation.value.active && remediation.value.forceLoadShedding,
  warning: remediation.value.active && !remediation.value.forceLoadShedding,
  subtle: !remediation.value.active
}))

const autonomyCardClass = computed(() => ({
  danger: autonomy.value.status === 'FAIL',
  warning: autonomy.value.remediationActive && autonomy.value.status !== 'PASS',
  subtle: autonomy.value.status === 'PASS'
}))

const firstAutonomyReason = computed(() => {
  const reasons = Array.isArray(autonomy.value.reasons) ? autonomy.value.reasons : []
  if (reasons.length > 0) {
    return formatReasonText(reasons[0])
  }
  return autonomy.value.collectorReachable ? '等待命令观测' : 'collector 不可达'
})

const incidentStatusText = computed(() =>
  formatReasonText(incident.value.statusReason, {
    fallback: incident.value.status === 'PASS' ? '数据质量正常' : '等待评估结果'
  })
)

const lifecycleReasonText = computed(() =>
  formatReasonText(incident.value.lifecycleReason, { fallback: '稳定' })
)

const remediationReasonText = computed(() =>
  formatReasonText(remediation.value.reason, { fallback: '稳定' })
)

const manualOverrideCardClass = computed(() => ({
  danger: manualOverride.value.active && manualOverride.value.pauseExchange,
  warning: manualOverride.value.active && !manualOverride.value.pauseExchange,
  subtle: !manualOverride.value.active
}))

const ackCardClass = computed(() => ({
  warning: acknowledgement.value.active,
  subtle: !acknowledgement.value.active
}))

const buildParams = () => {
  const params = { limit: 120 }
  if (appliedQuery.symbol) {
    params.symbol = appliedQuery.symbol
  }
  if (appliedQuery.exchange) {
    params.exchange = appliedQuery.exchange
  }
  if (appliedQuery.reasonCode) {
    params.reasonCode = appliedQuery.reasonCode
  }
  return params
}

// suspect 数据独立加载：与隔离主数据并行，失败只降级本卡片
const loadSuspect = async () => {
  if (disposed || permissionDenied.value) return
  const sequence = ++suspectRequestSequence
  suspectLoading.value = true
  try {
    const params = { recentHours: 24, limit: 120, minSigma: suspectFilter.minSigma }
    if (appliedQuery.symbol) {
      params.symbol = appliedQuery.symbol
    }
    if (suspectFilter.source) {
      params.source = suspectFilter.source
    }
    const queryKey = JSON.stringify(params)
    if (queryKey !== loadedSuspectKey) {
      suspectUpdatedAt.value = null
      suspectSummary.value = {}
      suspectBySource.value = []
      suspectItems.value = []
      loadedSuspectKey = queryKey
    }
    const data = await getDqSuspectEvents(params)
    if (disposed || sequence !== suspectRequestSequence) return
    suspectSummary.value = data.summary || {}
    suspectBySource.value = Array.isArray(data.bySource) ? data.bySource : []
    suspectItems.value = Array.isArray(data.items) ? data.items : []
    suspectLoadFailed.value = false
    suspectPermissionDenied.value = false
    suspectUpdatedAt.value = Date.now()
  } catch (error) {
    if (disposed || sequence !== suspectRequestSequence) return
    suspectLoadFailed.value = true
    if (isPermissionError(error)) {
      suspectUpdatedAt.value = null
      suspectPermissionDenied.value = true
      suspectSummary.value = {}
      suspectItems.value = []
      suspectBySource.value = []
    }
    devWarn('加载跨源可疑事件失败:', error)
  } finally {
    if (sequence === suspectRequestSequence) suspectLoading.value = false
  }
}

const applySuspectSource = (source) => {
  suspectFilter.source = suspectFilter.source === source ? '' : source
  loadSuspect()
}

const formatSigma = (value) => `${toFiniteNumber(value).toFixed(2)}σ`

const sigmaClass = (value) => {
  const sigma = toFiniteNumber(value)
  if (sigma >= 5) {
    return 'sigma-high'
  }
  return sigma >= 3 ? 'sigma-mid' : ''
}

const readObjectPayload = (payload) => {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) return {}
  if (!Object.prototype.hasOwnProperty.call(payload, 'data')) return payload
  const data = payload.data
  return data && typeof data === 'object' && !Array.isArray(data) ? data : {}
}

const clearRestrictedData = () => {
  clearPendingEvents()
  snapshotUpdatedAt.value = null
  suspectUpdatedAt.value = null
  permissionDenied.value = true
  accessEpoch++
  suspectRequestSequence++
  suspectLoading.value = false
  suspectLoadFailed.value = false
  for (const target of [
    items,
    topReasons,
    lifecycleHistory,
    remediationHistory,
    manualOverrideHistory,
    acknowledgementHistory,
    suspectItems,
    suspectBySource
  ])
    target.value = []
  for (const target of [
    summary,
    incident,
    remediation,
    manualOverride,
    acknowledgement,
    autonomy,
    suspectSummary
  ])
    target.value = {}
  Object.assign(manualForm, {
    operator: 'ops-oncall',
    note: '',
    ticketId: '',
    exchange: '',
    suppressedSymbolsInput: '',
    forceLoadShedding: true,
    pauseExchange: false,
    holdMinutes: 60
  })
  Object.assign(ackForm, { operator: 'ops-oncall', note: '', ticketId: '', holdMinutes: 60 })
  liveEventAt.value = 0
}

const loadData = async () => {
  if (disposed) return
  const params = buildParams()
  const queryKey = JSON.stringify(params)
  if (queryKey !== loadedQueryKey) {
    snapshotUpdatedAt.value = null
    summary.value = {}
    topReasons.value = []
    items.value = []
    liveEventAt.value = 0
    loadedQueryKey = queryKey
  }
  const sequence = ++quarantineRequestSequence
  clearPendingEvents()
  loading.value = true
  loadError.value = ''
  if (!suspectPermissionDenied.value) void loadSuspect()
  try {
    const results = await Promise.allSettled([getDqQuarantine(params), getDqAutonomyStatus()])
    if (disposed || sequence !== quarantineRequestSequence) return
    const failures = results.filter((result) => result.status === 'rejected')
    const failure = failures.find((result) => isPermissionError(result.reason)) || failures[0]
    if (failure) throw failure.reason
    const [res, autonomyRes] = results.map((result) => result.value)
    const wasDenied = permissionDenied.value
    permissionDenied.value = false
    const data = readObjectPayload(res)
    summary.value = data.summary || {}
    topReasons.value = Array.isArray(data.topReasons) ? data.topReasons : []
    items.value = Array.isArray(data.items) ? data.items : []
    incident.value = {
      ...incident.value,
      ...(data.incident || {})
    }
    lifecycleHistory.value = Array.isArray(data.lifecycleHistory) ? data.lifecycleHistory : []
    remediation.value = {
      ...remediation.value,
      ...(data.remediation || {})
    }
    remediationHistory.value = Array.isArray(data.remediationHistory) ? data.remediationHistory : []
    manualOverride.value = {
      ...manualOverride.value,
      ...(data.manualOverride || {})
    }
    manualOverrideHistory.value = Array.isArray(data.manualOverrideHistory)
      ? data.manualOverrideHistory
      : []
    acknowledgement.value = {
      ...acknowledgement.value,
      ...(data.acknowledgement || {})
    }
    acknowledgementHistory.value = Array.isArray(data.acknowledgementHistory)
      ? data.acknowledgementHistory
      : []
    autonomy.value = {
      ...autonomy.value,
      ...readObjectPayload(autonomyRes)
    }
    fallbackAvailable.value = true
    snapshotUpdatedAt.value = Date.now()
    // Arrival-order protection only: REST and socket events have no shared revision.
    pendingLiveEvents.forEach(mergeLiveItem)
    if (pendingIncident) applyIncidentEvent(pendingIncident)
    if (wasDenied && !suspectPermissionDenied.value) void loadSuspect()
  } catch (error) {
    if (disposed || sequence !== quarantineRequestSequence) return
    fallbackAvailable.value = false
    if (isPermissionError(error)) clearRestrictedData()
    devError('加载 DQ 隔离工作台失败:', error)
    loadError.value = error?.message || 'DQ 隔离工作台加载失败，请检查服务状态后重试'
    ElMessage.error('加载 DQ 隔离工作台失败')
  } finally {
    if (sequence === quarantineRequestSequence) {
      loading.value = false
      clearPendingEvents()
    }
  }
}

const handleQuery = () => {
  Object.assign(appliedQuery, queryForm)
  return loadData()
}

const resetQuery = () => {
  queryForm.symbol = ''
  queryForm.exchange = ''
  queryForm.reasonCode = ''
  return handleQuery()
}

const clearFilter = (field) => {
  Object.assign(queryForm, appliedQuery)
  queryForm[field] = ''
  return handleQuery()
}

const applyReason = (reasonCode) => {
  Object.assign(queryForm, appliedQuery)
  queryForm.reasonCode = reasonCode || ''
  return handleQuery()
}

const parseSuppressedSymbols = (value) => {
  if (!value) {
    return []
  }
  return String(value)
    .split(/[\s,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
}

const handleApplyManualOverride = async () => {
  if (disposed || permissionDenied.value || actionLoading.value) return
  const epoch = accessEpoch
  actionLoading.value = true
  try {
    const payload = {
      operator: manualForm.operator,
      note: manualForm.note,
      ticketId: manualForm.ticketId,
      exchange: manualForm.exchange,
      suppressedSymbols: parseSuppressedSymbols(manualForm.suppressedSymbolsInput),
      forceLoadShedding: manualForm.forceLoadShedding,
      pauseExchange: manualForm.pauseExchange,
      holdMs: Number(manualForm.holdMinutes || 60) * 60 * 1000
    }
    const res = await applyManualDqOverride(payload)
    if (disposed || epoch !== accessEpoch) return
    manualOverride.value = {
      ...manualOverride.value,
      ...readObjectPayload(res)
    }
    ElMessage.success('已应用人工接管')
    await loadData()
  } catch (error) {
    if (disposed || epoch !== accessEpoch) return
    devError('应用人工接管失败:', error)
    ElMessage.error('应用人工接管失败')
  } finally {
    if (!disposed) actionLoading.value = false
  }
}

const handleReleaseManualOverride = async () => {
  if (disposed || permissionDenied.value || actionLoading.value) return
  const epoch = accessEpoch
  actionLoading.value = true
  try {
    const res = await releaseManualDqOverride({
      operator: manualForm.operator,
      note: manualForm.note || 'manual-override-release',
      ticketId: manualForm.ticketId
    })
    if (disposed || epoch !== accessEpoch) return
    manualOverride.value = {
      ...manualOverride.value,
      ...readObjectPayload(res)
    }
    ElMessage.success('已释放人工接管')
    await loadData()
  } catch (error) {
    if (disposed || epoch !== accessEpoch) return
    devError('释放人工接管失败:', error)
    ElMessage.error('释放人工接管失败')
  } finally {
    if (!disposed) actionLoading.value = false
  }
}

const handleAcknowledgeIncident = async () => {
  if (disposed || permissionDenied.value || actionLoading.value) return
  const epoch = accessEpoch
  actionLoading.value = true
  try {
    const res = await acknowledgeDqIncident({
      operator: ackForm.operator,
      note: ackForm.note,
      ticketId: ackForm.ticketId,
      holdMs: Number(ackForm.holdMinutes || 60) * 60 * 1000
    })
    if (disposed || epoch !== accessEpoch) return
    acknowledgement.value = {
      ...acknowledgement.value,
      ...readObjectPayload(res)
    }
    ElMessage.success('已确认当前 incident')
    await loadData()
  } catch (error) {
    if (disposed || epoch !== accessEpoch) return
    devError('确认 incident 失败:', error)
    ElMessage.error('确认 incident 失败')
  } finally {
    if (!disposed) actionLoading.value = false
  }
}

const mergeLiveItem = (event) => {
  const normalized = {
    exchange: event.sourceExchange || event.exchange,
    source_symbol: event.sourceSymbol || event.source_symbol,
    std_symbol: event.stdSymbol || event.std_symbol,
    event_time: event.eventTime ?? event.event_time,
    quarantined_at: event.quarantinedAt ?? event.quarantined_at,
    trade_id: event.tradeId ?? event.trade_id,
    side: event.side,
    price: event.price,
    qty: event.quantity ?? event.qty,
    quote_qty: event.quoteQty ?? event.quote_qty,
    latency_ms: event.latencyMs ?? event.latency_ms,
    dq_score: event.dqScore ?? event.dq_score,
    reason_code: event.reasonCode || event.reason_code,
    reason_detail: event.reasonDetail || event.reason_detail,
    stage: event.stage
  }
  const eventKey = `${normalized.std_symbol}:${normalized.quarantined_at}:${normalized.reason_code}:${normalized.exchange}`
  const deduped = items.value.filter(
    (existing) =>
      `${existing.std_symbol}:${existing.quarantined_at}:${existing.reason_code}:${existing.exchange}` !==
      eventKey
  )
  items.value = [normalized, ...deduped].slice(0, 120)
  liveEventAt.value = normalized.quarantined_at
}

const handleDqEvent = (event) => {
  if (disposed || permissionDenied.value) return
  wsConnected.value = true
  if (!event?.stdSymbol && !event?.std_symbol) {
    return
  }
  const symbol = event.stdSymbol || event.std_symbol
  const exchange = event.sourceExchange || event.exchange
  const reasonCode = event.reasonCode || event.reason_code
  const symbolMatch = !appliedQuery.symbol || symbol === appliedQuery.symbol
  const exchangeMatch = !appliedQuery.exchange || exchange === appliedQuery.exchange
  const reasonMatch = !appliedQuery.reasonCode || reasonCode === appliedQuery.reasonCode
  if (symbolMatch && exchangeMatch && reasonMatch) {
    if (loading.value) pendingLiveEvents = [...pendingLiveEvents, event].slice(-120)
    mergeLiveItem(event)
  }
}

const handleIncidentEvent = (event) => {
  if (disposed || permissionDenied.value) return
  wsConnected.value = true
  if (!event || !event.status) {
    return
  }
  try {
    parseDqResponse(event)
  } catch (error) {
    devWarn('忽略无效 DQ incident 事件:', error)
    return
  }
  if (loading.value) {
    const previous = pendingIncident
    pendingIncident = { ...previous, ...event }
    for (const field of ['remediation', 'manualOverride', 'acknowledgement']) {
      if (event[field]) pendingIncident[field] = { ...previous?.[field], ...event[field] }
    }
  }
  applyIncidentEvent(event)
}

const applyIncidentEvent = (event) => {
  incident.value = {
    ...incident.value,
    ...event
  }
  if (event.remediation) {
    remediation.value = {
      ...remediation.value,
      ...event.remediation
    }
  }
  if (event.manualOverride) {
    manualOverride.value = {
      ...manualOverride.value,
      ...event.manualOverride
    }
  }
  if (event.acknowledgement) {
    acknowledgement.value = {
      ...acknowledgement.value,
      ...event.acknowledgement
    }
  }
}

const handleWsConnect = () => {
  if (disposed) return
  wsConnected.value = true
}

const handleWsDisconnect = () => {
  if (disposed) return
  wsConnected.value = false
}

const toFiniteNumber = (value, fallback = 0) => {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric : fallback
}

const formatCount = (value) => toFiniteNumber(value).toLocaleString('zh-CN')

const formatScore = (value) => {
  if (value === null || value === undefined || value === '') {
    return '-'
  }
  return toFiniteNumber(value, 0).toFixed(3)
}

const formatLatency = (value) => {
  const ms = toFiniteNumber(value, 0)
  if (ms < 1000) {
    return `${ms}ms`
  }
  return `${(ms / 1000).toFixed(1)}s`
}

const formatTime = (value) => formatDateTime(value, { fallback: '-' })

function formatReasonText(value, { fallback = '-' } = {}) {
  if (!value) {
    return fallback
  }
  const raw = String(value)
  if (raw === 'stable') return '稳定'
  if (raw === 'not-evaluated-yet') return '等待评估'
  if (raw === 'ack-pending') return '等待人工确认'
  if (raw.includes('sourceHealth=')) {
    const fields = Object.fromEntries(
      raw.split(',').flatMap((part) => {
        const [key, val] = part.split('=')
        return key && val !== undefined ? [[key.trim(), val.trim()]] : []
      })
    )
    const coverage = toFiniteNumber(fields.coverage ?? incident.value.sourceGlobalCoverage, null)
    const degraded = fields.degradedSymbols ?? incident.value.degradedSymbols ?? 0
    const active = fields.activeSymbols ?? incident.value.activeSymbols ?? 0
    const coverageText = coverage === null ? '覆盖率未知' : `覆盖率 ${(coverage * 100).toFixed(1)}%`
    return `源健康 ${fields.sourceHealth || incident.value.sourceHealthStatus || 'UNKNOWN'}，${coverageText}，退化 ${degraded}/${active}`
  }
  if (raw.startsWith('phase=')) {
    const parts = Object.fromEntries(
      raw.split(',').flatMap((part) => {
        const [key, val] = part.split('=')
        return key && val !== undefined ? [[key.trim(), val.trim()]] : []
      })
    )
    const phase = parts.phase || incident.value.lifecycleStatus || 'OPEN'
    const status = parts.status || incident.value.status || 'UNKNOWN'
    return `${phase} / ${status}${raw.includes('ack-pending') ? '，等待人工确认' : ''}`
  }
  return raw
}

let refreshTimer = null

onMounted(() => {
  loadData()
  onWebSocketEvent('connect', handleWsConnect)
  onWebSocketEvent('disconnect', handleWsDisconnect)
  onWebSocketEvent('dqQuarantine', handleDqEvent)
  onWebSocketEvent('dqIncident', handleIncidentEvent)
  refreshTimer = window.setInterval(() => {
    if (!permissionDenied.value) void loadData()
  }, 60_000)
})

onUnmounted(() => {
  disposed = true
  clearPendingEvents()
  quarantineRequestSequence++
  suspectRequestSequence++
  offWebSocketEvent('connect', handleWsConnect)
  offWebSocketEvent('disconnect', handleWsDisconnect)
  offWebSocketEvent('dqQuarantine', handleDqEvent)
  offWebSocketEvent('dqIncident', handleIncidentEvent)
  if (refreshTimer) {
    window.clearInterval(refreshTimer)
  }
})
</script>

<style scoped src="./DqQuarantineWorkbenchWorkspace.css"></style>
