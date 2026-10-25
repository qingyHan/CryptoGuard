import { exchangeName, type ArbitrageQuery, type ArbitrageSnapshot, type Route } from '@/domains/arbitrage'
import { Panel } from '@/shared/ui'

import { pctText } from './format'

const CHIP =
  'inline-flex items-center gap-2 rounded-control border border-rule bg-ink-1 px-2.5 py-1 text-xs text-text-2 hover:bg-ink-2 aria-pressed:border-brand aria-pressed:bg-brand/10 aria-pressed:text-text-1'

/** Exchanges are the same whatever their case: the address may carry either. */
const same = (a: string, b: string): boolean => a.toLowerCase() === b.toLowerCase()

const countWords = (count: number | undefined): string => (count === undefined ? '次数未知' : `${String(count)} 次`)

export interface ActivityBoardProps {
  snapshot: ArbitrageSnapshot
  query: ArbitrageQuery
  onRoute: (route: Route | undefined) => void
  onSymbol: (symbol: string | undefined) => void
}

/**
 * The busiest routes and pairs of the window (the backend's top eight of each, by count, then by the
 * largest spread). Choosing one narrows the page to it; choosing it again lets go. Their spreads are
 * the backend's, which mixes gross and net.
 */
export function ActivityBoard({ snapshot, query, onRoute, onSymbol }: ActivityBoardProps): React.JSX.Element {
  const chosen = (route: Route): boolean =>
    query.route !== undefined && same(query.route.low, route.low) && same(query.route.high, route.high)
  return (
    <div className="grid gap-6 lg:grid-cols-2">
      <Panel title="活跃路线" question="按出现次数与最大价差排序（价差为后端口径，毛净混合）">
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
                    {countWords(activity.count)} · 均值 {pctText(activity.avgPct)} · 峰值 {pctText(activity.maxPct)}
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
                    {countWords(activity.count)} · 峰值 {pctText(activity.maxPct)}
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
