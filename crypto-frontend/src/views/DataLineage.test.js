import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, shallowMount } from '@vue/test-utils'
import DataLineage from '@/features/data-lineage/DataLineageWorkspace.vue'

const dataLineageApi = vi.hoisted(() => ({
  getLineageLinks: vi.fn(),
  getLineageNodes: vi.fn()
}))

const devLog = vi.hoisted(() => ({ devError: vi.fn() }))

vi.mock('@/api/dataLineage', () => dataLineageApi)
vi.mock('@/utils/devLog', () => devLog)

vi.mock('vue-echarts', () => ({
  default: {
    name: 'VChart',
    template: '<div class="echarts-stub"></div>'
  }
}))

const makeComponent = (name) => ({
  name,
  template:
    '<div><slot name="header" /><slot name="meta" /><slot name="actions" /><slot /><slot name="prefix" /><slot name="footer" /></div>'
})

describe('DataLineage', () => {
  const mountWorkspace = () =>
    shallowMount(DataLineage, {
      global: {
        stubs: { PageShell: makeComponent('PageShell'), 'el-card': makeComponent('ElCard') },
        directives: { loading: () => {} }
      }
    })

  const deferred = () => {
    let resolve
    let reject
    const promise = new Promise((yes, no) => {
      resolve = yes
      reject = no
    })
    return { promise, resolve, reject }
  }

  beforeEach(() => {
    dataLineageApi.getLineageLinks.mockReset()
    dataLineageApi.getLineageNodes.mockReset()
    devLog.devError.mockReset()
  })

  it('distinguishes failed nodes from empty data and recovers on retry', async () => {
    dataLineageApi.getLineageNodes.mockRejectedValueOnce(new Error('invalid nodes'))
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    await flushPromises()
    expect(wrapper.vm.lineageDataState).toMatchObject({ state: 'error', retryable: true })
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
    dataLineageApi.getLineageNodes.mockResolvedValue([])
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.lineageDataState).toMatchObject({
      state: 'empty',
      errorCode: null,
      retryable: false
    })
    wrapper.unmount()
  })

  it('uses numeric zero IDs consistently for node focus and selection', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([{ id: 0, name: 'source' }])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    await flushPromises()
    await wrapper.find('.topology-node').trigger('click')
    expect(wrapper.vm.selectedNode).toBe('0')
    expect(wrapper.vm.selectedNodeRecord.name).toBe('source')
    wrapper.vm.selectSankeyNode({ dataType: 'node', name: 'source' })
    expect(wrapper.vm.selectedNode).toBeNull()
    wrapper.unmount()
  })

  it('桑基图不继承拓扑缩放，长链标签按容器列间距收缩', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue(
      Array.from({ length: 11 }, (_, index) => ({ id: String(index), name: `node-${index}` }))
    )
    dataLineageApi.getLineageLinks.mockResolvedValue(
      Array.from({ length: 10 }, (_, index) => ({
        source: String(index),
        target: String(index + 1)
      }))
    )
    const wrapper = mountWorkspace()
    await flushPromises()
    wrapper.vm.chartScale = 0.5
    wrapper.vm.chartWidth = 1017
    wrapper.vm.layoutMode = 'sankey'
    await flushPromises()
    expect(wrapper.find('.lineage-chart').attributes('style')).toContain('width: 100%')
    expect(wrapper.find('.chart-scroll > div').attributes('style')).toContain('zoom: 1')
    expect(wrapper.vm.sankeyOption.series[0].label.width).toBeLessThan(70)
    expect(wrapper.vm.sankeyOption.series[0].data.at(-1).label.width).toBe(80)
    wrapper.unmount()
  })

  it.each(
    ['getLineageNodes', 'getLineageLinks'].flatMap((endpoint) =>
      [401, 403].flatMap((status) => [
        { endpoint, error: { status } },
        { endpoint, error: { response: { status } } }
      ])
    )
  )('clears the graph on permission loss from $endpoint: $error', async ({ endpoint, error }) => {
    dataLineageApi.getLineageNodes.mockResolvedValue([{ id: 'source', name: 'source' }])
    dataLineageApi.getLineageLinks.mockResolvedValue([{ source: 'source', target: 'source' }])
    const wrapper = mountWorkspace()
    await flushPromises()
    wrapper.vm.selectedNode = 'source'
    wrapper.vm.nodeListOpen = true
    dataLineageApi[endpoint].mockRejectedValueOnce(error)
    await wrapper.vm.fetchLineage()
    await flushPromises()
    expect(wrapper.vm.lineageDataState).toMatchObject({
      state: 'permission-denied',
      data: null,
      retryable: false,
      isStale: false
    })
    expect(wrapper.vm.nodes).toEqual([])
    expect(wrapper.vm.links).toEqual([])
    expect(wrapper.vm.selectedNode).toBeNull()
    expect(wrapper.vm.nodeListOpen).toBe(false)
    expect(wrapper.find('.lineage-workbench').exists()).toBe(false)
    expect(wrapper.find('.runtime-summary').exists()).toBe(false)
    expect(wrapper.findComponent({ name: 'LoadErrorPlaceholder' }).exists()).toBe(true)
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.lineageDataState.state).toBe('success')
    wrapper.unmount()
  })

  it('does not recover denied content from a partial refresh', async () => {
    dataLineageApi.getLineageNodes
      .mockRejectedValueOnce({ status: 403 })
      .mockResolvedValue([{ name: 'source' }])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    await flushPromises()
    dataLineageApi.getLineageLinks.mockRejectedValueOnce(new Error('offline'))
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.lineageDataState).toMatchObject({ state: 'permission-denied', data: null })
    expect(wrapper.vm.nodes).toEqual([])
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.lineageDataState.state).toBe('success')
    wrapper.unmount()
  })

  it('does not restore an older graph after a newer permission denial', async () => {
    const old = deferred()
    dataLineageApi.getLineageNodes
      .mockReturnValueOnce(old.promise)
      .mockRejectedValue({ status: 403 })
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    await wrapper.vm.fetchLineage()
    old.resolve([{ name: 'old' }])
    await flushPromises()
    expect(wrapper.vm.lineageDataState).toMatchObject({ state: 'permission-denied', data: null })
    expect(wrapper.vm.nodes).toEqual([])
    wrapper.unmount()
  })

  it('clears focus when the selected node disappears from the refreshed graph', async () => {
    dataLineageApi.getLineageNodes
      .mockResolvedValueOnce([{ id: 'old', name: 'old' }])
      .mockResolvedValue([{ id: 'new', name: 'new' }])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    await flushPromises()
    wrapper.vm.selectedNode = 'old'
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.selectedNode).toBeNull()
    wrapper.unmount()
  })

  it('exposes link failure as retryable degradation and clears it after recovery', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([{ name: 'source' }])
    dataLineageApi.getLineageLinks.mockRejectedValueOnce(new Error('invalid links'))
    const wrapper = mountWorkspace()
    await flushPromises()
    expect(wrapper.vm.lineageDataState).toMatchObject({
      state: 'degraded',
      retryable: true,
      errorCode: 'lineage_links_unavailable'
    })
    expect(wrapper.vm.nodes).toEqual([{ name: 'source' }])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    await wrapper.vm.fetchLineage()
    expect(wrapper.vm.lineageDataState).toMatchObject({
      state: 'success',
      errorCode: null,
      retryable: false
    })
    wrapper.unmount()
  })

  it.each(['resolve', 'reject'])(
    'ignores obsolete node %s after a newer refresh',
    async (completion) => {
      const oldNodes = deferred()
      dataLineageApi.getLineageNodes
        .mockReturnValueOnce(oldNodes.promise)
        .mockResolvedValue([{ name: 'new' }])
      dataLineageApi.getLineageLinks.mockResolvedValue([])
      const wrapper = mountWorkspace()
      await wrapper.vm.fetchLineage()
      oldNodes[completion](completion === 'resolve' ? [{ name: 'old' }] : new Error('old error'))
      await flushPromises()
      expect(wrapper.vm.nodes).toEqual([{ name: 'new' }])
      expect(wrapper.vm.lineageDataState.state).toBe('success')
      expect(devLog.devError).not.toHaveBeenCalled()
      wrapper.unmount()
    }
  )

  it('does not commit a pending graph after unmount', async () => {
    const pending = deferred()
    dataLineageApi.getLineageNodes.mockReturnValue(pending.promise)
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = mountWorkspace()
    const vm = wrapper.vm
    wrapper.unmount()
    pending.resolve([{ name: 'late' }])
    await flushPromises()
    expect(vm.nodes).toEqual([])
    expect(devLog.devError).not.toHaveBeenCalled()
  })

  it('renders runtime summary and risk chips from lineage node statuses', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: 'crypto-trades (raw)', category: 'ods', layer: 1, status: 'RUNNING' },
      { name: 'dws_kline_1m', category: 'dws', layer: 3, status: 'DEGRADED' },
      { name: 'WebSocket Push', category: 'api', layer: 5, status: 'STALE' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([
      { source: 'crypto-trades (raw)', target: 'dws_kline_1m', status: 'DEGRADED' }
    ])

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard'),
          'el-button': makeComponent('ElButton'),
          'el-button-group': makeComponent('ElButtonGroup')
        },
        directives: {
          loading: () => {}
        }
      }
    })

    await flushPromises()

    expect(wrapper.text()).toContain('节点')
    expect(wrapper.text()).toContain('风险')
    expect(wrapper.text()).toContain('dws_kline_1m · 退化')
    expect(wrapper.text()).toContain('WebSocket Push · 数据滞后')
    expect(wrapper.vm.lineageSummary).toEqual({ total: 3, healthy: 1, degraded: 1, risky: 1 })
    expect(wrapper.find('svg.lineage-topology').exists()).toBe(true)
    expect(wrapper.find('.node-index').exists()).toBe(false)
    wrapper.vm.nodeListOpen = true
    await flushPromises()
    expect(wrapper.find('.node-index').exists()).toBe(true)
    expect(wrapper.findAll('.node-chip')).toHaveLength(3)
    await wrapper.findAll('.node-chip')[1].trigger('click')
    expect(wrapper.find('.selection-summary').text()).toContain('dws_kline_1m')
    expect(wrapper.find('svg.lineage-topology').attributes('role')).toBe('group')
    wrapper.vm.layoutMode = 'sankey'
    await flushPromises()
    const selected = wrapper.vm.sankeyOption.series[0].data.find(
      (node) => node.name === 'dws_kline_1m'
    )
    expect(selected.itemStyle.borderWidth).toBe(4)
    wrapper.vm.selectSankeyNode({ dataType: 'node', name: 'dws_kline_1m' })
    await flushPromises()
    expect(wrapper.find('.selection-summary').exists()).toBe(false)
  })

  it('keeps node status visible when lineage links fail', async () => {
    const error = new Error('links unavailable')
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: 'ods_trade', category: 'ods', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockRejectedValue(error)

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard'),
          'el-button': makeComponent('ElButton')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    expect(wrapper.vm.nodes).toHaveLength(1)
    expect(wrapper.vm.links).toEqual([])
    expect(wrapper.vm.loadWarning).toContain('仅展示节点运行状态')
    expect(devLog.devError).toHaveBeenCalledWith('加载数据血缘链路失败:', error)
  })

  it('escapes server-provided text before rendering chart tooltips', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { name: '<img src=x onerror=alert(1)>', category: 'api', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([])
    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    expect(wrapper.find('img').exists()).toBe(false)
    const tooltip = wrapper.vm.sankeyOption.tooltip.formatter({
      name: '<img src=x onerror=alert(1)>'
    })
    expect(tooltip).toContain('&lt;img')
    expect(tooltip).not.toContain('<img')
  })

  it('normalizes lineage links from either node IDs or backend node names', async () => {
    dataLineageApi.getLineageNodes.mockResolvedValue([
      { id: 'source-id', name: 'Binance', category: 'source', layer: 0, status: 'RUNNING' },
      { id: 'ods-id', name: 'ODS Trades', category: 'ods', layer: 1, status: 'RUNNING' }
    ])
    dataLineageApi.getLineageLinks.mockResolvedValue([
      { source: 'source-id', target: 'ODS Trades', status: 'RUNNING' }
    ])

    const wrapper = shallowMount(DataLineage, {
      global: {
        stubs: {
          PageShell: makeComponent('PageShell'),
          'el-card': makeComponent('ElCard')
        },
        directives: { loading: () => {} }
      }
    })
    await flushPromises()

    expect(wrapper.vm.topology.edges[0]).toMatchObject({
      source: 'source-id',
      target: 'ods-id'
    })
    expect(wrapper.vm.sankeyOption.series[0].links[0]).toMatchObject({
      source: 'Binance',
      target: 'ODS Trades'
    })
  })
})
