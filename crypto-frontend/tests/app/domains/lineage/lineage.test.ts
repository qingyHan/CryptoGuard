import { describe, expect, it } from 'vitest'

import {
  categoryText,
  filtering,
  graphOf,
  impactOf,
  isAtRisk,
  kindText,
  layerText,
  layoutOf,
  lineageAddressOf,
  lineageSearchOf,
  matches,
  NODE_HEIGHT,
  NODE_WIDTH,
  onChain,
  riskFirst,
  severityOf,
  statusText,
  statusTone,
  type LineageEdge,
  type LineageNode,
} from '@/domains/lineage'
import { linksFrom, nodesFrom, summaryFrom } from '@/domains/lineage/model/graph'
import { sample, type SampleName } from '@test/fixtures/samples'

function dataOf(name: SampleName): unknown {
  const { body } = sample(name)
  if (typeof body !== 'object' || body === null || !('data' in body)) throw new TypeError(`${name} has no data.`)
  return body.data
}

const node = (name: string, fields: Partial<LineageNode> = {}): LineageNode => ({
  key: name,
  name,
  category: 'dwd',
  layer: 0,
  kind: 'job',
  status: 'RUNNING',
  required: undefined,
  description: undefined,
  reason: undefined,
  lastSeenAt: undefined,
  throughputPerSecond: undefined,
  lagSeconds: undefined,
  ...fields,
})

const edge = (source: string, target: string, status = 'RUNNING'): LineageEdge => ({
  source,
  target,
  status,
  protocol: 'Kafka',
  description: undefined,
})

/** The captured lineage as a graph; it has no name conflicts. */
function captured(): { nodes: LineageNode[]; edges: LineageEdge[]; dangling: number } {
  const graph = graphOf(nodesFrom(dataOf('lineage/nodes.captured')), linksFrom(dataOf('lineage/links.captured')))
  return graph.kind === 'graph' ? graph : { nodes: [], edges: [], dangling: -1 }
}

