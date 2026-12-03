/**
 * How much the platform stores and how full the data volume is (`GET /admin/storage/overview`). The
 * database figures are estimates of this project's tables; the volume is the whole disk the data
 * lives on, which holds other things too, so the two are never added. A figure the backend does not
 * measure (no Kafka log directory or Lakehouse path configured) is unknown, not zero.
 *
 * The volume risk is the backend's: with risk monitoring switched off it still says HEALTHY, so the
 * page reads that as switched off; a level it does not know, or a volume it cannot read, is unknown. A
 * volume it cannot read has no usage even when monitoring is off. An incomplete reading can still
 * report individual measurements when a configured risk threshold cannot be evaluated.
 */
import { booleanIn, countIn, isRecord, numberIn, recordAt, textIn, type Fields } from '@/shared/lib/fields'

import { jobFrom, type LifecycleJob } from './job'

export type RiskLevel = 'critical' | 'warn' | 'healthy' | 'unknown' | 'disabled'

export interface StorageRisk {
  level: RiskLevel
  /** The backend's reason (`within-threshold`, `data-volume-path-missing`, …). */
  reason: string | undefined
  /** READY when at least one volume measurement is available, UNAVAILABLE when none is. */
  auditStatus: string
  usedBytes: number | undefined
  totalBytes: number | undefined
  /** 0–1. */
  usageRate: number | undefined
  warnRate: number | undefined
  criticalRate: number | undefined
  /** Absolute budgets; undefined when not in use. */
  warnBytes: number | undefined
  criticalBytes: number | undefined
}

export interface StorageOverview {
  mysqlBytes: number | undefined
  clickhouseBytes: number | undefined
  /** The whole data volume in use (history calls it `dockerWsl`). */
  volumeBytes: number | undefined
  kafkaBytes: number | undefined
  lakehouseBytes: number | undefined
  /** How the backend counts the database figures, in its words. */
  measurementScope: string | undefined
  policies: { total: number | undefined; enabled: number | undefined }
  latestJob: LifecycleJob | undefined
  risk: StorageRisk
}

const LEVELS: Readonly<Record<string, RiskLevel>> = {
  CRITICAL: 'critical',
  WARN: 'warn',
  HEALTHY: 'healthy',
  UNKNOWN: 'unknown',
}

/** A share 0–1, held to that range; unknown when not a number. */
const shareIn = (fields: Fields, ...names: readonly string[]): number | undefined => {
  const value = numberIn(fields, ...names)
  return value === undefined ? undefined : Math.min(1, Math.max(0, value))
}

/** A byte budget; 0 means none. */
const budgetIn = (fields: Fields, name: string): number | undefined => {
  const value = countIn(fields, name)
  return value === undefined || value === 0 ? undefined : value
}

const INCOMPLETE_USAGE = 'data-volume-usage-incomplete'

export function riskFrom(fields: Fields, volumeBytes: number | undefined): StorageRisk {
  const reportedLevel = textIn(fields, 'level')?.toUpperCase()
  const backendLevel = LEVELS[reportedLevel ?? ''] ?? 'unknown'
  const level: RiskLevel = booleanIn(fields, 'enabled') === false ? 'disabled' : backendLevel
  const auditStatus = textIn(fields, 'auditReportStatus')?.toUpperCase() ?? 'UNKNOWN'
  const reason = textIn(fields, 'reason')
  const partial = reportedLevel === 'UNKNOWN' && auditStatus === 'READY' && reason === INCOMPLETE_USAGE
  const unavailable = auditStatus === 'UNAVAILABLE' || (level === 'unknown' && !partial)
  return {
    level,
    reason,
    auditStatus,
    usedBytes: unavailable ? undefined : (countIn(fields, 'volumeUsedBytes', 'dockerWslUsedBytes') ?? volumeBytes),
    totalBytes: unavailable ? undefined : countIn(fields, 'volumeTotalBytes', 'dockerWslTotalBytes'),
    usageRate: unavailable ? undefined : shareIn(fields, 'volumeUsageRate', 'dockerWslUsageRate'),
    warnRate: shareIn(fields, 'warnRate'),
    criticalRate: shareIn(fields, 'criticalRate'),
    warnBytes: budgetIn(fields, 'warnBytes'),
    criticalBytes: budgetIn(fields, 'criticalBytes'),
  }
}

/** `GET /admin/storage/overview`. */
export function overviewFrom(data: unknown): StorageOverview {
  if (!isRecord(data)) throw new TypeError('The storage overview is not an object.')
  const volumeBytes = countIn(data, 'dockerWslBytes')
  const stats = recordAt(data, 'policyStats')
  const job = recordAt(data, 'latestJob')
  return {
    mysqlBytes: countIn(data, 'mysqlBytes'),
    clickhouseBytes: countIn(data, 'clickhouseBytes'),
    volumeBytes,
    kafkaBytes: countIn(data, 'kafkaBytes'),
    lakehouseBytes: countIn(data, 'lakehouseBytes'),
    measurementScope: textIn(data, 'measurementScope'),
    policies: { total: countIn(stats, 'total'), enabled: countIn(stats, 'enabled') },
    latestJob: Object.keys(job).length === 0 ? undefined : jobFrom(job),
    risk: riskFrom(recordAt(data, 'storageRisk'), volumeBytes),
  }
}

export const RISK_TEXT: Readonly<Record<RiskLevel, { title: string; label: string }>> = {
  critical: { title: '存储风险已达临界阈值', label: '高危' },
  warn: { title: '存储风险接近阈值', label: '预警' },
  healthy: { title: '存储风险处于健康区间', label: '正常' },
  unknown: { title: '存储风险状态未知', label: '未知' },
  disabled: { title: '风险监测已关闭', label: '未监测' },
}

/** What a risk level means and what to do, in words. */
export function riskDescription(risk: StorageRisk): string {
  if (risk.level === 'unknown') {
    if (risk.auditStatus === 'READY' && risk.reason === INCOMPLETE_USAGE)
      return '已采集部分数据卷读数，当前信息不足以判断存储风险。'
    if (risk.reason === 'data-volume-path-missing')
      return '配置的数据卷路径不存在，无法探测磁盘占用，请检查 crypto.storage.dataVolumePath 配置。'
    if (risk.reason === 'data-volume-unreadable') return '数据卷存在但无法读取容量信息，当前磁盘风险暂不可判定。'
    return `当前无法探测数据卷磁盘占用，状态为 ${risk.auditStatus}。`
  }
  const words: Readonly<Record<Exclude<RiskLevel, 'unknown'>, string>> = {
    critical:
      '文件系统占用已触发配置的使用率或字节预算阈值。请先确认实际剩余空间及占用来源，再决定清理或扩容；整盘占用不等于本项目用量。',
    warn: '数据卷磁盘已接近告警阈值，建议尽快完成策略清理、数据回收或归档，避免继续恶化。',
    healthy: '当前数据卷磁盘占用仍在阈值内，可以继续运行，但仍建议结合趋势和最新作业结果持续观察。',
    disabled: '后端的存储风险告警已关闭，下面的占用与阈值仅供参考，不会触发预警；需要监测时请在部署配置中开启。',
  }
  return words[risk.level]
}
