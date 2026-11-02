/**
 * What a node's or link's state means. The severity is the backend's own ranking (the state of a link
 * is the worse of its two ends by it); the tone is a quality colour of its own, never the market's rise
 * and fall colours, and always comes with its words.
 */
import type { LineageNode } from './graph'

export type StatusTone = 'ok' | 'idle' | 'warning' | 'high' | 'critical' | 'unknown'

const SEVERITY: Readonly<Record<string, number>> = {
  FAILED: 5,
  MISSING: 5,
  ERROR: 5,
  STALE: 4,
  STOPPED: 4,
  DISCONNECTED: 4,
  DEGRADED: 3,
  STARTING: 3,
  IDLE: 2,
  UNOBSERVED: 2,
  INFERRED: 1,
}

/** The first comparison that tells two apart: for ordering by several keys in turn. */
const firstOf = (...comparisons: readonly number[]): number => comparisons.find((comparison) => comparison !== 0) ?? 0

export const severityOf = (status: string): number => SEVERITY[status] ?? 0

const TEXT: Readonly<Record<string, string>> = {
  RUNNING: '运行中',
  INFERRED: '推断正常',
  IDLE: '低频空闲',
  UNOBSERVED: '未观测',
  DEGRADED: '退化',
  STARTING: '启动中',
  STALE: '数据滞后',
  STOPPED: '未运行',
  DISCONNECTED: '连接断开',
  FAILED: '失败',
  MISSING: '缺失',
  ERROR: '错误',
  UNKNOWN: '状态未知',
}

export const statusText = (status: string): string => TEXT[status] ?? status

const TONES: Readonly<Record<string, StatusTone>> = {
  RUNNING: 'ok',
  INFERRED: 'ok',
  IDLE: 'idle',
  UNOBSERVED: 'idle',
  DEGRADED: 'warning',
  STARTING: 'warning',
  STALE: 'high',
  STOPPED: 'high',
  DISCONNECTED: 'high',
  FAILED: 'critical',
  MISSING: 'critical',
  ERROR: 'critical',
}

export const statusTone = (status: string): StatusTone => TONES[status] ?? 'unknown'

/** The states the backend counts as risk (its `riskCount`); starting is not one of them. */
const RISKS: ReadonlySet<string> = new Set([
  'DEGRADED',
  'STALE',
  'FAILED',
  'MISSING',
  'STOPPED',
  'ERROR',
  'DISCONNECTED',
])

/** Needs a look, by the backend's own rule, so the list and the backend's count agree. */
export const isAtRisk = (status: string): boolean => RISKS.has(status)

/** The nodes at risk, worst first, and within the same state the one quiet longest first. */
export function riskFirst(nodes: readonly LineageNode[]): LineageNode[] {
  return nodes
    .filter((node) => isAtRisk(node.status))
    .toSorted((a, b) =>
      firstOf(
        severityOf(b.status) - severityOf(a.status),
        (a.lastSeenAt ?? 0) - (b.lastSeenAt ?? 0),
        a.name.localeCompare(b.name),
      ),
    )
}

const CATEGORY_TEXT: Readonly<Record<string, string>> = {
  source: '数据源',
  ods: 'ODS',
  dwd: 'DWD',
  dws: 'DWS',
  ads: 'ADS',
  api: '服务接口',
  compute: '计算作业',
}

export const categoryText = (category: string | undefined): string =>
  category === undefined ? '未分类' : (CATEGORY_TEXT[category] ?? category.toUpperCase())

const KIND_TEXT: Readonly<Record<string, string>> = {
  source: '采集源',
  topic: 'Kafka 主题',
  job: '作业',
  table: '表',
  api: '接口',
}

export const kindText = (kind: string | undefined): string => (kind === undefined ? '—' : (KIND_TEXT[kind] ?? kind))

const LAYER_TEXT = ['数据源', '消息与原始层', '流处理作业', '明细与汇总层', '应用数据层', '服务接口'] as const

export const layerText = (layer: number): string => LAYER_TEXT[layer] ?? `处理层 ${String(layer)}`
