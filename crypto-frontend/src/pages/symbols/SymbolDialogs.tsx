import { useQuery } from '@tanstack/react-query'
import { useEffect, useEffectEvent, useRef, useState } from 'react'

import {
  DEFAULT_SYNC,
  draftErrors,
  draftFromCandidate,
  draftOf,
  EMPTY_DRAFT,
  exchangeLabel,
  exchangesText,
  importGroups,
  outcomeText,
  priceStep,
  symbolQueries,
  SYNC_EXCHANGES,
  SYNC_LIMIT_MAX,
  syncErrors,
  type Candidate,
  type ImportOutcome,
  type QuoteCurrency,
  type SymbolConfig,
  type SymbolDraft,
  type SymbolDraftErrors,
  type SyncDraft,
  type SyncOutcome,
} from '@/domains/symbols'
import { failureText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, Dialog, SelectField, Switch, TextField } from '@/shared/ui'

import type { SymbolActions } from './use-symbol-actions'

/** False once the component is gone: an answer that comes after must not start another request. */
function useAlive(): { current: boolean } {
  const alive = useRef(true)
  useEffect(() => {
    alive.current = true
    return () => {
      alive.current = false
    }
  }, [])
  return alive
}

export type Editing = { kind: 'add' } | { kind: 'edit'; config: SymbolConfig }

interface SymbolFormProps {
  platform: Platform
  editing: Editing
  /** Candidates not yet configured, to fill the form from. */
  candidates: readonly Candidate[]
  actions: SymbolActions
  onClose: () => void
}

interface FormProps {
  /** The pair edited, or undefined for a new one. */
  id: number | undefined
  initial: SymbolDraft
  /** Why the form starts from the list's values rather than the stored ones. */
  stale: string | undefined
  candidates: readonly Candidate[]
  actions: SymbolActions
  onClose: () => void
}

function SymbolForm({ id, initial, stale, candidates, actions, onClose }: FormProps): React.JSX.Element {
  const alive = useAlive()
  const [draft, setDraft] = useState<SymbolDraft>(initial)
  const [tried, setTried] = useState(false)
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const [checking, setChecking] = useState(false)
  const errors: SymbolDraftErrors = draftErrors(draft)
  const shown: SymbolDraftErrors = tried ? errors : {}
  const change = (next: Partial<SymbolDraft>): void => {
    setDraft({ ...draft, ...next })
  }
  const submit = async (): Promise<void> => {
    setTried(true)
    setFailure(undefined)
    if (Object.keys(errors).length > 0) return
    if (id === undefined) {
      // A new pair is checked against the mapping centre first, so its reason is shown, not a bare refusal.
      setChecking(true)
      const check = await actions.validate(draft.symbol.trim().toUpperCase(), draft.quoteCurrency.trim().toUpperCase())
      setChecking(false)
      if (!alive.current) return
      if (!check.ok) {
        setFailure(`映射中心校验未通过：${check.reason ?? '原因未知'}`)
        return
      }
    }
    const saved = await actions.save(id, draft)
    if (!alive.current) return
    if (saved.ok) onClose()
    else if (saved.reason !== undefined) setFailure(saved.reason)
  }
  const field = (
    key: 'symbol' | 'baseCurrency' | 'quoteCurrency' | 'displayName',
    label: string,
    placeholder: string,
  ) => (
    <TextField
      label={label}
      placeholder={placeholder}
      value={draft[key]}
      error={shown[key]}
      disabled={key === 'symbol' && id !== undefined}
      onChange={(event) => {
        change({ [key]: event.target.value })
      }}
    />
  )
  const step = priceStep(draft.pricePrecision)
  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault()
        void submit()
      }}
      className="flex flex-col gap-4 px-5 pt-4 pb-5"
    >
      {stale !== undefined && <p className="text-sm text-warning-fg">{stale}</p>}
      {id === undefined && candidates.length > 0 && (
        <SelectField
          label="从映射中心候选填入"
          value={undefined}
          any="选择候选交易对"
          options={candidates.map((candidate) => ({
            value: candidate.symbol,
            label: `${candidate.symbol}（${candidate.activeExchanges.length === 0 ? '无启用交易所' : exchangesText(candidate.activeExchanges.map(exchangeLabel))}）`,
          }))}
          onChange={(symbol) => {
            const candidate = candidates.find((each) => each.symbol === symbol)
            if (candidate !== undefined) setDraft(draftFromCandidate(draft, candidate))
          }}
        />
      )}
      <div className="grid gap-3 sm:grid-cols-2">
        {field('symbol', '交易对', 'BTC-USDT')}
        {field('displayName', '显示名称（可选）', 'Bitcoin')}
        {field('baseCurrency', '基础货币', 'BTC')}
        {field('quoteCurrency', '计价货币', 'USDT')}
        <TextField
          label="最小价格（可选）"
          type="number"
          min={0}
          step={step}
          value={draft.minPrice}
          error={shown.minPrice}
          onChange={(event) => {
            change({ minPrice: event.target.value })
          }}
        />
        <TextField
          label="最大价格（可选）"
          type="number"
          min={0}
          step={step}
          value={draft.maxPrice}
          error={shown.maxPrice}
          onChange={(event) => {
            change({ maxPrice: event.target.value })
          }}
        />
        <TextField
          label="价格精度（小数位）"
          type="number"
          min={0}
          max={8}
          step={1}
          value={draft.pricePrecision}
          error={shown.pricePrecision}
          onChange={(event) => {
            change({ pricePrecision: event.target.value })
          }}
        />
      </div>
      <div className="flex flex-wrap gap-6">
        <Switch label="启用" showLabel checked={draft.isActive} onChange={(isActive) => change({ isActive })} />
        <Switch
          label="数据采集"
          showLabel
          checked={draft.collectEnabled}
          onChange={(collectEnabled) => change({ collectEnabled })}
        />
      </div>
      {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
      <div className="flex justify-end gap-2">
        <Button type="button" variant="ghost" onClick={onClose}>
          取消
        </Button>
        <Button type="submit" variant="primary" disabled={checking || actions.busy}>
          {checking ? '正在校验…' : actions.busy ? '正在保存…' : id === undefined ? '添加' : '保存'}
        </Button>
      </div>
    </form>
  )
}

