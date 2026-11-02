import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { ArrowSquareOutIcon } from '@phosphor-icons/react/dist/csr/ArrowSquareOut'
import { GaugeIcon } from '@phosphor-icons/react/dist/csr/Gauge'
import { useQuery, useQueryClient } from '@tanstack/react-query'

import {
  AdminReadFailure,
  CONSOLE_STATUS_LABEL,
  CONSOLE_STATUS_TONE,
  adminQueries,
  adminReadFailureMessage,
  consoleScopeText,
  type ConsoleEntry,
} from '@/domains/admin'
import type { Platform } from '@/shared/lib/platform'
import { Button, Tag } from '@/shared/ui'

import { ReadAt, SettingsSection } from './SettingsSection'

function ConsoleCard({ entry }: { entry: ConsoleEntry }): React.JSX.Element {
  const checked = entry.checkedAt === undefined ? undefined : new Date(entry.checkedAt)
  return (
    <li className="flex flex-col gap-4 rounded-panel bg-ink-1 p-5 shadow-panel">
      <div className="flex flex-col gap-1">
        <p className="text-md font-bold text-text-1">{entry.name}</p>
        <p className="text-xs text-text-3">{consoleScopeText(entry)}</p>
      </div>
      <div className="flex flex-wrap items-center gap-2">
        <Tag tone={CONSOLE_STATUS_TONE[entry.status]}>{CONSOLE_STATUS_LABEL[entry.status]}</Tag>
        {checked !== undefined && (
          <time dateTime={checked.toISOString()} className="text-xs text-text-3 tabular">
            {checked.toLocaleString('zh-CN', { hour12: false })}
          </time>
        )}
      </div>
      <div className="mt-auto">
        {entry.link.state === 'configured' ? (
          <a
            href={entry.link.url}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex h-9 items-center gap-2 rounded-control bg-ink-2 px-3 text-sm font-semibold text-brand transition-colors duration-150 ease-out hover:bg-brand/10"
          >
            打开 {entry.name}
            <span className="sr-only">（新标签页）</span>
            <ArrowSquareOutIcon size={15} aria-hidden="true" />
          </a>
        ) : (
          <p className="text-sm text-text-3">{entry.link.state === 'invalid' ? '入口配置无效' : '入口未配置'}</p>
        )}
      </div>
    </li>
  )
}

/**
 * The external consoles (Flink, Grafana, Prometheus), for administrators and operators. Only Flink is
 * probed; the others say so instead of showing a health they do not have.
 */
export function SystemConsolesSection({ platform }: { platform: Platform }): React.JSX.Element {
  const query = useQuery(adminQueries.systemConsoles(platform))
  const queryClient = useQueryClient()
  const refresh = (): void => {
    void queryClient.resetQueries({ queryKey: adminQueries.systemConsoles(platform).queryKey })
  }
  const failure = query.error instanceof AdminReadFailure ? adminReadFailureMessage('consoles', query.error) : undefined

  return (
    <SettingsSection
      id="consoles"
      title="系统控制台"
      icon={<GaugeIcon size={20} weight="duotone" aria-hidden="true" />}
      tools={
        <>
          {query.isSuccess && <ReadAt at={query.dataUpdatedAt} />}
          <Button size="sm" disabled={query.isFetching} onClick={refresh}>
            <ArrowClockwiseIcon size={14} aria-hidden="true" />
            刷新目录
          </Button>
        </>
      }
    >
      <div aria-busy={query.isFetching} className="flex flex-col gap-3">
        {query.isSuccess && (
          <ul aria-label="控制台目录" className="grid gap-3 md:grid-cols-3">
            {query.data.map((entry) => (
              <ConsoleCard key={entry.id} entry={entry} />
            ))}
          </ul>
        )}
        {query.isPending && (
          <output className="block rounded-panel bg-ink-1 p-5 text-sm text-text-3 shadow-panel">
            正在读取控制台目录…
          </output>
        )}
        {failure !== undefined && (
          <p role="alert" className="rounded-panel bg-ink-1 p-5 text-sm font-medium text-critical-fg shadow-panel">
            {failure}
          </p>
        )}
        <p className="text-xs text-text-3">外部控制台使用独立权限；入口可打开不代表服务健康。</p>
      </div>
    </SettingsSection>
  )
}
