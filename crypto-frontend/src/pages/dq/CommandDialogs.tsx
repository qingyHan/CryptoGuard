import { useState } from 'react'

import {
  ACKNOWLEDGE_MAX_MINUTES,
  acknowledgeErrors,
  DEFAULT_HOLD_MINUTES,
  exchangeName,
  EXCHANGES,
  OVERRIDE_ACTIONS,
  OVERRIDE_MAX_MINUTES,
  overrideConsequence,
  overrideErrors,
  reasonText,
  releaseErrors,
  stateText,
  symbolsOf,
  type AcknowledgeDraft,
  type DqControl,
  type DraftErrors,
  type OverrideAction,
  type OverrideDraft,
  type ReleaseDraft,
} from '@/domains/dq'
import { Button, Dialog, OptionGroup, SelectField, TextField } from '@/shared/ui'

import { clockText } from './format'
import type { DqActions } from './use-dq-actions'

/** The word an operator types before pausing a whole exchange. */
const PAUSE_WORD = '暂停'

interface CommandProps<Draft> {
  open: boolean
  onClose: () => void
  /** Sends the draft; true when the backend took it. */
  onSubmit: (draft: Draft) => Promise<boolean>
  busy: boolean
  /** Why the last attempt failed, when it did. */
  failure: string | undefined
  /** Who the backend records as the operator. */
  operator: string
}

function Operator({ name }: { name: string }): React.JSX.Element {
  return (
    <p className="text-sm text-text-2">
      操作人：<span className="font-medium text-text-1">{name}</span>（当前登录账号，写入审计记录）
    </p>
  )
}

function NoteField({
  label,
  value,
  error,
  onChange,
}: {
  label: string
  value: string
  error: string | undefined
  onChange: (value: string) => void
}): React.JSX.Element {
  return (
    <label className="flex flex-col gap-1.5 text-sm font-medium text-text-1">
      {label}
      <textarea
        value={value}
        rows={3}
        aria-invalid={error !== undefined}
        onChange={(event) => {
          onChange(event.target.value)
        }}
        className="w-full field resize-none px-3 py-2 font-normal"
      />
      {error !== undefined && <span className="text-xs font-normal text-critical-fg">{error}</span>}
    </label>
  )
}

const minutesOf = (text: string): number => (text.trim() === '' ? Number.NaN : Number(text))

/** The errors to show: none until the operator first tries to go on. */
const shownErrors = (tried: boolean, errors: DraftErrors): DraftErrors => (tried ? errors : {})

/**
 * Taking the remediation over by hand, in two steps: what to do, then what it will do to the collection,
 * confirmed (pausing a whole exchange needs the word typed).
 */
