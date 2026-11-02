import { CopyIcon } from '@phosphor-icons/react/dist/csr/Copy'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { useEffect, useRef, useState } from 'react'

import {
  backtestAddressOf,
  executionMutations,
  executionQueries,
  newBacktestDraft,
  ResultView,
  strategyOf,
  type BacktestDraft,
  type BacktestSearch,
  type CreatedRun,
} from '@/domains/execution'
import { COINS, marketQueries } from '@/domains/market'
import { useNow } from '@/shared/lib/clock'
import { ApiError, failureText, refusalText, useRefusal } from '@/shared/lib/errors'
import { formatDuration } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, IconButton, KeyValueList, Notice, PageHeader, Panel, Tag } from '@/shared/ui'

import { BacktestForm } from './BacktestForm'
import { RunHistory } from './RunHistory'

/** What the address says, as text; the page reads and checks it. */
export type BacktestAddress = BacktestSearch

export interface BacktestPageProps {
  platform: Platform
  address: BacktestAddress
  /** Changes the address from what it is when the change lands, not from when it was asked for. */
  onAddress: (change: (current: BacktestAddress) => BacktestAddress) => void
}

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

/** A return as shown to two decimals: one that shows as 0.00% is flat, neither a profit nor a loss. */
const flat = (pct: number): boolean => Math.abs(pct) < 0.005
const outcomeText = (pct: number): string => (flat(pct) ? '持平' : pct > 0 ? '盈利' : '亏损')
const outcomeTone = (pct: number): 'neutral' | 'ok' | 'critical' =>
  flat(pct) ? 'neutral' : pct > 0 ? 'ok' : 'critical'

const strategyLabel = (id: string | undefined): string => (id === undefined ? '—' : (strategyOf(id)?.label ?? id))

/** A run started on this page: what was asked for, and the answer once it came. */
interface Submitted {
  draft: BacktestDraft
  startedAt: number
  created: CreatedRun | undefined
}

/** Why a run did not finish, in the backend's words when it gave a reason. */
function runFailure(error: unknown): string {
  if (error instanceof ApiError && error.kind === 'timeout')
    return '等待超过 300 秒仍没有结果；后端可能仍在运行，完成后会出现在运行历史中。'
  if (error instanceof ApiError && error.kind === 'contract') return '后端的回答里没有可用的运行 ID，没有结果可读。'
  const said = refusalText(error)
  const bars = /need >= (\d+) bars, got (\d+)/.exec(said)
  if (bars !== null) {
    return `数据不足：这个策略至少需要 ${bars[1] ?? '?'} 根 K 线，所选区间只读到 ${bars[2] ?? '?'} 根。可加长区间或换用更短的周期。（${said}）`
  }
  if (said.includes('No historical data found')) return `所选区间没有历史数据。（${said}）`
  return said
}

function RunCode({ runId }: { runId: string }): React.JSX.Element {
  const [copied, setCopied] = useState<'idle' | 'copied' | 'failed'>('idle')
  const copy = async (): Promise<void> => {
    try {
      await navigator.clipboard.writeText(runId)
      setCopied('copied')
    } catch {
      setCopied('failed')
    }
  }
  return (
    <span className="inline-flex items-center gap-1 text-xs text-text-2">
      <span className="font-mono" title={runId}>
        Run {copied === 'failed' ? runId : runId.slice(0, 8)}
      </span>
      <IconButton
        size="sm"
        label="复制运行 ID"
        onClick={() => {
          void copy()
        }}
      >
        <CopyIcon size={14} aria-hidden="true" />
      </IconButton>
      {copied !== 'idle' && (
        <output className="text-text-3">{copied === 'copied' ? '已复制' : '无法自动复制，请手动选择'}</output>
      )}
    </span>
  )
}

