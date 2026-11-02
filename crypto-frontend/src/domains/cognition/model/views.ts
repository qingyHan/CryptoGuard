/**
 * The charts an answer can carry (`viewSpec`), read from what the investigation's tools returned. Each
 * reader takes the shapes the tools write and refuses what it cannot vouch for: a K-line window with one
 * bad row is not drawn at all, a missing depth level is left out rather than counted as zero, and no
 * trades mean no buy/sell split. The view's type is matched without regard to case.
 */
import type { Replay } from './session'

export type ViewKind = 'kline' | 'orderbook' | 'trades' | 'onchain' | 'counterfactual' | 'data'

const KINDS: Readonly<Record<string, ViewKind>> = {
  KLINE_TREND: 'kline',
  ORDERBOOK_SNAPSHOT: 'orderbook',
  ORDERBOOK_AREA: 'orderbook',
  TRADE_BURST: 'trades',
  ONCHAIN_FLOW: 'onchain',
  COUNTERFACTUAL_DOUBLE_TRACK: 'counterfactual',
  SANDBOX_REPLAY: 'counterfactual',
}

export const VIEW_NAME: Readonly<Record<ViewKind, string>> = {
  kline: 'K 线趋势',
  orderbook: '盘口深度',
  trades: '成交脉冲',
  onchain: '链上流向',
  counterfactual: '反事实双轨',
  data: '附带数据',
}

/** The view a type names; an unknown type is shown as its data. */
export const viewKindOf = (type: string): ViewKind => KINDS[type.trim().toUpperCase()] ?? 'data'

type Fields = Readonly<Record<string, unknown>>

const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

/** A number, or text that is one; anything else (empty text, true, Infinity) is not. */
function numberOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}

const first = (fields: Fields, keys: readonly string[]): unknown =>
  keys.map((key) => fields[key]).find((value) => value !== undefined && value !== null)

/** The backend's UTC wall-clock text (`2026-10-21 03:48:39`), an ISO instant, or epoch ms, as epoch ms. */
export function utcMomentOf(value: unknown): number | undefined {
  if (typeof value === 'number') return Number.isSafeInteger(value) && value > 0 ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const text = value.trim()
  if (/^\d+$/.test(text)) return utcMomentOf(Number(text))
  const wallClock = /^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2}(\.\d+)?)?$/.test(text)
  const parsed = Date.parse(wallClock ? `${text.replace(' ', 'T')}Z` : text)
  return Number.isNaN(parsed) || parsed <= 0 ? undefined : parsed
}

const listOf = (value: unknown): readonly unknown[] | undefined =>
  Array.isArray(value) ? value.map((item: unknown) => item) : undefined

/** A list given as it is, or under `key` of an object. */
const listIn = (data: unknown, key: string): readonly unknown[] | undefined =>
  listOf(data) ?? (isRecord(data) ? listOf(data[key]) : undefined)

// K-line trend ------------------------------------------------------------------------------------------

interface ViewCandle {
  at: number
  open: number
  high: number
  low: number
  close: number
  volume: number | undefined
}

export type KlineReading =
  | { status: 'ok'; candles: readonly ViewCandle[]; interval: string; volumeUnknown: number }
  | { status: 'empty' }
  | { status: 'invalid' }

function candleOf(row: unknown): ViewCandle | undefined {
  const cells = listOf(row)
  const values =
    cells !== undefined
      ? { time: cells[0], open: cells[1], high: cells[2], low: cells[3], close: cells[4], volume: cells[5] }
      : isRecord(row)
        ? {
            time: first(row, ['open_time', 'openTime', 'time']),
            open: row['open'],
            high: row['high'],
            low: row['low'],
            close: row['close'],
            volume: row['volume'],
          }
        : undefined
  if (values === undefined) return undefined
  const at = utcMomentOf(values.time)
  const [open, high, low, close] = [values.open, values.high, values.low, values.close].map(numberOf)
  if (at === undefined || open === undefined || high === undefined || low === undefined || close === undefined) {
    return undefined
  }
  if (open <= 0 || high <= 0 || low <= 0 || close <= 0) return undefined
  if (low > Math.min(open, close) || high < Math.max(open, close)) return undefined
  const hasVolume = values.volume !== undefined && values.volume !== null
  const volume = hasVolume ? numberOf(values.volume) : undefined
  if (hasVolume && (volume === undefined || volume < 0)) return undefined
  return { at, open, high, low, close, volume }
}

/**
 * A K-line window: rows as objects (`open_time`/`openTime`/`time`) or tuples `[time, o, h, l, c, v?]`,
 * oldest first in the result whatever the order given. One malformed row, an impossible price relation
 * or a repeated time makes the whole window invalid: a chart with holes would mislead.
 */
