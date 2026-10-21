import {
  caseOutcomeOf,
  caseOutcomeText,
  caseSimilarityOf,
  modelPredictionOf,
  momentOf,
  nodeTypeText,
  type EvidenceNode,
} from '@/domains/cognition'
import { formatNumber } from '@/shared/lib/format'
import { Button, KeyValueList, Sparkline, Tag } from '@/shared/ui'

import { localTime } from './format'

type Fields = Readonly<Record<string, unknown>>
const isRecord = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)
const recordsOf = (payload: unknown): Fields[] =>
  (Array.isArray(payload) ? payload : [payload]).filter((item): item is Fields => isRecord(item))

const numberOf = (value: unknown): number | undefined => {
  if (typeof value === 'number') return Number.isFinite(value) ? value : undefined
  if (typeof value !== 'string' || value.trim() === '') return undefined
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : undefined
}
const textOf = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value.trim() : undefined

/** `0x12ab…ef90`: an address or hash shortened, whole on hover. */
const shortened = (value: string): string => (value.length <= 14 ? value : `${value.slice(0, 6)}…${value.slice(-4)}`)
const at = (value: unknown): string => {
  const moment = momentOf(value)
  return moment === undefined ? '时间未知' : localTime(moment)
}

const PROVENANCE_TONE = { OBSERVED: 'ok', DERIVED: 'info', SYNTHETIC: 'warning', UNKNOWN: 'neutral' } as const

function KlineBody({ payload }: { payload: unknown }): React.JSX.Element {
  const records = recordsOf(payload)
  const closes = records
    .map((record) => numberOf(record['close']))
    .filter((close): close is number => close !== undefined)
  const interval = textOf(records[0]?.['interval'])
  // Oldest first, whichever order the backend listed them in.
  const ordered = records
    .map((record) => ({ at: momentOf(record['openTime']), close: numberOf(record['close']) }))
    .filter((point): point is { at: number; close: number } => point.at !== undefined && point.close !== undefined)
    .toSorted((a, b) => a.at - b.at)
  const first = ordered[0]?.close
  const last = ordered.at(-1)?.close
  const change = first !== undefined && last !== undefined && first > 0 ? ((last - first) / first) * 100 : undefined
  return (
    <div className="flex flex-wrap items-center gap-4 text-sm">
      <KeyValueList
        items={[
          { key: '周期', value: interval ?? '未提供' },
          { key: '样本', value: `${String(records.length)} 根` },
          {
            key: '区间变幅',
            value: change === undefined ? '无法计算' : `${change > 0 ? '+' : ''}${change.toFixed(2)}%`,
          },
        ]}
      />
      {ordered.length > 1 && closes.length > 1 && (
        <Sparkline
          values={ordered.map((point) => point.close)}
          label={`K 线收盘价走势，${String(ordered.length)} 根`}
        />
      )}
    </div>
  )
}

/** Total quantity on one side of an order book (`[[price, qty], …]`); an unreadable level is skipped. */
function sideVolume(side: unknown): number | undefined {
  if (!Array.isArray(side)) return undefined
  const quantities = side.map((level: unknown) => (Array.isArray(level) ? numberOf(level[1]) : undefined))
  const known = quantities.filter((quantity): quantity is number => quantity !== undefined)
  return known.length === 0 ? undefined : known.reduce((sum, quantity) => sum + quantity, 0)
}

function OrderbookBody({ payload, provenance }: { payload: unknown; provenance: string }): React.JSX.Element {
  const book = isRecord(payload) ? payload : {}
  const bids = sideVolume(book['bids'])
  const asks = sideVolume(book['asks'])
  const imbalance =
    bids !== undefined && asks !== undefined && bids + asks > 0 ? (bids - asks) / (bids + asks) : undefined
  return (
    <div className="flex flex-col gap-2 text-sm">
      {provenance === 'SYNTHETIC' && (
        <p className="text-warning-fg">当前盘口为系统合成数据，仅供示意，不代表真实挂单。</p>
      )}
      {provenance === 'UNKNOWN' && <p className="text-warning-fg">盘口来源未声明，暂不作为真实观测使用。</p>}
      <KeyValueList
        items={[
          { key: '买单量', value: bids === undefined ? '未提供' : formatNumber(bids, 4) },
          { key: '卖单量', value: asks === undefined ? '未提供' : formatNumber(asks, 4) },
          { key: '不平衡度', value: imbalance === undefined ? '无法计算' : `${(imbalance * 100).toFixed(1)}%` },
        ]}
      />
    </div>
  )
}

