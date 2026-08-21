import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import StorageGovernance from '@/features/storage-governance/StorageGovernanceWorkspace.vue'

const storageAdminApi = vi.hoisted(() => ({
  getStorageOverview: vi.fn(),
  getStorageUsageTrend: vi.fn(),
  getLifecyclePolicies: vi.fn(),
  runLifecycleJob: vi.fn(),
  updateLifecyclePolicy: vi.fn()
}))

const devLog = vi.hoisted(() => ({
  devError: vi.fn()
}))

vi.mock('@/api/storageAdmin', () => storageAdminApi)
vi.mock('@/utils/devLog', () => devLog)

vi.mock('element-plus', () => {
  const makeComponent = (name) => ({
    name,
    template:
      '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
  })

  const makeStaticComponent = (name) => ({
    name,
    template: '<div></div>'
  })

  return {
    ElMessage: {
      error: vi.fn(),
      success: vi.fn()
    },
    ElMessageBox: {
      confirm: vi.fn()
    },
    ElButton: makeComponent('ElButton'),
    ElCard: makeComponent('ElCard'),
    ElCol: makeComponent('ElCol'),
    ElDescriptions: makeComponent('ElDescriptions'),
    ElDescriptionsItem: makeComponent('ElDescriptionsItem'),
    ElDialog: makeComponent('ElDialog'),
    ElForm: makeComponent('ElForm'),
    ElFormItem: makeComponent('ElFormItem'),
    ElInput: makeComponent('ElInput'),
    ElInputNumber: makeComponent('ElInputNumber'),
    ElRow: makeComponent('ElRow'),
    ElSwitch: makeComponent('ElSwitch'),
    ElTable: makeComponent('ElTable'),
    ElTableColumn: makeStaticComponent('ElTableColumn'),
    ElTag: makeComponent('ElTag')
  }
})

const stubs = {
  PageShell: {
    template:
      '<section><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /></section>'
  },
  'el-card': { template: '<section><slot name="header" /><slot /></section>' },
  'el-row': { template: '<div><slot /></div>' },
  'el-col': { template: '<div><slot /></div>' },
  'el-button': { template: '<button><slot /></button>' },
  'el-tag': { template: '<span><slot /></span>' },
  'el-table': { template: '<div><slot /></div>' },
  'el-table-column': { template: '<div></div>' },
  'el-descriptions': { template: '<div><slot /></div>' },
  'el-descriptions-item': { template: '<div><slot /></div>' },
  'el-dialog': { template: '<div><slot /><slot name="footer" /></div>' },
  'el-form': { template: '<form><slot /></form>' },
  'el-form-item': { template: '<div><slot /></div>' },
  'el-input': { template: '<input />' },
  'el-input-number': { template: '<input type="number" />' },
  'el-switch': { template: '<input type="checkbox" />' }
}

