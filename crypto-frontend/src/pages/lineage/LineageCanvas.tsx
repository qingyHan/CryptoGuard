import { useEffect, useId, useRef, useState } from 'react'

import {
  categoryText,
  impactOf,
  kindText,
  layerText,
  layoutOf,
  matches,
  NODE_HEIGHT,
  NODE_WIDTH,
  onChain,
  statusText,
  statusTone,
  type LineageAddress,
  type LineageEdge,
  type LineageNode,
  type StatusTone,
} from '@/domains/lineage'
import { Button } from '@/shared/ui'

import { lagText, LINE_TONE, throughputText } from './format'

const SCALES = [0.25, 0.5, 0.75, 1, 1.25, 1.5] as const
const TONES: readonly StatusTone[] = ['ok', 'idle', 'warning', 'high', 'critical', 'unknown']

const boundedScale = (scale: number): number => Math.min(1, Math.max(0.25, Math.floor(scale * 100) / 100))

/** How visible a link is: on the selected chain it stands out, off it it fades; idle links stay faint. */
function edgeOpacity(
  edge: LineageEdge,
  selected: string | undefined,
  onSelectedChain: boolean,
  dimmed: boolean,
): number {
  if (selected !== undefined) return onSelectedChain ? 0.95 : 0.08
  if (dimmed) return 0.1
  return statusTone(edge.status) === 'idle' ? 0.3 : 0.55
}

export interface LineageCanvasProps {
  nodes: readonly LineageNode[]
  edges: readonly LineageEdge[]
  address: LineageAddress
  onSelect: (key: string | undefined) => void
  expanded?: boolean
  onToggleExpanded: () => void
}

/**
 * The lineage as layered lanes, drawn in SVG. A node is a button (it selects the node, or clears it when
 * pressed again); with a node selected its whole chain upstream and downstream stands out with the
 * links' protocols, and the rest fades. Filters fade what does not match, leaving every node in place.
 * The drawing scales by its own size (not CSS zoom), and scrolls in its frame.
 */
