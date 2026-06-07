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

vi.mock('@/api/storageAdmin', () => storageAdminApi)

vi.mock('element-plus', () => {
  const makeComponent = (name) => ({
    name,
    template: '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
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
  PageShell: { template: '<section><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /></section>' },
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
    storageAdminApi.getLifecyclePolicies.mockResolvedValue([])
    storageAdminApi.getStorageUsageTrend.mockResolvedValue([])
    storageAdminApi.runLifecycleJob.mockResolvedValue({})
    storageAdminApi.updateLifecyclePolicy.mockResolvedValue({})
  })

  it('should render unknown storage risk summary from overview payload', async () => {
    storageAdminApi.getStorageOverview.mockResolvedValue({
      mysqlBytes: 0,
      clickhouseBytes: 0,
      kafkaBytes: 0,
      lakehouseBytes: 0,
      storageRisk: {
        level: 'UNKNOWN',
        reason: 'docker-audit-report-missing',
        auditReportStatus: 'MISSING_FILE',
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
    expect(wrapper.text()).toContain('MISSING_FILE')
    expect(wrapper.text()).toContain('当前缺少 Docker 存储审计文件')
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
})
