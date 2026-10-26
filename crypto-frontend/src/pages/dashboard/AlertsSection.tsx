import { alertTypeText, type AlertBacklog, type AlertSummary } from '@/domains/alerts'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber } from '@/shared/lib/format'
import { SeverityMark } from '@/shared/ui'

/** The share of open alerts at each severity, as a bar: critical and high stand out, the rest is quiet. */
function SeverityBar({ backlog }: { backlog: AlertBacklog }): React.JSX.Element {
  const rest = Math.max(0, backlog.open - backlog.critical - backlog.high)
  const total = Math.max(1, backlog.critical + backlog.high + rest)
  const parts = [
    { key: 'critical', count: backlog.critical, fill: 'bg-critical' },
    { key: 'high', count: backlog.high, fill: 'bg-high' },
    { key: 'rest', count: rest, fill: 'bg-text-3/40' },
  ].filter((part) => part.count > 0)
  return (
    <div aria-hidden="true" className="flex h-2 overflow-hidden rounded-full bg-ink-2">
      {parts.map((part) => (
        <span key={part.key} className={part.fill} style={{ width: `${String((part.count / total) * 100)}%` }} />
      ))}
    </div>
  )
}

export interface AlertsSectionProps {
  backlog: AlertBacklog | undefined
  backlogFailed: boolean
  /** Unread alerts across the store; undefined while unknown. */
  unread: number | undefined
  latest: AlertSummary[] | undefined
  latestFailed: boolean
}

/**
 * What to handle first: the open alerts counted across the whole store (not a page of them, nor the last
 * 24 hours), and the latest ones. Unread alerts are marked.
 */
export function AlertsSection({
  backlog,
  backlogFailed,
  unread,
  latest,
  latestFailed,
}: AlertsSectionProps): React.JSX.Element {
  const now = useNow()
  return (
    <section
      id="dashboard-alerts"
      aria-labelledby="dashboard-alerts-title"
      className="flex scroll-mt-28 flex-col gap-5 rounded-panel bg-ink-1 p-6 shadow-panel"
    >
      <h2 id="dashboard-alerts-title" className="text-md font-semibold text-text-1">
        先处理
      </h2>
      {backlog === undefined ? (
        <p className="text-sm text-text-3">{backlogFailed ? '预警统计暂不可用' : '读取中…'}</p>
      ) : (
        <div className="flex flex-col gap-3">
          <div className="flex items-baseline gap-2">
            <p className="text-readout leading-none font-normal text-text-1 tabular">{formatNumber(backlog.open, 0)}</p>
            <p className="text-sm text-text-2">条预警待处理</p>
          </div>
          <SeverityBar backlog={backlog} />
          <dl className="grid grid-cols-3 gap-2 text-sm">
            <div>
              <dt className="text-xs text-text-3">严重</dt>
              <dd className={`font-semibold tabular ${backlog.critical > 0 ? 'text-critical-fg' : 'text-text-1'}`}>
                {backlog.critical}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-text-3">高</dt>
              <dd className={`font-semibold tabular ${backlog.high > 0 ? 'text-high-fg' : 'text-text-1'}`}>
                {backlog.high}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-text-3">未读</dt>
              <dd className="font-semibold text-text-1 tabular">{unread ?? '—'}</dd>
            </div>
          </dl>
        </div>
      )}
      <div className="flex min-h-0 flex-col gap-2">
        <h3 className="text-xs font-medium text-text-3">最新预警</h3>
        {latest === undefined ? (
          <p className="text-sm text-text-3">{latestFailed ? '最新预警暂不可用' : '读取中…'}</p>
        ) : latest.length === 0 ? (
          <p className="text-sm text-text-3">当前没有预警；规则命中后会出现在这里。</p>
        ) : (
          <ol aria-label="最新预警" className="flex flex-col">
            {latest.map((alert) => (
              <li key={alert.id} className="flex flex-col gap-1 py-2.5 first:pt-0 last:pb-0">
                <div className="flex items-center gap-2 text-sm">
                  {alert.severity === undefined ? (
                    <span className="text-text-3">级别未知</span>
                  ) : (
                    <SeverityMark severity={alert.severity} />
                  )}
                  <span className="font-semibold text-text-1">{alertTypeText(alert.type)}</span>
                  {alert.symbol !== undefined && <span className="text-text-2">{alert.symbol}</span>}
                  {alert.unread && (
                    <span className="size-1.5 rounded-full bg-brand" title="未读">
                      <span className="sr-only">未读</span>
                    </span>
                  )}
                  <span className="ml-auto text-xs whitespace-nowrap text-text-3 tabular">
                    {alert.triggeredAt === undefined ? '时间未知' : formatAge(alert.triggeredAt, now)}
                  </span>
                </div>
                <p className="truncate text-xs text-text-2" title={alert.message}>
                  {alert.message}
                </p>
              </li>
            ))}
          </ol>
        )}
      </div>
    </section>
  )
}
