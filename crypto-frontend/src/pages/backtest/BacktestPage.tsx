import { CopyIcon } from '@phosphor-icons/react/dist/csr/Copy'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from '@tanstack/react-router'
import { useEffect, useRef, useState } from 'react'

import {
  backtestAddressOf,
  executionMutations,
  executionQueries,
  jobActive,
  newBacktestDraft,
  ResultView,
  strategyOf,
  type BacktestDraft,
  type BacktestJob,
  type BacktestJobPhase,
  type BacktestSearch,
  RunTagList,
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

/** A backtest submitted on this page: what was asked for, when, and the job once the backend took it. */
interface Submitted {
  draft: BacktestDraft
  submittedAt: number
  jobId: string | undefined
}

const PHASE_TEXT: Readonly<Record<BacktestJobPhase, string>> = {
  queued: '排队中',
  'loading-data': '正在读取历史数据',
  'running-strategy': '正在逐根运行策略',
  persisting: '正在保存结果',
  done: '已结束',
}

/** A business reason the backend gave, said for people where it is a known one. */
function reasonText(said: string): string {
  const bars = /need >= (\d+) bars, got (\d+)/.exec(said)
  if (bars !== null) {
    return `数据不足：这个策略至少需要 ${bars[1] ?? '?'} 根 K 线，所选区间只读到 ${bars[2] ?? '?'} 根。可加长区间或换用更短的周期。（${said}）`
  }
  if (said.includes('No historical data found')) return `所选区间没有历史数据。（${said}）`
  return said
}

/** Why the backend did not take a backtest. */
function submitFailure(error: unknown): string {
  if (error instanceof ApiError && error.kind === 'contract') return '后端的回答里没有可用的任务 ID，无法跟踪这次回测。'
  if (error instanceof ApiError && error.status === 429) return '进行中的回测已达上限，等已有的回测结束后再提交。'
  if (error instanceof ApiError && error.code === 40_009) return '回测队列已满，请稍后再提交。'
  return reasonText(refusalText(error))
}

/** Why a job ended without a run. */
function jobFailure(job: BacktestJob): string {
  if (job.errorCode === 10_004) return '回测执行中断：服务重启或停止，这次回测没有完成。可以重新运行。'
  if (job.errorCode === 500 || job.errorMessage === undefined) return '回测失败：服务内部错误。'
  return reasonText(job.errorMessage)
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
 * runs. A run is checked here first, then submitted as a job the backend runs on its own; the page reads
 * the job every two seconds, says which step it is at, can cancel it, and opens the run it made. Leaving
 * the page stops reading, not the job: it finishes and appears in the history. The run open and the runs
 * compared live in the address.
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
  const submit = useMutation(executionMutations.submitJob(platform))
  const cancel = useMutation(executionMutations.cancelJob(platform))
  const toPaper = useMutation(executionMutations.paperFromRun(platform))
  const [draft, setDraft] = useState<BacktestDraft>(() => newBacktestDraft(Date.now()))
  const [submitted, setSubmitted] = useState<Submitted | undefined>(undefined)
  const jobId = submitted?.jobId
  const jobRead = useQuery({ ...executionQueries.job(platform, jobId ?? ''), enabled: jobId !== undefined })
  const job = jobRead.data?.jobId === jobId ? jobRead.data : undefined
  const running = submit.isPending || (jobId !== undefined && (job === undefined || jobActive(job)))
  // The page being left: a resource to release on unmount, not a value to render; answers still awaited
  // are not followed once it is.
  const leaving = useRef<AbortController | undefined>(undefined)
  useEffect(() => {
    const page = new AbortController()
    leaving.current = page
    return () => {
      page.abort()
    }
  }, [])

  // A job that made its run opens it, once; the history is read again to list it.
  const openedRun = useRef<string | undefined>(undefined)
  const madeRun = job?.status === 'succeeded' ? job.runId : undefined
  useEffect(() => {
    if (madeRun === undefined || openedRun.current === madeRun) return
    openedRun.current = madeRun
    onAddress((current) => ({ ...current, run: madeRun }))
    void client.invalidateQueries({ queryKey: executionQueries.recentRunsKey() })
  }, [madeRun, onAddress, client])

  const pairs = watchlist.data?.available.map((pair) => pair.symbol) ?? COINS.map((coin) => coin.symbol)
  const opened = run === undefined ? undefined : recent.data?.find((each) => each.runId === run)
  const ownRun = submitted !== undefined && madeRun !== undefined && madeRun === run ? submitted : undefined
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
    if (running) return
    const signal = leaving.current?.signal
    setSubmitted({ draft: next, submittedAt: Date.now(), jobId: undefined })
    cancel.reset()
    try {
      const queued = await submit.mutateAsync(next)
      if (signal?.aborted === true) return
      setSubmitted({ draft: next, submittedAt: Date.now(), jobId: queued.jobId })
    } catch {
      // The failure is shown from the mutation's state.
    }
  }

  const stop = async (id: string): Promise<void> => {
    if (cancel.isPending) return
    try {
      const after = await cancel.mutateAsync(id)
      client.setQueryData(executionQueries.jobKey(id), after)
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
          { key: '数据 · 引擎', value: `${job?.dataSource ?? '—'} · ${job?.engineMode ?? '—'}` },
          { key: '数据版本', value: job?.dataVersion ?? '未提供' },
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
            running={running}
            onRun={(next) => void start(next)}
          />
          {running && submitted !== undefined && (
            <Notice tone="neutral">
              {/* Announced as the step changes; the time ticking beside it is not. */}
              <output>
                {job === undefined
                  ? '正在提交回测…'
                  : `回测${job.status === 'queued' ? '已提交，排队中' : `运行中：${job.phase === undefined ? '—' : PHASE_TEXT[job.phase]}`}。离开本页不会取消，完成后会出现在运行历史中。`}
                {job?.cancelRequested === true &&
                  (job.phase === 'persisting'
                    ? '结果正在保存，已来不及取消，完成后照常可看。'
                    : '已请求取消，将在下一个检查点停止。')}
              </output>{' '}
              <span className="tabular">已用 {formatDuration(now - (job?.startedAt ?? submitted.submittedAt))}</span>
              {job !== undefined && !job.cancelRequested && (
                <Button size="sm" variant="ghost" disabled={cancel.isPending} onClick={() => void stop(job.jobId)}>
                  取消回测
                </Button>
              )}
            </Notice>
          )}
          {jobRead.isError && jobActive(job ?? jobRead.data) && (
            <p className="flex flex-wrap items-center gap-2 text-sm text-warning-fg">
              回测任务状态读取失败：{failureText(jobRead.error)}。会继续每 2 秒重读。
            </p>
          )}
          {cancel.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="没有取消">
              {refusalText(cancel.error)}
            </Notice>
          )}
          {job?.status === 'cancelled' && (
            <Notice tone="neutral" title="回测已取消">
              没有生成运行记录。
            </Notice>
          )}
          {toPaper.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="模拟盘账户没有创建">
              {refusalText(toPaper.error)}
            </Notice>
          )}
          {submit.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="回测没有提交">
              {submitFailure(submit.error)}
            </Notice>
          )}
          {job?.status === 'failed' && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="回测没有完成">
              {jobFailure(job)}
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
              caveat={
                <div className="flex flex-col gap-3">
                  {settings !== undefined && <KeyValueList items={settings} />}
                  <RunTagList platform={platform} runId={run} />
                </div>
              }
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
        fresh={madeRun}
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
