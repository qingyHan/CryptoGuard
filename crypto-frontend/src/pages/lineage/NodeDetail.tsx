import {
  categoryText,
  impactOf,
  kindText,
  layerText,
  statusText,
  statusTone,
  type LineageEdge,
  type LineageNode,
} from '@/domains/lineage'
import { formatAge } from '@/shared/lib/format'
import { KeyValueList, Tag } from '@/shared/ui'

import { lagText, TAG_TONE, throughputText } from './format'

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

function Neighbours({
  title,
  entries,
  onSelect,
}: {
  title: string
  entries: readonly { node: LineageNode; protocol: string | undefined }[]
  onSelect: (key: string) => void
}): React.JSX.Element {
  return (
    <div className="flex flex-col gap-1.5">
      <h4 className="text-xs font-medium text-text-3">
        {title}（{entries.length}）
      </h4>
      {entries.length === 0 ? (
        <p className="text-sm text-text-3">无</p>
      ) : (
        <ul aria-label={title} className="flex flex-col gap-1">
          {entries.map(({ node, protocol }) => (
            <li key={node.key}>
              <button
                type="button"
                onClick={() => {
                  onSelect(node.key)
                }}
                className="flex w-full items-baseline justify-between gap-2 rounded-control px-2 py-1 text-left text-sm hover:bg-ink-2 focus-visible:outline-2 focus-visible:outline-brand"
              >
                <span className="min-w-0 truncate text-text-1">{node.name}</span>
                <span className="shrink-0 text-xs text-text-3">
                  {[protocol, statusText(node.status)].filter((part) => part !== undefined).join(' · ')}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

export interface NodeDetailProps {
  node: LineageNode
  nodes: readonly LineageNode[]
  edges: readonly LineageEdge[]
  now: number
  onSelect: (key: string) => void
}

/** One node: its state and why, how fresh it is, what it carries, and what it reads from and feeds. */
export function NodeDetail({ node, nodes, edges, now, onSelect }: NodeDetailProps): React.JSX.Element {
  const byKey = new Map(nodes.map((each) => [each.key, each]))
  const impact = impactOf(node.key, edges)
  const neighbours = (side: 'source' | 'target') =>
    edges.flatMap((edge) => {
      const other = side === 'source' ? edge.source : edge.target
      const own = side === 'source' ? edge.target : edge.source
      const found = own === node.key && other !== node.key ? byKey.get(other) : undefined
      return found === undefined ? [] : [{ node: found, protocol: edge.protocol }]
    })
  const metric = [throughputText(node.throughputPerSecond), lagText(node.lagSeconds)].filter(
    (part) => part !== undefined,
  )
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-col gap-1.5">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="text-md font-semibold break-words text-text-1">{node.name}</h3>
          <Tag tone={TAG_TONE[statusTone(node.status)]}>{statusText(node.status)}</Tag>
        </div>
        {node.reason !== undefined && <p className="text-sm break-words text-text-2">{node.reason}</p>}
      </div>
      <KeyValueList
        items={[
          { key: '种类', value: `${kindText(node.kind)} · ${categoryText(node.category)}` },
          { key: '所在层', value: layerText(node.layer) },
          {
            key: '最近活动',
            value:
              node.lastSeenAt === undefined ? (
                '未知'
              ) : (
                <span className="tabular">
                  {TIME.format(node.lastSeenAt)}（{formatAge(node.lastSeenAt, now)}）
                </span>
              ),
          },
          ...(metric.length === 0 ? [] : [{ key: '吞吐与滞后', value: metric.join(' · ') }]),
          ...(node.required === undefined ? [] : [{ key: '必需节点', value: node.required ? '是' : '否' }]),
          ...(node.description === undefined ? [] : [{ key: '说明', value: node.description }]),
        ]}
      />
      <p className="text-sm text-text-2">
        影响面：上游 <strong className="font-semibold text-text-1 tabular">{impact.upstream.size}</strong> 个节点，下游{' '}
        <strong className="font-semibold text-text-1 tabular">{impact.downstream.size}</strong> 个节点（含间接）。
      </p>
      <Neighbours title="直接上游" entries={neighbours('source')} onSelect={onSelect} />
      <Neighbours title="直接下游" entries={neighbours('target')} onSelect={onSelect} />
    </div>
  )
}