function OverrideDialog({
  open,
  onClose,
  onSubmit,
  busy,
  failure,
  operator,
  now,
}: CommandProps<OverrideDraft> & { now: number }): React.JSX.Element {
  const [exchange, setExchange] = useState<string | undefined>(undefined)
  const [action, setAction] = useState<OverrideAction>('suppress')
  const [symbolText, setSymbolText] = useState('')
  const [minutes, setMinutes] = useState(String(DEFAULT_HOLD_MINUTES))
  const [note, setNote] = useState('')
  const [ticketId, setTicketId] = useState('')
  const [step, setStep] = useState<'fill' | 'confirm'>('fill')
  const [tried, setTried] = useState(false)
  const [typed, setTyped] = useState('')
  const [shownOpen, setShownOpen] = useState(open)
  if (shownOpen !== open) {
    // Each opening starts afresh.
    setShownOpen(open)
    setExchange(undefined)
    setAction('suppress')
    setSymbolText('')
    setMinutes(String(DEFAULT_HOLD_MINUTES))
    setNote('')
    setTicketId('')
    setStep('fill')
    setTried(false)
    setTyped('')
  }
  const parsed = symbolsOf(symbolText)
  const draft: OverrideDraft = {
    exchange,
    action,
    symbols: parsed.symbols,
    holdMinutes: minutesOf(minutes),
    note,
    ticketId,
  }
  const errors: DraftErrors = {
    ...overrideErrors(draft),
    ...(action !== 'pause' && parsed.unreadable.length > 0
      ? { symbols: `无法识别：${parsed.unreadable.join('、')}` }
      : {}),
  }
  const shown = shownErrors(tried, errors)
  const send = async (sent: typeof draft): Promise<void> => {
    if (await onSubmit(sent)) onClose()
  }
  const until = now + draft.holdMinutes * 60_000
  const armed = action !== 'pause' || typed.trim() === PAUSE_WORD
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title={step === 'fill' ? '人工接管' : '确认人工接管'}
      width="md"
    >
      {step === 'fill' ? (
        <form
          noValidate
          onSubmit={(event) => {
            event.preventDefault()
            setTried(true)
            if (Object.keys(errors).length === 0) setStep('confirm')
          }}
          className="flex flex-col gap-4 px-5 pt-4 pb-5"
        >
          <OptionGroup
            legend="动作"
            name="dq-override-action"
            value={action}
            options={OVERRIDE_ACTIONS}
            onChange={setAction}
          />
          <div className="grid gap-3 sm:grid-cols-2">
            <div className="flex flex-col gap-1">
              <SelectField
                label="交易所"
                value={exchange}
                any={action === 'pause' ? '请选择交易所' : '全部交易所'}
                options={EXCHANGES}
                onChange={setExchange}
              />
              {shown.exchange !== undefined && <span className="text-xs text-critical-fg">{shown.exchange}</span>}
            </div>
            <TextField
              label={`保持时长（分钟，1–${String(OVERRIDE_MAX_MINUTES)}）`}
              inputMode="numeric"
              value={minutes}
              error={shown.holdMinutes}
              onChange={(event) => {
                setMinutes(event.target.value)
              }}
            />
          </div>
          {action !== 'pause' && (
            <TextField
              label={action === 'shed' ? '抑制交易对（可选，逗号或空格分隔）' : '抑制交易对（逗号或空格分隔）'}
              placeholder="BTC-USDT, ETH-USDT"
              value={symbolText}
              error={shown.symbols}
              onChange={(event) => {
                setSymbolText(event.target.value)
              }}
            />
          )}
          <NoteField label="原因（必填）" value={note} error={shown.note} onChange={setNote} />
          <TextField
            label="工单号（必填）"
            value={ticketId}
            error={shown.ticketId}
            onChange={(event) => {
              setTicketId(event.target.value)
            }}
          />
          <Operator name={operator} />
          <div className="flex justify-end gap-2">
            <Button type="button" variant="ghost" onClick={onClose}>
              取消
            </Button>
            <Button type="submit" variant="primary">
              下一步：查看影响
            </Button>
          </div>
        </form>
      ) : (
        <div className="flex flex-col gap-4 px-5 pt-4 pb-5">
          <p className="text-sm text-text-1">
            将对 {exchange === undefined ? '各交易所' : exchangeName(exchange)} 执行「
            {OVERRIDE_ACTIONS.find((each) => each.value === action)?.label}」，持续 {String(draft.holdMinutes)} 分钟（至{' '}
            {clockText(until)}）。
          </p>
          <p className="text-sm font-medium text-warning-fg">{overrideConsequence(draft)}</p>
          <p className="text-sm text-text-2">
            原因：{note.trim()} · 工单：{ticketId.trim()} · 操作人：{operator}
          </p>
          {action === 'pause' && (
            <label className="flex flex-col gap-1.5 text-sm text-text-2">
              请输入「{PAUSE_WORD}」以确认
              <input
                value={typed}
                autoComplete="off"
                onChange={(event) => {
                  setTyped(event.target.value)
                }}
                className="h-9 field px-3"
              />
            </label>
          )}
          {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
          <div className="flex justify-end gap-2">
            <Button
              variant="ghost"
              disabled={busy}
              onClick={() => {
                setStep('fill')
              }}
            >
              返回修改
            </Button>
            <Button
              variant="primary"
              disabled={busy || !armed}
              onClick={() => {
                void send(draft)
              }}
            >
              {busy ? '正在接管…' : '确认接管'}
            </Button>
          </div>
        </div>
      )}
    </Dialog>
  )
}

