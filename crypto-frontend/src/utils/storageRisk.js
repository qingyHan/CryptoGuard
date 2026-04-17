const LEVEL_META = {
  CRITICAL: {
    levelLabel: '高危',
    alertType: 'error',
    tagType: 'danger',
    title: '存储风险已达临界阈值'
  },
  WARN: {
    levelLabel: '预警',
    alertType: 'warning',
    tagType: 'warning',
    title: '存储风险接近阈值'
  },
  HEALTHY: {
    levelLabel: '正常',
    alertType: 'success',
    tagType: 'success',
    title: '存储风险处于健康区间'
  },
  UNKNOWN: {
    levelLabel: '未知',
    alertType: 'info',
    tagType: 'info',
    title: '存储风险状态未知'
  }
}

function toFiniteNumber(value, fallback = 0) {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric : fallback
}

function normalizeLevel(rawLevel) {
  const level = String(rawLevel || 'UNKNOWN').toUpperCase()
  return LEVEL_META[level] ? level : 'UNKNOWN'
}

function buildDescription(level, reason, auditStatus) {
  if (level === 'CRITICAL') {
    return 'Docker WSL 存储已越过临界阈值，建议立即执行清理或扩容，避免影响 ClickHouse、Kafka 与 Lakehouse 的落盘。'
  }
  if (level === 'WARN') {
    return 'Docker WSL 存储已接近告警阈值，建议尽快完成策略清理、数据回收或归档，避免继续恶化。'
  }
  if (level === 'HEALTHY') {
    return '当前存储仍在阈值内，可以继续运行，但仍建议结合趋势和最新作业结果持续观察。'
  }
  if (reason === 'docker-audit-report-missing') {
    return '当前缺少 Docker 存储审计文件，系统无法确认真实磁盘风险，不能把这个状态视为健康。'
  }
  if (reason === 'docker-audit-report-unreadable') {
    return 'Docker 存储审计文件存在但不可读，当前风险状态不可信，需要先修复审计链路。'
  }
  return `当前无法可靠读取 Docker 存储审计信息，审计状态为 ${auditStatus}。`
}

export function normalizeStorageRisk(rawRisk = {}, overview = {}) {
  const level = normalizeLevel(rawRisk.level)
  const meta = LEVEL_META[level]
  const auditStatus = String(rawRisk.auditReportStatus || 'UNKNOWN').toUpperCase()
  const usedBytes = toFiniteNumber(rawRisk.dockerWslUsedBytes ?? overview.dockerWslBytes)
  const totalBytes = toFiniteNumber(rawRisk.dockerWslTotalBytes)
  const usageRate = Math.max(0, Math.min(1, toFiniteNumber(rawRisk.dockerWslUsageRate)))
  const warnRate = Math.max(0, Math.min(1, toFiniteNumber(rawRisk.warnRate)))
  const criticalRate = Math.max(0, Math.min(1, toFiniteNumber(rawRisk.criticalRate)))
  const reason = String(rawRisk.reason || 'unknown')

  return {
    level,
    levelLabel: meta.levelLabel,
    alertType: meta.alertType,
    tagType: meta.tagType,
    title: meta.title,
    description: buildDescription(level, reason, auditStatus),
    reason,
    auditStatus,
    usedBytes,
    totalBytes,
    usageRate,
    warnRate,
    criticalRate
  }
}
