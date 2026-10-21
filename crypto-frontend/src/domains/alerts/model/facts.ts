/**
 * The facts an alert's own type records in its metadata (thresholds, windows, the legs of an arbitrage),
 * as labelled readings. Only what the backend sent is listed; a missing value is left out, not shown as
 * zero. A type without its own reading lists its plain metadata values as they came.
 */
import { formatNumber, formatSigned } from '@/shared/lib/format'

import { priceDigits, type AlertRecord } from './record'

export interface Fact {
  label: string
  value: string
  /** A reading worth the reader's attention (a wide arbitrage spread). */
  notable?: boolean
}

const numberOf = (value: unknown): number | undefined => {
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}

const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

/** Adds `label: format(value)` when the value is a number. */
function numeric(
  facts: Fact[],
  label: string,
  value: unknown,
  format: (value: number) => string,
  notable = false,
): void {
  const number = numberOf(value)
  if (number !== undefined) facts.push({ label, value: format(number), ...(notable ? { notable } : {}) })
}

const price = (value: number): string => formatNumber(value, priceDigits(value))
const percent = (value: number): string => `${formatSigned(value, 2)}%`
const amount = (value: number): string => formatNumber(value, 2)

/** Metadata the workspace shows elsewhere (or that is bookkeeping), never as a plain fact. */
const SHOWN_ELSEWHERE = new Set(['brief', 'explanation', 'dedupCount', 'dedupFingerprint', 'lastSuppressedAlertId'])

function plainFacts(metadata: Readonly<Record<string, unknown>>): Fact[] {
  return Object.entries(metadata).flatMap(([key, value]): Fact[] => {
    if (SHOWN_ELSEWHERE.has(key)) return []
    if (typeof value === 'number' && Number.isFinite(value)) return [{ label: key, value: String(value) }]
    if (typeof value === 'string' && value !== '') return [{ label: key, value }]
    if (typeof value === 'boolean') return [{ label: key, value: value ? '是' : '否' }]
    return []
  })
}

export function factsOf(record: AlertRecord): Fact[] {
  const { metadata } = record
  const facts: Fact[] = []
  switch (record.type) {
    case 'PRICE_SPIKE':
    case 'PRICE_DROP':
      numeric(facts, '变动幅度', record.changePercent ?? metadata['changePercent'], percent)
      numeric(facts, '触发阈值', metadata['threshold'], (value) => `${formatNumber(value, 2)}%`)
      numeric(facts, '检测窗口', metadata['windowMinutes'], (value) => `${String(value)} 分钟`)
      numeric(facts, '变动前价格', metadata['previousPrice'], price)
      return facts
    case 'ARBITRAGE_OPPORTUNITY': {
      const low = numberOf(metadata['minPrice'])
      const high = numberOf(metadata['maxPrice'])
      const lowVenue = textOf(metadata['minExchange'])
      const highVenue = textOf(metadata['maxExchange'])
      if (lowVenue !== undefined || low !== undefined) {
        facts.push({
          label: '低价所',
          value: `${lowVenue ?? '来源未知'}${low === undefined ? '' : ` @ ${price(low)}`}`,
        })
      }
      if (highVenue !== undefined || high !== undefined) {
        facts.push({
          label: '高价所',
          value: `${highVenue ?? '来源未知'}${high === undefined ? '' : ` @ ${price(high)}`}`,
        })
      }
      const spread = numberOf(metadata['spreadPct']) ?? record.changePercent
      if (spread !== undefined) facts.push({ label: '价差', value: percent(spread), notable: spread >= 0.5 })
      numeric(facts, '持续时间', metadata['durationMs'], (value) => `${formatNumber(value / 1000, 1)} 秒`)
      return facts
    }
    case 'VOLUME_ANOMALY':
      numeric(facts, '当前成交量', metadata['currentVolume'], amount)
      numeric(facts, '均值', metadata['avgVolume'], amount)
      numeric(facts, '放大倍数', metadata['volumeMultiplier'], (value) => `${formatNumber(value, 1)}×`)
      numeric(facts, '统计窗口', metadata['statisticsWindowMinutes'], (value) => `${String(value)} 分钟`)
      return facts
    case 'WHALE_TRADE': {
      numeric(facts, '交易金额', metadata['tradeAmount'], amount)
      const direction = textOf(metadata['tradeDirection'])
      if (direction !== undefined)
        facts.push({ label: '方向', value: direction.toUpperCase() === 'BUY' ? '买入' : '卖出' })
      numeric(facts, '笔数', metadata['tradeCount'], (value) => String(value))
      return facts
    }
    default:
      return plainFacts(metadata)
  }
}