export function klinesOf(data: unknown): KlineReading {
  const rows = listIn(data, 'klines')
  if (rows === undefined) return { status: 'invalid' }
  if (rows.length === 0) return { status: 'empty' }
  const candles: ViewCandle[] = []
  for (const row of rows) {
    const candle = candleOf(row)
    if (candle === undefined) return { status: 'invalid' }
    candles.push(candle)
  }
  if (new Set(candles.map((candle) => candle.at)).size !== candles.length) return { status: 'invalid' }
  const interval = isRecord(data) && typeof data['interval'] === 'string' ? data['interval'] : '1m'
  return {
    status: 'ok',
    candles: candles.toSorted((a, b) => a.at - b.at),
    interval,
    volumeUnknown: candles.filter((candle) => candle.volume === undefined).length,
  }
}

// Order book ---------------------------------------------------------------------------------------------

export interface DepthStep {
  price: number
  quantity: number
  /** The quantity from the best price to this one. */
  cumulative: number
}

export interface OrderbookReading {
  bids: readonly DepthStep[]
  asks: readonly DepthStep[]
  mid: number | undefined
  bidTotal: number
  askTotal: number
  /** (bid − ask) / (bid + ask), from −1 to 1; undefined without any depth. */
  imbalance: number | undefined
  /** The levels that were left out because their price or quantity was missing. */
  skipped: number
  source: 'observed' | 'synthetic' | 'undeclared'
  provenance: string | undefined
}

const PROVENANCES = new Set(['OBSERVED', 'DERIVED', 'SYNTHETIC', 'UNKNOWN'])

function depthOf(levels: unknown): { steps: DepthStep[]; skipped: number } {
  const rows = listOf(levels) ?? []
  let cumulative = 0
  let skipped = 0
  const steps: DepthStep[] = []
  for (const row of rows) {
    const cells = listOf(row)
    const price = numberOf(cells?.[0])
    const quantity = numberOf(cells?.[1])
    if (price === undefined || quantity === undefined || price <= 0 || quantity < 0) {
      skipped += 1
      continue
    }
    cumulative += quantity
    steps.push({ price, quantity, cumulative })
  }
  return { steps, skipped }
}

export function orderbookOf(data: unknown): OrderbookReading | undefined {
  if (!isRecord(data)) return undefined
  const bids = depthOf(data['bids'])
  const asks = depthOf(data['asks'])
  const bidTotal = bids.steps.at(-1)?.cumulative ?? 0
  const askTotal = asks.steps.at(-1)?.cumulative ?? 0
  const bestBid = bids.steps[0]?.price
  const bestAsk = asks.steps[0]?.price
  const provenance = typeof data['provenance'] === 'string' ? data['provenance'].trim().toUpperCase() : undefined
  const source =
    data['synthetic'] === true || provenance === 'SYNTHETIC'
      ? 'synthetic'
      : provenance !== undefined && PROVENANCES.has(provenance) && provenance !== 'UNKNOWN'
        ? 'observed'
        : 'undeclared'
  return {
    bids: bids.steps,
    asks: asks.steps,
    mid: bestBid !== undefined && bestAsk !== undefined ? (bestBid + bestAsk) / 2 : undefined,
    bidTotal,
    askTotal,
    imbalance: bidTotal + askTotal > 0 ? (bidTotal - askTotal) / (bidTotal + askTotal) : undefined,
    skipped: bids.skipped + asks.skipped,
    source,
    provenance,
  }
}

// Trade burst --------------------------------------------------------------------------------------------

interface ViewTrade {
  id: string | undefined
  price: number
  quantity: number
  /** price × quantity, in the quote currency. */
  amount: number
  /** The buyer was the maker: the taker sold. */
  side: 'buy' | 'sell'
  at: number | undefined
}

export interface TradesReading {
  /** Newest first. */
  trades: readonly ViewTrade[]
  buyAmount: number
  sellAmount: number
  /** The buy share of the amount; undefined without trades (never 50/50 by default). */
  buyShare: number | undefined
  skipped: number
}

function tradeOf(row: unknown): ViewTrade | undefined {
  if (!isRecord(row)) return undefined
  const price = numberOf(row['price'])
  const quantity = numberOf(first(row, ['qty', 'quantity']))
  if (price === undefined || quantity === undefined || price <= 0 || quantity <= 0) return undefined
  const maker = first(row, ['maker', 'm', 'isBuyerMaker'])
  const id = first(row, ['tradeId', 'id'])
  return {
    id: typeof id === 'string' || typeof id === 'number' ? String(id) : undefined,
    price,
    quantity,
    amount: price * quantity,
    side: maker === true ? 'sell' : 'buy',
    at: utcMomentOf(first(row, ['eventTime', 'time', 'T'])),
  }
}

