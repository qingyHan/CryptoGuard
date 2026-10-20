import { Link } from '@tanstack/react-router'

import type { HealthTone } from '@/domains/monitor'
import { formatAge } from '@/shared/lib/format'

import type { ServiceRow } from './use-system-health'

const DOT: Readonly<Record<HealthTone, string>> = {
  ok: 'bg-consensus-fg',
  warning: 'bg-warning-fg',
  critical: 'bg-critical-fg',
  unknown: 'bg-text-3',
}

const STATE_TEXT: Readonly<Record<HealthTone, string>> = {
  ok: 'text-consensus-fg',
  warning: 'text-warning-fg',
  critical: 'text-critical-fg',
  unknown: 'text-text-2',
}

function Row({ row, now }: { row: ServiceRow; now: number }): React.JSX.Element {
  return (
    <li className="flex flex-col gap-1 border-b border-rule px-4 py-3 last:border-b-0">
      <div className="flex items-baseline justify-between gap-3">
        <h3 className="text-sm font-semibold text-text-1">{row.label}</h3>
        <span className={`flex items-center gap-1.5 text-sm font-medium ${STATE_TEXT[row.tone]}`}>
          <span aria-hidden="true" className={`size-2 shrink-0 rounded-full ${DOT[row.tone]}`} />
          {row.state}
        </span>
      </div>
      {row.figure !== undefined && <p className="text-xs text-text-2 tabular">{row.figure}</p>}
      {row.reason !== undefined && (
        <p className={`text-xs ${row.tone === 'critical' ? 'text-critical-fg' : 'text-text-2'}`}>{row.reason}</p>
      )}
      <p className="text-xs text-text-3 tabular">
        {row.stale && <span className="text-warning-fg">读取失败，显示的是上次读数 · </span>}
        {row.readAt === undefined
          ? row.id === 'realtime'
            ? '尚未收到推送'
            : '尚未读到'
          : `${row.id === 'realtime' ? '最近推送' : '读取于'} ${formatAge(row.readAt, now)}`}
      </p>
    </li>
  )
}

/**
 * The status center: every monitored service on one line — its state, the figure behind it, why it is
 * not fine, and when it was last read. It shows what the shell already read; it reads nothing itself.
 */
export function StatusCenter({
  rows,
  now,
  onNavigate,
}: {
  rows: readonly ServiceRow[]
  now: number
  onNavigate: () => void
}): React.JSX.Element {
  return (
    <section aria-labelledby="status-center-title" className="flex flex-col">
      <h2 id="status-center-title" className="px-4 pt-4 pb-2 text-md font-semibold text-text-1">
        系统状态
      </h2>
      <ul aria-label="服务" className="flex flex-col">
        {rows.map((row) => (
          <Row key={row.id} row={row} now={now} />
        ))}
      </ul>
      <div className="border-t border-rule px-4 py-3">
        <Link to="/dashboard" onClick={onNavigate} className="text-sm font-medium text-brand hover:underline">
          打开运行总览
        </Link>
      </div>
    </section>
  )
}
