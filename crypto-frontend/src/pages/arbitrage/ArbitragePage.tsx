import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'

import {
  arbitrageQueryOf,
  arbitrageSearchOf,
  exchangeName,
  frequencyText,
  hasConditions,
  KNOWN_EXCHANGES,
  netStats,
  type ArbitrageQuery,
  type ArbitrageSearch,
  type ArbitrageSnapshot,
  type SourceHealth,
} from '@/domains/arbitrage'
import { CopilotLaunchButton } from '@/domains/cognition'
import { COINS } from '@/domains/market'
import { useNow } from '@/shared/lib/clock'
import { failureText } from '@/shared/lib/errors'
import { formatAge, formatNumber } from '@/shared/lib/format'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, FreshnessStamp, Notice, PageHeader, Panel, StatStrip } from '@/shared/ui'

import { ActivityBoard } from './ActivityBoard'
import { ArbitrageFilters } from './ArbitrageFilters'
import { netTone, pctText, timeText } from './format'
import { OpportunityTable } from './OpportunityTable'
import { useArbitrage } from './use-arbitrage'

/** What the address says, as text; the page reads and checks it. */
export type ArbitrageAddress = ArbitrageSearch

export interface ArbitragePageProps {
  platform: Platform
  address: ArbitrageAddress
  onAddress: (next: ArbitrageAddress) => void
}

const countText = (value: number | undefined): string => (value === undefined ? '—' : formatNumber(value, 0))

function healthText(name: string, health: SourceHealth): string {
  const state = health.enabled === undefined ? '开关状态未知' : health.enabled ? '已开启' : '未开启'
  const recent = health.recent === undefined ? '' : health.recent ? ' · 最近有数据' : ' · 最近无数据'
  return `${name}：${state} · 窗口内 ${countText(health.count)} 条${recent}`
}

function emptyText(query: ArbitrageQuery, snapshot: ArbitrageSnapshot | undefined): string {
  if (hasConditions(query)) return '当前条件没有匹配的套利机会。'
  if (snapshot?.independent.recent === false && snapshot.mainline.recent === false) {
    return `两个来源最近都没有产生机会${snapshot.independent.enabled === false ? '（独立套利作业未开启）' : ''}。`
  }
  return '最近窗口内暂无可展示的套利机会。'
}

/**
 * Arbitrage monitoring: which cross-exchange spreads are still worth something after the round-trip
 * cost, and how fresh that is. Figures are net spreads; the backend's own averages mix gross and net
 * spreads and are only given as such. Opportunities arrive by push while the page is open and are read
 * on a timer besides; the conditions live in the address.
 */
