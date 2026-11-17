import { isRecord } from '@/shared/lib/fields'

import type { Fact } from './record'

const METRICS: ReadonlyMap<string, { label: string; unit: string }> = new Map([
  ['PRICE_SPIKE', { label: '累计涨幅', unit: '%' }],
  ['PRICE_DROP', { label: '累计跌幅', unit: '%' }],
  ['VOLATILITY_ANOMALY', { label: '窗口振幅', unit: '%' }],
  ['VOLUME_ANOMALY', { label: '相邻等长窗成交量倍数', unit: ' 倍' }],
  ['PRICE_ABOVE', { label: '收盘价', unit: '' }],
  ['PRICE_BELOW', { label: '收盘价', unit: '' }],
])
const OPERATORS: ReadonlyMap<string, string> = new Map([
  ['GREATER_THAN', '>'],
  ['GREATER_THAN_OR_EQUAL', '≥'],
  ['LESS_THAN', '<'],
  ['LESS_THAN_OR_EQUAL', '≤'],
])
const UNAVAILABLE: Fact[] = [{ label: '命中证据', value: '缺失或无法读取' }]

function decimal(value: unknown): value is string {
  return typeof value === 'string' && /^-?\d+(?:\.\d+)?$/.test(value)
}

function instant(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && Number.isFinite(new Date(value).getTime())
}

/** 精确分式是命中依据，前端不重新计算规则或用单根涨幅替代。 */
export function cepFacts(metadata: Readonly<Record<string, unknown>>): Fact[] {
  const conditions = metadata['matchedConditions']
  if (metadata['schemaVersion'] !== 2 || !Array.isArray(conditions) || conditions.length === 0) return UNAVAILABLE
  const facts: Fact[] = []
  for (const [index, condition] of conditions.entries()) {
    if (!isRecord(condition)) return UNAVAILABLE
    const {
      stepIndex,
      conditionType,
      operator,
      threshold,
      observationWindowMinutes,
      numerator,
      denominator,
      startTimeMs,
      endTimeMs,
      matchedAtMs,
    } = condition
    const metric = typeof conditionType === 'string' ? METRICS.get(conditionType) : undefined
    const comparison = typeof operator === 'string' ? OPERATORS.get(operator) : undefined
    if (
      metric === undefined ||
      comparison === undefined ||
      typeof stepIndex !== 'number' ||
      !Number.isSafeInteger(stepIndex) ||
      stepIndex < 0 ||
      !decimal(threshold) ||
      !decimal(numerator) ||
      !decimal(denominator) ||
      /^-?0+(?:\.0+)?$/.test(denominator) ||
      denominator.startsWith('-') ||
      !instant(startTimeMs) ||
      !instant(endTimeMs) ||
      !instant(matchedAtMs) ||
      startTimeMs >= endTimeMs ||
      endTimeMs !== matchedAtMs
    )
      return UNAVAILABLE
    const absolute = conditionType === 'PRICE_ABOVE' || conditionType === 'PRICE_BELOW'
    if (
      absolute
        ? observationWindowMinutes !== null && observationWindowMinutes !== undefined
        : typeof observationWindowMinutes !== 'number' ||
          !Number.isSafeInteger(observationWindowMinutes) ||
          observationWindowMinutes <= 0
    )
      return UNAVAILABLE
    facts.push({
      label: `步骤 ${String(stepIndex + 1)} · 条件 ${String(index + 1)}`,
      value: `${metric.label}；(${numerator} ÷ ${denominator})${metric.unit}；阈值 ${comparison} ${threshold}${metric.unit}${
        absolute ? '' : `；观察 ${String(observationWindowMinutes)} 分钟`
      }`,
    })
    facts.push({
      label: `条件 ${String(index + 1)} · 范围（UTC）`,
      value: `${new Date(startTimeMs).toISOString()} 至 ${new Date(endTimeMs).toISOString()}（结束不含）`,
    })
  }
  return facts
}