export function tradesOf(data: unknown): TradesReading | undefined {
  const rows = listIn(data, 'trades')
  if (rows === undefined) return undefined
  const trades = rows.flatMap((row) => {
    const trade = tradeOf(row)
    return trade === undefined ? [] : [trade]
  })
  const sum = (side: ViewTrade['side']): number =>
    trades.filter((trade) => trade.side === side).reduce((total, trade) => total + trade.amount, 0)
  const buyAmount = sum('buy')
  const sellAmount = sum('sell')
  return {
    trades: trades.toSorted((a, b) => (b.at ?? 0) - (a.at ?? 0)),
    buyAmount,
    sellAmount,
    buyShare: buyAmount + sellAmount > 0 ? buyAmount / (buyAmount + sellAmount) : undefined,
    skipped: rows.length - trades.length,
  }
}

// On-chain flow ------------------------------------------------------------------------------------------

interface ViewTransfer {
  from: string
  to: string
  amount: number | undefined
  asset: string | undefined
  usd: number | undefined
  at: number | undefined
  txHash: string | undefined
}

export interface OnchainReading {
  /** The largest transfers first (by USD value, those without one last). */
  transfers: readonly ViewTransfer[]
  skipped: number
}

/** At most this many transfers are drawn; the list shows them all. */
export const DRAWN_TRANSFERS = 10

/** `0x1234…abcd`: the first six and last four characters of a long address. */
export const shortAddress = (address: string): string =>
  address.length > 12 ? `${address.slice(0, 6)}…${address.slice(-4)}` : address

/** A flow's stroke grows with its value, from 1 to at most 6. */
export const flowWidthOf = (usd: number | undefined): number => Math.min(6, 1 + (usd ?? 0) / 2_000_000)

function transferOf(row: unknown): ViewTransfer | undefined {
  if (!isRecord(row)) return undefined
  const from = row['fromAddress']
  const to = row['toAddress']
  if (typeof from !== 'string' || from.trim() === '' || typeof to !== 'string' || to.trim() === '') return undefined
  const asset = row['asset']
  const hash = row['txHash']
  return {
    from: from.trim(),
    to: to.trim(),
    amount: numberOf(row['amount']),
    asset: typeof asset === 'string' && asset !== '' ? asset : undefined,
    usd: numberOf(first(row, ['valueUsd', 'amountUsd'])),
    at: utcMomentOf(row['blockTime']),
    txHash: typeof hash === 'string' && hash !== '' ? hash : undefined,
  }
}

export function onchainOf(data: unknown): OnchainReading | undefined {
  const rows = listIn(data, 'transfers')
  if (rows === undefined) return undefined
  const transfers = rows.flatMap((row) => {
    const transfer = transferOf(row)
    return transfer === undefined ? [] : [transfer]
  })
  return {
    transfers: transfers.toSorted((a, b) => (b.usd ?? -1) - (a.usd ?? -1)),
    skipped: rows.length - transfers.length,
  }
}

// Counterfactual replay ----------------------------------------------------------------------------------

function trackOf(data: Fields, key: string, length: number): number[] {
  const values = data[key]
  if (!Array.isArray(values) || values.length !== length) {
    throw new TypeError(`The replay's ${key} is not ${String(length)} numbers.`)
  }
  return values.map((value) => {
    if (typeof value !== 'number' || !Number.isFinite(value)) throw new TypeError(`The replay's ${key} has a gap.`)
    return value
  })
}

/**
 * A counterfactual replay: one finite number per moment on every track, and whether the backend claims
 * a cause. Anything less is not a replay.
 */
export function replayFrom(data: unknown): Replay {
  if (!isRecord(data) || typeof data['symbol'] !== 'string') throw new TypeError('The replay has no pair.')
  const stamps = data['timestamps']
  if (!Array.isArray(stamps)) throw new TypeError('The replay has no moments.')
  const times = stamps.map((stamp) => {
    const at = utcMomentOf(stamp)
    if (at === undefined) throw new TypeError('A moment of the replay is not a time.')
    return at
  })
  const causalClaim = data['causalClaim']
  if (typeof causalClaim !== 'boolean') throw new TypeError('The replay does not say whether it claims a cause.')
  const narrative = data['narrative']
  return {
    symbol: data['symbol'],
    targetAt: utcMomentOf(data['targetTime']),
    times,
    realPrices: trackOf(data, 'realPrices', times.length),
    counterfactualPrices: trackOf(data, 'counterfactualPrices', times.length),
    realRsi: trackOf(data, 'realRsi', times.length),
    counterfactualRsi: trackOf(data, 'counterfactualRsi', times.length),
    narrative: typeof narrative === 'string' ? narrative : '',
    causalClaim,
  }
}
