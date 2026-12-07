import { CheckCircleIcon } from '@phosphor-icons/react/dist/csr/CheckCircle'
import { PlusIcon } from '@phosphor-icons/react/dist/csr/Plus'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useMutation, useQuery } from '@tanstack/react-query'
import { useState } from 'react'

import { COINS, marketQueries } from '@/domains/market'
import {
  hasFilter,
  MalformedParameters,
  matchesFilter,
  statisticsOf,
  STRATEGY_TYPES,
  strategyFilterOf,
  strategyMutations,
  strategySearchOf,
  typeOf,
  type StateFilter,
  type Strategy,
  type StrategyFilter,
  type StrategySearch,
} from '@/domains/strategy'
import { ApiError, failureText, refusalText } from '@/shared/lib/errors'
import { useMediaQuery } from '@/shared/lib/media'
import type { Platform } from '@/shared/lib/platform'
import {
  Button,
  Caveat,
  ConfirmDialog,
  ErrorState,
  Notice,
  PageHeader,
  Panel,
  SegmentedControl,
  Select,
  TextField,
} from '@/shared/ui'

import { StrategyDrawer } from './StrategyDrawer'
import { StrategyTable } from './StrategyTable'
import { useStrategies } from './use-strategies'

/** What the address says, as text; the page reads and checks it. */
export type StrategiesAddress = StrategySearch

export interface StrategiesPageProps {
  platform: Platform
  address: StrategiesAddress
  onAddress: (next: StrategiesAddress) => void
}

/** Why the list could not be read: a malformed parameter set is named, as the baseline did. */
const loadFailure = (error: unknown): string =>
  error instanceof ApiError && error.cause instanceof MalformedParameters ? error.cause.message : failureText(error)

type Editing = { strategy: Strategy | undefined } | undefined

/**
 * Strategy configuration: the monitoring rules the strategy monitor runs — which pairs, which thresholds,
 * on or off, and when each last fired. The backend returns all of them at once, so searching and
 * filtering narrow what was read. Writes are checked by the backend before they are saved.
 */
