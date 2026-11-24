import { sample } from './samples'

type Fields = Record<string, unknown>
const isFields = (value: unknown): value is Fields =>
  typeof value === 'object' && value !== null && !Array.isArray(value)

interface RecoveryAnswer extends Fields {
  data: Fields & { feedProgress: Fields }
}

/** A captured account with recovery metadata; prices, quantities and market times remain from the capture. */
export function paperRecovery(
  state: 'GAP' | 'RECOVERING' | 'CURRENT' | 'WAITING',
  accountId: string,
  read = false,
): RecoveryAnswer {
  const { body } = sample('paper/fed.holding')
  const data = isFields(body) ? body['data'] : undefined
  const result = isFields(data) ? data['result'] : undefined
  const last = isFields(data) ? data['lastBarTimestamp'] : undefined
  if (
    !isFields(body) ||
    !isFields(data) ||
    !isFields(result) ||
    !Array.isArray(result['trades']) ||
    result['trades'].length === 0 ||
    typeof last !== 'number'
  ) {
    throw new TypeError('The paper capture is missing its account, bar or fills.')
  }
  const checkedAt = last + 180_000
  return {
    ...body,
    data: {
      ...data,
      accountId,
      feedMode: 'REALTIME',
      dataSource: 'REALTIME_KLINE',
      accepted: read ? undefined : state !== 'WAITING',
      feedProgress: {
        status: state,
        reason: state === 'GAP' || state === 'WAITING' ? 'MISSING_BAR' : null,
        evaluatedAt: checkedAt,
        targetBarTimestamp: state === 'CURRENT' ? last : last + 120_000,
        nextBarTimestamp: last + 60_000,
        processedBars: state === 'WAITING' ? 0 : 2,
        recoveredBars: state === 'WAITING' ? 0 : 2,
        totalRecoveredBars: 4,
        lastRecoveryAt: checkedAt,
        lastRecoveryFrom: last - 60_000,
        lastRecoveryTo: last,
      },
      result: {
        ...result,
        trades: result['trades'].map((fill: unknown) =>
          isFields(fill) ? Object.assign({}, fill, { calculationMode: 'RECOVERY', calculatedAt: checkedAt }) : fill,
        ),
      },
    },
  }
}