export function ArbitragePage({ platform, address, onAddress }: ArbitragePageProps): React.JSX.Element {
  const query = arbitrageQueryOf(address)
  const view = useArbitrage(platform, query)
  const now = useNow()
  const narrow = !useMediaQuery('(min-width: 768px)')
  const { read } = view
  const snapshot = view.denied ? undefined : read.data
  const stats = netStats(view.items)
  const setQuery = (next: ArbitrageQuery): void => {
    onAddress(arbitrageSearchOf(next))
  }
  const retry = (): void => {
    void read.refetch()
  }
  const symbols = [
    ...new Set([
      ...(query.symbol === undefined ? [] : [query.symbol]),
      ...(snapshot?.symbols.map((activity) => activity.symbol) ?? []),
      ...COINS.map((coin) => coin.symbol),
    ]),
  ]
  // Exchanges in lower case, as the backend writes and matches them; each once.
  const exchanges = [
    ...new Set(
      [
        ...KNOWN_EXCHANGES,
        ...view.items.flatMap((item) => [item.low.exchange ?? [], item.high.exchange ?? []].flat()),
        ...(query.exchange === undefined ? [] : [query.exchange]),
      ].map((exchange) => exchange.toLowerCase()),
    ),
  ]
  // The backend counts by one exchange and by each source's own spread; with a route or a net minimum the
  // table narrows further, so the count shown is the table's own.
  const narrowedHere = query.route !== undefined || query.minNet > 0
  const shownTotal = narrowedHere ? view.items.length : snapshot?.summary.total
  const readAge = read.dataUpdatedAt === 0 || snapshot === undefined ? undefined : formatAge(read.dataUpdatedAt, now)

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="套利监控"
        actions={
          <>
            {view.denied && (
              <Button size="sm" disabled={read.isFetching} onClick={retry}>
                重新检查权限
              </Button>
            )}
            <CopilotLaunchButton
              input={{
                kind: 'ARBITRAGE',
                symbol: query.symbol,
                sourceRoute: '/arbitrage',
                label: `来自套利监控 · ${query.symbol ?? '全市场'}`,
                initialMessage: '请结合跨所套利事件、K 线、资金费率和相关预警，评估当前机会与风险，仅提供只读建议。',
              }}
            />
          </>
        }
      />
      <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-text-3">
        <FreshnessStamp
          freshness={view.live ? 'fresh' : 'polling'}
          age={view.live ? '实时推送已连接，每 60 秒核对一次汇总' : '实时推送未连接，每 30 秒读取一次'}
        />
        <span>最近读取 {readAge ?? '—'}</span>
        <span>最近实时事件 {view.lastPushAt === undefined ? '暂无' : timeText(view.lastPushAt)}</span>
      </p>

      {view.denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权查看套利机会">
          读到的机会与实时推送都不会显示，也不再定时读取。权限调整后点「重新检查权限」。
        </Notice>
      ) : (
        <>
          {read.isError && snapshot !== undefined && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="刷新失败">
              保留 {formatAge(read.dataUpdatedAt, now)}读到的快照；实时事件不代表汇总已更新。{failureText(read.error)}
              <Button size="sm" variant="ghost" disabled={read.isFetching} onClick={retry}>
                重试
              </Button>
            </Notice>
          )}
          {snapshot === undefined ? (
            read.isError ? (
              <ErrorState title="套利机会读取失败" onRetry={retry} retrying={read.isFetching}>
                {failureText(read.error)}
              </ErrorState>
            ) : (
              <div aria-busy="true" className="flex flex-col gap-3">
                <span className="sr-only">正在读取套利机会</span>
                <div aria-hidden="true" className="h-24 animate-pulse rounded-panel bg-ink-2" />
                <div aria-hidden="true" className="h-48 animate-pulse rounded-panel bg-ink-2" />
              </div>
            )
          ) : (
            <>
              <section aria-label="净价差结论" className="flex flex-col gap-2">
                <StatStrip
                  stats={[
                    {
                      label: '窗口内机会',
                      value: countText(shownTotal),
                      note: narrowedHere
                        ? `已加载机会中符合全部条件的（最多加载 120 条）；后端按单一交易所与各自口径计 ${countText(snapshot.summary.total)} 条`
                        : `近 ${String(query.hours)} 小时 · 其中最近 24 小时 ${countText(snapshot.summary.last24h)} · 按读取计，不含之后的实时推送`,
                    },
                    {
                      label: '平均净价差',
                      value: <span className={netTone(stats?.mean)}>{pctText(stats?.mean)}</span>,
                      note: '已加载机会中净价差已知者的均值；无成本分解的按 0.25% 估算',
                    },
                    {
                      label: '最大净价差',
                      value: <span className={netTone(stats?.max)}>{pctText(stats?.max)}</span>,
                      note: `已加载 ${String(view.items.length)} 条（最多 120 条）`,
                    },
                    {
                      label: '套利频率',
                      value: frequencyText(snapshot.summary.total, query.hours),
                      note: `${String(query.hours)} 小时窗口内，按后端读取计数`,
                    },
                  ]}
                />
                <p className="text-xs text-text-3">
                  后端汇总：净价差平均 {pctText(snapshot.summary.net.avgPct)} · 最大{' '}
                  {pctText(snapshot.summary.net.maxPct)}
                  ；毛价差（独立作业，未扣成本）平均 {pctText(snapshot.summary.gross.avgPct)} · 最大{' '}
                  {pctText(snapshot.summary.gross.maxPct)} · 活跃交易对 {countText(snapshot.summary.activeSymbols)} ·
                  最近机会 {timeText(snapshot.summary.latestAt)}
                </p>
              </section>
              <ActivityBoard
                snapshot={snapshot}
                query={query}
                onRoute={(route) => {
                  setQuery({ ...query, route, exchange: undefined })
                }}
                onSymbol={(symbol) => {
                  setQuery({ ...query, symbol })
                }}
              />
            </>
          )}
          <Panel
            title="套利机会"
            question="毛价差 − 往返成本 = 净价差"
            primary
            tools={
              <Button size="sm" variant="ghost" disabled={read.isFetching} onClick={retry}>
                <ArrowClockwiseIcon size={14} aria-hidden="true" />
                刷新
              </Button>
            }
          >
            <div className="flex flex-col gap-4">
              <ArbitrageFilters query={query} symbols={symbols} exchanges={exchanges} onQuery={setQuery} />
              {query.route !== undefined && (
                <p className="text-xs text-text-3">
                  后端只能按一个交易所筛选：先按买入所 {exchangeName(query.route.low)} 读取，再在读到的机会中按卖出所{' '}
                  {exchangeName(query.route.high)} 过滤。
                </p>
              )}
              {snapshot !== undefined && (
                <OpportunityTable
                  items={view.items}
                  narrow={narrow}
                  empty={<p className="px-3.5 py-6 text-sm text-text-3">{emptyText(query, snapshot)}</p>}
                />
              )}
              <p className="text-xs text-text-3">
                「估算」：来源没有给出成本分解，往返成本按双边吃单各 0.1% 加滑点 0.05% 共 0.25%
                估算。主链预警的价差已扣除成本，不再重复扣减。
              </p>
            </div>
          </Panel>
          {snapshot !== undefined && (
            <section aria-label="来源健康" className="flex flex-col gap-1 text-xs text-text-2">
              <p>{healthText('独立套利作业', snapshot.independent)}</p>
              <p>{healthText('主链实时套利预警', snapshot.mainline)}</p>
            </section>
          )}
        </>
      )}
    </div>
  )
}