/** Total quantity of the trades whose quantity can be read. */
const volume = (list: Fields[]): number => list.reduce((sum, trade) => sum + (numberOf(trade['q']) ?? 0), 0)

function TradeBurstBody({ payload }: { payload: unknown }): React.JSX.Element {
  const trades = recordsOf(payload)
  // `m` is true when the buyer was the maker: the aggressor sold.
  const sells = trades.filter((trade) => trade['m'] === true)
  const buys = trades.filter((trade) => trade['m'] === false)
  return (
    <div className="flex flex-col gap-2 text-sm">
      <p className="text-text-2">
        买入 {buys.length} 笔（{formatNumber(volume(buys), 4)}）· 卖出 {sells.length} 笔（
        {formatNumber(volume(sells), 4)}）
        {trades.length > buys.length + sells.length &&
          ` · 方向未知 ${String(trades.length - buys.length - sells.length)} 笔`}
      </p>
      <ul className="flex flex-col gap-0.5 text-xs text-text-2">
        {trades.slice(0, 8).map((trade, index) => (
          // Trades come in their recorded order and are never reordered here.
          <li key={`${String(trade['T'])}-${String(index)}`} className="tabular">
            {numberOf(trade['p']) === undefined ? '价格未知' : formatNumber(numberOf(trade['p']) ?? 0, 2)} ×{' '}
            {numberOf(trade['q']) === undefined ? '数量未知' : formatNumber(numberOf(trade['q']) ?? 0, 4)} ·{' '}
            {trade['m'] === true ? '卖出' : trade['m'] === false ? '买入' : '方向未知'} · {at(trade['T'])}
          </li>
        ))}
      </ul>
    </div>
  )
}

function OnChainBody({ payload }: { payload: unknown }): React.JSX.Element {
  return (
    <ul className="flex flex-col gap-2 text-xs text-text-2">
      {recordsOf(payload).map((transfer, index) => {
        const usd = numberOf(transfer['valueUsd'])
        const from = textOf(transfer['fromAddress'])
        const to = textOf(transfer['toAddress'])
        const hash = textOf(transfer['txHash'])
        const confirmations = numberOf(transfer['confirmations'])
        return (
          <li key={hash ?? String(index)} className="flex flex-col gap-0.5">
            <span className="text-text-1">
              {numberOf(transfer['amount']) === undefined
                ? '数量未知'
                : formatNumber(numberOf(transfer['amount']) ?? 0, 4)}{' '}
              {textOf(transfer['asset']) ?? ''}
              {usd !== undefined && ` · $${formatNumber(usd, 0)}`}
              {usd !== undefined && usd > 100_000 && <span className="ml-1 text-warning-fg">大额</span>}
            </span>
            <span title={`${from ?? '未知'} → ${to ?? '未知'}`}>
              {from === undefined ? '来源地址未知' : shortened(from)} →{' '}
              {to === undefined ? '去向地址未知' : shortened(to)}
            </span>
            <span>
              确认数 {confirmations === undefined ? '未提供' : String(confirmations)}
              {hash !== undefined && <span title={hash}> · 交易 {shortened(hash)}</span>} · {at(transfer['blockTime'])}
            </span>
          </li>
        )
      })}
    </ul>
  )
}

function CaseBody({ payload, nodeId }: { payload: unknown; nodeId: string }): React.JSX.Element {
  const fields = isRecord(payload) ? payload : {}
  const similarity = caseSimilarityOf(fields)
  const features = numberOf(fields['featuresCount'])
  const price = numberOf(fields['trigger_price'] ?? fields['triggerPrice'])
  return (
    <KeyValueList
      items={[
        { key: '案例', value: <span className="font-mono break-all">{textOf(fields['caseId']) ?? nodeId}</span> },
        { key: '匹配维度', value: features === undefined ? '未提供' : `${String(features)} 维` },
        { key: '案例触发价', value: price === undefined ? '未提供' : formatNumber(price, 2) },
        { key: '30 分钟后变幅', value: caseOutcomeText(caseOutcomeOf(fields)) },
        {
          key: '相似度',
          value: (
            <span title="1/(1+L2 距离)，不是胜率">
              {similarity === undefined ? '相似度未知' : `L2 距离映射分数 ${similarity.toFixed(4)}`}
            </span>
          ),
        },
      ]}
    />
  )
}

