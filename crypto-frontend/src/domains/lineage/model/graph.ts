/**
 * The runtime lineage (`/lineage/nodes`, `/lineage/links`): the backend's registry of sources, topics,
 * jobs, tables and APIs, each with the state the backend observed. A node is known by its id when it has
 * one, else by its name (the backend sends names only); a link names its two ends by either. Where a
 * name or id would match two nodes the graph cannot be drawn truthfully, so it is refused with the
 * names involved rather than joined to one of them at random. A link to a node that is not listed is
 * left out and counted.
 */
import { booleanIn, countIn, isRecord, momentIn, numberIn, textIn, type Fields } from '@/shared/lib/fields'

export interface LineageNode {
  /** The node's identity: its id when it has one, else its name. */
  key: string
  name: string
  /** source, ods, dwd, dws, ads, api, compute, … as the backend says. */
  category: string | undefined
  /** The column it is drawn in, 0 and up. */
  layer: number
  /** source, topic, job, table or api. */
  kind: string | undefined
  /** Upper case: RUNNING, STALE, … ; UNKNOWN when the backend says nothing. */
  status: string
  required: boolean | undefined
  description: string | undefined
  reason: string | undefined
  lastSeenAt: number | undefined
  throughputPerSecond: number | undefined
  lagSeconds: number | undefined
}

export interface LineageLink {
  /** The key of each end, as given; resolved to nodes by `graphOf`. */
  source: string
  target: string
  protocol: string | undefined
  description: string | undefined
  status: string
}

/** Text that is not empty, or any finite number (0 included): an identity. */
function identityIn(fields: Fields, name: string): string | undefined {
  const value = fields[name]
  if (typeof value === 'number') return Number.isFinite(value) ? String(value) : undefined
  return typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined
}

const listOf = (data: unknown, what: string): Fields[] => {
  if (!Array.isArray(data) || !data.every(isRecord))
    throw new TypeError(`The lineage ${what} are not a list of objects.`)
  return data
}

/** `GET /lineage/nodes`. A node with neither id nor name is a broken answer. */
export function nodesFrom(data: unknown): LineageNode[] {
  return listOf(data, 'nodes').map((fields) => {
    const id = identityIn(fields, 'id')
    const name = identityIn(fields, 'name')
    const key = id ?? name
    if (key === undefined) throw new TypeError('A lineage node has neither id nor name.')
    const lag = numberIn(fields, 'lagSeconds')
    const throughput = numberIn(fields, 'throughputPerSecond')
    return {
      key,
      name: name ?? key,
      category: textIn(fields, 'category')?.toLowerCase(),
      layer: countIn(fields, 'layer') ?? 0,
      kind: textIn(fields, 'kind')?.toLowerCase(),
      status: textIn(fields, 'status')?.toUpperCase() ?? 'UNKNOWN',
      required: booleanIn(fields, 'required'),
      description: textIn(fields, 'description'),
      reason: textIn(fields, 'reason'),
      lastSeenAt: momentIn(fields, 'lastSeenTime'),
      throughputPerSecond: throughput !== undefined && throughput >= 0 ? throughput : undefined,
      lagSeconds: lag !== undefined && lag >= 0 ? lag : undefined,
    }
  })
}

/** `GET /lineage/links`. A link without both ends is a broken answer. */
export function linksFrom(data: unknown): LineageLink[] {
  return listOf(data, 'links').map((fields) => {
    const source = identityIn(fields, 'source')
    const target = identityIn(fields, 'target')
    if (source === undefined || target === undefined) throw new TypeError('A lineage link lacks an end.')
    return {
      source,
      target,
      protocol: textIn(fields, 'protocol'),
      description: textIn(fields, 'description'),
      status: textIn(fields, 'status')?.toUpperCase() ?? 'UNKNOWN',
    }
  })
}

export interface LineageEdge extends LineageLink {
  /** Both ends as node keys. */
  source: string
  target: string
}

export type LineageGraph =
  | { kind: 'graph'; nodes: LineageNode[]; edges: LineageEdge[]; dangling: number }
  /** Names or ids that match more than one node: no link can be drawn truthfully. */
  | { kind: 'conflict'; names: string[] }

/** The nodes with their links joined to them by key or by name. */
export function graphOf(nodes: readonly LineageNode[], links: readonly LineageLink[]): LineageGraph {
  const byReference = new Map<string, Set<string>>()
  const refer = (reference: string, key: string): void => {
    const keys = byReference.get(reference) ?? new Set<string>()
    keys.add(key)
    byReference.set(reference, keys)
  }
  const keys = new Map<string, number>()
  for (const node of nodes) {
    keys.set(node.key, (keys.get(node.key) ?? 0) + 1)
    refer(node.key, node.key)
    refer(node.name, node.key)
  }
  const ambiguous = [
    ...new Set([
      ...[...keys].filter(([, count]) => count > 1).map(([key]) => key),
      ...[...byReference].filter(([, matches]) => matches.size > 1).map(([reference]) => reference),
    ]),
  ]
  if (ambiguous.length > 0) return { kind: 'conflict', names: ambiguous.toSorted((a, b) => a.localeCompare(b)) }
  const resolve = (reference: string): string | undefined => [...(byReference.get(reference) ?? [])][0]
  const edges: LineageEdge[] = []
  let dangling = 0
  for (const link of links) {
    const source = resolve(link.source)
    const target = resolve(link.target)
    if (source === undefined || target === undefined) dangling += 1
    else edges.push({ ...link, source, target })
  }
  return { kind: 'graph', nodes: [...nodes], edges, dangling }
}

export interface LineageSummary {
  nodeCount: number | undefined
  runningCount: number | undefined
  riskCount: number | undefined
  /** Each status the backend counted, most first. */
  statusCounts: { status: string; count: number }[]
}

/** `GET /lineage/summary`: the backend's own counts. */
export function summaryFrom(data: unknown): LineageSummary {
  if (!isRecord(data)) throw new TypeError('The lineage summary is not an object.')
  const counts = data['statusCounts']
  return {
    nodeCount: countIn(data, 'nodeCount'),
    runningCount: countIn(data, 'runningCount'),
    riskCount: countIn(data, 'riskCount'),
    statusCounts: isRecord(counts)
      ? Object.keys(counts)
          .flatMap((status) => {
            const count = countIn(counts, status)
            return count === undefined ? [] : [{ status: status.toUpperCase(), count }]
          })
          .toSorted((a, b) => (a.count === b.count ? a.status.localeCompare(b.status) : b.count - a.count))
      : [],
  }
}
