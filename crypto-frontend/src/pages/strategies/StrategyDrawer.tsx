import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useMutation } from '@tanstack/react-query'
import { useId, useState } from 'react'

import {
  DESCRIPTION_MAX,
  draftOf,
  draftProblems,
  CREATABLE_TYPES,
  newDraft,
  strategyMutations,
  StrategyRefused,
  typeOf,
  withType,
  type DraftField,
  type Strategy,
  type StrategyDraft,
} from '@/domains/strategy'
import { refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, Dialog, KeyValueList, Notice, Switch, TextField } from '@/shared/ui'

const SELECT =
  'h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none disabled:opacity-60'

export interface StrategyDrawerProps {
  platform: Platform
  open: boolean
  /** The strategy to edit; a new one when absent. */
  strategy: Strategy | undefined
  /** The pairs a strategy may watch (the collected pool), and whether that list could be read. */
  pairs: readonly string[]
  pairsKnown: boolean
  onClose: () => void
  onSaved: (saved: Strategy, created: boolean) => void
}

/** Why the save failed, in words; the backend's check names no field, so the page says what it checked. */
function failureWords(error: unknown): { title: string; text: string } {
  if (error instanceof StrategyRefused) {
    return {
      title: '后端判定配置无效',
      text: '后端只返回「配置无效」，没有说明是哪一项；常见原因是交易对不在可采集池中，或类型、参数不被接受。本页已核对：名称、类型、交易对已填写，参数在允许范围内。',
    }
  }
  return { title: '保存失败', text: refusalText(error) }
}

/**
 * Creates or edits a strategy. The form is drawn from the type's registered parameters, each with its
 * unit, range and meaning; the draft is checked here first and then by the backend's own check, and
 * only then saved. A type kept from older versions shows its parameters as they are and keeps them.
 */