/** An edit starts from the pair as stored now, not as the list showed it: the form waits for that read. */
function EditForm({
  platform,
  config,
  ...rest
}: Omit<SymbolFormProps, 'editing'> & { config: SymbolConfig }): React.JSX.Element {
  const latest = useQuery(symbolQueries.detail(platform, config.id))
  if (latest.isPending) return <p className="px-5 py-6 text-sm text-text-3">正在读取最新配置…</p>
  return (
    <SymbolForm
      {...rest}
      id={config.id}
      initial={draftOf(latest.data ?? config)}
      stale={latest.isError ? `未能读取最新配置（${failureText(latest.error)}），以列表中的值为准。` : undefined}
    />
  )
}

/** Adding a pair (from a candidate or by hand) or editing one. */
export function SymbolDialog(props: SymbolFormProps & { open: boolean }): React.JSX.Element {
  return (
    <Dialog
      open={props.open}
      onOpenChange={(next) => {
        if (!next) props.onClose()
      }}
      title={props.editing.kind === 'add' ? '新增交易对' : `编辑 ${props.editing.config.symbol}`}
      width="md"
    >
      {props.open &&
        (props.editing.kind === 'edit' ? (
          <EditForm
            platform={props.platform}
            config={props.editing.config}
            candidates={props.candidates}
            actions={props.actions}
            onClose={props.onClose}
          />
        ) : (
          <SymbolForm
            id={undefined}
            initial={EMPTY_DRAFT}
            stale={undefined}
            candidates={props.candidates}
            actions={props.actions}
            onClose={props.onClose}
          />
        ))}
    </Dialog>
  )
}

type Check = { state: 'checking' } | { state: 'valid' } | { state: 'invalid'; reason: string }

/** How many pairs are checked at once. */
const CHECKS_AT_ONCE = 4

