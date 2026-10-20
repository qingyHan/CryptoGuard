import { alertTypeText, type AlertStatistics, type AlertSummary } from '@/domains/alerts'
import { useNow } from '@/shared/lib/clock'
import { formatAge, formatNumber } from '@/shared/lib/format'
import { SeverityMark } from '@/shared/ui'

/** The share of open alerts at each severity, as a bar: critical and high stand out, the rest is quiet. */
function SeverityBar({ statistics }: { statistics: AlertStatistics }): React.JSX.Element {
  const rest = Math.max(0, statistics.open - statistics.critical - statistics.high)
  const total = Math.max(1, statistics.critical + statistics.high + rest)
  const parts = [
    { key: 'critical', count: statistics.critical, fill: 'bg-critical' },
    { key: 'high', count: statistics.high, fill: 'bg-high' },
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
  statistics: AlertStatistics | undefined
  statisticsFailed: boolean
  latest: AlertSummary[] | undefined
  latestFailed: boolean
}

/**
 * What to handle first: alerts counted across the whole store (not a page of them), and the latest
 * ones. Unread alerts are marked.
 */
export function AlertsSection({
  statistics,
  statisticsFailed,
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
      {statistics === undefined ? (
        <p className="text-sm text-text-3">{statisticsFailed ? '预警统计暂不可用' : '读取中…'}</p>
      ) : (
        <div className="flex flex-col gap-3">
          <div className="flex items-baseline gap-2">
            <p className="text-readout leading-none font-bold text-text-1 tabular">
              {formatNumber(statistics.open, 0)}
            </p>
            <p className="text-sm text-text-2">条预警待处理</p>
          </div>
          <SeverityBar statistics={statistics} />
          <dl className="grid grid-cols-3 gap-2 text-sm">
            <div>
              <dt className="text-xs text-text-3">严重</dt>
              <dd className={`font-semibold tabular ${statistics.critical > 0 ? 'text-critical-fg' : 'text-text-1'}`}>
                {statistics.critical}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-text-3">高</dt>
              <dd className={`font-semibold tabular ${statistics.high > 0 ? 'text-high-fg' : 'text-text-1'}`}>
                {statistics.high}
              </dd>
            </div>
            <div>
              <dt className="text-xs text-text-3">未读</dt>
              <dd className="font-semibold text-text-1 tabular">{statistics.unread}</dd>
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
