import { useMemo } from 'react'

import {
  DRAWN_TRANSFERS,
  flowWidthOf,
  klinesOf,
  onchainOf,
  orderbookOf,
  replayFrom,
  shortAddress,
  tradesOf,
  VIEW_NAME,
  viewKindOf,
  type AnswerView as AnswerViewSpec,
  type DepthStep,
  type ViewKind,
} from '@/domains/cognition'
import { TimeSeriesChart, type ChartSeries } from '@/shared/charts'
import { formatNumber, formatPercent } from '@/shared/lib/format'
import { Caveat, Markdown, ScrollArea, Tag } from '@/shared/ui'

import { ReplayCharts } from './LocalResult'

const RANGE = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

const timeText = (at: number | undefined): string =>
  at === undefined ? '时间未提供' : new Date(at).toLocaleString('zh-CN', { hour12: false })

/** The quote currency a pair is priced in (`BTC-USDT` → `USDT`), when it can be told. */
function quoteOf(symbol: string | undefined): string {
  if (symbol === undefined) return ''
  const dashed = symbol.split('-')
  if (dashed.length > 1) return dashed.at(-1) ?? ''
  return /(USDT|USDC|USD|BTC|ETH)$/.exec(symbol)?.[1] ?? ''
}

function Explained({ children }: { children: string }): React.JSX.Element {
  return <p className="rounded-control bg-ink-2 px-3 py-2 text-xs text-text-2">{children}</p>
}

function KlineView({ data, symbol }: { data: unknown; symbol: string | undefined }): React.JSX.Element {
  const reading = useMemo(() => klinesOf(data), [data])
  const series = useMemo((): readonly ChartSeries[] => {
    if (reading.status !== 'ok') return []
    return [
      { id: 'candles', kind: 'candles', points: reading.candles },
      {
        id: 'volume',
        kind: 'volume',
        // A candle without a volume is left out of the bars, not drawn as zero.
        points: reading.candles.flatMap((candle) =>
          candle.volume === undefined
            ? []
            : [{ at: candle.at, value: candle.volume, rising: candle.close >= candle.open }],
        ),
      },
    ]
  }, [reading])
  if (reading.status === 'empty') return <Explained>暂无 K 线样本，不能据此判断行情。</Explained>
  if (reading.status === 'invalid') return <Explained>K 线证据格式、价格关系或时间顺序异常，暂不绘图。</Explained>
  const first = reading.candles[0]
  const last = reading.candles.at(-1)
  const high = Math.max(...reading.candles.map((candle) => candle.high))
  const low = Math.min(...reading.candles.map((candle) => candle.low))
  const change = first !== undefined && last !== undefined ? (last.close - first.close) / first.close : undefined
  const quote = quoteOf(symbol)
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-text-2 tabular">
        <span>周期 {reading.interval}</span>
        <span>{reading.candles.length} 根</span>
        {first !== undefined && last !== undefined && (
          // The chart's axis shows times only; the evidence may be from another day.
          <span>
            {RANGE.format(first.at)} — {RANGE.format(last.at)}
          </span>
        )}
        {change !== undefined && <span>区间幅度 {formatPercent(change, 2)}</span>}
        <span>
          最高 {formatNumber(high)} {quote}
        </span>
        <span>
          最低 {formatNumber(low)} {quote}
        </span>
      </p>
      <TimeSeriesChart
        label="K 线趋势"
        summary={`${String(reading.candles.length)} 根 ${reading.interval} K 线，最高 ${formatNumber(high)}，最低 ${formatNumber(low)}`}
        series={series}
        height={220}
        valueFormat={(value) => formatNumber(value)}
      />
      {reading.volumeUnknown > 0 && (
        <p className="text-xs text-text-3">{reading.volumeUnknown} 根 K 线成交量未知，未按零成交量绘制。</p>
      )}
    </div>
  )
}

/** A cumulative depth ladder, scaled to the deeper side. */
function DepthLadder({ steps, side, scale }: { steps: readonly DepthStep[]; side: 'bid' | 'ask'; scale: number }) {
  return (
    <ol aria-label={side === 'bid' ? '买盘累计深度' : '卖盘累计深度'} className="flex flex-col gap-0.5">
      {steps.map((step) => (
        <li key={step.price} className="grid grid-cols-[6rem_1fr_5rem] items-center gap-2 text-xs tabular">
          <span className={side === 'bid' ? 'text-up-fg' : 'text-down-fg'}>{formatNumber(step.price)}</span>
          <svg viewBox="0 0 100 6" preserveAspectRatio="none" className="h-2 w-full" aria-hidden="true">
            <rect
              width={scale > 0 ? (step.cumulative / scale) * 100 : 0}
              height={6}
              className={side === 'bid' ? 'fill-up' : 'fill-down'}
            />
          </svg>
          <span className="text-right text-text-2">{formatNumber(step.cumulative, 4)}</span>
        </li>
      ))}
    </ol>
  )
}