function ImportFlow({
  candidates,
  actions,
  onClose,
}: {
  candidates: readonly Candidate[]
  actions: SymbolActions
  onClose: () => void
}): React.JSX.Element {
  const alive = useAlive()
  // The choice as it was when the dialog opened: changes to the list behind it do not reach the import.
  const [chosen] = useState(candidates)
  const [checks, setChecks] = useState<ReadonlyMap<string, Check>>(
    () => new Map(chosen.map((candidate) => [candidate.symbol, { state: 'checking' }])),
  )
  const [outcome, setOutcome] = useState<ImportOutcome | undefined>(undefined)
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const [started, setStarted] = useState(false)
  const validate = useEffectEvent((symbol: string, quoteCurrency: string) => actions.validate(symbol, quoteCurrency))
  useEffect(() => {
    let cancelled = false
    const queue = [...chosen]
    /** Checks the next pair in the queue, then the one after, until none is left. */
    const worker = async (): Promise<void> => {
      const candidate = queue.shift()
      if (candidate === undefined || cancelled) return
      const { symbol } = candidate
      const result =
        candidate.quoteCurrency === undefined
          ? { ok: false as const, reason: '缺少计价货币' }
          : await validate(symbol, candidate.quoteCurrency)
      if (cancelled) return
      setChecks((current) =>
        new Map(current).set(
          symbol,
          result.ok ? { state: 'valid' } : { state: 'invalid', reason: result.reason ?? '原因未知' },
        ),
      )
      await worker()
    }
    void Promise.all(Array.from({ length: CHECKS_AT_ONCE }, () => worker()))
    return () => {
      cancelled = true
    }
  }, [chosen])
  const valid = chosen.filter((candidate) => checks.get(candidate.symbol)?.state === 'valid')
  const pending = [...checks.values()].some((check) => check.state === 'checking')
  const run = async (): Promise<void> => {
    if (started) return
    setStarted(true)
    const { groups } = importGroups(valid)
    const result = await actions.importMany(groups)
    if (!alive.current) return
    if (result.ok) setOutcome(result.value)
    else if (result.reason !== undefined) {
      setFailure(result.reason)
      setStarted(false)
    }
  }
  if (outcome !== undefined) {
    return (
      <div className="flex flex-col gap-4 px-5 pt-4 pb-5">
        <p className="text-sm text-text-1">
          新增 {outcome.imported.length} 个，已存在跳过 {outcome.skipped.length} 个，无效 {outcome.invalid.size} 个。
        </p>
        <label className="flex flex-col gap-1.5 text-sm text-text-2">
          明细（可复制）
          <textarea readOnly rows={8} value={outcomeText(outcome)} className="w-full field px-3 py-2 font-normal" />
        </label>
        <div className="flex justify-end">
          <Button variant="primary" onClick={onClose}>
            完成
          </Button>
        </div>
      </div>
    )
  }
  const checked = (state: 'valid' | 'checking' | 'invalid'): number =>
    chosen.filter((candidate) => checks.get(candidate.symbol)?.state === state).length
  return (
    <div className="flex flex-col gap-4 px-5 pt-4 pb-5">
      <p className="text-sm text-text-2">逐个向映射中心校验所选的 {chosen.length} 个交易对，只导入校验通过的。</p>
      <output className="text-sm text-text-1">
        可导入 {checked('valid')}，校验中 {checked('checking')}，无效 {checked('invalid')}
      </output>
      {/* Laid out in columns rather than scrolled: a scrolled list would hold nothing to focus. */}
      <ul aria-label="导入预检" className="grid gap-x-6 gap-y-1 text-sm sm:grid-cols-2">
        {chosen.map((candidate) => {
          const status = checks.get(candidate.symbol)
          return (
            <li key={candidate.symbol} className="flex flex-wrap gap-x-3">
              <span className="w-28 font-medium text-text-1">{candidate.symbol}</span>
              {status?.state === 'valid' && <span className="text-consensus-fg">可导入</span>}
              {status?.state === 'checking' && <span className="text-text-3">校验中…</span>}
              {status?.state === 'invalid' && <span className="text-critical-fg">无效：{status.reason}</span>}
            </li>
          )
        })}
      </ul>
      {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
      <div className="flex justify-end gap-2">
        <Button variant="ghost" disabled={started} onClick={onClose}>
          取消
        </Button>
        <Button
          variant="primary"
          disabled={pending || valid.length === 0 || started}
          onClick={() => {
            void run()
          }}
        >
          {started ? '正在导入…' : pending ? '校验中…' : `导入 ${String(valid.length)} 个`}
        </Button>
      </div>
    </div>
  )
}

/** Importing chosen candidates: each is checked first, then the valid ones are imported, with the outcome kept. */
export function ImportDialog({
  open,
  candidates,
  actions,
  onClose,
}: {
  open: boolean
  candidates: readonly Candidate[]
  actions: SymbolActions
  onClose: () => void
}): React.JSX.Element {
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="导入候选交易对"
      width="md"
    >
      {open && <ImportFlow candidates={candidates} actions={actions} onClose={onClose} />}
    </Dialog>
  )
}

/** `list` with `value` added, or taken out when it is there. */
const toggleIn = (list: readonly string[], value: string): string[] =>
  list.includes(value) ? list.filter((each) => each !== value) : [...list, value]

