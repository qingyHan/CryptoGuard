import { ArrowClockwiseIcon } from '@phosphor-icons/react/dist/csr/ArrowClockwise'
import { WarningIcon } from '@phosphor-icons/react/dist/csr/Warning'
import { useEffect, useEffectEvent, useState } from 'react'

import {
  categoryText,
  filtering,
  lineageAddressOf,
  lineageSearchOf,
  LINEAGE_REFRESH_MS,
  riskFirst,
  statusText,
  statusTone,
  type LineageAddress,
  type LineageEdge,
  type LineageNode,
  type LineageSearch,
  type LineageSummary,
  type StatusTone,
} from '@/domains/lineage'
import { useNow } from '@/shared/lib/clock'
import { failureText } from '@/shared/lib/errors'
import { formatAge } from '@/shared/lib/format'
import type { Platform } from '@/shared/lib/platform'
import {
  Button,
  Dialog,
  EmptyState,
  ErrorState,
  Notice,
  PageHeader,
  Panel,
  SelectField,
  StatStrip,
  Switch,
  Tag,
  TextField,
} from '@/shared/ui'

import { TAG_TONE, seenText } from './format'
import { LineageCanvas } from './LineageCanvas'
import { NodeDetail } from './NodeDetail'
import { useLineage } from './use-lineage'

/** What the address says, as text; the page reads and checks it. */
export type LineagePageAddress = LineageSearch

export interface LineagePageProps {
  platform: Platform
  address: LineagePageAddress
  onAddress: (next: LineagePageAddress) => void
}

const MINUTE = String(LINEAGE_REFRESH_MS / 60_000)

const figure = (value: number | undefined): string => (value === undefined ? '—' : String(value))

function SummaryStrip({
  summary,
  failed,
  age,
}: {
  summary: LineageSummary | undefined
  failed: boolean
  /** How old the counts are, when their latest refresh failed. */
  age: string
}): React.JSX.Element {
  return (
    <div className="flex flex-col gap-2">
      <StatStrip
        stats={[
          { label: '节点', value: figure(summary?.nodeCount), note: '后端注册的全部节点' },
          { label: '运行', value: figure(summary?.runningCount), note: '运行中与推断正常' },
          { label: '风险', value: figure(summary?.riskCount), note: '退化、滞后、未运行、失败或缺失' },
          {
            label: '其他',
            value: figure(
              summary?.nodeCount === undefined || summary.runningCount === undefined || summary.riskCount === undefined
                ? undefined
                : summary.nodeCount - summary.runningCount - summary.riskCount,
            ),
            note: '空闲、未观测、启动中等',
          },
        ]}
      />
      {summary === undefined ? (
        failed && <p className="text-xs text-text-3">后端汇总暂不可用。</p>
      ) : (
        <>
          {failed && (
            <p className="text-xs text-warning-fg">汇总刷新失败，以上是 {age}读到的计数，可能与当前节点不一致。</p>
          )}
          <ul aria-label="各状态节点数" className="flex flex-wrap gap-1.5">
            {summary.statusCounts.map((each) => (
              <li key={each.status}>
                <Tag tone={TAG_TONE[statusTone(each.status)]}>
                  {statusText(each.status)} {each.count}
                </Tag>
              </li>
            ))}
          </ul>
        </>
      )}
    </div>
  )
}

