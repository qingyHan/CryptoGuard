import { useQuery } from '@tanstack/react-query'

import { exchangeOf } from '@/domains/market'
import {
  monitorQueries,
  serviceReadings,
  summarize,
  type HealthSummary,
  type HealthTone,
  type ServiceReading,
} from '@/domains/monitor'
import { failureText, isAccessDenied } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import type { RealtimeStatus } from '@/shared/lib/realtime'

/** One line of the status center. */
export interface ServiceRow {
  id: ServiceReading['id'] | 'realtime' | 'monitor'
  label: string
  tone: HealthTone
  state: string
  figure: string | undefined
  reason: string | undefined
  /** When the reading was last taken successfully (epoch ms); undefined when never. */
  readAt: number | undefined
  /** The latest read failed and the row shows an earlier reading. */
  stale: boolean
}

export interface SystemHealth {
  /** The realtime link, then the monitoring reads, then each monitored service. */
  rows: readonly ServiceRow[]
  /** The monitoring reads and the services together; the realtime link has its own place on the strip. */
  summary: HealthSummary
}

interface Read<T> {
  data: T | undefined
  isError: boolean
  error: unknown
  dataUpdatedAt: number
}

const REALTIME: Readonly<Record<RealtimeStatus, { tone: HealthTone; state: string; reason?: string }>> = {
  idle: { tone: 'unknown', state: '未连接' },
  connecting: { tone: 'unknown', state: '连接中' },
  live: { tone: 'ok', state: '实时' },
  reconnecting: { tone: 'warning', state: '重连中', reason: '推送中断，正在重连；行情改为定时读取' },
  offline: { tone: 'critical', state: '离线', reason: '推送不可用；行情改为定时读取' },
  unauthorized: { tone: 'critical', state: '需要重新登录', reason: '登录已失效，推送被拒绝' },
}

/** A read as the shell shows it: data the account may not read is dropped, not kept on screen. */
function usable<T>(read: Read<T>): T | undefined {
  return read.isError && isAccessDenied(read.error) ? undefined : read.data
}

function monitorRow(pipeline: Read<unknown>, sources: Read<unknown>): ServiceRow {
  const base = { id: 'monitor', label: '监测接口', figure: undefined, stale: false } as const
  const reads = [
    { name: '管道概览', read: pipeline },
    { name: '行情源证据', read: sources },
  ]
  const failed = reads.filter(({ read }) => read.isError)
  const succeeded = reads.map(({ read }) => read.dataUpdatedAt).filter((at) => at > 0)
  const readAt = succeeded.length === 0 ? undefined : Math.max(...succeeded)
  if (failed.length === 0) {
    const tone: HealthTone = readAt === undefined ? 'unknown' : 'ok'
    return { ...base, tone, state: readAt === undefined ? '读取中' : '正常', reason: undefined, readAt }
  }
  if (failed.every(({ read }) => isAccessDenied(read.error))) {
    return { ...base, tone: 'unknown', state: '无权访问', reason: '当前账号不能读取监测数据', readAt }
  }
  return {
    ...base,
    tone: failed.length === reads.length ? 'critical' : 'warning',
    state: failed.length === reads.length ? '读取失败' : '部分读取失败',
    reason: failed.map(({ name, read }) => `${name}：${failureText(read.error)}`).join('；'),
    readAt,
  }
}

/**
 * How the system stands, read once for the whole shell: the pulse strip sums it up and the status
 * center lists it. It reads the same monitoring queries as the dashboard, with the same mapping, so a
 * page showing both makes one request per refresh and never shows two answers.
 */
export function useSystemHealth(
  platform: Platform,
  realtime: { status: RealtimeStatus; lastMessageAt: number | undefined },
): SystemHealth {
  const pipeline = useQuery(monitorQueries.pipeline(platform))
  const sources = useQuery(monitorQueries.sources(platform))

  const readings = serviceReadings(usable(pipeline), usable(sources), (name) => exchangeOf(name).label)
  const services = readings.map((reading): ServiceRow => {
    const read: Read<unknown> = reading.id === 'collector' || reading.id === 'coverage' ? sources : pipeline
    const kept = usable(read) !== undefined
    return {
      id: reading.id,
      label: reading.label,
      tone: reading.tone,
      state: reading.state,
      figure: reading.figure,
      // A reading kept from before a failed read is shown with what happened since.
      reason: read.isError && !kept ? failureText(read.error) : reading.reason,
      readAt: kept && read.dataUpdatedAt > 0 ? read.dataUpdatedAt : undefined,
      stale: read.isError && kept,
    }
  })
  const monitor = monitorRow(pipeline, sources)
  const link = REALTIME[realtime.status]
  const realtimeRow: ServiceRow = {
    id: 'realtime',
    label: '实时链路',
    tone: link.tone,
    state: link.state,
    figure: undefined,
    reason: link.reason,
    readAt: realtime.lastMessageAt,
    stale: false,
  }

  return {
    rows: [realtimeRow, monitor, ...services],
    summary: summarize([monitor.tone, ...services.map((row) => row.tone)]),
  }
}
