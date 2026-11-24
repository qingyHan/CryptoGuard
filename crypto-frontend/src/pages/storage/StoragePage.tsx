import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { BroomIcon } from '@phosphor-icons/react/dist/csr/Broom'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useQuery } from '@tanstack/react-query'
import { lazy, Suspense, useState } from 'react'

import { latestJobOf, TREND_RANGES, type RetentionPolicy, type TrendDays } from '@/domains/storage'
import { hasAnyRole, sessionQueries } from '@/domains/session'
import { useNow } from '@/shared/lib/clock'
import { failureText } from '@/shared/lib/errors'
import { formatAge } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import { Button, ErrorState, Notice, PageHeader, Panel } from '@/shared/ui'

import { CapacityView, StoreUsage } from './CapacityView'
import { JobFacts, PolicyTables } from './PolicyTables'
import { useStorageActions } from './use-storage-actions'
import { useStorage } from './use-storage'

const PolicyDialog = lazy(() => import('./StorageDialogs').then((module) => ({ default: module.PolicyDialog })))
const CleanupDialog = lazy(() => import('./StorageDialogs').then((module) => ({ default: module.CleanupDialog })))

/** What the address says, as text; the page reads and checks it. */
export interface StorageAddress {
  days?: string | undefined
}

export interface StoragePageProps {
  platform: Platform
  address: StorageAddress
  onAddress: (next: StorageAddress) => void
}

const DEFAULT_DAYS: TrendDays = 7

const daysOf = (address: StorageAddress): TrendDays =>
  TREND_RANGES.find((range) => String(range.days) === address.days)?.days ?? DEFAULT_DAYS

/**
 * Storage governance: is there room left, and can the clean-up be run safely. The data volume's risk,
 * its trend against the thresholds and when it would be full lead; below are each store's figures, the
 * retention policies and the latest run. The clean-up is one guided flow (scope, dry run, then the run
 * itself behind a typed word); a run still under way is followed until it is over.
 */
