/**
 * Where each node and link is drawn. Columns are the backend's layers, left to right, an empty layer
 * keeping its column; within a column the nodes are ordered by the barycentre of their neighbours
 * (two sweeps down and up), which brings linked nodes level and uncrosses most links. A link runs from
 * the right edge of its source to the left edge of its target as a cubic curve; a link to the same
 * column or back leaves and enters on the right.
 */
import type { LineageEdge, LineageNode } from './graph'

export const NODE_WIDTH = 208
export const NODE_HEIGHT = 64
const COLUMN_GAP = 104
const ROW_GAP = 16
const TOP = 44
const LEFT = 24
/** The rounds of downward then upward ordering. */
const SWEEPS = 2

interface PlacedNode {
  node: LineageNode
  x: number
  y: number
}

interface PlacedEdge {
  edge: LineageEdge
  path: string
  /** Where its label goes. */
  middle: { x: number; y: number }
}

export interface LineageLayout {
  nodes: PlacedNode[]
  edges: PlacedEdge[]
  columns: { layer: number; x: number }[]
  width: number
  height: number
}

/** The mean position of a node's neighbours in the order so far; undefined without any. */
function barycentre(neighbours: readonly string[], position: ReadonlyMap<string, number>): number | undefined {
  const known = neighbours.flatMap((key) => {
    const at = position.get(key)
    return at === undefined ? [] : [at]
  })
  return known.length === 0 ? undefined : known.reduce((sum, at) => sum + at, 0) / known.length
}

/** The columns' order after the sweeps: each column sorted by where its neighbours on one side sit. */
function orderColumns(columns: readonly (readonly LineageNode[])[], edges: readonly LineageEdge[]): LineageNode[][] {
  const upstream = new Map<string, string[]>()
  const downstream = new Map<string, string[]>()
  for (const edge of edges) {
    upstream.set(edge.target, [...(upstream.get(edge.target) ?? []), edge.source])
    downstream.set(edge.source, [...(downstream.get(edge.source) ?? []), edge.target])
  }
  let order = columns.map((column) => [...column])
  const positions = (): Map<string, number> =>
    new Map(order.flatMap((column) => column.map((node, index): [string, number] => [node.key, index])))
  const sortBy = (column: readonly LineageNode[], neighbours: ReadonlyMap<string, string[]>): LineageNode[] => {
    const position = positions()
    return column
      .map((node, index) => ({ node, index, at: barycentre(neighbours.get(node.key) ?? [], position) ?? index }))
      .toSorted((a, b) => (a.at === b.at ? a.index - b.index : a.at - b.at))
      .map((entry) => entry.node)
  }
  for (let sweep = 0; sweep < SWEEPS; sweep += 1) {
    for (let layer = 1; layer < order.length; layer += 1) {
      order = order.map((column, index) => (index === layer ? sortBy(column, upstream) : column))
    }
    for (let layer = order.length - 2; layer >= 0; layer -= 1) {
      order = order.map((column, index) => (index === layer ? sortBy(column, downstream) : column))
    }
  }
  return order
}

const round = (value: number): number => Math.round(value * 10) / 10

function pathOf(source: PlacedNode, target: PlacedNode): { path: string; middle: { x: number; y: number } } {
  const sy = source.y + NODE_HEIGHT / 2
  const ty = target.y + NODE_HEIGHT / 2
  if (target.x > source.x) {
    const sx = source.x + NODE_WIDTH
    const tx = target.x
    const bend = Math.max(40, (tx - sx) / 2)
    return {
      path: `M ${String(sx)} ${String(sy)} C ${String(round(sx + bend))} ${String(sy)}, ${String(round(tx - bend))} ${String(ty)}, ${String(tx)} ${String(ty)}`,
      middle: { x: round((sx + tx) / 2), y: round((sy + ty) / 2) },
    }
  }
  // Same column or backwards: out of the source's right edge and into the target's right edge.
  const sx = source.x + NODE_WIDTH
  const tx = target.x + NODE_WIDTH
  const bend = Math.max(sx, tx) + 40 + Math.abs(ty - sy) / 8
  const endY = source === target ? ty + NODE_HEIGHT / 4 : ty
  return {
    path: `M ${String(sx)} ${String(sy)} C ${String(round(bend))} ${String(sy)}, ${String(round(bend))} ${String(endY)}, ${String(tx)} ${String(endY)}`,
    middle: { x: round(bend - 10), y: round((sy + endY) / 2) },
  }
}

export function layoutOf(nodes: readonly LineageNode[], edges: readonly LineageEdge[]): LineageLayout {
  const lastLayer = Math.max(0, ...nodes.map((node) => node.layer))
  const columns = Array.from({ length: lastLayer + 1 }, (_, layer) => nodes.filter((node) => node.layer === layer))
  const ordered = orderColumns(columns, edges)
  const placed = ordered.flatMap((column, layer) =>
    column.map((node, index): PlacedNode => ({
      node,
      x: LEFT + layer * (NODE_WIDTH + COLUMN_GAP),
      y: TOP + index * (NODE_HEIGHT + ROW_GAP),
    })),
  )
  const byKey = new Map(placed.map((entry) => [entry.node.key, entry]))
  const placedEdges = edges.flatMap((edge) => {
    const source = byKey.get(edge.source)
    const target = byKey.get(edge.target)
    return source === undefined || target === undefined ? [] : [{ edge, ...pathOf(source, target) }]
  })
  const tallest = Math.max(1, ...ordered.map((column) => column.length))
  return {
    nodes: placed,
    edges: placedEdges,
    columns: ordered.map((_, layer) => ({ layer, x: LEFT + layer * (NODE_WIDTH + COLUMN_GAP) })),
    width: LEFT * 2 + (lastLayer + 1) * NODE_WIDTH + lastLayer * COLUMN_GAP + 48,
    height: TOP + tallest * (NODE_HEIGHT + ROW_GAP) + 24,
  }
}

export interface Impact {
  /** Every node the selected one reads from, directly or not. */
  upstream: Set<string>
  /** Every node that reads from it, directly or not. */
  downstream: Set<string>
}

const reach = (start: string, next: ReadonlyMap<string, readonly string[]>): Set<string> => {
  const seen = new Set<string>()
  const queue = [...(next.get(start) ?? [])]
  for (let key = queue.shift(); key !== undefined; key = queue.shift()) {
    if (key !== start && !seen.has(key)) {
      seen.add(key)
      queue.push(...(next.get(key) ?? []))
    }
  }
  return seen
}

/** What a node depends on and what depends on it, all the way along. */
export function impactOf(key: string, edges: readonly LineageEdge[]): Impact {
  const up = new Map<string, string[]>()
  const down = new Map<string, string[]>()
  for (const edge of edges) {
    up.set(edge.target, [...(up.get(edge.target) ?? []), edge.source])
    down.set(edge.source, [...(down.get(edge.source) ?? []), edge.target])
  }
  return { upstream: reach(key, up), downstream: reach(key, down) }
}

/** A link on the selected node's chain: both ends upstream of it (or it), or both downstream (or it). */
export function onChain(edge: LineageEdge, key: string, impact: Impact): boolean {
  const above = (end: string): boolean => end === key || impact.upstream.has(end)
  const below = (end: string): boolean => end === key || impact.downstream.has(end)
  return (above(edge.source) && above(edge.target)) || (below(edge.source) && below(edge.target))
}
