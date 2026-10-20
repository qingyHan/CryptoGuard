/**
 * Perpetual funding and the gap between the perpetual's mark price and the spot index
 * (FundingRateHistoryService): one fact per UTC hour, from Binance's premium index. The funding rate is
 * a fraction per funding interval, not a percentage; the annualized rate is the simple product
 * rate × (8760 / interval hours), not compounded and not a return; basis = mark − index and
 * basis rate = basis / index.
 */
import { decimalOf } from './quote'

export interface FundingSnapshot {
  /** The UTC hour the fact belongs to (epoch ms); undefined when the backend does not say. */
  bucketAt: number | undefined
  intervalHours: number | undefined
  /** Per funding interval, as a fraction. */
  rate: number | undefined
  /** Simple annualization, as a fraction. */
  annualized: number | undefined
  markPrice: number | undefined
  indexPrice: number | undefined
  basis: number | undefined
  /** basis / index, as a fraction. */
  basisRate: number | undefined
  nextFundingAt: number | undefined
  exchange: string | undefined
  source: string | undefined
}

export interface FundingHistory {
  /** Observed facts exist, or the backend has no sample for the pair. */
  provenance: 'observed' | 'none'
  latest: FundingSnapshot | undefined
  /** Facts with an hour, oldest first. */
  history: readonly FundingSnapshot[]
  /** How many facts the backend holds for the window, those without an hour included. */
  count: number
}

function fieldOf(value: object, name: string): unknown {
  return name in value ? Object.getOwnPropertyDescriptor(value, name)?.value : undefined
}

/** A time as the backend writes LocalDateTime: ISO or `yyyy-MM-dd HH:mm:ss` text without a zone, meaning UTC. */
function utcInstantOf(value: unknown): number | undefined {
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const text = value.trim().replace(' ', 'T')
  const parsed = Date.parse(/[zZ]$|[+-]\d{2}:?\d{2}$/.test(text) ? text : `${text}Z`)
  return Number.isNaN(parsed) ? undefined : parsed
}

const textOf = (value: object, name: string): string | undefined => {
  const raw = fieldOf(value, name)
  return typeof raw === 'string' && raw.trim() !== '' ? raw.trim() : undefined
}

function snapshotOf(value: object): FundingSnapshot {
  const interval = decimalOf(fieldOf(value, 'fundingIntervalHours'))
  return {
    bucketAt: utcInstantOf(fieldOf(value, 'bucketTime')),
    intervalHours: interval !== undefined && interval > 0 ? interval : undefined,
    rate: decimalOf(fieldOf(value, 'fundingRate')),
    annualized: decimalOf(fieldOf(value, 'annualizedRate')),
    markPrice: decimalOf(fieldOf(value, 'markPrice')),
    indexPrice: decimalOf(fieldOf(value, 'indexPrice')),
    basis: decimalOf(fieldOf(value, 'basis')),
    basisRate: decimalOf(fieldOf(value, 'basisRate')),
    nextFundingAt: utcInstantOf(fieldOf(value, 'nextFundingTime')),
    exchange: textOf(value, 'exchange'),
    source: textOf(value, 'source'),
  }
}

const isObject = (value: unknown): value is object =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/**
 * The response, believed only when it is consistent with itself: a count that matches the facts, an
 * observed answer with a latest fact, a no-sample answer with none. Anything else is not a funding
 * history, and fails rather than showing a made-up state.
 */
export function fundingHistoryFrom(data: unknown): FundingHistory {
  if (!isObject(data) || typeof fieldOf(data, 'symbol') !== 'string') {
    throw new TypeError('The funding response has no symbol.')
  }
  const history = fieldOf(data, 'history')
  const count = fieldOf(data, 'count')
  const provenance = fieldOf(data, 'provenance')
  const latest = fieldOf(data, 'latest')
  if (!Array.isArray(history) || !history.every(isObject))
    throw new TypeError('The funding history is not a list of facts.')
  if (typeof count !== 'number' || !Number.isSafeInteger(count) || count < 0 || count !== history.length) {
    throw new TypeError('The funding count does not match its facts.')
  }
  if (provenance === 'NO_SAMPLE') {
    if (count !== 0 || (latest !== undefined && latest !== null))
      throw new TypeError('A funding answer without samples has some.')
    return { provenance: 'none', latest: undefined, history: [], count: 0 }
  }
  if (provenance !== 'OBSERVED' || count === 0 || !isObject(latest)) {
    throw new TypeError('An observed funding answer has no latest fact.')
  }
  const facts = history
    .map(snapshotOf)
    .filter((fact) => fact.bucketAt !== undefined)
    .toSorted((a, b) => (a.bucketAt ?? 0) - (b.bucketAt ?? 0))
  return { provenance: 'observed', latest: snapshotOf(latest), history: facts, count }
}