/** Releasing a takeover: what is in force, and why it is let go. */
function ReleaseDialog({
  open,
  onClose,
  onSubmit,
  busy,
  failure,
  operator,
  control,
  now,
}: CommandProps<ReleaseDraft> & { control: DqControl | undefined; now: number }): React.JSX.Element {
  const [note, setNote] = useState('')
  const [ticketId, setTicketId] = useState('')
  const [tried, setTried] = useState(false)
  const [shownOpen, setShownOpen] = useState(open)
  if (shownOpen !== open) {
    setShownOpen(open)
    setNote('')
    setTicketId('')
    setTried(false)
  }
  const draft: ReleaseDraft = { note, ticketId }
  const errors = releaseErrors(draft)
  const shown = shownErrors(tried, errors)
  const send = async (sent: typeof draft): Promise<void> => {
    if (await onSubmit(sent)) onClose()
  }
  const override = control?.manualOverride
  const expireAt = override?.expireAt
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="释放人工接管"
      width="md"
    >
      <form
        noValidate
        onSubmit={(event) => {
          event.preventDefault()
          setTried(true)
          if (Object.keys(errors).length === 0) void send(draft)
        }}
        className="flex flex-col gap-4 px-5 pt-4 pb-5"
      >
        {override !== undefined && (
          <p className="text-sm text-text-1">
            当前接管：{stateText(override.action)} ·{' '}
            {override.exchange === undefined
              ? '范围未知'
              : override.exchange === ''
                ? '各交易所'
                : exchangeName(override.exchange)}
            {expireAt !== undefined && expireAt > now && ` · 原定至 ${clockText(expireAt)}`}
          </p>
        )}
        <p className="text-sm text-text-2">释放后恢复自动处置：采集器按后端当前的自动处置计划执行。</p>
        <NoteField label="原因（必填）" value={note} error={shown.note} onChange={setNote} />
        <TextField
          label="工单号（可选）"
          value={ticketId}
          error={shown.ticketId}
          onChange={(event) => {
            setTicketId(event.target.value)
          }}
        />
        <Operator name={operator} />
        {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
        <div className="flex justify-end gap-2">
          <Button type="button" variant="ghost" disabled={busy} onClick={onClose}>
            取消
          </Button>
          <Button type="submit" variant="primary" disabled={busy}>
            {busy ? '正在释放…' : '确认释放'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}

/** Acknowledging the open incident: what it is, for how long, and why. */
function AcknowledgeDialog({
  open,
  onClose,
  onSubmit,
  busy,
  failure,
  operator,
  control,
}: CommandProps<AcknowledgeDraft> & { control: DqControl | undefined }): React.JSX.Element {
  const [minutes, setMinutes] = useState(String(DEFAULT_HOLD_MINUTES))
  const [note, setNote] = useState('')
  const [ticketId, setTicketId] = useState('')
  const [tried, setTried] = useState(false)
  const [shownOpen, setShownOpen] = useState(open)
  if (shownOpen !== open) {
    setShownOpen(open)
    setMinutes(String(DEFAULT_HOLD_MINUTES))
    setNote('')
    setTicketId('')
    setTried(false)
  }
  const draft: AcknowledgeDraft = { holdMinutes: minutesOf(minutes), note, ticketId }
  const errors = acknowledgeErrors(draft)
  const shown = shownErrors(tried, errors)
  const send = async (sent: typeof draft): Promise<void> => {
    if (await onSubmit(sent)) onClose()
  }
  const incident = control?.incident
  return (
    <Dialog
      open={open}
      onOpenChange={(next) => {
        if (!next) onClose()
      }}
      title="确认事件"
      width="md"
    >
      <form
        noValidate
        onSubmit={(event) => {
          event.preventDefault()
          setTried(true)
          if (Object.keys(errors).length === 0) void send(draft)
        }}
        className="flex flex-col gap-4 px-5 pt-4 pb-5"
      >
        {incident !== undefined && (
          <p className="text-sm text-text-1">
            当前事件：{stateText(incident.status)}
            {incident.severity === undefined ? '' : `（${incident.severity}）`} ·{' '}
            {reasonText(incident.statusReason, '等待评估')}
          </p>
        )}
        <p className="text-sm text-text-2">确认表示已有人接手此事件；确认在保持时长后到期。</p>
        <TextField
          label={`保持时长（分钟，1–${String(ACKNOWLEDGE_MAX_MINUTES)}）`}
          inputMode="numeric"
          value={minutes}
          error={shown.holdMinutes}
          onChange={(event) => {
            setMinutes(event.target.value)
          }}
        />
        <NoteField label="确认说明（必填）" value={note} error={shown.note} onChange={setNote} />
        <TextField
          label="工单号（可选）"
          value={ticketId}
          error={shown.ticketId}
          onChange={(event) => {
            setTicketId(event.target.value)
          }}
        />
        <Operator name={operator} />
        {failure !== undefined && <p className="text-sm text-critical-fg">{failure}</p>}
        <div className="flex justify-end gap-2">
          <Button type="button" variant="ghost" disabled={busy} onClick={onClose}>
            取消
          </Button>
          <Button type="submit" variant="primary" disabled={busy}>
            {busy ? '正在确认…' : '确认事件'}
          </Button>
        </div>
      </form>
    </Dialog>
  )
}

export interface CommandDialogsProps {
  /** The dialog open, if any. */
  command: 'override' | 'release' | 'acknowledge' | undefined
  onClose: () => void
  actions: DqActions
  /** Why the last write failed, when it did. */
  failure: string | undefined
  operator: string
  control: DqControl | undefined
  now: number
}

/** The three operator dialogs, loaded together the first time one opens. */
export function CommandDialogs({
  command,
  onClose,
  actions,
  failure,
  operator,
  control,
  now,
}: CommandDialogsProps): React.JSX.Element {
  const shared = { onClose, busy: actions.busy, failure, operator }
  return (
    <>
      <OverrideDialog {...shared} open={command === 'override'} onSubmit={actions.override} now={now} />
      <ReleaseDialog {...shared} open={command === 'release'} onSubmit={actions.release} control={control} now={now} />
      <AcknowledgeDialog
        {...shared}
        open={command === 'acknowledge'}
        onSubmit={actions.acknowledge}
        control={control}
      />
    </>
  )
}