const SOURCE_NOTE = {
  observed: undefined,
  synthetic: '当前盘口为系统合成数据，仅供示意，不代表真实挂单。',
  undeclared: '盘口来源未声明，暂不作为真实观测使用。',
} as const

function OrderbookView({ data }: { data: unknown }): React.JSX.Element {
  const book = useMemo(() => orderbookOf(data), [data])
  if (book === undefined) return <Explained>盘口数据格式无法识别。</Explained>
  const scale = Math.max(book.bidTotal, book.askTotal)
  const note = SOURCE_NOTE[book.source]
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-text-2 tabular">
        <Tag tone={book.source === 'observed' ? 'ok' : 'warning'}>{book.provenance ?? 'UNKNOWN'}</Tag>
        <span>中间价 {book.mid === undefined ? '无法计算' : formatNumber(book.mid)}</span>
        <span>买量 {formatNumber(book.bidTotal, 4)}</span>
        <span>卖量 {formatNumber(book.askTotal, 4)}</span>
        {book.imbalance !== undefined && <span>倾斜度 {formatPercent(book.imbalance)}</span>}
      </p>
      {note !== undefined && <Caveat>{note}</Caveat>}
      <div className="grid gap-3 sm:grid-cols-2">
        <DepthLadder steps={book.bids} side="bid" scale={scale} />
        <DepthLadder steps={book.asks} side="ask" scale={scale} />
      </div>
      {book.skipped > 0 && <p className="text-xs text-text-3">{book.skipped} 档缺少价格或数量，未计入深度。</p>}
    </div>
  )
}