describe('StorageGovernance view', () => {
  beforeEach(() => {
    devLog.devError.mockReset()
    storageAdminApi.getLifecyclePolicies.mockResolvedValue([])
    storageAdminApi.getStorageUsageTrend.mockResolvedValue([])
    storageAdminApi.runLifecycleJob.mockResolvedValue({})
    storageAdminApi.updateLifecyclePolicy.mockResolvedValue({})
  })

  it('should render unknown storage risk only when data volume is unprobeable', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 0,
      clickhouseBytes: 0,
      kafkaBytes: 0,
      lakehouseBytes: 0,
      storageRisk: {
        level: 'UNKNOWN',
        reason: 'data-volume-path-missing',
        auditReportStatus: 'UNAVAILABLE',
        dockerWslUsedBytes: 0,
        dockerWslTotalBytes: 0,
        dockerWslUsageRate: 0
      },
      latestJob: {}
    })

    const wrapper = shallowMount(StorageGovernance, {
      global: {
        stubs
      }
    })
    await flushPromises()

    expect(storageAdminApi.getStorageOverview).toHaveBeenCalledTimes(1)
    expect(wrapper.text()).toContain('存储风险状态未知')
    expect(wrapper.text()).toContain('未知')
    expect(wrapper.text()).toContain('UNAVAILABLE')
    expect(wrapper.text()).toContain('配置的数据卷路径不存在')
  })

  it('should render the cross-platform data-volume metric card from dockerWslBytes', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 1024,
      clickhouseBytes: 2048,
      kafkaBytes: 0,
      lakehouseBytes: 0,
      dockerWslBytes: 5368709120,
      storageRisk: {
        level: 'HEALTHY',
        reason: 'within-threshold',
        auditReportStatus: 'READY',
        volumeSource: 'filesystem',
        dockerWslUsedBytes: 5368709120,
        dockerWslTotalBytes: 10737418240,
        dockerWslUsageRate: 0.5,
        warnRate: 0.7,
        criticalRate: 0.85
      },
      latestJob: {}
    })

    const wrapper = shallowMount(StorageGovernance, {
      global: {
        stubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('数据卷磁盘')
    expect(wrapper.text()).toContain('存储风险处于健康区间')
    expect(wrapper.text()).toContain('正常')
  })

  it('should render the trend chart when at least two samples exist', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 1024,
      clickhouseBytes: 2048,
      storageRisk: {
        level: 'HEALTHY',
        auditReportStatus: 'READY',
        dockerWslUsedBytes: 1,
        dockerWslTotalBytes: 10
      },
      latestJob: {}
    })
    storageAdminApi.getStorageUsageTrend.mockResolvedValue([
      {
        ts: '2026-06-07T10:00:00',
        mysqlBytes: 100,
        clickhouseBytes: 200,
        kafkaBytes: 0,
        lakehouseBytes: 0,
        totalBytes: 300
      },
      {
        ts: '2026-06-07T10:05:00',
        mysqlBytes: 110,
        clickhouseBytes: 220,
        kafkaBytes: 0,
        lakehouseBytes: 0,
        totalBytes: 330
      }
    ])

    const wrapper = shallowMount(StorageGovernance, {
      global: {
        stubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('分层存储用量趋势')
    expect(wrapper.text()).not.toContain('数据采集中')
  })

  it('should show the collecting empty-state when trend has fewer than two samples', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      storageRisk: {
        level: 'HEALTHY',
        auditReportStatus: 'READY',
        dockerWslUsedBytes: 1,
        dockerWslTotalBytes: 10
      },
      latestJob: {}
    })
    storageAdminApi.getStorageUsageTrend.mockResolvedValue([
      { ts: '2026-06-07T10:00:00', mysqlBytes: 100, clickhouseBytes: 200, totalBytes: 300 }
    ])

    const wrapper = shallowMount(StorageGovernance, {
      global: {
        stubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('数据采集中')
  })

  it('should render critical usage and thresholds when risk is critical', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 10,
      clickhouseBytes: 20,
      kafkaBytes: 30,
      lakehouseBytes: 40,
      storageRisk: {
        level: 'CRITICAL',
        reason: 'docker-wsl-over-critical-threshold',
        auditReportStatus: 'READY',
        dockerWslUsedBytes: 950,
        dockerWslTotalBytes: 1000,
        dockerWslUsageRate: 0.95,
        warnRate: 0.7,
        criticalRate: 0.85
      },
      latestJob: {}
    })

    const wrapper = shallowMount(StorageGovernance, {
      global: {
        stubs
      }
    })
    await flushPromises()

    expect(wrapper.text()).toContain('存储风险已达临界阈值')
    expect(wrapper.text()).toContain('高危')
    expect(wrapper.text()).toContain('READY')
    expect(wrapper.text()).toContain('95.00%')
    expect(wrapper.text()).toContain('70.00% / 85.00%')
  })

  it('keeps successful sections visible when one storage endpoint fails', async () => {
    const trendError = new Error('trend unavailable')
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 1024,
      storageRisk: { level: 'HEALTHY', dockerWslUsedBytes: 1, dockerWslTotalBytes: 10 },
      latestJob: {}
    })
    storageAdminApi.getLifecyclePolicies.mockResolvedValue([{ id: 1, layer: 'ods' }])
    storageAdminApi.getStorageUsageTrend.mockRejectedValue(trendError)

    const wrapper = shallowMount(StorageGovernance, { global: { stubs } })
    await flushPromises()

    expect(wrapper.vm.overview.mysqlBytes).toBe(1024)
    expect(wrapper.vm.policies).toHaveLength(1)
    expect(wrapper.vm.loadWarning).toContain('用量趋势')
    expect(devLog.devError).toHaveBeenCalledWith('加载存储用量趋势失败:', trendError)
  })

  it('sorts trend samples chronologically before rendering', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({ storageRisk: {}, latestJob: {} })
    storageAdminApi.getStorageUsageTrend.mockResolvedValue([
      { ts: '2026-06-07T10:05:00', mysqlBytes: 2 },
      { ts: '2026-06-07T10:00:00', mysqlBytes: 1 }
    ])

    const wrapper = shallowMount(StorageGovernance, { global: { stubs } })
    await flushPromises()

    expect(wrapper.vm.trendRows.map((row) => row.mysqlBytes)).toEqual([1, 2])
  })
})
