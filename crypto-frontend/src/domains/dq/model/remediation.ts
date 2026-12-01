import { isRecord, textIn, type Fields } from '@/shared/lib/fields'

import { exchangeName, stateText } from './codes'
import type { DqMeasure, DqRemediation, DqRemediationEvidence } from './control'

const invalid = (): never => {
  throw new TypeError('The DQ remediation response is not a complete valid measure snapshot.')
}

/** Control protocol timestamps are milliseconds, including zero; no seconds or text coercion. */
function timestamp(value: unknown): number {
  return typeof value === 'number' &&
    Number.isSafeInteger(value) &&
    value >= 0 &&
    !Number.isNaN(new Date(value).getTime())
    ? value
    : invalid()
}

/** A broken leaf invalidates the snapshot, rather than disappearing and looking like a release. */
export function measuresFrom(value: unknown): readonly DqMeasure[] {
  if (!Array.isArray(value)) return invalid()
  const keys = new Set<string>()
  return value.map((item: unknown) => {
    if (!isRecord(item)) return invalid()
    const { kind, exchange, suppressedSymbols } = item
    if (kind !== 'SUPPRESS_SYMBOLS' && kind !== 'REDUCE_LOAD' && kind !== 'PAUSE_EXCHANGE') return invalid()
    if (typeof exchange !== 'string' || exchange !== exchange.trim().toUpperCase()) return invalid()
    if (!Array.isArray(suppressedSymbols)) return invalid()
    const symbols = suppressedSymbols.map((symbol: unknown): string =>
      typeof symbol === 'string' && symbol.trim() !== '' ? symbol : invalid(),
    )
    if (new Set(symbols).size !== symbols.length) return invalid()
    if (kind === 'SUPPRESS_SYMBOLS' ? symbols.length === 0 : symbols.length !== 0) return invalid()
    if (kind === 'REDUCE_LOAD' && exchange !== '') return invalid()
    if (kind === 'PAUSE_EXCHANGE' && exchange === '') return invalid()
    const issuedAt = timestamp(item['issuedAt'])
    const expireAt = timestamp(item['expireAt'])
    if (expireAt <= issuedAt) return invalid()
    const key = `${kind}:${exchange}`
    if (keys.has(key)) return invalid()
    keys.add(key)
    return { kind, exchange, suppressedSymbols: [...symbols], issuedAt, expireAt }
  })
}

function evidenceFrom(value: unknown): DqRemediationEvidence {
  if (!isRecord(value)) return invalid()
  const { pressure, targets, exchange } = value
  if (pressure !== 'ACTIVE' && pressure !== 'INACTIVE' && pressure !== 'UNKNOWN' && pressure !== 'DISABLED')
    return invalid()
  if (targets !== 'OBSERVED' && targets !== 'EMPTY' && targets !== 'UNAVAILABLE' && targets !== 'NOT_REQUIRED')
    return invalid()
  if (typeof exchange !== 'string' || (targets === 'OBSERVED' && exchange.trim() === '')) return invalid()
  return { pressure, targets, exchange }
}

export const remediationEvidencePending = (evidence: DqRemediationEvidence | undefined): boolean =>
  evidence?.pressure === 'UNKNOWN' ||
  (evidence?.pressure === 'ACTIVE' && (evidence.targets === 'EMPTY' || evidence.targets === 'UNAVAILABLE'))

/** A REST read or a pushed execution update must carry one complete v2 snapshot. */
export function remediationFrom(fields: Fields): DqRemediation {
  const evidence = 'evidence' in fields ? evidenceFrom(fields['evidence']) : undefined
  const origin = fields['origin']
  if (origin !== undefined && origin !== 'AUTOMATIC' && origin !== 'MANUAL') return invalid()
  const metadata: Pick<DqRemediation, 'reason' | 'evidence' | 'origin'> = {
    reason: textIn(fields, 'reason'),
    evidence,
    origin,
  }
  if (
    fields['protocolVersion'] !== 2 ||
    typeof fields['reason'] !== 'string' ||
    typeof fields['incidentStatus'] !== 'string'
  )
    return invalid()
  const measures = measuresFrom(fields['measures'])
  const updatedAt = timestamp(fields['updatedAt'])
  const evaluatedAt = timestamp(fields['evaluatedAt'])
  const expireAt = timestamp(fields['expireAt'])
  if (
    evaluatedAt < updatedAt ||
    measures.some((measure) => measure.issuedAt > evaluatedAt || measure.expireAt <= evaluatedAt)
  )
    return invalid()
  if (
    measures.length > 0 &&
    (expireAt <= updatedAt || Math.max(...measures.map((measure) => measure.expireAt)) !== expireAt)
  )
    return invalid()
  const forceLoadShedding = measures.some((measure) => measure.kind === 'REDUCE_LOAD')
  const pauseExchange = measures.some((measure) => measure.kind === 'PAUSE_EXCHANGE')
  const suppressedSymbols = [...new Set(measures.flatMap((measure) => measure.suppressedSymbols))]
  const exchanges = [
    ...new Set(measures.filter((measure) => measure.kind !== 'REDUCE_LOAD').map((measure) => measure.exchange)),
  ]
  const active = measures.length > 0
  const scope = !active
    ? 'NONE'
    : forceLoadShedding
      ? measures.length === 1
        ? 'GLOBAL'
        : 'MULTIPLE'
      : exchanges.length > 1
        ? 'MULTIPLE'
        : pauseExchange
          ? 'EXCHANGE'
          : 'SYMBOL'
  const action = pauseExchange
    ? forceLoadShedding
      ? 'PAUSE_EXCHANGE_AND_REDUCE_LOAD'
      : 'PAUSE_EXCHANGE'
    : forceLoadShedding
      ? suppressedSymbols.length === 0
        ? 'REDUCE_LOAD'
        : 'REDUCE_LOAD_AND_SUPPRESS_SYMBOLS'
      : active
        ? 'SUPPRESS_SYMBOLS'
        : 'NONE'
  return {
    ...metadata,
    active,
    action,
    scope,
    exchange: exchanges.length === 1 && scope !== 'MULTIPLE' ? exchanges[0] : undefined,
    suppressedSymbols,
    forceLoadShedding,
    pauseExchange,
    updatedAt,
    evaluatedAt,
    expireAt,
    measures,
  }
}

/** Only a push may update metadata without carrying an execution snapshot. */
export function remediationPatchFrom(fields: Fields): Partial<DqRemediation> {
  if ('measures' in fields) return remediationFrom(fields)
  if (
    [
      'protocolVersion',
      'active',
      'action',
      'scope',
      'exchange',
      'suppressedSymbols',
      'forceLoadShedding',
      'pauseExchange',
      'updatedAt',
      'evaluatedAt',
      'expireAt',
    ].some((key) => key in fields)
  )
    return invalid()
  return {
    ...('reason' in fields ? { reason: textIn(fields, 'reason') } : {}),
    ...('evidence' in fields ? { evidence: evidenceFrom(fields['evidence']) } : {}),
  }
}

/** Labels use each measure's own scope; a mixed plan's blank summary exchange is not a global scope. */
export function measureText(measure: DqMeasure): string {
  const place = measure.exchange === '' ? '各交易所' : exchangeName(measure.exchange)
  return measure.kind === 'SUPPRESS_SYMBOLS'
    ? `${place} · ${stateText(measure.kind)} ${measure.suppressedSymbols.join('、')}`
    : `${place} · ${stateText(measure.kind)}`
}
