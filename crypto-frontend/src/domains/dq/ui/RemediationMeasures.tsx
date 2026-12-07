import { measureText } from '../model/remediation'
import type { DqMeasure } from '../model/control'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

export function RemediationMeasures({
  measures,
  now,
}: {
  measures: readonly DqMeasure[]
  now: number
}): React.JSX.Element {
  return (
    <ul aria-label="逐项处置期限" className="flex flex-col gap-2 text-sm text-text-2">
      {measures.map((measure) => (
        <li key={`${measure.kind}:${measure.exchange}`} className="min-w-0 break-words">
          <p className="font-medium text-text-1">{measureText(measure)}</p>
          <p>
            发出于 <time dateTime={new Date(measure.issuedAt).toISOString()}>{TIME.format(measure.issuedAt)}</time>
            {' · '}计划到期{' '}
            <time dateTime={new Date(measure.expireAt).toISOString()}>{TIME.format(measure.expireAt)}</time>
            {measure.expireAt <= now && <span className="text-warning-fg"> · 期限已过，等待执行核对</span>}
          </p>
        </li>
      ))}
    </ul>
  )
}
