import { useQuery } from '@tanstack/react-query'
import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { lazy, Suspense, useState } from 'react'

import { CopilotLaunchButton } from '@/domains/cognition'
import {
  dqAddressOf,
  autonomyForControl,
  dqSearchOf,
  exchangeName,
  reasonName,
  reasonText,
  stateText,
  timelineOf,
  type DqAddress,
  type DqAutonomy,
  type DqQuery,
  type DqSearch,
  type DqTab,
  type DqWorkbench,
} from '@/domains/dq'
import { COINS } from '@/domains/market'
import { hasAnyRole, sessionQueries } from '@/domains/session'
import { useNow } from '@/shared/lib/clock'
import { failureText } from '@/shared/lib/errors'
import { formatAge } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import {
  Button,
  Caveat,
  ErrorState,
  FreshnessStamp,
  KeyValueList,
  Notice,
  PageHeader,
  Panel,
  Tabs,
  Tag,
} from '@/shared/ui'

import { ControlBand } from './ControlBand'
import { countText, scoreText, timeText } from './format'
import { QuarantineRows } from './QuarantineRows'
import { Suspects } from './Suspects'
import { Timeline } from './Timeline'
import { useDqActions } from './use-dq-actions'
import { useDq, type DqLink } from './use-dq'

const CommandDialogs = lazy(() => import('./CommandDialogs').then((module) => ({ default: module.CommandDialogs })))

/** What the address says, as text; the page reads and checks it. */
export type DqPageAddress = DqSearch

export interface DqPageProps {
  platform: Platform
  address: DqPageAddress
  onAddress: (next: DqPageAddress) => void
}

/** Who may take over, release and acknowledge (backend: POST /api/monitor/** is ADMIN or OPS). */
const OPERATORS = ['ROLE_ADMIN', 'ROLE_OPS']

const TAB_TEXT: Readonly<Record<DqTab, string>> = { rows: '隔离明细', suspects: '跨源可疑', timeline: '处置时间线' }

function linkText(link: DqLink): { fresh: boolean; text: string } {
  if (link.status !== 'live') return { fresh: false, text: '实时推送未连接，每 60 秒读取一次' }
  if (!link.subscribed) return { fresh: false, text: '已连接，DQ 主题未订阅，每 60 秒读取一次' }
  return { fresh: true, text: '已连接并订阅 DQ 推送，每 60 秒核对一次汇总' }
}

function DaySummary({ workbench }: { workbench: DqWorkbench }): React.JSX.Element {
  const { summary } = workbench
  return (
    <Panel title="24 小时态势" question="最近 24 小时，不随筛选变化">
      <KeyValueList
        items={[
          { key: '24 小时隔离', value: countText(summary.quarantined24h) },
          { key: '累计隔离', value: countText(summary.total) },
          { key: '影响交易对', value: countText(summary.affectedSymbols) },
          { key: '影响来源', value: countText(summary.affectedSources) },
          { key: '平均被拒 DQ 分', value: scoreText(summary.avgRejectedScore) },
          { key: '最近隔离', value: timeText(summary.latestAt) },
        ]}
      />
    </Panel>
  )
}

