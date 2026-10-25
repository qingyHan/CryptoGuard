import { useState } from 'react'

import { PAPER_INTERVALS, PAPER_STRATEGIES, paperProblems, type PaperDraft, type PaperField } from '@/domains/execution'
import { Button, Dialog, TextField } from '@/shared/ui'

const SELECT =
  'h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none'

export interface AccountFormProps {
  open: boolean
  /** Where the form starts: the account shown, or the defaults. */
  initial: PaperDraft
  pairs: readonly string[]
  pending: boolean
  failure: string | undefined
  onClose: () => void
  onStart: (draft: PaperDraft) => void
}

/** A new paper account. Its strategy is only a label: the engine computes no signal (said in the form). */
export function AccountForm({
  open,
  initial,
  pairs,
  pending,
  failure,
  onClose,
  onStart,
}: AccountFormProps): React.JSX.Element {
  const [draft, setDraft] = useState(initial)
  const [checked, setChecked] = useState(false)
  // Each opening starts from what the page offers.
  const [shown, setShown] = useState({ open, initial })
  if (shown.open !== open || shown.initial !== initial) {
    setShown({ open, initial })
    setDraft(initial)
    setChecked(false)
  }
  const problems = paperProblems(draft)
  const problem = (field: PaperField): string | undefined => (checked ? problems[field] : undefined)
  const set = (next: Partial<PaperDraft>): void => {
    setDraft({ ...draft, ...next })
  }
  const submit = (event: { preventDefault: () => void }): void => {
    event.preventDefault()
    setChecked(true)
    if (Object.keys(problems).length === 0) onStart(draft)
  }
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="新建模拟盘账户"
      width="md"
    >
      <form noValidate onSubmit={submit} className="flex flex-col gap-4 px-5 pt-4 pb-5">
        <div className="grid gap-3 sm:grid-cols-3">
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
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            策略标签
            <select
              className={SELECT}
              value={draft.strategy}
              onChange={(event) => {
                set({ strategy: PAPER_STRATEGIES.find((each) => each.id === event.target.value)?.id ?? draft.strategy })
              }}
            >
              {PAPER_STRATEGIES.map((each) => (
                <option key={each.id} value={each.id}>
                  {each.label}
                </option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            实时周期
            <select
              className={SELECT}
              value={draft.interval}
              onChange={(event) => {
                set({ interval: PAPER_INTERVALS.find((each) => each === event.target.value) ?? draft.interval })
              }}
            >
              {PAPER_INTERVALS.map((each) => (
                <option key={each} value={each}>
                  {each}
                </option>
              ))}
            </select>
          </label>
        </div>
        <p className="text-xs text-text-3">
          模拟盘引擎不计算策略信号，策略只作为账户标签；只有调试模式手动写入的买卖会成交。
        </p>
        <div className="grid grid-cols-2 gap-3">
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
        {failure !== undefined && (
          <p role="alert" className="text-sm text-critical-fg">
            启动失败：{failure}
          </p>
        )}
        <div className="flex justify-end gap-2 pt-2">
          <Button onClick={onClose}>取消</Button>
          <Button type="submit" variant="primary" disabled={pending}>
            {pending ? '启动中…' : '启动模拟盘'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}