export function StoragePage({ platform, address, onAddress }: StoragePageProps): React.JSX.Element {
  const days = daysOf(address)
  const storage = useStorage(platform, days)
  const profile = useQuery(sessionQueries.me(platform)).data
  const canMaintain = profile !== undefined && hasAnyRole(profile.roles, ['OPS'])
  const actions = useStorageActions(platform, storage.denied || !canMaintain, storage.deniedAt)
  const now = useNow()
  const [editing, setEditing] = useState<RetentionPolicy | undefined>(undefined)
  const [cleaning, setCleaning] = useState(false)
  // A refusal ends whatever was about to be done.
  if ((storage.denied || !canMaintain) && (editing !== undefined || cleaning)) {
    setEditing(undefined)
    setCleaning(false)
  }
  // The dialogs load the first time one is opened and stay mounted from then on.
  const [opened, setOpened] = useState(false)
  if ((editing !== undefined || cleaning) && !opened) setOpened(true)

  const overview = storage.denied ? undefined : storage.overview.data
  const policies = storage.denied ? undefined : storage.policies.data
  const trend = storage.denied ? undefined : storage.trend.data
  const job = storage.denied ? undefined : latestJobOf(actions.job, overview?.latestJob)
  const running = job?.status === 'running' && !actions.gaveUp && !actions.refused
  const fetching = storage.overview.isFetching || storage.trend.isFetching || storage.policies.isFetching
  const enabled = (policies ?? []).filter((policy) => policy.enabled)
  const readAt = Math.min(storage.overview.dataUpdatedAt, storage.policies.dataUpdatedAt)

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="存储治理"
        actions={
          <>
            {storage.denied ? (
              <Button size="sm" disabled={fetching} onClick={storage.refresh}>
                重新检查权限
              </Button>
            ) : (
              <Button size="sm" variant="ghost" disabled={fetching} onClick={storage.refresh}>
                <ArrowClockwiseIcon size={14} aria-hidden="true" />
                刷新
              </Button>
            )}
            <Button
              size="sm"
              variant="primary"
              disabled={!canMaintain || storage.denied || policies === undefined || actions.busy || running}
              title={running ? '已有清理作业在运行，结束后才能再次清理' : undefined}
              onClick={() => {
                setCleaning(true)
              }}
            >
              <BroomIcon size={14} aria-hidden="true" />
              执行清理
            </Button>
          </>
        }
      />
      {!storage.denied && !canMaintain && (
        <p className="text-sm text-text-2">
          {profile === undefined
            ? '身份尚未确认，暂不能修改全局保留策略或执行清理。'
            : '当前账号仅可查看；修改全局保留策略和执行清理需要运维权限。'}
        </p>
      )}
      {!storage.denied && (
        <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-text-3">
          <span>最近读取 {readAt === 0 ? '—' : formatAge(readAt, now)}</span>
          <span>不自动刷新：后端每 5 分钟采样一次，清理或修改策略后自动重读</span>
        </p>
      )}

      {storage.denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权查看存储治理数据">
          容量、策略与作业都不会显示，也不能演练或清理。权限调整后点「重新检查权限」。
        </Notice>
      ) : storage.allFailed && overview === undefined ? (
        <ErrorState title="存储治理数据读取失败" onRetry={storage.refresh} retrying={fetching}>
          {failureText(storage.overview.error)}
        </ErrorState>
      ) : (
        <div aria-busy={fetching} className="flex flex-col gap-6">
          {storage.failed.length > 0 && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="部分数据读取失败">
              {storage.failed.join('、')}读取失败，已保留其余可用数据。
              <Button size="sm" variant="ghost" disabled={fetching} onClick={storage.refresh}>
                重试
              </Button>
            </Notice>
          )}
          <Panel title="容量与风险" question="数据卷还够用吗" primary>
            {overview === undefined ? (
              storage.overview.isError ? (
                <ErrorState title="容量概览读取失败" onRetry={storage.refresh} retrying={fetching}>
                  {failureText(storage.overview.error)}
                </ErrorState>
              ) : (
                <div aria-hidden="true" className="h-64 animate-pulse rounded-panel bg-ink-2" />
              )
            ) : (
              <CapacityView
                overview={overview}
                trend={trend}
                trendState={trend !== undefined ? 'read' : storage.trend.isError ? 'failed' : 'reading'}
                days={days}
                onDays={(next) => {
                  onAddress({ days: next === DEFAULT_DAYS ? undefined : String(next) })
                }}
              />
            )}
          </Panel>
          <div className="grid gap-6 xl:grid-cols-[minmax(0,1fr)_22rem]">
            <div className="flex min-w-0 flex-col gap-6">
              {overview !== undefined && (
                <Panel title="库表用量" question="各存储自身的占用，不含数据卷上的其他数据">
                  <StoreUsage overview={overview} trend={trend} />
                </Panel>
              )}
              <Panel title="保留策略" question="各层保留多少天，清理是否执行">
                {policies === undefined ? (
                  storage.policies.isError ? (
                    <ErrorState title="生命周期策略读取失败" onRetry={storage.refresh} retrying={fetching}>
                      {failureText(storage.policies.error)}
                    </ErrorState>
                  ) : (
                    <p className="text-sm text-text-3">读取中…</p>
                  )
                ) : (
                  <PolicyTables policies={policies} onEdit={canMaintain ? setEditing : undefined} busy={actions.busy} />
                )}
              </Panel>
            </div>
            <aside aria-label="作业" className="flex flex-col gap-6">
              <Panel title="最新作业" question="最近一次保留期清理或演练">
                {job === undefined ? (
                  <p className="text-sm text-text-3">{overview === undefined ? '读取中…' : '还没有执行过清理作业。'}</p>
                ) : (
                  <JobFacts job={job} />
                )}
              </Panel>
            </aside>
          </div>
        </div>
      )}
      {/* Loaded when a dialog is first opened, then mounted while the page is refused too, so a dialog
          open at that moment closes rather than vanishes. */}
      {opened && (
        <Suspense fallback={null}>
          <PolicyDialog
            policy={editing}
            actions={actions}
            onClose={() => {
              setEditing(undefined)
            }}
          />
          <CleanupDialog
            open={cleaning}
            enabled={enabled}
            actions={actions}
            onClose={() => {
              setCleaning(false)
            }}
          />
        </Suspense>
      )}
    </div>
  )
}