/**
 * Backtesting: how a set of parameters would have done on history, and how it compares with earlier
 * runs. A run is checked here first, then run by the backend to the end before it answers (seconds,
 * or minutes for trades replayed tick by tick); leaving the page stops waiting, not the run. The run
 * open and the runs compared live in the address.
 */
export function BacktestPage({ platform, address, onAddress }: BacktestPageProps): React.JSX.Element {
  const client = useQueryClient()
  const navigate = useNavigate()
  const now = useNow()
  const { run, compare } = backtestAddressOf(address)
  const catalogue = useQuery(executionQueries.catalogue(platform))
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const recent = useQuery(executionQueries.recentRuns(platform))
  const historyDenied = useRefusal(recent)
  const result = useQuery({ ...executionQueries.run(platform, run ?? ''), enabled: run !== undefined })
  const create = useMutation(executionMutations.createRun(platform))
  const toPaper = useMutation(executionMutations.paperFromRun(platform))
  const [draft, setDraft] = useState<BacktestDraft>(() => newBacktestDraft(Date.now()))
  const [submitted, setSubmitted] = useState<Submitted | undefined>(undefined)
  // The wait for a run in flight, and the page being left: resources to release on unmount, not
  // values to render. A run has its own wait; leaving ends it and every other answer still awaited.
  const waiting = useRef<AbortController | undefined>(undefined)
  const leaving = useRef<AbortController | undefined>(undefined)
  useEffect(() => {
    const page = new AbortController()
    leaving.current = page
    return () => {
      page.abort()
      waiting.current?.abort()
    }
  }, [])

  const pairs = watchlist.data?.available.map((pair) => pair.symbol) ?? COINS.map((coin) => coin.symbol)
  const opened = run === undefined ? undefined : recent.data?.find((each) => each.runId === run)
  const ownRun = submitted?.created?.runId === run ? submitted : undefined
  const initialCash = ownRun === undefined ? opened?.initialCash : Number(ownRun.draft.initialCash)

  // Continues the open run on a paper account; the backend reads the run itself and answers the same
  // account for the same run. Once the page is left, the answer is not followed.
  const continueOnPaper = async (runId: string): Promise<void> => {
    if (toPaper.isPending) return
    const signal = leaving.current?.signal
    try {
      const account = await toPaper.mutateAsync(runId)
      if (signal?.aborted === true) return
      void navigate({ to: '/paper-trading', search: { accountId: account.accountId } })
    } catch {
      // The failure is shown from the mutation's state.
    }
  }

  const start = async (next: BacktestDraft): Promise<void> => {
    const controller = new AbortController()
    waiting.current = controller
    setSubmitted({ draft: next, startedAt: Date.now(), created: undefined })
    try {
      const created = await create.mutateAsync({ draft: next, signal: controller.signal })
      setSubmitted({ draft: next, startedAt: Date.now(), created })
      onAddress((current) => ({ ...current, run: created.runId }))
      void client.invalidateQueries({ queryKey: executionQueries.recentRunsKey() })
    } catch {
      // The failure is shown from the mutation's state.
    }
  }

  const settings =
    ownRun !== undefined
      ? [
          { key: '策略', value: strategyLabel(ownRun.draft.strategy) },
          {
            key: '交易对 · 周期',
            value: `${ownRun.draft.symbol} · ${ownRun.draft.mode === 'trade-ticks' ? '逐笔' : ownRun.draft.interval}`,
          },
          { key: '区间', value: `${TIME.format(ownRun.draft.start)} – ${TIME.format(ownRun.draft.end)}` },
          { key: '数据 · 引擎', value: `${ownRun.created?.dataSource ?? '—'} · ${ownRun.created?.engineMode ?? '—'}` },
          { key: '数据版本', value: ownRun.created?.dataVersion ?? '未提供' },
        ]
      : opened !== undefined
        ? [
            { key: '策略', value: strategyLabel(opened.strategy) },
            { key: '交易对 · 周期', value: `${opened.symbol ?? '—'} · ${opened.interval ?? '—'}` },
            {
              key: '区间',
              value: `${opened.startAt === undefined ? '—' : TIME.format(opened.startAt)} – ${opened.endAt === undefined ? '—' : TIME.format(opened.endAt)}`,
            },
          ]
        : undefined

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader title="策略回测" />
      <div className="grid items-start gap-6 xl:grid-cols-[24rem_minmax(0,1fr)]">
        <div className="flex flex-col gap-3">
          <BacktestForm
            draft={draft}
            onDraft={setDraft}
            catalogue={catalogue.data}
            catalogueFailed={catalogue.isError}
            onRetryCatalogue={() => void catalogue.refetch()}
            pairs={pairs}
            running={create.isPending}
            onRun={(next) => void start(next)}
          />
          {create.isPending && submitted !== undefined && (
            <Notice tone="neutral">
              {/* Announced once; the time ticking beside it is not. */}
              <output>回测运行中。后端跑完才回答；离开本页只停止等待，运行完成后会出现在运行历史中。</output>{' '}
              <span className="tabular">已用 {formatDuration(now - submitted.startedAt)}</span>
            </Notice>
          )}
          {toPaper.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="模拟盘账户没有创建">
              {refusalText(toPaper.error)}
            </Notice>
          )}
          {create.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="回测没有完成">
              {runFailure(create.error)}
            </Notice>
          )}
        </div>

        <div className="flex min-w-0 flex-col gap-6">
          {run === undefined ? (
            <Panel title="回测结果统计">
              <p className="text-sm text-text-3">配置参数后点击开始回测，或在运行历史中打开一次运行。</p>
            </Panel>
          ) : result.data === undefined ? (
            <Panel title="回测结果统计">
              {result.isError ? (
                result.error instanceof ApiError && result.error.kind === 'not-found' ? (
                  <p className="text-sm text-text-2">找不到运行 {run.slice(0, 8)}：它不存在，或不属于当前账号。</p>
                ) : (
                  <ErrorState
                    title="运行结果读取失败"
                    onRetry={() => void result.refetch()}
                    retrying={result.isFetching}
                  >
                    {failureText(result.error)}
                  </ErrorState>
                )
              ) : (
                <p aria-busy="true" className="text-sm text-text-3">
                  正在读取运行 {run.slice(0, 8)} 的结果…
                </p>
              )}
            </Panel>
          ) : (
            <ResultView
              title="回测结果统计"
              result={result.data}
              initialCash={initialCash}
              openPosition="回测结束时仍持有的仓位按末价平仓，计入其中"
              tools={
                <span className="flex flex-wrap items-center gap-2">
                  <RunCode runId={run} />
                  {result.data.totalReturnPct !== undefined && (
                    <Tag tone={outcomeTone(result.data.totalReturnPct)}>{outcomeText(result.data.totalReturnPct)}</Tag>
                  )}
                  <Button
                    size="sm"
                    variant="ghost"
                    onClick={() => {
                      void navigate({ to: '/analysis', search: { run } })
                    }}
                  >
                    在深度分析中归因
                  </Button>
                  <Button
                    size="sm"
                    variant="secondary"
                    disabled={toPaper.isPending}
                    onClick={() => void continueOnPaper(run)}
                  >
                    {toPaper.isPending ? '正在创建模拟盘…' : '在模拟盘中继续观察'}
                  </Button>
                </span>
              }
              caveat={settings === undefined ? undefined : <KeyValueList items={settings} />}
            />
          )}
        </div>
      </div>

      <RunHistory
        platform={platform}
        read={recent}
        denied={historyDenied}
        open={run}
        compared={compare}
        fresh={submitted?.created?.runId}
        onOpen={(runId) => {
          onAddress((current) => ({ ...current, run: runId }))
        }}
        onCompare={(runIds) => {
          onAddress((current) => ({ ...current, compare: runIds.length === 0 ? undefined : runIds.join(',') }))
        }}
      />
    </div>
  )
}