function TradesView({ data, symbol }: { data: unknown; symbol: string | undefined }): React.JSX.Element {
  const reading = useMemo(() => tradesOf(data), [data])
  if (reading === undefined) return <Explained>成交数据格式无法识别。</Explained>
  if (reading.buyShare === undefined) return <Explained>这段时间没有可用的成交，不显示买卖占比。</Explained>
  const quote = quoteOf(symbol)
  return (
    <div className="flex flex-col gap-2">
      <p className="flex flex-wrap gap-x-4 gap-y-1 text-xs tabular">
        <span className="text-up-fg">
          买入 {formatNumber(reading.buyAmount)} {quote}（{formatPercent(reading.buyShare)}）
        </span>
        <span className="text-down-fg">
          卖出 {formatNumber(reading.sellAmount)} {quote}（{formatPercent(1 - reading.buyShare)}）
        </span>
      </p>
      <svg viewBox="0 0 100 4" preserveAspectRatio="none" className="h-2 w-full" aria-hidden="true">
        <rect width={reading.buyShare * 100} height={4} className="fill-up" />
        <rect x={reading.buyShare * 100} width={(1 - reading.buyShare) * 100} height={4} className="fill-down" />
      </svg>
      <ScrollArea label="逐笔成交" className="max-h-56 overflow-auto">
        <table className="w-full text-xs tabular">
          <thead className="text-left text-text-3">
            <tr>
              <th className="py-1 font-normal">时间</th>
              <th className="py-1 font-normal">方向</th>
              <th className="py-1 text-right font-normal">价格</th>
              <th className="py-1 text-right font-normal">数量</th>
              <th className="py-1 text-right font-normal">成交额 {quote}</th>
            </tr>
          </thead>
          <tbody>
            {reading.trades.map((trade, index) => (
              <tr key={trade.id ?? index} className="border-t border-rule">
                <td className="py-1">{timeText(trade.at)}</td>
                <td className={trade.side === 'buy' ? 'py-1 text-up-fg' : 'py-1 text-down-fg'}>
                  {trade.side === 'buy' ? '买入' : '卖出'}
                </td>
                <td className="py-1 text-right">{formatNumber(trade.price)}</td>
                <td className="py-1 text-right">{formatNumber(trade.quantity, 4)}</td>
                <td className="py-1 text-right">{formatNumber(trade.amount)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </ScrollArea>
      {reading.skipped > 0 && <p className="text-xs text-text-3">{reading.skipped} 笔缺少价格或数量，未计入。</p>}
    </div>
  )
}

const FLOW_ROW = 22

function OnchainView({ data }: { data: unknown }): React.JSX.Element {
  const reading = useMemo(() => onchainOf(data), [data])
  if (reading === undefined) return <Explained>链上转账数据格式无法识别。</Explained>
  if (reading.transfers.length === 0) return <Explained>没有可用的链上转账。</Explained>
  const drawn = reading.transfers.slice(0, DRAWN_TRANSFERS)
  return (
    <div className="flex flex-col gap-2">
      <svg viewBox={`0 0 320 ${String(drawn.length * FLOW_ROW)}`} className="w-full" aria-hidden="true">
        {drawn.map((transfer, index) => {
          const y = index * FLOW_ROW + FLOW_ROW / 2
          return (
            <g key={transfer.txHash ?? index}>
              <text x={0} y={y + 4} fontSize={10} className="fill-text-2 font-mono">
                {shortAddress(transfer.from)}
              </text>
              <line
                x1={96}
                x2={224}
                y1={y}
                y2={y}
                strokeWidth={flowWidthOf(transfer.usd)}
                className="stroke-brand"
                strokeLinecap="round"
              />
              <text x={232} y={y + 4} fontSize={10} className="fill-text-2 font-mono">
                {shortAddress(transfer.to)}
              </text>
            </g>
          )
        })}
      </svg>
      <ul className="flex flex-col gap-1 text-xs">
        {reading.transfers.map((transfer, index) => (
          <li key={transfer.txHash ?? index} className="flex flex-col gap-0.5 border-t border-rule pt-1">
            <span className="text-text-1 tabular">
              {transfer.amount === undefined ? '数量未提供' : formatNumber(transfer.amount, 4)} {transfer.asset ?? ''}
              {transfer.usd !== undefined && ` · ${formatNumber(transfer.usd)} USD`}
              {transfer.usd !== undefined && transfer.usd > 1_000_000 && ' · 超大额'}
            </span>
            <span className="font-mono break-all text-text-2">
              {transfer.from} → {transfer.to}
            </span>
            <span className="text-text-3">
              {timeText(transfer.at)}
              {transfer.txHash !== undefined && ` · ${transfer.txHash}`}
            </span>
          </li>
        ))}
      </ul>
    </div>
  )
}

function DataView({ data }: { data: unknown }): React.JSX.Element {
  return (
    <ScrollArea preformatted label="原始数据" className="max-h-64 overflow-auto rounded-control bg-ink-2 p-2 text-xs">
      {JSON.stringify(data, null, 2)}
    </ScrollArea>
  )
}

function CounterfactualView({ data }: { data: unknown }): React.JSX.Element {
  const replay = useMemo(() => {
    try {
      return replayFrom(data)
    } catch {
      return undefined
    }
  }, [data])
  if (replay === undefined) return <Explained>反事实回放数据格式无法识别。</Explained>
  return (
    <div className="flex flex-col gap-2">
      <p className="text-xs">
        <Tag tone={replay.causalClaim ? 'warning' : 'neutral'}>{replay.causalClaim ? '声明因果' : '仅相关'}</Tag>
      </p>
      <ReplayCharts replay={replay} />
      {replay.narrative !== '' && <Markdown>{replay.narrative}</Markdown>}
    </div>
  )
}

const RENDER: Readonly<Record<ViewKind, (data: unknown, symbol: string | undefined) => React.JSX.Element>> = {
  kline: (data, symbol) => <KlineView data={data} symbol={symbol} />,
  orderbook: (data) => <OrderbookView data={data} />,
  trades: (data, symbol) => <TradesView data={data} symbol={symbol} />,
  onchain: (data) => <OnchainView data={data} />,
  counterfactual: (data) => <CounterfactualView data={data} />,
  data: (data) => <DataView data={data} />,
}

export interface AnswerViewProps {
  view: AnswerViewSpec
  /** The pair the conversation is about, for the quote currency. */
  symbol: string | undefined
}

/** A chart or a grid of figures an answer carries; an unknown type is shown as its data. */
export function AnswerView({ view, symbol }: AnswerViewProps): React.JSX.Element {
  const kind = viewKindOf(view.type)
  return (
    // A section, not a figure: the charts inside are figures of their own.
    <section
      aria-label={`附带视图：${VIEW_NAME[kind]}`}
      className="flex flex-col gap-2 rounded-control border border-rule p-3"
    >
      <p className="flex flex-wrap items-center gap-2 text-xs">
        <Tag tone="info">{VIEW_NAME[kind]}</Tag>
        {view.title !== undefined && <span className="text-text-1">{view.title}</span>}
      </p>
      {RENDER[kind](view.data, symbol)}
    </section>
  )
}