export function StrategiesPage({ platform, address, onAddress }: StrategiesPageProps): React.JSX.Element {
  const filter = strategyFilterOf(address)
  const strategies = useStrategies(platform)
  const watchlist = useQuery(marketQueries.watchlist(platform))
  const remove = useMutation(strategyMutations.remove(platform))
  const narrow = !useMediaQuery('(min-width: 1024px)')
  const [editing, setEditing] = useState<Editing>(undefined)
  const [removing, setRemoving] = useState<Strategy | undefined>(undefined)
  const [done, setDone] = useState<string | undefined>(undefined)
  const [removeFailure, setRemoveFailure] = useState<string | undefined>(undefined)
  const { read, denied, list, refresh, reconcile } = strategies

  // A refused account changes nothing: an open editor or confirmation is dropped, unsent.
  if (denied && (editing !== undefined || removing !== undefined)) {
    setEditing(undefined)
    setRemoving(undefined)
  }

  const setFilter = (next: StrategyFilter): void => {
    onAddress(strategySearchOf(next))
  }
  const pairs = watchlist.data?.available.map((pair) => pair.symbol) ?? COINS.map((coin) => coin.symbol)
  const rows = list?.filter((strategy) => matchesFilter(strategy, filter)) ?? []
  const counts = list === undefined ? undefined : statisticsOf(list)
  const countsText =
    counts === undefined
      ? ''
      : `共 ${String(counts.total)} 条，启用 ${String(counts.enabled)} 条${[...counts.byType]
          .map(([type, count]) => ` · ${typeOf(type).label} ${String(count)}`)
          .join('')}`
  const knownTypes = [
    ...new Set([...STRATEGY_TYPES.map((each) => each.type), ...(list ?? []).map((each) => each.type)]),
  ]

  const confirmRemove = async (strategy: Strategy): Promise<void> => {
    try {
      await remove.mutateAsync(strategy.id)
      setRemoving(undefined)
      setDone(`策略「${strategy.name}」已删除`)
      reconcile((current) => current.filter((each) => each.id !== strategy.id))
    } catch (error) {
      setRemoving(undefined)
      setRemoveFailure(`删除「${strategy.name}」失败：${refusalText(error)}`)
    }
  }

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="策略配置"
        actions={
          <Button
            variant="primary"
            disabled={denied || list === undefined}
            onClick={() => {
              setDone(undefined)
              setEditing({ strategy: undefined })
            }}
          >
            <PlusIcon size={16} aria-hidden="true" />
            新建策略
          </Button>
        }
      />
      {done !== undefined && (
        <Notice tone="brand" icon={<CheckCircleIcon size={16} />}>
          <output>{done}</output>
        </Notice>
      )}
      {removeFailure !== undefined && (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="删除没有完成">
          {removeFailure}
        </Notice>
      )}

      {denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权查看策略">
          策略不会显示，也不能新建或修改。权限调整后刷新页面。
        </Notice>
      ) : list === undefined ? (
        read.isError ? (
          <ErrorState title="策略列表读取失败" onRetry={refresh} retrying={read.isFetching}>
            {loadFailure(read.error)}
          </ErrorState>
        ) : (
          <div aria-busy="true" className="flex flex-col gap-3">
            <span className="sr-only">正在读取策略</span>
            <div aria-hidden="true" className="h-64 animate-pulse rounded-panel bg-ink-2" />
          </div>
        )
      ) : (
        <Panel
          title="监控策略"
          question={countsText}
          tools={
            <Button size="sm" variant="ghost" disabled={read.isFetching} onClick={refresh}>
              {read.isError ? '重试' : '刷新策略'}
            </Button>
          }
          primary
        >
          <div className="flex flex-col gap-4">
            {read.isError && <Caveat>最近一次刷新失败（{failureText(read.error)}），显示的是之前读到的策略。</Caveat>}
            <section aria-label="筛选条件" className="flex flex-wrap items-end gap-3">
              <div className="w-56">
                <TextField
                  label="搜索名称或描述"
                  type="search"
                  value={filter.search}
                  onChange={(event) => {
                    setFilter({ ...filter, search: event.target.value })
                  }}
                />
              </div>
              <label className="flex flex-col gap-1.5 text-sm text-text-2">
                类型
                <Select
                  value={filter.type ?? ''}
                  onChange={(event) => {
                    setFilter({ ...filter, type: event.target.value === '' ? undefined : event.target.value })
                  }}
                >
                  <option value="">全部类型</option>
                  {knownTypes.map((type) => (
                    <option key={type} value={type}>
                      {typeOf(type).label}
                    </option>
                  ))}
                </Select>
              </label>
              <SegmentedControl
                label="启用状态"
                name="strategies-state"
                value={filter.state ?? 'all'}
                options={[
                  { value: 'all', label: '全部' },
                  { value: 'enabled', label: '已启用' },
                  { value: 'disabled', label: '已停用' },
                ]}
                onChange={(value) => {
                  setFilter({
                    ...filter,
                    state: value === 'enabled' || value === 'disabled' ? (value satisfies StateFilter) : undefined,
                  })
                }}
              />
            </section>
            <StrategyTable
              rows={rows}
              narrow={narrow}
              evaluationTime={strategies.evaluationTime}
              evaluationUnavailable={read.isError}
              switching={strategies.switching}
              switchFailures={strategies.switchFailures}
              empty={
                <p className="px-3.5 py-6 text-sm text-text-3">
                  {hasFilter(filter) ? '没有符合条件的策略。' : '尚未配置策略，点「新建策略」开始。'}
                </p>
              }
              onToggle={strategies.toggle}
              onEdit={(strategy) => {
                setDone(undefined)
                setEditing({ strategy })
              }}
              onRemove={(strategy) => {
                setRemoveFailure(undefined)
                setRemoving(strategy)
              }}
            />
          </div>
        </Panel>
      )}

      {!denied && (
        <StrategyDrawer
          platform={platform}
          open={editing !== undefined}
          strategy={editing?.strategy}
          pairs={pairs}
          pairsKnown={watchlist.data !== undefined}
          onClose={() => {
            setEditing(undefined)
          }}
          onSaved={(saved, created) => {
            setEditing(undefined)
            setDone(`策略「${saved.name}」已${created ? '创建' : '保存'}`)
            if (created) {
              refresh()
            } else {
              reconcile((current) =>
                current.map((each) => (each.id === saved.id ? { ...each, evaluation: undefined } : each)),
              )
            }
          }}
        />
      )}
      {!denied && (
        <ConfirmDialog
          open={removing !== undefined}
          onOpenChange={(open) => {
            if (!open) setRemoving(undefined)
          }}
          title="删除策略"
          description={
            removing === undefined
              ? ''
              : `删除「${removing.name}」（${typeOf(removing.type).label}）后，引擎不再按它监控，且无法恢复。`
          }
          confirmLabel="删除"
          pending={remove.isPending}
          pendingLabel="删除中…"
          onConfirm={() => {
            if (removing !== undefined) void confirmRemove(removing)
          }}
        />
      )}
    </div>
  )
}
