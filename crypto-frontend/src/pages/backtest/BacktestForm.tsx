import { PlayIcon } from '@phosphor-icons/react/dist/csr/Play'
import { useState } from 'react'

import {
  backtestProblems,
  BACKTEST_STRATEGIES,
  DATA_MODES,
  INTERVALS,
  strategyOf,
  type BacktestDraft,
  type BacktestField,
  type CatalogueEntry,
} from '@/domains/execution'
import { Button, Panel, TextField } from '@/shared/ui'

const SELECT =
  'h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none disabled:opacity-60'

const DAY = 86_400_000
const SPANS = [
  { days: 1, label: '最近 1 天' },
  { days: 7, label: '最近 7 天' },
  { days: 30, label: '最近 30 天' },
] as const

/** Epoch ms as the value of a local `datetime-local` input, and back. */
const two = (value: number): string => String(value).padStart(2, '0')

function localText(at: number): string {
  const date = new Date(at)
  return `${String(date.getFullYear())}-${two(date.getMonth() + 1)}-${two(date.getDate())}T${two(date.getHours())}:${two(date.getMinutes())}`
}
const atOf = (text: string): number | undefined => {
  const at = new Date(text).getTime()
  return Number.isNaN(at) ? undefined : at
}

export interface BacktestFormProps {
  draft: BacktestDraft
  onDraft: (draft: BacktestDraft) => void
  /** The strategies the backend lists; undefined until read or when it could not be read. */
  catalogue: readonly CatalogueEntry[] | undefined
  catalogueFailed: boolean
  onRetryCatalogue: () => void
  /** Pairs offered. */
  pairs: readonly string[]
  running: boolean
  onRun: (draft: BacktestDraft) => void
}

/**
 * The settings of a run. Every value is checked as the backend checks it, and every strategy
 * parameter against the range the engine accepts — the engine would otherwise use its default
 * without saying so. Nothing is sent until the draft is clean.
 */
