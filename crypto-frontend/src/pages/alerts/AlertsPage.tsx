import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { lazy, Suspense, useState } from 'react'

import {
  alertQueries,
  alertQueryOf,
  alertSearchOf,
  EXPIRY_DAYS,
  hasConditions,
  LIFECYCLE_TEXT,
  type AlertQuery,
  type AlertRecord,
  type AlertSearch,
  type StatusFilter,
} from '@/domains/alerts'
import { CopilotLaunchButton, useLaunchCopilot } from '@/domains/cognition'
import { marketQueries } from '@/domains/market'
import { hasAnyRole, sessionQueries } from '@/domains/session'
import { isAccessDenied, useView } from '@/shared/lib/errors'
import { formatNumber } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, ConfirmDialog, DockTopic, EmptyState, ErrorState, Notice, PageHeader, Tabs } from '@/shared/ui'

import { AlertFilters } from './AlertFilters'
import { AlertTable } from './AlertTable'
import { useAlertActions } from './use-alert-actions'
import { useAlertFeed } from './use-alert-feed'

// The detail (with the Markdown of its explanation) and the routing tab load when first shown, so the
// list does not carry them.
const AlertDetail = lazy(() => import('./AlertDetail').then((module) => ({ default: module.AlertDetail })))
const AlertWhy = lazy(() => import('./WhyReport').then((module) => ({ default: module.AlertWhy })))
const RoutingPanel = lazy(() => import('./RoutingPanel').then((module) => ({ default: module.RoutingPanel })))

/** Shown while a part of the page loads. */
const loading = <p className="py-6 text-sm text-text-3">读取中…</p>

/** The address of the workspace: the list's query, the alert whose detail is open, and the tab. */
export interface AlertsAddress extends AlertSearch {
  /** The record id of the alert shown in the evidence dock. */
  alert?: string | undefined
  /** `routing` for the notification routing tab. */
  tab?: string | undefined
  /** `why` to show the alert's Why report rather than its detail. */
  view?: string | undefined
}

export interface AlertsPageProps {
  platform: Platform
  address: AlertsAddress
  onAddress: (address: AlertsAddress) => void
}

const STATUS_TABS: readonly StatusFilter[] = ['open', 'acked', 'resolved', 'all']
const STATUS_LABEL: Readonly<Record<StatusFilter, string>> = { ...LIFECYCLE_TEXT, all: '全部' }
/** Roles that may purge expired alerts (backend SecurityConfig). */
const PURGERS = ['ROLE_ADMIN', 'ROLE_OPS']

/** An event handler that runs `work` and lets it finish on its own; `work` reports its own outcome. */
const later = (work: () => Promise<unknown>) => (): void => {
  void work()
}

/** A batch or a deletion waiting for the reader to confirm it. */
type Pending = { kind: 'remove'; records: AlertRecord[] } | { kind: 'purge' }

const recordIdOf = (value: string | undefined): number | undefined => {
  const id = Number(value)
  return Number.isSafeInteger(id) && id > 0 ? id : undefined
}

/** The investigation's question about one alert. */
const diagnosis = (record: AlertRecord): string =>
  `我想对预警 [${record.type === '' ? '未命名预警' : record.type}] (${record.symbol ?? '未知交易对'}) 进行深入诊断。` +
  `触发价格是 ${record.price === undefined ? '未知' : String(record.price)}，` +
  `异常涨跌幅是 ${record.changePercent === undefined ? '未知' : String(record.changePercent)}%。` +
  '请先查询项目内证据，再给出只读判断和后续验证建议。'

/**
 * The alerts workspace: which alerts need handling, and how far each has got (open → acknowledged →
 * resolved). Every condition lives in the address; new alerts are announced rather than inserted; one
 * alert's detail opens in the evidence dock. A second tab holds the notification routing.
 */