describe('lineage · reading', () => {
  it('reads the captured nodes by name, with their state, activity, throughput and lag', () => {
    const nodes = nodesFrom(dataOf('lineage/nodes.captured'))
    expect(nodes).toHaveLength(38)
    expect(nodes[0]).toMatchObject({
      key: 'Binance WS',
      name: 'Binance WS',
      category: 'source',
      layer: 0,
      kind: 'source',
      status: 'INFERRED',
      required: false,
      lastSeenAt: 1_793_088_956_815,
      throughputPerSecond: 26.36,
    })
    expect(nodes.filter((each) => each.lagSeconds !== undefined).length).toBeGreaterThan(0)
  })

  it('joins the captured links to their nodes; every end is registered', () => {
    const graph = captured()
    expect(graph.edges).toHaveLength(47)
    expect(graph.dangling).toBe(0)
    expect(graph.edges[0]).toMatchObject({ source: 'Binance WS', target: 'crypto-trades (raw)', protocol: 'WebSocket' })
  })

  it('takes 0 as an identity, and a node known by id is joined by id or by name [E-L7-03] [E-L7-27→M77]', () => {
    const nodes = nodesFrom([
      { id: 0, name: 'Binance', layer: 0 },
      { id: 'ods-id', name: 'ODS Trades', layer: 1 },
    ])
    expect(nodes.map((each) => [each.key, each.name])).toEqual([
      ['0', 'Binance'],
      ['ods-id', 'ODS Trades'],
    ])
    const graph = graphOf(
      nodes,
      linksFrom([
        { source: 0, target: 'ODS Trades' },
        { source: 'Binance', target: 'ods-id' },
      ]),
    )
    expect(graph.kind === 'graph' ? graph.edges.map((each) => [each.source, each.target]) : []).toEqual([
      ['0', 'ods-id'],
      ['0', 'ods-id'],
    ])
  })

  it('leaves out and counts a link to a node not listed [E-L7-28]', () => {
    const graph = graphOf(
      [node('a'), node('b')],
      linksFrom([
        { source: 'a', target: 'b' },
        { source: 'a', target: 'ghost' },
      ]),
    )
    expect(graph).toMatchObject({ kind: 'graph', dangling: 1 })
    expect(graph.kind === 'graph' ? graph.edges : []).toHaveLength(1)
  })

  it('refuses a graph where a name or id matches two nodes, naming them [E-L7-27→M77]', () => {
    expect(graphOf([node('a'), node('a')], [])).toEqual({ kind: 'conflict', names: ['a'] })
    // One node's name is another's id: a link to it could mean either.
    expect(graphOf([node('x', { key: 'b' }), node('b', { key: 'c' })], [])).toEqual({ kind: 'conflict', names: ['b'] })
  })

  it('refuses a node with neither id nor name, a link without both ends, and anything not a list of objects', () => {
    expect(() => nodesFrom([{ layer: 1 }])).toThrow(TypeError)
    expect(() => nodesFrom([{ id: Number.NaN, name: ' ' }])).toThrow(TypeError)
    expect(() => linksFrom([{ source: 'a' }])).toThrow(TypeError)
    expect(() => nodesFrom({})).toThrow(TypeError)
    expect(() => linksFrom([1])).toThrow(TypeError)
    expect(nodesFrom([])).toEqual([])
  })

  it('reads a node’s missing or broken fields as unknown, never as zero', () => {
    expect(
      nodesFrom([{ name: 'n', layer: -2, status: '', lagSeconds: -1, throughputPerSecond: 'x' }])[0],
    ).toMatchObject({
      layer: 0,
      status: 'UNKNOWN',
      lagSeconds: undefined,
      throughputPerSecond: undefined,
      category: undefined,
    })
  })

  it('reads the backend’s counts, statuses most first [E-L7-21→M77]', () => {
    expect(summaryFrom(dataOf('lineage/summary.captured'))).toEqual({
      nodeCount: 38,
      runningCount: 23,
      riskCount: 5,
      statusCounts: [
        { status: 'RUNNING', count: 19 },
        { status: 'IDLE', count: 8 },
        { status: 'INFERRED', count: 4 },
        { status: 'STALE', count: 4 },
        { status: 'STARTING', count: 1 },
        { status: 'STOPPED', count: 1 },
        { status: 'UNOBSERVED', count: 1 },
      ],
    })
    expect(summaryFrom({ statusCounts: [] }).statusCounts).toEqual([])
    expect(() => summaryFrom([])).toThrow(TypeError)
  })
})

describe('lineage · edges of the answer', () => {
  it('names a node known only by id after its id', () => {
    expect(nodesFrom([{ id: 7 }])[0]).toMatchObject({ key: '7', name: '7' })
  })

  it('names every conflicting identity, in order', () => {
    expect(graphOf([node('b'), node('b'), node('a'), node('a')], [])).toEqual({ kind: 'conflict', names: ['a', 'b'] })
  })

  it('leaves out a status count that is not a whole number', () => {
    expect(summaryFrom({ statusCounts: { RUNNING: 2, odd: 'x', stale: 1.5, idle: -1 } }).statusCounts).toEqual([
      { status: 'RUNNING', count: 2 },
    ])
  })

  it('puts a node never seen before one seen, and keeps exact ties as they are', () => {
    const order = riskFirst([
      node('seen', { status: 'STALE', lastSeenAt: 5 }),
      node('never', { status: 'STALE' }),
      node('twin', { status: 'FAILED', lastSeenAt: 1 }),
      node('twin', { status: 'FAILED', lastSeenAt: 1 }),
    ])
    expect(order.map((each) => each.name)).toEqual(['twin', 'twin', 'never', 'seen'])
  })
})