function SyncFlow({
  quoteCurrencies,
  actions,
  onClose,
}: {
  quoteCurrencies: readonly QuoteCurrency[]
  actions: SymbolActions
  onClose: () => void
}): React.JSX.Element {
  const alive = useAlive()
  const [draft, setDraft] = useState<SyncDraft>(DEFAULT_SYNC)
  const [tried, setTried] = useState(false)
  const [outcome, setOutcome] = useState<SyncOutcome | undefined>(undefined)
  const [failure, setFailure] = useState<string | undefined>(undefined)
  const errors = syncErrors(draft)
  const shown = tried ? errors : {}
  const quotes = [...new Set([...DEFAULT_SYNC.quoteCurrencies, ...quoteCurrencies.map((quote) => quote.quoteCurrency)])]
  const run = async (): Promise<void> => {
    setTried(true)
    setFailure(undefined)
    if (Object.keys(errors).length > 0) return
    const result = await actions.sync(draft)
    if (!alive.current) return
    if (result.ok) setOutcome(result.value)
    else if (result.reason !== undefined) setFailure(result.reason)
  }
  if (outcome !== undefined) {
    return (
      <div className="flex flex-col gap-4 px-5 pt-4 pb-5">
        <p className="text-sm text-text-1">
          新增 {outcome.inserted ?? '—'}，更新 {outcome.updated ?? '—'}，未变 {outcome.skipped ?? '—'}，无效{' '}
          {outcome.invalid ?? '—'}。
        </p>
        <ul aria-label="各交易所结果" className="flex flex-col gap-1 text-sm">
          {outcome.exchanges.map((each) => (
            <li key={each.exchange} className="flex flex-wrap gap-x-3">
              <span className="w-20 font-medium text-text-1">{exchangeLabel(each.exchange)}</span>
              {each.error === undefined ? (
                <span className="text-text-2">
                  共 {each.total ?? '—'}：新增 {each.counts.inserted ?? '—'}，更新 {each.counts.updated ?? '—'}，未变{' '}
                  {each.counts.skipped ?? '—'}，无效 {each.counts.invalid ?? '—'}
                </span>
              ) : (
                <span className="text-critical-fg">失败：{each.error}</span>
              )}
            </li>
          ))}
        </ul>
        <div className="flex justify-end">
          <Button variant="primary" onClick={onClose}>
            完成
          </Button>
        </div>
      </div>
    )
  }
  return (
    <form
      noValidate
      onSubmit={(event) => {
        event.preventDefault()
        void run()
      }}
      className="flex flex-col gap-4 px-5 pt-4 pb-5"
    >
      <p className="text-sm text-text-2">从交易所拉取上架清单，写入映射中心（新增或更新），不改动已入池的交易对。</p>
      <fieldset className="flex flex-col gap-2">
        <legend className="text-sm font-medium text-text-1">交易所</legend>
        <div className="flex flex-wrap gap-4">
          {SYNC_EXCHANGES.map((exchange) => (
            <label key={exchange.value} className="inline-flex items-center gap-2 text-sm text-text-1">
              <input
                type="checkbox"
                checked={draft.exchanges.includes(exchange.value)}
                onChange={() => {
                  setDraft({ ...draft, exchanges: toggleIn(draft.exchanges, exchange.value) })
                }}
              />
              {exchange.label}
            </label>
          ))}
        </div>
        {shown.exchanges !== undefined && <span className="text-xs text-critical-fg">{shown.exchanges}</span>}
      </fieldset>
      <fieldset className="flex flex-col gap-2">
        <legend className="text-sm font-medium text-text-1">计价货币</legend>
        <div className="flex flex-wrap gap-4">
          {quotes.map((quote) => (
            <label key={quote} className="inline-flex items-center gap-2 text-sm text-text-1">
              <input
                type="checkbox"
                checked={draft.quoteCurrencies.includes(quote)}
                onChange={() => {
                  setDraft({ ...draft, quoteCurrencies: toggleIn(draft.quoteCurrencies, quote) })
                }}
              />
              {quote}
            </label>
          ))}
        </div>
        {shown.quoteCurrencies !== undefined && (
          <span className="text-xs text-critical-fg">{shown.quoteCurrencies}</span>
        )}
      </fieldset>
      <TextField
        label={`每个交易所最多（1–${String(SYNC_LIMIT_MAX)}）`}
        inputMode="numeric"
        value={draft.limit}
        error={shown.limit}
        onChange={(event) => {
          setDraft({ ...draft, limit: event.target.value })
        }}
        className="w-48"
      />
      {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
      <div className="flex justify-end gap-2">
        <Button type="button" variant="ghost" disabled={actions.busy} onClick={onClose}>
          取消
        </Button>
        <Button type="submit" variant="primary" disabled={actions.busy}>
          {actions.busy ? '正在同步…' : '开始同步'}
        </Button>
      </div>
    </form>
  )
}

/** Synchronising the mapping centre with the exchanges' catalogues, with the outcome per exchange. */
export function SyncDialog({
  open,
  quoteCurrencies,
  actions,
  onClose,
}: {
  open: boolean
  quoteCurrencies: readonly QuoteCurrency[]
  actions: SymbolActions
  onClose: () => void
}): React.JSX.Element {
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="同步交易所目录"
      width="md"
    >
      {open && <SyncFlow quoteCurrencies={quoteCurrencies} actions={actions} onClose={onClose} />}
    </Dialog>
  )
}