export function AlertsPage({ platform, address, onAddress }: AlertsPageProps): React.JSX.Element {
  const client = useQueryClient()
  const navigate = useNavigate()
  const launch = useLaunchCopilot()
  const query = alertQueryOf(address)
  const tab = address.tab === 'routing' ? 'routing' : 'alerts'
  const openId = recordIdOf(address.alert)
  const showsWhy = address.view === 'why'
  const profile = useQuery(sessionQueries.me(platform)).data
  const mayPurge = profile !== undefined && hasAnyRole(profile.roles, PURGERS)
  const watchlist = useQuery(marketQueries.watchlist(platform)).data
  const symbols = watchlist?.available.map((pair) => pair.symbol) ?? []

  const recordsQuery = useQuery({ ...alertQueries.records(platform, query), enabled: tab === 'alerts' })
  const records = useView(recordsQuery)
  const counts = useView(useQuery({ ...alertQueries.counts(platform, query), enabled: tab === 'alerts' }))
  const feed = useAlertFeed(platform)
  const actions = useAlertActions(platform)
  const [pending, setPending] = useState<Pending | undefined>(undefined)

  // The selection belongs to the rows it was made on: another page or condition starts with none.
  const queryKey = JSON.stringify(query)
  const [selection, setSelection] = useState<{ key: string; ids: ReadonlySet<number> }>({
    key: queryKey,
    ids: new Set(),
  })
  const selected = selection.key === queryKey ? selection.ids : new Set<number>()
  const select = (ids: ReadonlySet<number>): void => {
    setSelection({ key: queryKey, ids })
  }

  const go = (next: Partial<AlertsAddress>): void => {
    onAddress({ ...alertSearchOf(query), alert: address.alert, tab: address.tab, view: address.view, ...next })
  }
  const setQuery = (next: AlertQuery): void => {
    go(alertSearchOf(next))
  }
  const open = (record: AlertRecord): void => {
    go({ alert: String(record.recordId), view: undefined })
  }
  const trace = (record: AlertRecord): void => {
    go({ alert: String(record.recordId), view: 'why' })
  }
  const explain = (record: AlertRecord): void => {
    launch?.({
      kind: 'ALERT',
      symbol: record.symbol,
      alertId: record.alertId,
      alertRecordId: record.recordId,
      at: record.triggeredAt,
      sourceRoute: '/alerts',
      label: `来自预警列表 · ${record.symbol ?? '未知交易对'}`,
      initialMessage: diagnosis(record),
    })
  }
  const toChart = (record: AlertRecord): void => {
    if (record.symbol === undefined) return
    void navigate({
      to: '/market',
      search: { symbol: record.symbol, ...(record.triggeredAt === undefined ? {} : { at: record.triggeredAt }) },
    })
  }
  const refreshList = async (): Promise<void> => {
    feed.clear()
    if (query.page !== 1) setQuery({ ...query, page: 1 })
    await client.invalidateQueries({ queryKey: alertQueries.workspace() })
  }

  const rows = records.data?.records ?? []
  const total = records.data?.total
  const pages = total === undefined ? undefined : Math.max(1, Math.ceil(total / query.size))
  const chosen = rows.filter((record) => selected.has(record.recordId))
  const snapshot = rows.find((record) => record.recordId === openId)

  const list = (
    <div className="flex flex-col gap-4 pt-4">
      <nav aria-label="按状态查看" className="flex flex-wrap gap-2">
        {STATUS_TABS.map((status) => {
          const count = status === 'all' || counts.data === undefined ? undefined : counts.data[status]
          return (
            <button
              key={status}
              type="button"
              aria-current={query.status === status ? 'true' : undefined}
              onClick={() => {
                setQuery({ ...query, status, page: 1 })
              }}
              className="inline-flex h-8 items-center gap-2 rounded-control px-3 text-sm text-text-2 hover:bg-ink-2 aria-[current=true]:bg-brand/10 aria-[current=true]:font-semibold aria-[current=true]:text-text-1"
            >
              {STATUS_LABEL[status]}
              {count !== undefined && <span className="text-xs text-text-3 tabular">{formatNumber(count, 0)}</span>}
            </button>
          )
        })}
      </nav>
      <AlertFilters query={query} symbols={symbols} onQuery={setQuery} />
      {feed.fresh > 0 && !records.denied && (
        <output className="flex items-center gap-3 rounded-control border border-brand/40 bg-brand/8 px-3.5 py-2 text-sm text-text-1">
          有 {feed.fresh} 条新预警
          <Button size="sm" variant="ghost" onClick={() => void refreshList()}>
            <ArrowClockwiseIcon size={14} aria-hidden="true" />
            刷新
          </Button>
        </output>
      )}
      {actions.notice !== undefined && (
        <output className={`text-sm ${actions.notice.tone === 'ok' ? 'text-text-2' : 'text-warning-fg'}`}>
          {actions.notice.text}
        </output>
      )}
      {chosen.length > 0 && (
        <div className="flex flex-wrap items-center gap-2 rounded-control bg-ink-2 px-3.5 py-2 text-sm">
          <span>已选 {chosen.length} 条：</span>
          <Button
            size="sm"
            disabled={actions.busy}
            onClick={later(async () => {
              if (await actions.acknowledgeMany(chosen.map((record) => record.recordId))) select(new Set())
            })}
          >
            确认
          </Button>
          <Button
            size="sm"
            disabled={actions.busy}
            onClick={later(async () => {
              if (await actions.resolveMany(chosen.map((record) => record.recordId))) select(new Set())
            })}
          >
            解除
          </Button>
          <Button
            size="sm"
            disabled={actions.busy}
            onClick={() => {
              setPending({ kind: 'remove', records: chosen })
            }}
          >
            删除
          </Button>
        </div>
      )}
      {records.denied ? (
        <Notice tone="warning">当前账号无权查看预警。</Notice>
      ) : records.data === undefined ? (
        records.failed ? (
          <ErrorState
            title="预警读取失败"
            onRetry={() => void recordsQuery.refetch()}
            retrying={recordsQuery.isFetching}
          >
            {recordsQuery.error instanceof Error && !isAccessDenied(recordsQuery.error)
              ? '后端返回的预警分页格式无效，或服务暂不可用。'
              : '请稍后重试。'}
          </ErrorState>
        ) : (
          <p aria-busy="true" className="py-10 text-center text-sm text-text-3">
            读取中…
          </p>
        )
      ) : rows.length === 0 && pages !== undefined && total !== undefined && total > 0 && query.page > pages ? (
        // Past the last page (after the last rows of a page were handled, or from an old address): the
        // alerts are elsewhere, not gone.
        <EmptyState
          title="本页已无记录"
          action={
            <Button
              onClick={() => {
                setQuery({ ...query, page: pages })
              }}
            >
              返回第 {pages} 页
            </Button>
          }
        >
          共 {formatNumber(total, 0)} 条，在前 {pages} 页。
        </EmptyState>
      ) : rows.length === 0 ? (
        hasConditions(query) ? (
          <EmptyState
            title="当前条件下没有预警"
            action={
              <Button
                onClick={() => {
                  setQuery({
                    ...query,
                    symbol: undefined,
                    type: undefined,
                    severity: undefined,
                    read: undefined,
                    since: undefined,
                    page: 1,
                  })
                }}
              >
                清空筛选
              </Button>
            }
          />
        ) : (
          <EmptyState title={`没有${STATUS_LABEL[query.status]}的预警`}>异常规则命中后会在这里出现。</EmptyState>
        )
      ) : (
        <>
          {records.failed && <Notice tone="warning">刷新失败，以下为上次读取的列表。</Notice>}
          <AlertTable
            records={rows}
            selected={selected}
            onSelect={select}
            current={openId}
            busy={actions.busy}
            actions={{
              open,
              trace,
              acknowledge: (record) => void actions.acknowledge(record.recordId),
              resolve: (record) => void actions.resolve(record.recordId),
            }}
          />
        </>
      )}
      {pages !== undefined && total !== undefined && total > 0 && (
        <nav aria-label="分页" className="flex flex-wrap items-center justify-end gap-3 text-sm text-text-2">
          <span>
            共 {formatNumber(total, 0)} 条 · 第 {query.page} / {pages} 页
          </span>
          <Button
            size="sm"
            disabled={query.page <= 1}
            onClick={() => {
              setQuery({ ...query, page: query.page - 1 })
            }}
          >
            上一页
          </Button>
          <Button
            size="sm"
            disabled={query.page >= pages}
            onClick={() => {
              setQuery({ ...query, page: query.page + 1 })
            }}
          >
            下一页
          </Button>
        </nav>
      )}
    </div>
  )

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="预警管理"
        actions={
          <>
            {mayPurge && (
              <Button
                onClick={() => {
                  setPending({ kind: 'purge' })
                }}
              >
                清理过期预警
              </Button>
            )}
            <CopilotLaunchButton
              input={{
                kind: 'GENERAL',
                symbol: query.symbol,
                sourceRoute: '/alerts',
                label: '来自预警管理',
              }}
            />
          </>
        }
      />
      <Tabs
        value={tab}
        onChange={(next) => {
          go({ tab: next === 'routing' ? 'routing' : undefined })
        }}
        items={[
          { value: 'alerts', label: '预警', content: list },
          {
            value: 'routing',
            label: '通知路由',
            content: (
              <div className="pt-4">
                <Suspense fallback={loading}>
                  <RoutingPanel platform={platform} />
                </Suspense>
              </div>
            ),
          },
        ]}
      />
      {openId !== undefined && showsWhy && (
        // Keyed by the alert: another alert's report starts afresh (its reads, its verdict, its events).
        <DockTopic key={`why-${String(openId)}`} label="追因">
          <Suspense fallback={loading}>
            <AlertWhy platform={platform} recordId={openId} snapshot={snapshot} />
          </Suspense>
          <Button
            size="sm"
            variant="ghost"
            className="mt-4 self-start"
            onClick={() => {
              go({ alert: undefined, view: undefined })
            }}
          >
            关闭追因
          </Button>
        </DockTopic>
      )}
      {openId !== undefined && !showsWhy && (
        <DockTopic label="预警详情">
          <Suspense fallback={loading}>
            <AlertDetail
              platform={platform}
              recordId={openId}
              snapshot={snapshot}
              busy={actions.busy}
              onAcknowledge={(record) => void actions.acknowledge(record.recordId)}
              onResolve={(record) => void actions.resolve(record.recordId)}
              onExplain={explain}
              onTrace={trace}
              onChart={toChart}
              onRemove={(record) => {
                setPending({ kind: 'remove', records: [record] })
              }}
              onClose={() => {
                go({ alert: undefined, view: undefined })
              }}
            />
          </Suspense>
        </DockTopic>
      )}
      <ConfirmDialog
        open={pending !== undefined}
        onOpenChange={(next) => {
          if (!next) setPending(undefined)
        }}
        title={pending?.kind === 'purge' ? '清理过期预警' : '删除预警'}
        description={
          pending?.kind === 'purge'
            ? `删除创建时间早于 ${String(EXPIRY_DAYS)} 天的全部预警记录（包括未读与待处理），不可恢复。`
            : `删除选中的 ${String(pending?.records.length ?? 0)} 条预警，不可恢复。`
        }
        confirmLabel={pending?.kind === 'purge' ? '清理' : '删除'}
        {...(pending?.kind === 'purge' ? { confirmWord: '清理' } : {})}
        pending={actions.busy}
        onConfirm={later(async () => {
          if (pending === undefined) return
          if (pending.kind === 'purge') await actions.purgeExpired()
          else if (pending.records.length === 1 && pending.records[0] !== undefined)
            await actions.remove(pending.records[0].recordId)
          else if (await actions.removeMany(pending.records.map((record) => record.recordId))) select(new Set())
          setPending(undefined)
        })}
      />
    </div>
  )
}
