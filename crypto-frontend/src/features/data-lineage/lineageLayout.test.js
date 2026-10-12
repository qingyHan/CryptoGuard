import { describe, expect, it } from 'vitest'
import { layoutLineage, layoutSankey } from './lineageLayout'

describe('血缘边界布局', () => {
  it('保留契约允许的数字零 ID，拓扑和桑基链路一致', () => {
    const nodes = [
      { id: 0, name: 'source' },
      { id: 1, name: 'sink' }
    ]
    const links = [{ source: 0, target: 1 }]
    expect(layoutLineage(nodes, links).edges).toMatchObject([{ source: '0', target: '1' }])
    expect(layoutSankey(nodes, links).edges).toMatchObject([{ source: 'source', target: 'sink' }])
  })
  it('解析 ID 和名称并精确连接边界，忽略悬空引用', () => {
    const graph = layoutLineage(
      [
        { id: 'raw', name: 'raw topic', layer: 0 },
        { id: 'job', name: 'ETL', layer: 1 },
        { id: 'sink', name: 'table', layer: 2 }
      ],
      [
        { source: 'raw topic', target: 'job' },
        { source: 'raw', target: 'sink' },
        { source: 'missing', target: 'job' }
      ]
    )
    expect(graph.edges).toHaveLength(2)
    expect(graph.edges[0].path).toBe('M 248 124 C 280.4 124, 287.6 124, 320 124')
    expect(graph.edges[1].path).toBe('M 248 124 H 272 V 212 H 588 V 124 H 612')
    expect(graph.nodes[0].width).toBe(220)
  })
  it('反向边进入目标右边界，同层边和自环不穿过节点', () => {
    const graph = layoutLineage(
      [
        { id: 'a', name: 'a', layer: 0 },
        { id: 'b', name: 'b', layer: 1 },
        { id: 'c', name: 'c', layer: 1 }
      ],
      [
        { source: 'b', target: 'a' },
        { source: 'b', target: 'c' },
        { source: 'c', target: 'c' }
      ]
    )
    expect(graph.edges[0].path).toBe('M 320 124 C 287.6 124, 280.4 124, 248 124')
    expect(graph.edges[1].path).toBe('M 540 124 C 572.4 104, 572.4 244, 540 224')
    expect(graph.edges[2].path).toBe('M 540 224 C 572.4 204, 572.4 262, 540 242')
  })
  it('桑基顺序按依赖计算而非存储分层，循环不能静默展示', () => {
    const nodes = [
      { id: 'job', name: 'ETL', layer: 2 },
      { id: 'topic', name: 'DWD', layer: 1 },
      { name: '孤立节点' }
    ]
    const links = [{ source: 'job', target: 'topic' }]
    const sankey = layoutSankey(nodes, links)
    expect(sankey.nodes.map((node) => node.depth)).toEqual([0, 1])
    expect(sankey.isolated).toBe(1)
    expect(sankey.cyclic).toBe(false)
    expect(layoutSankey(nodes, [...links, { source: 'topic', target: 'job' }]).cyclic).toBe(true)
  })
})
