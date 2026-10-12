import { describe, expect, it } from 'vitest'
import { normalizeStorageRisk } from './storageRisk'

describe('storageRisk utils', () => {
  it('should expose unknown risk when the data volume path is missing', () => {
    const risk = normalizeStorageRisk({
      level: 'UNKNOWN',
      reason: 'data-volume-path-missing',
      auditReportStatus: 'UNAVAILABLE'
    })

    expect(risk.level).toBe('UNKNOWN')
    expect(risk.levelLabel).toBe('未知')
    expect(risk.alertType).toBe('info')
    expect(risk.auditStatus).toBe('UNAVAILABLE')
    expect(risk.description).toContain('数据卷路径不存在')
  })

  it('should normalize critical risk payload into display metadata', () => {
    const risk = normalizeStorageRisk({
      level: 'CRITICAL',
      reason: 'docker-wsl-over-critical-threshold',
      auditReportStatus: 'READY',
      dockerWslUsedBytes: 950,
      dockerWslTotalBytes: 1000,
      dockerWslUsageRate: 0.95,
      warnRate: 0.7,
      criticalRate: 0.85
    })

    expect(risk.level).toBe('CRITICAL')
    expect(risk.levelLabel).toBe('高危')
    expect(risk.tagType).toBe('danger')
    expect(risk.usageRate).toBe(0.95)
    expect(risk.warnRate).toBe(0.7)
    expect(risk.criticalRate).toBe(0.85)
    expect(risk.description).toContain('整盘占用不等于本项目用量')
  })
})
