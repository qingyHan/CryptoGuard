import {
  exchangeName,
  type ArbitrageQuery,
  type ArbitrageSnapshot,
  type Route,
  type SpreadStats,
} from '@/domains/arbitrage'
import { Panel } from '@/shared/ui'

import { spreadWords } from './format'

const CHIP =
  'inline-flex items-center gap-2 rounded-control border border-rule bg-ink-1 px-2.5 py-1 text-xs text-text-2 hover:bg-ink-2 aria-pressed:border-brand aria-pressed:bg-brand/10 aria-pressed:text-text-1'

/** Exchanges are the same whatever their case: the address may carry either. */
const same = (a: string, b: string): boolean => a.toLowerCase() === b.toLowerCase()

const countWords = (count: number | undefined): string => (count === undefined ? '次数未知' : `${String(count)} 次`)

/** The spreads of a route or pair, each basis apart (FR-23); 「价差未知」 when neither had a sample. */
function spreadsWords(activity: { gross: SpreadStats; net: SpreadStats }, average: boolean): string {
  const words = [spreadWords('净价差', activity.net, average), spreadWords('毛价差', activity.gross, average)].filter(
    (each) => each !== undefined,
  )
  return words.length === 0 ? '价差未知' : words.join(' · ')
}

export interface ActivityBoardProps {
  snapshot: ArbitrageSnapshot
  query: ArbitrageQuery
  onRoute: (route: Route | undefined) => void
  onSymbol: (symbol: string | undefined) => void
}

/**
 * The busiest routes and pairs of the window (the backend's top eight of each, by count, then by the
 * largest net and then gross spread). Choosing one narrows the page to it; choosing it again lets go.
 * Net spreads (mainline) and gross spreads (independent job, before costs) are shown apart.
 */
export function ActivityBoard({ snapshot, query, onRoute, onSymbol }: ActivityBoardProps): React.JSX.Element {
  const chosen = (route: Route): boolean =>
    query.route !== undefined && same(query.route.low, route.low) && same(query.route.high, route.high)
  return (
    <div className="grid gap-6 lg:grid-cols-2">
      <Panel title="活跃路线" question="按出现次数排序，其次净价差、毛价差的峰值">
        {snapshot.routes.length === 0 ? (
          <p className="text-sm text-text-3">窗口内没有活跃路线。</p>
        ) : (
          <ul aria-label="活跃路线" className="flex flex-wrap gap-2">
            {snapshot.routes.map((activity) => (
              <li key={`${activity.route.low}>${activity.route.high}`}>
                <button
                  type="button"
                  aria-pressed={chosen(activity.route)}
                  onClick={() => {
                    onRoute(chosen(activity.route) ? undefined : activity.route)
                  }}
                  className={CHIP}
                >
                  <span className="font-medium text-text-1">
                    {exchangeName(activity.route.low)} → {exchangeName(activity.route.high)}
                  </span>
                  <span className="tabular">
                    {countWords(activity.count)} · {spreadsWords(activity, true)}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </Panel>
      <Panel title="活跃交易对" question="选择即按该交易对筛选">
        {snapshot.symbols.length === 0 ? (
          <p className="text-sm text-text-3">窗口内没有活跃交易对。</p>
        ) : (
          <ul aria-label="活跃交易对" className="flex flex-wrap gap-2">
            {snapshot.symbols.map((activity) => (
              <li key={activity.symbol}>
                <button
                  type="button"
                  aria-pressed={query.symbol === activity.symbol}
                  onClick={() => {
                    onSymbol(query.symbol === activity.symbol ? undefined : activity.symbol)
                  }}
                  className={CHIP}
                >
                  <span className="font-medium text-text-1">{activity.symbol}</span>
                  <span className="tabular">
                    {countWords(activity.count)} · {spreadsWords(activity, false)}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </Panel>
    </div>
  )
}