function RiskStrip({
  nodes,
  selected,
  now,
  onSelect,
}: {
  nodes: readonly LineageNode[]
  selected: string | undefined
  now: number
  onSelect: (key: string) => void
}): React.JSX.Element {
  const risky = riskFirst(nodes)
  return (
    <section aria-labelledby="lineage-risk-title" className="flex flex-col gap-2">
      <h2 id="lineage-risk-title" className="text-md font-semibold text-text-1">
        风险节点
        <span className="ml-2 text-xs font-normal text-text-3">最严重的在前，同级中最久未活动的在前</span>
      </h2>
      {risky.length === 0 ? (
        <p className="text-sm text-text-2">当前没有退化、滞后、未运行、失败或缺失的节点。</p>
      ) : (
        <ul className="flex flex-wrap gap-2">
          {risky.map((node) => (
            <li key={node.key}>
              <button
                type="button"
                aria-pressed={node.key === selected}
                onClick={() => {
                  onSelect(node.key)
                }}
                className="flex items-center gap-2 rounded-control border border-rule bg-ink-1 px-2.5 py-1.5 text-left text-sm hover:bg-ink-2 focus-visible:outline-2 focus-visible:outline-brand aria-pressed:border-brand aria-pressed:bg-tint-brand"
              >
                <Tag tone={TAG_TONE[statusTone(node.status)]}>{statusText(node.status)}</Tag>
                <span className="text-text-1">{node.name}</span>
                <span className="text-xs text-text-3">{seenText(node.lastSeenAt, now)}</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

const LEGEND: readonly { tone: StatusTone; text: string }[] = [
  { tone: 'ok', text: '运行中 / 推断正常' },
  { tone: 'idle', text: '低频空闲 / 未观测' },
  { tone: 'warning', text: '退化 / 启动中' },
  { tone: 'high', text: '数据滞后 / 未运行' },
  { tone: 'critical', text: '失败 / 缺失' },
]

function Filters({
  address,
  categories,
  onAddress,
}: {
  address: LineageAddress
  categories: readonly string[]
  onAddress: (next: LineageAddress) => void
}): React.JSX.Element {
  const [query, setQuery] = useState(address.query)
  return (
    <search aria-label="筛选节点" className="flex flex-wrap items-end gap-3">
      <TextField
        label="名称"
        placeholder="搜索节点名称"
        value={query}
        onChange={(event) => {
          setQuery(event.target.value)
          onAddress({ ...address, query: event.target.value.trim() })
        }}
        className="w-56"
      />
      <SelectField
        label="分类"
        value={address.category}
        any="全部分类"
        options={categories.map((category) => ({ value: category, label: categoryText(category) }))}
        onChange={(category) => {
          onAddress({ ...address, category })
        }}
        className="w-40"
      />
      <div className="flex h-9 items-center">
        <Switch
          label="只看风险节点"
          showLabel
          checked={address.riskOnly}
          onChange={(riskOnly) => {
            onAddress({ ...address, riskOnly })
          }}
        />
      </div>
      {filtering(address) && (
        <Button
          size="sm"
          variant="ghost"
          onClick={() => {
            setQuery('')
            onAddress({ ...address, query: '', category: undefined, riskOnly: false })
          }}
        >
          清除筛选
        </Button>
      )}
    </search>
  )
}

function NodeList({
  nodes,
  selected,
  onSelect,
}: {
  nodes: readonly LineageNode[]
  selected: string | undefined
  onSelect: (key: string | undefined) => void
}): React.JSX.Element {
  return (
    <details className="group rounded-panel bg-ink-1 shadow-panel">
      <summary className="cursor-pointer px-5 py-3 text-sm font-medium text-text-1 focus-visible:outline-2 focus-visible:outline-brand">
        节点清单（{nodes.length}）
      </summary>
      <ul aria-label="节点清单" className="grid gap-1 px-5 pb-4 sm:grid-cols-2 xl:grid-cols-3">
        {nodes.map((node) => (
          <li key={node.key}>
            <button
              type="button"
              aria-pressed={node.key === selected}
              onClick={() => {
                onSelect(node.key === selected ? undefined : node.key)
              }}
              className="flex w-full items-center justify-between gap-2 rounded-control px-2 py-1 text-left text-sm hover:bg-ink-2 focus-visible:outline-2 focus-visible:outline-brand aria-pressed:bg-tint-brand"
            >
              <span className="min-w-0 truncate text-text-1">{node.name}</span>
              <Tag tone={TAG_TONE[statusTone(node.status)]}>{statusText(node.status)}</Tag>
            </button>
          </li>
        ))}
      </ul>
    </details>
  )
}

/**
 * The runtime lineage: where is something broken, and what does it reach. The backend's counts and the
 * nodes at risk lead; the lanes below show every node by layer, and selecting one (on the drawing, in
 * the risk strip or in the list) shows its whole chain and its details. The page reads again every
 * minute while shown; a failed read keeps what was last read and says how old it is.
 */
export function LineagePage({ platform, address, onAddress }: LineagePageProps): React.JSX.Element {
  const [expanded, setExpanded] = useState(false)
  const view = lineageAddressOf(address)
  const lineage = useLineage(platform)
  const now = useNow()
  const go = (next: LineageAddress): void => {
    onAddress(lineageSearchOf(next))
  }
  const select = (node: string | undefined): void => {
    go({ ...view, node })
  }
  const graph = lineage.graph
  if (expanded && (lineage.denied || graph?.kind !== 'graph' || graph.nodes.length === 0)) setExpanded(false)
  const nodes: readonly LineageNode[] = graph?.kind === 'graph' ? graph.nodes : []
  const edges: readonly LineageEdge[] = graph?.kind === 'graph' ? graph.edges : []
  const selectedNode = nodes.find((node) => node.key === view.node)
  // A selection of a node that is gone (after a refresh, or a refusal) is dropped from the address.
  const gone = view.node !== undefined && (lineage.denied || (graph?.kind === 'graph' && selectedNode === undefined))
  const dropSelection = useEffectEvent(() => {
    onAddress(lineageSearchOf({ ...view, node: undefined }))
  })
  useEffect(() => {
    if (gone) dropSelection()
  }, [gone])
  const categories = [...new Set(nodes.flatMap((node) => (node.category === undefined ? [] : [node.category])))]
  const fetching = lineage.nodes.isFetching || lineage.links.isFetching || lineage.summary.isFetching
  const readAt = lineage.nodes.dataUpdatedAt
  const linksMissing = lineage.links.data === undefined && lineage.links.isError

  return (
    <div className="flex flex-col gap-6 px-4 pt-8 pb-20 lg:px-8">
      <PageHeader
        title="数据血缘"
        actions={
          lineage.denied ? (
            <Button size="sm" disabled={fetching} onClick={lineage.refresh}>
              重新检查权限
            </Button>
          ) : (
            <Button size="sm" variant="ghost" disabled={fetching} onClick={lineage.refresh}>
              <ArrowClockwiseIcon size={14} aria-hidden="true" />
              刷新
            </Button>
          )
        }
      />
      {!lineage.denied && (
        <p className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-text-3">
          <span>最近读取 {readAt === 0 ? '—' : formatAge(readAt, now)}</span>
          <span>页面显示时每 {MINUTE} 分钟自动刷新</span>
        </p>
      )}

      {lineage.denied ? (
        <Notice tone="warning" icon={<WarningIcon size={16} />} title="当前账号无权查看数据血缘">
          节点、链路与汇总都不会显示，也不再定时读取。权限调整后点「重新检查权限」。
        </Notice>
      ) : graph === undefined ? (
        lineage.nodes.isError ? (
          <ErrorState title="血缘节点读取失败" onRetry={lineage.refresh} retrying={fetching}>
            {failureText(lineage.nodes.error)}
          </ErrorState>
        ) : (
          <div aria-busy="true" className="flex flex-col gap-3">
            <span className="sr-only">正在读取数据血缘</span>
            <div aria-hidden="true" className="h-24 animate-pulse rounded-panel bg-ink-2" />
            <div aria-hidden="true" className="h-96 animate-pulse rounded-panel bg-ink-2" />
          </div>
        )
      ) : graph.kind === 'conflict' ? (
        <ErrorState title="血缘数据有重名节点，无法确定链路端点" onRetry={lineage.refresh} retrying={fetching}>
          以下名称对应多个节点：{graph.names.join('、')}。为避免把链路连错，页面不绘制拓扑；请在后端注册表中消除重名。
        </ErrorState>
      ) : nodes.length === 0 ? (
        <EmptyState title="当前没有可展示的数据血缘节点">后端注册表为空，或运行态尚未注入。</EmptyState>
      ) : (
        <div aria-busy={fetching} className="flex flex-col gap-6">
          {lineage.nodes.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="刷新失败">
              显示的是 {formatAge(readAt, now)}读到的节点状态，可能已经变化。{failureText(lineage.nodes.error)}
              <Button size="sm" variant="ghost" disabled={fetching} onClick={lineage.refresh}>
                重试
              </Button>
            </Notice>
          )}
          {lineage.links.isError && (
            <Notice tone="warning" icon={<WarningIcon size={16} />} title="血缘链路暂不可用">
              {linksMissing
                ? '当前仅展示节点运行状态，图中没有链路。'
                : `链路保留 ${formatAge(lineage.links.dataUpdatedAt, now)}读到的结构。`}
              <Button
                size="sm"
                variant="ghost"
                disabled={lineage.links.isFetching}
                onClick={() => {
                  void lineage.links.refetch()
                }}
              >
                重试链路
              </Button>
            </Notice>
          )}
          <SummaryStrip
            summary={lineage.summary.data}
            failed={lineage.summary.isError}
            age={formatAge(lineage.summary.dataUpdatedAt, now)}
          />
          <RiskStrip nodes={nodes} selected={view.node} now={now} onSelect={select} />
          <div
            className={`grid grid-cols-[minmax(0,1fr)] gap-6 ${selectedNode === undefined ? '' : '2xl:grid-cols-[minmax(0,1fr)_22rem]'}`}
          >
            <Panel title="链路拓扑" question="按层从左到右；选中节点高亮它的整条上下游" primary>
              <Filters address={view} categories={categories} onAddress={go} />
              <LineageCanvas
                nodes={nodes}
                edges={edges}
                address={view}
                onSelect={select}
                onToggleExpanded={() => {
                  setExpanded(true)
                }}
              />
              <ul aria-label="状态图例" className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-text-2">
                {LEGEND.map((each) => (
                  <li key={each.tone} className="flex items-center gap-1.5">
                    <Tag tone={TAG_TONE[each.tone]}>{each.text}</Tag>
                  </li>
                ))}
              </ul>
              {graph.dangling > 0 && (
                <p className="text-xs text-text-3">另有 {graph.dangling} 条链路指向未注册的节点，未绘制。</p>
              )}
            </Panel>
            {selectedNode !== undefined && (
              <aside aria-label="节点详情" className="flex min-w-0 flex-col gap-6">
                <Panel title="节点详情" question="状态原因、活动与影响面">
                  <NodeDetail node={selectedNode} nodes={nodes} edges={edges} now={now} onSelect={select} />
                </Panel>
              </aside>
            )}
          </div>
          <Dialog open={expanded} onOpenChange={setExpanded} placement="fullscreen" title="链路拓扑全屏">
            {expanded && (
              <div className="flex min-h-0 flex-1 flex-col p-4">
                <LineageCanvas
                  nodes={nodes}
                  edges={edges}
                  address={view}
                  onSelect={select}
                  expanded
                  onToggleExpanded={() => {
                    setExpanded(false)
                  }}
                />
              </div>
            )}
          </Dialog>
          <NodeList nodes={nodes} selected={view.node} onSelect={select} />
        </div>
      )}
    </div>
  )
}
