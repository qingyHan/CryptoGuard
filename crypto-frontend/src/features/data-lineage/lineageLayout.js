import { getLineageNodeId } from '@/contracts/dataLineage'

// 使用固定的分层泳道布局，保证节点和连线始终在同一坐标系内。
// 连线不再绕到画布顶部，避免大量长竖线叠加造成“蜘蛛网”效果。
export function layoutLineage(nodes, links) {
  const nodeWidth = 220
  const nodeHeight = 76
  const columnGap = 72
  const top = 86
  const rowGap = 24
  const layerLabels = [
    '数据源',
    '消息与原始层',
    '流处理作业',
    '明细与汇总层',
    '应用数据层',
    '服务接口'
  ]
  const references = new Map()
  const columns = new Map()
  nodes.forEach((node) => {
    const layer = Math.max(0, Number(node.layer) || 0)
    if (!columns.has(layer)) columns.set(layer, [])
    columns.get(layer).push(node)
  })
  const maxLayer = Math.max(0, ...columns.keys())
  const placedColumns = Array.from({ length: maxLayer + 1 }, (_, layer) => {
    const items = columns.get(layer) || []
    const x = 28 + layer * (nodeWidth + columnGap)
    return {
      layer,
      label: layerLabels[layer] || `处理层 ${layer}`,
      x,
      y: 18,
      width: nodeWidth,
      height: Math.max(104, top + items.length * (nodeHeight + rowGap) - rowGap + 18)
    }
  })
  const placed = nodes.map((node) => {
    const layer = Math.max(0, Number(node.layer) || 0)
    const index = (columns.get(layer) || []).indexOf(node)
    const item = {
      ...node,
      id: getLineageNodeId(node),
      x: 28 + layer * (nodeWidth + columnGap),
      y: top + index * (nodeHeight + rowGap),
      width: nodeWidth,
      height: nodeHeight
    }
    references.set(item.id, item)
    references.set(String(node.name), item)
    return item
  })
  const edges = []
  const contentBottom = Math.max(180, ...placed.map((node) => node.y + nodeHeight))
  let bypassCount = 0
  for (const link of links) {
    const source = references.get(String(link.source))
    const target = references.get(String(link.target))
    if (!source || !target) continue
    const forward = target.x > source.x
    const sameColumn = target.x === source.x
    const sx = source.x + (forward || sameColumn ? nodeWidth : 0)
    const sy = source.y + nodeHeight / 2
    const tx = target.x + (forward ? 0 : nodeWidth)
    const ty = target.y + nodeHeight / 2
    let path
    if (sameColumn) {
      // 同层依赖从右侧出入；自环使用两个不同端口，避免零长度箭头。
      const endY = source.id === target.id ? ty + 18 : ty
      const bend = sx + columnGap * 0.45
      path = `M ${sx} ${sy} C ${bend} ${sy - 20}, ${bend} ${endY + 20}, ${tx} ${endY}`
    } else if (Math.abs(target.x - source.x) === nodeWidth + columnGap) {
      const direction = forward ? 1 : -1
      const curve = columnGap * 0.45
      path = `M ${sx} ${sy} C ${sx + direction * curve} ${sy}, ${tx - direction * curve} ${ty}, ${tx} ${ty}`
    } else {
      // 跨层边沿列间空隙绕过中间节点，不能穿过无关节点后再指向终点。
      const direction = forward ? 1 : -1
      const railY = contentBottom + 32 + bypassCount++ * 12
      const exitX = sx + direction * 24
      const entryX = tx - direction * 24
      path = `M ${sx} ${sy} H ${exitX} V ${railY} H ${entryX} V ${ty} H ${tx}`
    }
    edges.push({
      ...link,
      source: source.id,
      target: target.id,
      path,
      label: `${source.name} → ${target.name}`
    })
  }
  return {
    nodes: placed,
    edges,
    columns: placedColumns,
    width: Math.max(980, ...placed.map((n) => n.x + nodeWidth + columnGap)),
    height: Math.max(480, contentBottom + 64 + bypassCount * 12)
  }
}

// 物理存储层不等于依赖深度；桑基图必须按真实有向边计算顺序。
export function layoutSankey(nodes, links) {
  const references = new Map()
  nodes.forEach((node) => {
    references.set(getLineageNodeId(node), node.name)
    references.set(node.name, node.name)
  })
  const edges = links
    .map((link) => ({
      ...link,
      source: references.get(String(link.source)),
      target: references.get(String(link.target))
    }))
    .filter((link) => link.source && link.target)
  const connected = new Set(edges.flatMap((link) => [link.source, link.target]))
  const placed = nodes
    .filter((node) => connected.has(node.name))
    .map((node) => ({ ...node, depth: 0 }))
  const byName = new Map(placed.map((node) => [node.name, node]))
  const incoming = new Map(placed.map((node) => [node.name, 0]))
  const outgoing = new Map(placed.map((node) => [node.name, []]))
  edges.forEach((edge) => {
    incoming.set(edge.target, incoming.get(edge.target) + 1)
    outgoing.get(edge.source).push(edge.target)
  })
  const queue = placed.filter((node) => incoming.get(node.name) === 0)
  for (let index = 0; index < queue.length; index++) {
    const node = queue[index]
    outgoing.get(node.name).forEach((name) => {
      const target = byName.get(name)
      target.depth = Math.max(target.depth, node.depth + 1)
      incoming.set(name, incoming.get(name) - 1)
      if (incoming.get(name) === 0) queue.push(target)
    })
  }
  const counts = new Map()
  placed.forEach((node) => counts.set(node.depth, (counts.get(node.depth) || 0) + 1))
  return {
    nodes: placed,
    edges,
    cyclic: queue.length !== placed.length,
    isolated: nodes.length - placed.length,
    height: Math.max(480, Math.max(0, ...counts.values()) * 56 + 64)
  }
}