function TopReasons({
  workbench,
  query,
  onQuery,
}: {
  workbench: DqWorkbench
  query: DqQuery
  onQuery: (query: DqQuery) => void
}): React.JSX.Element {
  return (
    <Panel title="Top 隔离原因" question="最近 24 小时前 5 位，点选即按该原因筛选">
      {workbench.topReasons.length === 0 ? (
        <p className="text-sm text-text-3">最近窗口内暂无隔离原因统计。</p>
      ) : (
        <ul aria-label="Top 隔离原因" className="flex flex-col gap-2">
          {workbench.topReasons.map((reason) => (
            <li key={reason.code}>
              <button
                type="button"
                aria-pressed={query.reasonCode === reason.code}
                onClick={() => {
                  onQuery({ ...query, reasonCode: reason.code })
                }}
                className="flex w-full items-baseline justify-between gap-3 rounded-control px-2 py-1.5 text-left text-sm hover:bg-ink-2 aria-pressed:bg-tint-brand"
              >
                <span className="min-w-0 truncate text-text-1" title={reason.code}>
                  {reasonName(reason.code)}
                </span>
                <span className="shrink-0 text-xs text-text-2 tabular">
                  {countText(reason.count)} 次 · {countText(reason.symbols)} 对
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </Panel>
  )
}

function AutonomyCheck({ autonomy, failed }: { autonomy: DqAutonomy | undefined; failed: boolean }): React.JSX.Element {
  return (
    <Panel title="自治闭环校验" question="后端期望的处置计划与采集器的实际执行是否一致">
      {autonomy === undefined ? (
        <p className="text-sm text-text-3">{failed ? '自治校验暂不可用。' : '读取中…'}</p>
      ) : (
        <div className="flex flex-col gap-3">
          <KeyValueList
            items={[
              { key: '预期动作', value: stateText(autonomy.expectedAction ?? 'NONE') },
              {
                key: '目标交易所',
                value:
                  autonomy.expectedExchange === undefined ? '见逐项处置范围' : exchangeName(autonomy.expectedExchange),
              },
              { key: '采集角色', value: stateText(autonomy.collectorRole ?? 'UNKNOWN') },
              {
                key: '命令观测',
                value: autonomy.collectorCommandObserved === true ? '已观测' : '未观测',
              },
            ]}
          />
          <div className="flex flex-wrap items-center gap-1.5 text-xs text-text-3">
            预期抑制：
            {autonomy.expectedSuppressedSymbols.length === 0
              ? '无'
              : autonomy.expectedSuppressedSymbols.map((symbol) => <Tag key={symbol}>{symbol}</Tag>)}
          </div>
          {autonomy.reasons.length > 0 && (
            <ul aria-label="自治原因" className="flex flex-col gap-1 text-sm text-critical-fg">
              {autonomy.reasons.map((reason) => (
                <li key={reason}>{reasonText(reason)}</li>
              ))}
            </ul>
          )}
        </div>
      )}
    </Panel>
  )
}

type Command = 'override' | 'release' | 'acknowledge'

/**
 * The quarantine workbench: does someone have to act on data quality now, and why. The answer and the
 * six parts of the control plane it comes from lead; below are the quarantined rows (pushed as they
 * happen), the cross-source suspects and one timeline of what was done. Operators (ADMIN or OPS) take
 * the remediation over, release it or acknowledge the incident, each confirmed with its effect shown.
 */
export function DqPage({ platform, address, onAddress }: DqPageProps): React.JSX.Element {
  const view: DqAddress = dqAddressOf(address)
  const { query, tab, source } = view
  const dq = useDq(platform, query, source)
  const now = useNow()
  const profile = useQuery(sessionQueries.me(platform)).data
  const operator = profile !== undefined && hasAnyRole(profile.roles, OPERATORS) ? profile.username : undefined
  const actions = useDqActions(platform, operator, dq.deniedAt)
  const [command, setCommand] = useState<Command | undefined>(undefined)

  const go = (next: Partial<DqAddress>): void => {
    onAddress(dqSearchOf({ ...view, ...next }))
  }
  const setQuery = (next: DqQuery): void => {
    go({ query: next })
  }
  const recheck = (): void => {
    dq.check()
    void dq.workbench.refetch()
    void dq.autonomy.refetch()
    if (!dq.denied && !dq.suspectsDenied) void dq.suspects.refetch()
  }
  const read = dq.denied ? undefined : dq.workbench.data
  const link = linkText(dq.link)
  const symbols = [
    ...new Set([
      ...(query.symbol === undefined ? [] : [query.symbol]),
      ...COINS.map((coin) => coin.symbol),
      ...dq.rows.map((row) => row.symbol),
    ]),
  ]
  const readsAfterWrite =
    !actions.busy &&
    (actions.writeSequence === undefined ||
      (dq.workbench.data !== undefined &&
        dq.workbench.data.readSequence > actions.writeSequence &&
        dq.autonomy.data?.readSequence !== undefined &&
        dq.autonomy.data.readSequence > actions.writeSequence))
  const autonomy =
    dq.denied || dq.autonomy.isError
      ? undefined
      : autonomyForControl(dq.control, dq.autonomy.data, now, readsAfterWrite)
  const start = (next: Command): void => {
    actions.dismissNotice()
    setCommand(next)
  }
  const close = (): void => {
    setCommand(undefined)
  }
  const failure = actions.notice?.tone === 'warning' ? actions.notice.text : undefined
  // A refusal ends whatever the operator was about to do.
  if (dq.denied && command !== undefined) setCommand(undefined)
  // The dialogs load the first time one is opened and stay mounted from then on.
  const [opened, setOpened] = useState(false)
  if (command !== undefined && !opened) setOpened(true)

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="质量隔离台"
        actions={
          dq.denied ? (
            <Button size="sm" disabled={dq.workbench.isFetching || dq.autonomy.isFetching} onClick={recheck}>
              重新检查权限
            </Button>
          ) : (
            <>
              <Button size="sm" variant="ghost" disabled={dq.workbench.isFetching} onClick={recheck}>
                <ArrowClockwiseIcon size={14} aria-hidden="true" />
                刷新
              </Button>
              <CopilotLaunchButton
                input={{
                  kind: 'DATA_QUALITY',
                  symbol: query.symbol ?? 'BTC-USDT',
                  sourceRoute: '/dq-quarantine',
                  label: `来自质量隔离台 · ${query.symbol ?? (query.exchange === undefined ? '全局' : exchangeName(query.exchange))}`,
                  initialMessage:
                    '请结合项目运行态、DQ 可疑事件、相关预警与数据新鲜度，复核当前质量风险并给出只读处置建议。',
                }}
              />
            </>
          )
        }
      />
      {!dq.denied && (
        <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-text-3">
          <FreshnessStamp freshness={link.fresh ? 'fresh' : 'polling'} age={link.text} />
          <span>
            最近读取 {read === undefined || dq.rowsPending ? '—' : formatAge(dq.workbench.dataUpdatedAt, now)}
          </span>
          <span>最近 DQ 推送 {dq.link.lastEventAt === undefined ? '尚未收到' : timeText(dq.link.lastEventAt)}</span>
        </p>
      )}

      {dq.denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权查看质量隔离数据">
          隔离明细、处置状态与实时推送都不会显示，也不再定时读取。权限调整后点「重新检查权限」。
        </Notice>
      ) : read === undefined || dq.control === undefined ? (
        dq.workbench.isError ? (
          <ErrorState title="质量隔离数据读取失败" onRetry={recheck} retrying={dq.workbench.isFetching}>
            {failureText(dq.workbench.error)}
          </ErrorState>
        ) : (
          <div aria-busy="true" className="flex flex-col gap-3">
            <span className="sr-only">正在读取质量隔离数据</span>
            <div aria-hidden="true" className="h-32 animate-pulse rounded-panel bg-ink-2" />
            <div aria-hidden="true" className="h-64 animate-pulse rounded-panel bg-ink-2" />
          </div>
        )
      ) : (
        <>
          {dq.workbench.isError && !dq.rowsPending && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="刷新失败">
              保留 {formatAge(dq.workbench.dataUpdatedAt, now)}读到的快照；实时事件不代表汇总已更新。
              {failureText(dq.workbench.error)}
              <Button size="sm" variant="ghost" disabled={dq.workbench.isFetching} onClick={recheck}>
                重试
              </Button>
            </Notice>
          )}
          <ControlBand control={dq.control} autonomy={autonomy} autonomyFailed={dq.autonomy.isError} now={now} />
          {actions.notice?.tone === 'ok' && command === undefined && <Caveat live>{actions.notice.text}</Caveat>}
          <div className="@container grid gap-6 xl:grid-cols-[minmax(0,1fr)_22rem]">
            <Panel title="隔离与处置" primary>
              <Tabs
                value={tab}
                onChange={(next) => {
                  go({ tab: next })
                }}
                items={[
                  {
                    value: 'rows',
                    label: TAB_TEXT.rows,
                    count: dq.rows.length,
                    content: (
                      <QuarantineRows
                        query={query}
                        rows={dq.rows}
                        pending={
                          dq.rowsPending
                            ? { failed: dq.workbench.isError, error: dq.workbench.error, retry: recheck }
                            : undefined
                        }
                        symbols={symbols}
                        onQuery={setQuery}
                      />
                    ),
                  },
                  {
                    value: 'suspects',
                    label: TAB_TEXT.suspects,
                    content: (
                      <Suspects
                        snapshot={dq.suspectData}
                        denied={dq.suspectsDenied}
                        failed={dq.suspects.isError}
                        error={dq.suspects.error}
                        fetching={dq.suspects.isFetching}
                        readAt={dq.suspects.dataUpdatedAt === 0 ? undefined : formatAge(dq.suspects.dataUpdatedAt, now)}
                        source={source}
                        onSource={(next) => {
                          go({ source: next })
                        }}
                        onRetry={() => {
                          void dq.suspects.refetch()
                        }}
                      />
                    ),
                  },
                  {
                    value: 'timeline',
                    label: TAB_TEXT.timeline,
                    content: <Timeline entries={timelineOf(read.workbench.trails)} />,
                  },
                ]}
              />
            </Panel>
            <aside aria-label="态势与操作" className="order-first flex flex-col gap-6 xl:order-none">
              <Panel title="人工操作" question="人工接管、释放与事件确认">
                {operator === undefined ? (
                  <p className="text-sm text-text-2">人工接管与事件确认需要运维或管理员权限。</p>
                ) : (
                  <div className="flex flex-wrap gap-2">
                    <Button
                      variant="primary"
                      disabled={actions.busy}
                      onClick={() => {
                        start('acknowledge')
                      }}
                    >
                      确认事件
                    </Button>
                    <Button
                      disabled={actions.busy}
                      onClick={() => {
                        start('override')
                      }}
                    >
                      人工接管
                    </Button>
                    <Button
                      disabled={actions.busy || dq.control.manualOverride.active !== true}
                      onClick={() => {
                        start('release')
                      }}
                    >
                      释放接管
                    </Button>
                  </div>
                )}
              </Panel>
              <DaySummary workbench={read.workbench} />
              <TopReasons workbench={read.workbench} query={query} onQuery={setQuery} />
              <AutonomyCheck autonomy={autonomy} failed={dq.autonomy.isError} />
            </aside>
          </div>
        </>
      )}
      {/* Loaded when an operator first opens one, then mounted while the page is refused too, so a dialog
          open at that moment closes rather than vanishes. */}
      {operator !== undefined && opened && (
        <Suspense fallback={null}>
          <CommandDialogs
            command={dq.denied ? undefined : command}
            onClose={close}
            actions={actions}
            failure={failure}
            operator={operator}
            control={dq.control}
            now={now}
          />
        </Suspense>
      )}
    </div>
  )
}