export function LineageCanvas({
  nodes,
  edges,
  address,
  onSelect,
  expanded = false,
  onToggleExpanded,
}: LineageCanvasProps): React.JSX.Element {
  const frame = useRef<HTMLElement>(null)
  const [manualScale, setScale] = useState<number>()
  const [fitScale, setFitScale] = useState(1)
  const layout = layoutOf(nodes, edges)
  const scale = manualScale ?? fitScale
  const id = useId()
  const markerId = (tone: StatusTone): string => `${id}-lineage-arrow-${tone}`
  const { width, height } = layout
  useEffect(() => {
    const element = frame.current
    if (!expanded || element === null) return undefined
    const observer = new ResizeObserver(() => {
      setFitScale(boundedScale(Math.min(element.clientWidth / width, element.clientHeight / height)))
    })
    observer.observe(element)
    return () => {
      observer.disconnect()
    }
  }, [expanded, width, height])
  const selected = address.node
  const impact = selected === undefined ? undefined : impactOf(selected, edges)
  const inChain = (key: string): boolean =>
    impact === undefined || key === selected || impact.upstream.has(key) || impact.downstream.has(key)
  const nameOf = new Map(nodes.map((node) => [node.key, node.name]))
  const matching = new Set(nodes.filter((node) => matches(node, address)).map((node) => node.key))
  // The next step up or down from where the drawing is, which after 「适应宽度」 may lie between steps.
  const step = (direction: 'in' | 'out'): void => {
    const next = direction === 'in' ? SCALES.find((each) => each > scale) : SCALES.findLast((each) => each < scale)
    if (next !== undefined) setScale(next)
  }
  const fit = (): void => {
    const availableWidth = frame.current?.clientWidth ?? layout.width
    setScale(boundedScale(availableWidth / layout.width))
  }

  return (
    <div className={`flex min-w-0 flex-col gap-2 ${expanded ? 'min-h-0 flex-1' : ''}`}>
      <div className="flex shrink-0 flex-wrap items-center gap-2">
        <Button
          size="sm"
          variant="ghost"
          aria-label="缩小"
          disabled={scale <= SCALES[0]}
          onClick={() => {
            step('out')
          }}
        >
          −
        </Button>
        <output aria-label="缩放比例" className="w-12 text-center text-xs text-text-2 tabular">
          {Math.round(scale * 100)}%
        </output>
        <Button
          size="sm"
          variant="ghost"
          aria-label="放大"
          disabled={scale >= 1.5}
          onClick={() => {
            step('in')
          }}
        >
          +
        </Button>
        <Button size="sm" variant="ghost" onClick={fit}>
          适应宽度
        </Button>
        <Button
          size="sm"
          variant="ghost"
          onClick={() => {
            setScale(1)
          }}
        >
          原始大小
        </Button>
        {selected !== undefined && (
          <Button
            size="sm"
            variant="ghost"
            onClick={() => {
              onSelect(undefined)
            }}
          >
            清除选中
          </Button>
        )}
        {expanded && (
          <Button
            size="sm"
            variant="ghost"
            onClick={() => {
              setScale(undefined)
            }}
          >
            适应屏幕
          </Button>
        )}
        <Button size="sm" variant="secondary" className="ml-auto" onClick={onToggleExpanded}>
          {expanded ? '退出全屏' : '全屏展开'}
        </Button>
      </div>
      <figure
        ref={frame}
        aria-label="数据血缘拓扑图"
        className={`m-0 overflow-auto rounded-panel border border-rule bg-ink-0 ${expanded ? 'min-h-0 flex-1' : 'max-h-[70vh]'}`}
      >
        <svg
          width={layout.width * scale}
          height={layout.height * scale}
          viewBox={`0 0 ${String(layout.width)} ${String(layout.height)}`}
          className="mx-auto block"
        >
          <defs>
            {TONES.map((tone) => (
              <marker
                key={tone}
                id={markerId(tone)}
                viewBox="0 0 10 10"
                refX="9"
                refY="5"
                markerWidth="7"
                markerHeight="7"
                orient="auto-start-reverse"
              >
                <path d="M 0 0 L 10 5 L 0 10 z" className={LINE_TONE[tone].fill} />
              </marker>
            ))}
          </defs>
          {layout.columns.map((column) => (
            <text key={column.layer} x={column.x} y={22} className="fill-text-3 text-xs">
              {layerText(column.layer)}
            </text>
          ))}
          {layout.edges.map(({ edge, path, middle }, index) => {
            const tone = statusTone(edge.status)
            const chained = selected !== undefined && impact !== undefined && onChain(edge, selected, impact)
            const dimmed = !matching.has(edge.source) || !matching.has(edge.target)
            const name = `${nameOf.get(edge.source) ?? edge.source} → ${nameOf.get(edge.target) ?? edge.target}`
            return (
              <g
                key={`${String(index)}:${edge.source}→${edge.target}`}
                opacity={edgeOpacity(edge, selected, chained, dimmed)}
              >
                <path
                  d={path}
                  fill="none"
                  strokeWidth={chained ? 2 : 1.25}
                  className={LINE_TONE[tone].stroke}
                  markerEnd={`url(#${markerId(tone)})`}
                >
                  <title>
                    {[name, edge.protocol, statusText(edge.status), edge.description].filter(Boolean).join(' · ')}
                  </title>
                </path>
                {chained && edge.protocol !== undefined && (
                  <text
                    x={middle.x}
                    y={middle.y - 4}
                    textAnchor="middle"
                    className="fill-text-2 stroke-ink-0 text-2xs"
                    strokeWidth={3}
                    paintOrder="stroke"
                  >
                    {edge.protocol}
                  </text>
                )}
              </g>
            )
          })}
          {layout.nodes.map(({ node, x, y }) => {
            const tone = LINE_TONE[statusTone(node.status)]
            const faded = !matching.has(node.key) || !inChain(node.key)
            const metric = lagText(node.lagSeconds) ?? throughputText(node.throughputPerSecond)
            return (
              <foreignObject key={node.key} x={x} y={y} width={NODE_WIDTH} height={NODE_HEIGHT}>
                <button
                  type="button"
                  aria-pressed={node.key === selected}
                  title={node.name}
                  onClick={() => {
                    onSelect(node.key === selected ? undefined : node.key)
                  }}
                  className={`flex size-full flex-col justify-center gap-0.5 rounded-control border border-l-4 bg-ink-1 px-2.5 text-left transition-opacity duration-150 hover:bg-ink-2 focus-visible:outline-2 focus-visible:outline-brand aria-pressed:ring-2 aria-pressed:ring-brand ${tone.border} ${
                    faded ? 'opacity-30' : ''
                  }`}
                >
                  <span className="truncate text-xs font-semibold text-text-1">{node.name}</span>
                  <span className="truncate text-2xs text-text-3">
                    {kindText(node.kind)} · {categoryText(node.category)}
                  </span>
                  <span className="flex items-center justify-between gap-2 text-2xs">
                    <span className="text-text-2">{statusText(node.status)}</span>
                    {metric !== undefined && <span className="truncate text-text-3 tabular">{metric}</span>}
                  </span>
                </button>
              </foreignObject>
            )
          })}
        </svg>
      </figure>
    </div>
  )
}
