/**
 * The three things an operator can do (backend MonitorController, ADMIN or OPS only): take over the
 * remediation by hand, release that takeover, and acknowledge the incident. Each is written as a draft,
 * checked here before anything is sent, and turned into the backend's body with the signed-in user as
 * the operator. The backend keeps a takeover for at most 6 hours and an acknowledgement for at most 4;
 * the limits here are the same, so nothing is cut short without the operator knowing.
 */
import { normalizeSymbol } from '@/domains/market/model'

import { exchangeName } from './codes'

export type OverrideAction = 'suppress' | 'shed' | 'pause'

export const OVERRIDE_ACTIONS: readonly { value: OverrideAction; label: string; description: string }[] = [
  { value: 'suppress', label: '抑制交易对', description: '停止采集所列交易对，其余照常。' },
  { value: 'shed', label: '全局降载', description: '降低各交易所采集负载；可同时抑制所列交易对。' },
  { value: 'pause', label: '整所暂停', description: '停止采集该交易所的全部交易对，并全局降载。' },
]

export const OVERRIDE_MAX_MINUTES = 360
export const ACKNOWLEDGE_MAX_MINUTES = 240
export const DEFAULT_HOLD_MINUTES = 60
const NOTE_MAX = 200
const TICKET_MAX = 64

export interface OverrideDraft {
  /** Lower case, as the page lists exchanges; the backend upper-cases it. */
  exchange: string | undefined
  action: OverrideAction
  symbols: readonly string[]
  holdMinutes: number
  note: string
  ticketId: string
}

export interface ReleaseDraft {
  note: string
  ticketId: string
}

export interface AcknowledgeDraft {
  holdMinutes: number
  note: string
  ticketId: string
}

/** Why a draft cannot be sent, field by field; empty when it can. */
export type DraftErrors = Partial<Record<'exchange' | 'symbols' | 'holdMinutes' | 'note' | 'ticketId', string>>

const holdError = (minutes: number, max: number): string | undefined =>
  Number.isInteger(minutes) && minutes >= 1 && minutes <= max ? undefined : `保持时长须为 1–${String(max)} 分钟的整数`

function noteError(note: string): string | undefined {
  if (note.trim() === '') return '请写明原因'
  return note.trim().length > NOTE_MAX ? `原因不超过 ${String(NOTE_MAX)} 个字` : undefined
}

function ticketError(ticket: string, required: boolean): string | undefined {
  if (ticket.trim() === '') return required ? '请填写工单号' : undefined
  return ticket.trim().length > TICKET_MAX ? `工单号不超过 ${String(TICKET_MAX)} 个字符` : undefined
}

type DraftField = keyof DraftErrors

const withoutBlanks = (errors: Partial<Record<DraftField, string | undefined>>): DraftErrors =>
  Object.fromEntries(Object.entries(errors).filter(([, message]) => message !== undefined))

export function overrideErrors(draft: OverrideDraft): DraftErrors {
  return withoutBlanks({
    exchange: draft.action === 'pause' && draft.exchange === undefined ? '整所暂停须选择交易所' : undefined,
    symbols: draft.action === 'suppress' && draft.symbols.length === 0 ? '请至少列出一个要抑制的交易对' : undefined,
    holdMinutes: holdError(draft.holdMinutes, OVERRIDE_MAX_MINUTES),
    note: noteError(draft.note),
    ticketId: ticketError(draft.ticketId, true),
  })
}

export const releaseErrors = (draft: ReleaseDraft): DraftErrors =>
  withoutBlanks({ note: noteError(draft.note), ticketId: ticketError(draft.ticketId, false) })

export const acknowledgeErrors = (draft: AcknowledgeDraft): DraftErrors =>
  withoutBlanks({
    holdMinutes: holdError(draft.holdMinutes, ACKNOWLEDGE_MAX_MINUTES),
    note: noteError(draft.note),
    ticketId: ticketError(draft.ticketId, false),
  })

/** `BTC-USDT, ethusdt，SOL/USDT` → the pairs, normalised and each once, and what could not be read as one. */
export function symbolsOf(text: string): { symbols: string[]; unreadable: string[] } {
  const words = text
    .split(/[\s,，、]+/)
    .map((word) => word.trim())
    .filter((word) => word !== '')
  const symbols = new Set<string>()
  const unreadable: string[] = []
  for (const word of words) {
    const symbol = normalizeSymbol(word)
    if (symbol === undefined) unreadable.push(word)
    else symbols.add(symbol)
  }
  return { symbols: [...symbols], unreadable }
}

/**
 * The request bodies. The backend records the signed-in user as the operator, so none is sent; it
 * checks the same required fields as here and refuses a write without them.
 */
export function overrideBody(draft: OverrideDraft): Readonly<Record<string, unknown>> {
  return {
    note: draft.note.trim(),
    ticketId: draft.ticketId.trim(),
    exchange: draft.exchange?.toUpperCase() ?? '',
    suppressedSymbols: draft.action === 'pause' ? [] : draft.symbols,
    forceLoadShedding: draft.action !== 'suppress',
    pauseExchange: draft.action === 'pause',
    holdMs: draft.holdMinutes * 60_000,
  }
}

export const releaseBody = (draft: ReleaseDraft): Readonly<Record<string, unknown>> => ({
  note: draft.note.trim(),
  ticketId: draft.ticketId.trim(),
})

export const acknowledgeBody = (draft: AcknowledgeDraft): Readonly<Record<string, unknown>> => ({
  note: draft.note.trim(),
  ticketId: draft.ticketId.trim(),
  holdMs: draft.holdMinutes * 60_000,
})

/** What a takeover will do to the collection, said before it is sent. */
export function overrideConsequence(draft: OverrideDraft): string {
  const place = draft.exchange === undefined ? '各交易所' : exchangeName(draft.exchange)
  const symbols = draft.symbols.join('、')
  const effect: Readonly<Record<OverrideAction, string>> = {
    pause: `采集器将停止采集 ${place} 的全部交易对，并降低各交易所的采集负载。`,
    shed: `${symbols === '' ? '' : `采集器将停止采集 ${place} 的 ${symbols}；`}降低各交易所的采集负载。`,
    suppress: `采集器将停止采集 ${place} 的 ${symbols}。`,
  }
  return effect[draft.action]
}