describe('lineage · states', () => {
  it('ranks states as the backend does and counts as risk exactly what it counts', () => {
    expect(['FAILED', 'STALE', 'DEGRADED', 'IDLE', 'INFERRED', 'RUNNING'].map(severityOf)).toEqual([5, 4, 3, 2, 1, 0])
    expect(['DEGRADED', 'STALE', 'FAILED', 'MISSING', 'STOPPED', 'ERROR', 'DISCONNECTED'].every(isAtRisk)).toBe(true)
    expect(['STARTING', 'IDLE', 'RUNNING', 'UNKNOWN'].some(isAtRisk)).toBe(false)
    const nodes = nodesFrom(dataOf('lineage/nodes.captured'))
    const summary = summaryFrom(dataOf('lineage/summary.captured'))
    expect(nodes.filter((each) => isAtRisk(each.status))).toHaveLength(summary.riskCount ?? -1)
  })

  it('puts the worst first, then the one quiet longest [E-L7-22]', () => {
    const order = riskFirst([
      node('dws_kline_1m', { status: 'DEGRADED', lastSeenAt: 5 }),
      node('WebSocket Push', { status: 'STALE', lastSeenAt: 9 }),
      node('older', { status: 'STALE', lastSeenAt: 2 }),
      node('fine', { status: 'RUNNING' }),
    ])
    expect(order.map((each) => `${each.name} · ${statusText(each.status)}`)).toEqual([
      'older · 数据滞后',
      'WebSocket Push · 数据滞后',
      'dws_kline_1m · 退化',
    ])
  })

  it('says each state in words with a quality tone of its own', () => {
    expect(statusText('INFERRED')).toBe('推断正常')
    expect(statusText('WEIRD')).toBe('WEIRD')
    expect(['RUNNING', 'IDLE', 'STARTING', 'STOPPED', 'MISSING', 'WEIRD'].map(statusTone)).toEqual([
      'ok',
      'idle',
      'warning',
      'high',
      'critical',
      'unknown',
    ])
    expect([categoryText('compute'), categoryText(undefined), categoryText('mq')]).toEqual(['计算作业', '未分类', 'MQ'])
    expect([kindText('topic'), kindText(undefined), kindText('view')]).toEqual(['Kafka 主题', '—', 'view'])
    expect([layerText(0), layerText(5), layerText(7)]).toEqual(['数据源', '服务接口', '处理层 7'])
  })
})

describe('lineage · layout', () => {
  it('draws one column per layer, an empty layer keeping its column [E-L7-29→M77]', () => {
    const layout = layoutOf([node('a', { layer: 0 }), node('c', { layer: 2 })], [edge('a', 'c')])
    expect(layout.columns.map((column) => column.layer)).toEqual([0, 1, 2])
    expect(layout.nodes.map((each) => [each.node.key, each.x])).toEqual([
      ['a', 24],
      ['c', 24 + 2 * (NODE_WIDTH + 104)],
    ])
    // Right edge of the source to the left edge of the target; both control points at the middle.
    const [placed] = layout.edges
    expect(placed?.path).toBe(
      `M ${String(24 + NODE_WIDTH)} ${String(44 + NODE_HEIGHT / 2)} C 440 76, 440 76, 648 ${String(44 + NODE_HEIGHT / 2)}`,
    )
    expect(layout.width).toBeGreaterThan(3 * NODE_WIDTH)
  })

  it('orders each column by its neighbours, which uncrosses links [E-L7-30→M77]', () => {
    const nodes = [node('a1'), node('a2'), node('b1', { layer: 1 }), node('b2', { layer: 1 })]
    const layout = layoutOf(nodes, [edge('a1', 'b2'), edge('a2', 'b1')])
    const column = (layer: number) =>
      layout.nodes
        .filter((each) => each.node.layer === layer)
        .toSorted((a, b) => a.y - b.y)
        .map((each) => each.node.key)
    expect(column(0)).toEqual(['a1', 'a2'])
    expect(column(1)).toEqual(['b2', 'b1'])
  })

  it('draws a link back or within a column, and one to itself, out of and into the right edge [E-L7-31→M77]', () => {
    const layout = layoutOf([node('a'), node('b', { layer: 1 })], [edge('b', 'a'), edge('a', 'a')])
    expect(layout.edges.map((each) => each.path.startsWith(`M ${String(24 + NODE_WIDTH + 312)}`))).toEqual([
      true,
      false,
    ])
    for (const placed of layout.edges) expect(placed.path).toMatch(/^M [\d.]+ [\d.]+ C [\d., ]+$/)
    expect(layoutOf([], []).nodes).toEqual([])
  })

  it('lays the captured lineage out without overlap, every link drawn', () => {
    const graph = captured()
    const layout = layoutOf(graph.nodes, graph.edges)
    expect(layout.edges).toHaveLength(47)
    const spots = new Set(layout.nodes.map((each) => `${String(each.x)},${String(each.y)}`))
    expect(spots.size).toBe(38)
    expect(Math.max(...layout.nodes.map((each) => each.y + NODE_HEIGHT))).toBeLessThanOrEqual(layout.height)
  })
})

