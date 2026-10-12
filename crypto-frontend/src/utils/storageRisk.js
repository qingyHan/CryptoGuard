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
    return '文件系统占用已触发配置的使用率或字节预算阈值。请先确认实际剩余空间及占用来源，再决定清理或扩容；整盘占用不等于本项目用量。'
  }
  if (level === 'WARN') {
    return '数据卷磁盘已接近告警阈值，建议尽快完成策略清理、数据回收或归档，避免继续恶化。'
  }
  if (level === 'HEALTHY') {
    return '当前数据卷磁盘占用仍在阈值内，可以继续运行，但仍建议结合趋势和最新作业结果持续观察。'
  }
  if (reason === 'data-volume-path-missing') {
    return '配置的数据卷路径不存在，无法探测磁盘占用，请检查 crypto.storage.dataVolumePath 配置。'
  }
  if (reason === 'data-volume-unreadable') {
    return '数据卷存在但无法读取容量信息，当前磁盘风险暂不可判定。'
  }
  return `当前无法探测数据卷磁盘占用，状态为 ${auditStatus}。`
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
    usedBytes: level === 'UNKNOWN' ? null : usedBytes,
    totalBytes: level === 'UNKNOWN' ? null : totalBytes,
    usageRate: level === 'UNKNOWN' ? null : usageRate,
    warnRate,
    criticalRate,
    warnBytes: toFiniteNumber(rawRisk.warnBytes),
    criticalBytes: toFiniteNumber(rawRisk.criticalBytes)
  }
}
