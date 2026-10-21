import { useState } from 'react'

import {
  channelText,
  RULE_CHANNELS,
  RULE_DEFAULTS,
  SEVERITY_TEXT,
  type AlertSeverity,
  type NotificationRule,
  type RuleChannel,
} from '@/domains/alerts'
import { Button, Dialog, Switch, TextField } from '@/shared/ui'

const SELECT =
  'h-9 rounded-control border border-rule-strong bg-ink-1 px-2 text-sm text-text-1 focus:border-brand focus:outline-none'
const SEVERITIES: readonly AlertSeverity[] = ['critical', 'high', 'medium', 'low']
/** The backend clamps the hourly limit to this range. */
const PER_HOUR = { min: 1, max: 1000 } as const

interface Draft {
  name: string
  symbolPattern: string
  severityMin: AlertSeverity
  channel: RuleChannel
  enabled: boolean
  quietHoursMuted: boolean
  maxPerHour: string
}

const draftOf = (rule: NotificationRule | undefined): Draft => ({
  name: rule?.name ?? '',
  symbolPattern: rule?.symbolPattern ?? RULE_DEFAULTS.symbolPattern,
  severityMin: rule?.severityMin ?? RULE_DEFAULTS.severityMin,
  channel: rule?.channel ?? RULE_DEFAULTS.channel,
  enabled: rule?.enabled ?? RULE_DEFAULTS.enabled,
  quietHoursMuted: rule?.quietHoursMuted ?? RULE_DEFAULTS.quietHoursMuted,
  maxPerHour: String(rule?.maxPerHour ?? RULE_DEFAULTS.maxPerHour),
})

/** What is wrong with the draft, field by field; nothing when it can be saved. */
function problemsOf(draft: Draft): Partial<Record<'name' | 'symbolPattern' | 'maxPerHour', string>> {
  const perHour = Number(draft.maxPerHour)
  return {
    ...(draft.name.trim() === '' ? { name: '请填写规则名称' } : {}),
    ...(draft.symbolPattern.trim() === '' ? { symbolPattern: '填写交易对，或用 * 表示全部' } : {}),
    ...(!Number.isSafeInteger(perHour) || perHour < PER_HOUR.min || perHour > PER_HOUR.max
      ? { maxPerHour: `请填写 ${String(PER_HOUR.min)}–${String(PER_HOUR.max)} 的整数` }
      : {}),
  }
}

export interface RuleDialogProps {
  open: boolean
  /** The rule to edit; a new one when absent. */
  rule: NotificationRule | undefined
  pending: boolean
  onOpenChange: (open: boolean) => void
  onSave: (rule: NotificationRule) => Promise<void>
}

/**
 * Creates or edits a routing rule. The fields say what the backend fills in when left at their
 * defaults; what is saved is what the backend answers with.
 */
export function RuleDialog({ open, rule, pending, onOpenChange, onSave }: RuleDialogProps): React.JSX.Element {
  const [draft, setDraft] = useState<Draft>(() => draftOf(rule))
  const [checked, setChecked] = useState(false)
  // Each opening starts from the rule it edits.
  const [shown, setShown] = useState<{ open: boolean; rule: NotificationRule | undefined }>({ open, rule })
  if (shown.open !== open || shown.rule !== rule) {
    setShown({ open, rule })
    setDraft(draftOf(rule))
    setChecked(false)
  }
  const problems = problemsOf(draft)
  const set = (next: Partial<Draft>): void => {
    setDraft({ ...draft, ...next })
  }
  const submit = async (event: { preventDefault: () => void }): Promise<void> => {
    event.preventDefault()
    setChecked(true)
    if (Object.keys(problems).length > 0) return
    await onSave({
      id: rule?.id,
      name: draft.name.trim(),
      symbolPattern: draft.symbolPattern.trim().toUpperCase() === '*' ? '*' : draft.symbolPattern.trim().toUpperCase(),
      severityMin: draft.severityMin,
      channel: draft.channel,
      enabled: draft.enabled,
      quietHoursMuted: draft.quietHoursMuted,
      maxPerHour: Number(draft.maxPerHour),
    })
  }
  const shownProblem = (field: keyof ReturnType<typeof problemsOf>): string | undefined =>
    checked ? problems[field] : undefined

  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      title={rule === undefined ? '新建路由规则' : '编辑路由规则'}
      width="md"
    >
      <form noValidate onSubmit={(event) => void submit(event)} className="flex flex-col gap-4 px-5 pt-4 pb-5">
        <TextField
          label="名称"
          value={draft.name}
          error={shownProblem('name')}
          onChange={(event) => {
            set({ name: event.target.value })
          }}
        />
        <TextField
          label="交易对（* 表示全部）"
          value={draft.symbolPattern}
          error={shownProblem('symbolPattern')}
          onChange={(event) => {
            set({ symbolPattern: event.target.value })
          }}
        />
        <div className="grid gap-4 sm:grid-cols-2">
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            最低严重度（缺省为高）
            <select
              className={SELECT}
              value={draft.severityMin}
              onChange={(event) => {
                set({
                  severityMin: SEVERITIES.find((each) => each === event.target.value) ?? RULE_DEFAULTS.severityMin,
                })
              }}
            >
              {SEVERITIES.map((severity) => (
                <option key={severity} value={severity}>
                  {SEVERITY_TEXT[severity]}
                </option>
              ))}
            </select>
          </label>
          <label className="flex flex-col gap-1.5 text-sm text-text-2">
            渠道
            <select
              className={SELECT}
              value={draft.channel}
              onChange={(event) => {
                set({ channel: RULE_CHANNELS.find((each) => each === event.target.value) ?? RULE_DEFAULTS.channel })
              }}
            >
              {RULE_CHANNELS.map((channel) => (
                <option key={channel} value={channel}>
                  {channelText(channel)}
                </option>
              ))}
            </select>
          </label>
        </div>
        <TextField
          label="每小时上限（1–1000，缺省 60）"
          inputMode="numeric"
          value={draft.maxPerHour}
          error={shownProblem('maxPerHour')}
          onChange={(event) => {
            set({ maxPerHour: event.target.value })
          }}
        />
        <div className="flex flex-col gap-2">
          <Switch
            label="静默时段内不发送"
            showLabel
            checked={draft.quietHoursMuted}
            onChange={(quietHoursMuted) => {
              set({ quietHoursMuted })
            }}
          />
          <Switch
            label="启用"
            showLabel
            checked={draft.enabled}
            onChange={(enabled) => {
              set({ enabled })
            }}
          />
        </div>
        <div className="flex justify-end gap-2 pt-2">
          <Button
            onClick={() => {
              onOpenChange(false)
            }}
          >
            取消
          </Button>
          <Button type="submit" variant="primary" disabled={pending}>
            {pending ? '保存中…' : '保存'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}