describe('lineage · impact', () => {
  it('follows a node’s chain all the way upstream and downstream', () => {
    const edges = [
      edge('src', 'topic'),
      edge('topic', 'job'),
      edge('job', 'table'),
      edge('table', 'api'),
      edge('other', 'api'),
    ]
    const impact = impactOf('job', edges)
    expect([...impact.upstream].toSorted()).toEqual(['src', 'topic'])
    expect([...impact.downstream].toSorted()).toEqual(['api', 'table'])
    expect(edges.map((each) => onChain(each, 'job', impact))).toEqual([true, true, true, true, false])
  })

  it('stops at a loop rather than going round it', () => {
    const impact = impactOf('a', [edge('a', 'b'), edge('b', 'a')])
    expect([...impact.downstream]).toEqual(['b'])
    expect([...impact.upstream]).toEqual(['b'])
  })

  it('finds what the captured stale snapshot feeds and depends on', () => {
    const graph = captured()
    const impact = impactOf('ads_feature_snapshot_1m', graph.edges)
    expect(impact.upstream.has('Binance WS')).toBe(true)
    expect(impact.downstream.has('REST API')).toBe(true)
    expect(impact.downstream.has('Binance WS')).toBe(false)
  })
})

describe('lineage · address', () => {
  it('reads and writes the selection and filters, every one checked', () => {
    const address = lineageAddressOf({ node: ' 0 ', risk: '1', category: 'ADS', q: `  ${'x'.repeat(100)}` })
    expect(address).toEqual({ node: '0', riskOnly: true, category: 'ads', query: 'x'.repeat(80) })
    expect(lineageAddressOf({ node: '', risk: 'yes', category: ' ' })).toEqual({
      node: undefined,
      riskOnly: false,
      category: undefined,
      query: '',
    })
    expect(lineageSearchOf(address)).toEqual({ node: '0', risk: '1', category: 'ads', q: 'x'.repeat(80) })
    expect(lineageSearchOf(lineageAddressOf({}))).toEqual({
      node: undefined,
      risk: undefined,
      category: undefined,
      q: undefined,
    })
  })

  it('matches by risk, category and name or key; any filter set is filtering', () => {
    const none = lineageAddressOf({})
    const stale = node('ads_x', { status: 'STALE', category: 'ads' })
    expect(matches(stale, none)).toBe(true)
    expect(filtering(none)).toBe(false)
    expect(matches(node('ok'), { ...none, riskOnly: true })).toBe(false)
    expect(matches(stale, { ...none, riskOnly: true, category: 'ads', query: 'ADS_' })).toBe(true)
    expect(matches(stale, { ...none, category: 'dws' })).toBe(false)
    expect(matches(stale, { ...none, query: 'nothing' })).toBe(false)
    expect(filtering({ ...none, query: 'a' })).toBe(true)
  })
})
