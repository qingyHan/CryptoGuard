import { describe, expect, it } from 'vitest'
import { normalizeStorageRisk } from './storageRisk'

describe('storageRisk utils', () => {
  it('should expose unknown risk when audit telemetry is missing', () => {
    const risk = normalizeStorageRisk({
      level: 'UNKNOWN',
      reason: 'docker-audit-report-missing',
      auditReportStatus: 'MISSING_FILE'
    })

    expect(risk.level).toBe('UNKNOWN')
    expect(risk.levelLabel).toBe('未知')
    expect(risk.alertType).toBe('info')
    expect(risk.auditStatus).toBe('MISSING_FILE')
    expect(risk.description).toContain('缺少 Docker 存储审计文件')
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
    expect(risk.description).toContain('临界阈值')
  })
})