export function StrategyDrawer({
  platform,
  open,
  strategy,
  pairs,
  pairsKnown,
  onClose,
  onSaved,
}: StrategyDrawerProps): React.JSX.Element {
  const save = useMutation(strategyMutations.save(platform))
  const initial = (): StrategyDraft => (strategy === undefined ? newDraft('PRICE_SPIKE') : draftOf(strategy))
  const [draft, setDraft] = useState<StrategyDraft>(initial)
  const [checked, setChecked] = useState(false)
  // Each opening starts from the strategy it edits.
  const [shown, setShown] = useState<{ open: boolean; strategy: Strategy | undefined }>({ open, strategy })
  if (shown.open !== open || shown.strategy !== strategy) {
    setShown({ open, strategy })
    setDraft(initial())
    setChecked(false)
    save.reset()
  }
  const descriptionId = useId()
  const type = typeOf(draft.type)
  const problems = draftProblems(draft)
  const problem = (field: DraftField): string | undefined => (checked ? problems[field] : undefined)
  const set = (next: Partial<StrategyDraft>): void => {
    setDraft({ ...draft, ...next })
  }
  const choices = [...new Set([...pairs, ...draft.symbols])]

  const submit = async (event: { preventDefault: () => void }): Promise<void> => {
    event.preventDefault()
    setChecked(true)
    if (Object.keys(problems).length > 0) return
    try {
      const saved = await save.mutateAsync({ draft, stored: strategy?.parameters ?? {} })
      onSaved(saved, strategy === undefined)
    } catch {
      // The failure is shown from the mutation's state below.
    }
  }
  const failure = save.isError ? failureWords(save.error) : undefined

  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title={strategy === undefined ? '新建策略' : `编辑策略：${strategy.name}`}
      placement="right"
      width="panel"
    >
      <form noValidate onSubmit={(event) => void submit(event)} className="flex min-h-0 flex-1 flex-col">
        <div className="flex flex-col gap-4 overflow-y-auto px-5 pt-4 pb-5">
          <TextField
            label="策略名称（最多 100 字）"
            value={draft.name}
            error={problem('name')}
            onChange={(event) => {
              set({ name: event.target.value })
            }}
          />
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            策略类型
            <select
              className={SELECT}
              value={draft.type}
              disabled={!type.creatable}
              onChange={(event) => {
                setDraft(withType(draft, event.target.value))
              }}
            >
              {!type.creatable && <option value={type.type}>{type.label}</option>}
              {CREATABLE_TYPES.map((each) => (
                <option key={each.type} value={each.type}>
                  {each.label}
                </option>
              ))}
            </select>
            {!type.creatable && (
              <span className="text-xs text-text-3">
                {type.executes
                  ? '这是旧版本的类型：后端按对应的新类型执行，参数可以修改；类型不能更改。'
                  : '这是旧版本的类型：后端不执行它，参数不能在这里修改，保存时原样保留；不能启用。'}
              </span>
            )}
          </label>

          <fieldset className="m-0 flex flex-col gap-2 border-0 p-0">
            <legend className="mb-1.5 text-sm text-text-2">监控的交易对</legend>
            <Switch
              label="全部交易对"
              showLabel
              checked={draft.allSymbols}
              onChange={(allSymbols) => {
                set({ allSymbols })
              }}
            />
            {!draft.allSymbols && (
              <div className="flex flex-wrap gap-x-4 gap-y-2">
                {choices.map((pair) => (
                  <label key={pair} className="inline-flex items-center gap-1.5 text-sm text-text-1">
                    <input
                      type="checkbox"
                      checked={draft.symbols.includes(pair)}
                      onChange={(event) => {
                        set({
                          symbols: event.target.checked
                            ? [...draft.symbols, pair]
                            : draft.symbols.filter((each) => each !== pair),
                        })
                      }}
                    />
                    {pair}
                  </label>
                ))}
              </div>
            )}
            {!pairsKnown && (
              <p className="text-xs text-warning-fg">
                可采集交易对读取失败，这里只列出常见交易对；不在可采集池中的交易对会被后端拒绝。
              </p>
            )}
            {problem('symbols') !== undefined && (
              <p role="alert" className="text-xs text-critical-fg">
                {problem('symbols')}
              </p>
            )}
          </fieldset>

          <fieldset className="m-0 flex flex-col gap-3 border-0 p-0">
            <legend className="mb-1.5 text-sm text-text-2">参数</legend>
            {type.editable ? (
              type.parameters.map((spec) => (
                <div key={spec.key} className="flex flex-col gap-1">
                  <TextField
                    label={`${spec.label}（${spec.unit}，${String(spec.min)}–${String(spec.max)}）`}
                    inputMode="decimal"
                    value={draft.parameters[spec.key] ?? ''}
                    error={problem(`parameter:${spec.key}`)}
                    onChange={(event) => {
                      set({ parameters: { ...draft.parameters, [spec.key]: event.target.value } })
                    }}
                  />
                  <p className="text-xs text-text-3">{spec.description}</p>
                </div>
              ))
            ) : Object.keys(draft.parameters).length === 0 ? (
              <p className="text-sm text-text-3">没有参数。</p>
            ) : (
              <KeyValueList items={Object.entries(draft.parameters).map(([key, value]) => ({ key, value }))} />
            )}
          </fieldset>

          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            描述（可选）
            <textarea
              rows={3}
              value={draft.description}
              aria-describedby={descriptionId}
              aria-invalid={problem('description') !== undefined}
              onChange={(event) => {
                set({ description: event.target.value })
              }}
              className="rounded-control border border-rule-strong bg-ink-1 px-3 py-2 text-sm text-text-1 focus:border-brand focus:outline-none"
            />
            <span
              id={descriptionId}
              className={problem('description') === undefined ? 'text-xs text-text-3' : 'text-xs text-critical-fg'}
            >
              {problem('description') ?? `${String(draft.description.trim().length)} / ${String(DESCRIPTION_MAX)}`}
            </span>
          </label>

          <Switch
            label="启用"
            showLabel
            checked={draft.enabled}
            // A type the engine does not run can be switched off, not on.
            disabled={!type.executes && !draft.enabled}
            onChange={(enabled) => {
              set({ enabled })
            }}
          />

          {failure !== undefined && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title={failure.title}>
              {failure.text}
            </Notice>
          )}
        </div>
        <div className="mt-auto flex justify-end gap-2 border-t border-rule px-5 py-4">
          <Button onClick={onClose}>取消</Button>
          <Button type="submit" variant="primary" disabled={save.isPending}>
            {save.isPending ? '保存中…' : strategy === undefined ? '创建' : '保存'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}
