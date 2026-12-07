/**
 * The four audit trails the backend keeps — incident lifecycle, automatic remediation, manual override
 * and acknowledgement — as one timeline, newest first. Each entry is read field by field; the words of
 * every entry are built here so the page only lays them out.
 */
import { booleanIn, countIn, momentIn, textIn, textsIn, type Fields } from '@/shared/lib/fields'

import { exchangeName, stateText, triggerText } from './codes'
import { reasonText } from './reason'
import { measuresFrom, measureText } from './remediation'

export type TimelineKind = 'lifecycle' | 'remediation' | 'manual' | 'acknowledgement'

export const TIMELINE_KIND_TEXT: Readonly<Record<TimelineKind, string>> = {
  lifecycle: '生命周期',
  remediation: '自动处置',
  manual: '人工接管',
  acknowledgement: '事件确认',
}

export interface TimelineEntry {
  key: string
  kind: TimelineKind
  at: number | undefined
  /** What changed, in a few words. */
  title: string
  /** The details, one per line, each once. */
  lines: readonly string[]
}

export interface AuditTrails {
  lifecycle: readonly Fields[]
  remediation: readonly Fields[]
  manual: readonly Fields[]
  acknowledgement: readonly Fields[]
}

const CHANGE_TEXT: Readonly<Record<string, string>> = {
  ACTIVATED: '处置启动',
  UPDATED: '处置更新',
  RECOVERED: '处置解除',
  NOOP: '无变化',
  MANUAL_APPLIED: '接管生效',
  MANUAL_RELEASED: '接管释放',
  MANUAL_EXPIRED: '自然过期',
  ACKNOWLEDGED: '已确认',
}

const changeText = (change: string): string => CHANGE_TEXT[change] ?? change

/** Each line once: an entry's lines are keyed by their text. */
const unique = (lines: readonly string[]): string[] => [...new Set(lines)]

/** Where a plan applies: an exchange (or all of them) and how widely. */
const placeText = (exchange: string | undefined, scope: string | undefined): string =>
  `${scope === 'MULTIPLE' ? '分项范围' : exchange === undefined ? '全局' : exchangeName(exchange)} / ${stateText(scope ?? 'NONE')}`

function lifecycleEntry(fields: Fields, index: number): TimelineEntry {
  const lifecycle = textIn(fields, 'lifecycleStatus')
  const previous = textIn(fields, 'previousLifecycleStatus')
  return {
    key: `lifecycle-${String(index)}`,
    kind: 'lifecycle',
    at: momentIn(fields, 'updatedAt'),
    title: stateText(lifecycle),
    lines: unique([
      `事件状态：${stateText(textIn(fields, 'status'))}`,
      `${stateText(previous)} → ${stateText(lifecycle)}`,
      reasonText(textIn(fields, 'reason'), '稳定'),
      `来源：${triggerText(textIn(fields, 'triggerType'))}`,
    ]),
  }
}

function remediationEntry(fields: Fields, index: number): TimelineEntry {
  const action = textIn(fields, 'action')
  const exchange = textIn(fields, 'exchange')
  const previousAction = textIn(fields, 'previousAction')
  const previousExchange = textIn(fields, 'previousExchange')
  const hasPrevious =
    previousAction !== undefined || previousExchange !== undefined || textIn(fields, 'previousScope') !== undefined
  const expired = booleanIn(fields, 'manualOverrideExpired') === true
  const suppressed = textsIn(fields, 'suppressedSymbols').length
  const lines = [
    `${stateText(action)} · ${placeText(exchange, textIn(fields, 'scope'))}`,
    `来源：${triggerText(textIn(fields, 'triggerType'))}`,
    ...(hasPrevious
      ? [
          `前态：${stateText(previousAction ?? 'NONE')} / ${textIn(fields, 'previousScope') === 'MULTIPLE' ? '分项范围' : previousExchange === undefined ? '全局' : exchangeName(previousExchange)} → ${stateText(action ?? 'NONE')} / ${textIn(fields, 'scope') === 'MULTIPLE' ? '分项范围' : exchange === undefined ? '全局' : exchangeName(exchange)}`,
        ]
      : []),
    ...(expired
      ? [
          '恢复原因：人工接管已过期',
          `${textIn(fields, 'manualOverrideOperator') ?? 'manual'} / ${textIn(fields, 'manualOverrideTicketId') ?? 'no-ticket'}`,
        ]
      : []),
    booleanIn(fields, 'pauseExchange') === true
      ? '整所暂停'
      : `抑制 ${String(countIn(fields, 'suppressedSymbolCount') ?? suppressed)} 对`,
  ]
  for (const [key, label] of [
    ['previousMeasures', '前态措施'],
    ['measures', '本次措施'],
  ] as const) {
    if (!(key in fields)) continue
    try {
      const measures = measuresFrom(fields[key])
      lines.push(
        ...(measures.length === 0
          ? [`${label}：无`]
          : measures.map(
              (measure) =>
                `${label}：${measureText(measure)}；发出 ${new Date(measure.issuedAt).toISOString()}；计划到期 ${new Date(measure.expireAt).toISOString()}`,
            )),
      )
    } catch (error) {
      if (!(error instanceof TypeError)) throw error
      lines.push(`${label}：记录无效，无法确认范围与期限`)
    }
  }
  return {
    key: `remediation-${String(index)}`,
    kind: 'remediation',
    at: momentIn(fields, 'auditAt', 'updatedAt'),
    title: changeText(textIn(fields, 'changeType') ?? 'UPDATED'),
    lines: unique(lines),
  }
}

function manualEntry(fields: Fields, index: number): TimelineEntry {
  const change = textIn(fields, 'changeType') ?? 'MANUAL'
  const exchange = textIn(fields, 'exchange')
  return {
    key: `manual-${String(index)}`,
    kind: 'manual',
    at: momentIn(fields, 'auditAt', 'updatedAt'),
    title: changeText(change),
    lines: unique([
      `${stateText(textIn(fields, 'action'))} · ${exchange === undefined ? '全局' : exchangeName(exchange)}`,
      `${textIn(fields, 'operator') ?? 'manual'} / ${textIn(fields, 'ticketId') ?? 'no-ticket'}`,
      ...(textIn(fields, 'note') === undefined ? [] : [reasonText(textIn(fields, 'note'))]),
    ]),
  }
}

function acknowledgementEntry(fields: Fields, index: number): TimelineEntry {
  return {
    key: `acknowledgement-${String(index)}`,
    kind: 'acknowledgement',
    at: momentIn(fields, 'auditAt', 'updatedAt'),
    title: changeText(textIn(fields, 'changeType') ?? 'ACKNOWLEDGED'),
    lines: unique([
      `${textIn(fields, 'operator') ?? 'ops'} / ${textIn(fields, 'ticketId') ?? 'no-ticket'}`,
      reasonText(textIn(fields, 'note') ?? textIn(fields, 'incidentReason')),
    ]),
  }
}

/** The four trails as one, newest first; entries without a time go last, in the order they came. */
export function timelineOf(trails: AuditTrails): TimelineEntry[] {
  const entries: TimelineEntry[] = [
    ...trails.lifecycle.map(lifecycleEntry),
    ...trails.remediation.map(remediationEntry),
    ...trails.manual.map(manualEntry),
    ...trails.acknowledgement.map(acknowledgementEntry),
  ]
  return entries.toSorted((a, b) => (b.at ?? Number.NEGATIVE_INFINITY) - (a.at ?? Number.NEGATIVE_INFINITY))
}