function PredictionBody({ payload }: { payload: unknown }): React.JSX.Element {
  const prediction = modelPredictionOf(payload)
  return (
    <div className="flex flex-col gap-2 text-sm">
      <KeyValueList
        items={[
          { key: '模型', value: prediction.model },
          { key: '方向', value: prediction.direction },
          { key: '记录分数', value: prediction.score },
          { key: '模型版本', value: prediction.version },
          { key: '信号时间', value: prediction.at === undefined ? '时间未知' : localTime(prediction.at) },
        ]}
      />
      <output className="text-xs text-warning-fg">{prediction.semantics}</output>
    </div>
  )
}

/** The plain values of evidence without a reading of its own (features, market events, …). */
function PlainBody({ payload }: { payload: unknown }): React.JSX.Element {
  const records = recordsOf(payload)
  const first = records[0] ?? {}
  const items = Object.entries(first).flatMap(([key, value]) =>
    typeof value === 'number' || typeof value === 'string' || typeof value === 'boolean'
      ? [{ key, value: String(value) }]
      : [],
  )
  return (
    <div className="flex flex-col gap-1 text-sm">
      {records.length > 1 && <p className="text-xs text-text-3">共 {records.length} 条记录，以下为第一条</p>}
      {items.length === 0 ? <p className="text-text-3">没有可显示的字段</p> : <KeyValueList items={items} />}
    </div>
  )
}

function Body({ node }: { node: EvidenceNode }): React.JSX.Element {
  if (!node.readable) return <p className="text-sm text-warning-fg">载荷数据解析错误</p>
  switch (node.nodeType) {
    case 'KLINE_SNAPSHOT':
      return <KlineBody payload={node.payload} />
    case 'ORDERBOOK_SNAPSHOT':
      return <OrderbookBody payload={node.payload} provenance={node.provenance} />
    case 'TRADE_BURST':
      return <TradeBurstBody payload={node.payload} />
    case 'ON_CHAIN_EVENT':
      return <OnChainBody payload={node.payload} />
    case 'CASE_HISTORY':
      return <CaseBody payload={node.payload} nodeId={node.nodeId} />
    case 'MODEL_PREDICTION':
      return <PredictionBody payload={node.payload} />
    default:
      return <PlainBody payload={node.payload} />
  }
}

export interface EvidenceCardProps {
  node: EvidenceNode
  /** Cited, hovered or focused in the narrative right now. */
  highlighted: boolean
  /** Where on the market chart the evidence points, when it points somewhere. */
  location: { symbol: string; at: number } | undefined
  onLocate: (node: EvidenceNode) => void
}

/**
 * One piece of evidence: its kind, id, where it came from and how much the engine leaned on it, then a
 * reading of its own kind. Synthetic evidence is set back visually. The wrapper carries no role.
 */
export function EvidenceCard({ node, highlighted, location, onLocate }: EvidenceCardProps): React.JSX.Element {
  return (
    <div
      id={`evidence-${node.nodeId}`}
      className={`flex scroll-mt-4 flex-col gap-2 rounded-control border p-3 transition-colors duration-150 ${
        highlighted ? 'border-brand bg-brand/8' : 'border-rule'
      } ${node.provenance === 'SYNTHETIC' ? 'opacity-70' : ''}`}
    >
      <div className="flex flex-wrap items-center gap-2 text-xs">
        <span className="font-semibold text-text-1">{nodeTypeText(node.nodeType)}</span>
        <Tag tone={PROVENANCE_TONE[node.provenance]}>{node.provenance}</Tag>
        {node.relevance !== undefined && (
          <span className="text-text-3">节点重要程度 {(node.relevance * 100).toFixed(0)}%</span>
        )}
        <span className="w-full font-mono break-all text-text-3">{node.nodeId}</span>
      </div>
      <Body node={node} />
      {location !== undefined && (
        <Button size="sm" variant="ghost" className="self-start" onClick={() => onLocate(node)}>
          在 K 线看 {location.symbol} · {localTime(location.at)}
        </Button>
      )}
    </div>
  )
}