export function BacktestForm({
  draft,
  onDraft,
  catalogue,
  catalogueFailed,
  onRetryCatalogue,
  pairs,
  running,
  onRun,
}: BacktestFormProps): React.JSX.Element {
  const [checked, setChecked] = useState(false)
  const problems = backtestProblems(draft)
  const problem = (field: BacktestField): string | undefined => (checked ? problems[field] : undefined)
  const set = (next: Partial<BacktestDraft>): void => {
    onDraft({ ...draft, ...next })
  }
  const strategy = strategyOf(draft.strategy)
  const typed = draft.parameters[draft.strategy] ?? {}
  // The backend's catalogue decides which strategies run; one the page has no parameters for is listed, not offered.
  const listed =
    catalogue === undefined || catalogue.length === 0 ? undefined : new Set(catalogue.map((entry) => entry.id))
  const unknown = catalogue?.filter((entry) => strategyOf(entry.id) === undefined) ?? []

  const submit = (event: { preventDefault: () => void }): void => {
    event.preventDefault()
    setChecked(true)
    if (Object.keys(problems).length === 0) onRun(draft)
  }

  return (
    <Panel title="回测参数配置" primary>
      <form noValidate onSubmit={submit} className="flex flex-col gap-4">
        {catalogueFailed && (
          <output className="flex flex-wrap items-center gap-2 text-xs text-warning-fg">
            策略目录暂不可用，当前使用内置策略清单；回测参数与结果不受影响。
            <Button size="sm" variant="ghost" onClick={onRetryCatalogue}>
              重新读取策略目录
            </Button>
          </output>
        )}
        <label className="flex flex-col gap-1.5 text-sm text-text-2">
          回测策略
          <select
            className={SELECT}
            value={draft.strategy}
            onChange={(event) => {
              const next = strategyOf(event.target.value)
              if (next !== undefined) set({ strategy: next.id })
            }}
          >
            {BACKTEST_STRATEGIES.map((each) => (
              <option key={each.id} value={each.id} disabled={listed !== undefined && !listed.has(each.id)}>
                {each.label}
                {listed !== undefined && !listed.has(each.id) ? '（后端未提供）' : ''}
              </option>
            ))}
            {unknown.map((entry) => (
              <option key={entry.id} value={entry.id} disabled>
                {entry.name}（本页没有它的参数表）
              </option>
            ))}
          </select>
        </label>
        <label className="flex flex-col gap-1.5 text-sm text-text-2">
          交易对
          <select
            className={SELECT}
            value={draft.symbol}
            onChange={(event) => {
              set({ symbol: event.target.value })
            }}
          >
            {[...new Set([draft.symbol, ...pairs])].map((pair) => (
              <option key={pair} value={pair}>
                {pair}
              </option>
            ))}
          </select>
        </label>

        <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
          <legend className="mb-1.5 text-sm text-text-2">回测区间（最长 31 天）</legend>
          <div className="flex flex-wrap gap-1.5">
            {SPANS.map((span) => (
              <Button
                key={span.days}
                size="sm"
                variant="ghost"
                onClick={() => {
                  const end = Date.now()
                  set({ start: end - span.days * DAY, end })
                }}
              >
                {span.label}
              </Button>
            ))}
          </div>
          <div className="grid grid-cols-2 gap-2">
            <label className="flex flex-col gap-1 text-xs text-text-3">
              开始
              <input
                type="datetime-local"
                value={localText(draft.start)}
                onChange={(event) => {
                  const at = atOf(event.target.value)
                  if (at !== undefined) set({ start: at })
                }}
                className="h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1"
              />
            </label>
            <label className="flex flex-col gap-1 text-xs text-text-3">
              结束
              <input
                type="datetime-local"
                value={localText(draft.end)}
                onChange={(event) => {
                  const at = atOf(event.target.value)
                  if (at !== undefined) set({ end: at })
                }}
                className="h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1"
              />
            </label>
          </div>
          {problem('window') !== undefined && (
            <p role="alert" className="text-xs text-critical-fg">
              {problem('window')}
            </p>
          )}
        </fieldset>

        <div className="grid grid-cols-2 gap-2">
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            数据与引擎
            <select
              className={SELECT}
              value={draft.mode}
              onChange={(event) => {
                set({ mode: DATA_MODES.find((each) => each.mode === event.target.value)?.mode ?? draft.mode })
              }}
            >
              {DATA_MODES.map((each) => (
                <option key={each.mode} value={each.mode}>
                  {each.label}
                </option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            K 线周期
            <select
              className={SELECT}
              value={draft.interval}
              disabled={draft.mode === 'trade-ticks'}
              onChange={(event) => {
                set({ interval: INTERVALS.find((each) => each === event.target.value) ?? draft.interval })
              }}
            >
              {INTERVALS.map((each) => (
                <option key={each} value={each}>
                  {each}
                </option>
              ))}
            </select>
          </label>
        </div>
        {draft.mode === 'trade-ticks' && (
          <p className="text-xs text-text-3">逐笔回放按成交时间推进，不分周期；大区间可能需要数分钟。</p>
        )}

        <div className="grid grid-cols-2 gap-2">
          <TextField
            label="初始资金（USDT）"
            inputMode="decimal"
            value={draft.initialCash}
            error={problem('initialCash')}
            onChange={(event) => {
              set({ initialCash: event.target.value })
            }}
          />
          <TextField
            label="仓位比例（%）"
            inputMode="decimal"
            value={draft.positionPct}
            error={problem('positionPct')}
            onChange={(event) => {
              set({ positionPct: event.target.value })
            }}
          />
          <TextField
            label="手续费率（%，0–10）"
            inputMode="decimal"
            value={draft.feePct}
            error={problem('feePct')}
            onChange={(event) => {
              set({ feePct: event.target.value })
            }}
          />
          <TextField
            label="滑点（bps）"
            inputMode="numeric"
            value={draft.slippageBps}
            error={problem('slippageBps')}
            onChange={(event) => {
              set({ slippageBps: event.target.value })
            }}
          />
        </div>

        {strategy !== undefined && (
          <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
            <legend className="mb-1.5 text-sm text-text-2">
              {strategy.id} 参数（{strategy.label}）
            </legend>
            <div className="grid grid-cols-2 gap-2">
              {strategy.parameters.map((parameter) => (
                <TextField
                  key={parameter.key}
                  label={`${parameter.label}（${String(parameter.min)}–${String(parameter.max)}）`}
                  inputMode="decimal"
                  value={typed[parameter.key] ?? ''}
                  error={problem(`parameter:${parameter.key}`)}
                  onChange={(event) => {
                    set({
                      parameters: {
                        ...draft.parameters,
                        [draft.strategy]: { ...typed, [parameter.key]: event.target.value },
                      },
                    })
                  }}
                />
              ))}
            </div>
            <p className="text-xs text-text-3">超出范围的参数后端会静默改用默认值，所以这里先拦下。</p>
          </fieldset>
        )}

        <Button type="submit" variant="primary" disabled={running} className="w-full">
          <PlayIcon size={16} aria-hidden="true" />
          {running ? '回测运行中…' : '开始回测'}
        </Button>
      </form>
    </Panel>
  )
}
