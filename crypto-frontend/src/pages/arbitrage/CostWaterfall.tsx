import { costOf, costText, grossOf, hasBreakdown, netOf, type Opportunity } from '@/domains/arbitrage'
import { Tag } from '@/shared/ui'

import { netTone, pctText } from './format'

const WIDTH = 96
const HEIGHT = 8

/**
 * The cost waterfall of one opportunity: the gross spread as a track, the round-trip cost taken off its
 * end, and what is left — the net spread — filled. `scale` is the spread (in percent) the full width
 * stands for, the same for every row so the bars compare. A cost the source did not give is the assumed
 * one, marked 「估算」; a row with only a net spread (no gross, no cost) shows just that.
 */
export function CostWaterfall({ item, scale }: { item: Opportunity; scale: number }): React.JSX.Element {
  const net = netOf(item)
  const given = hasBreakdown(item)
  const gross = grossOf(item)
  // The cost was assumed: a gross spread with neither a cost nor a net spread from the source.
  const estimated = gross !== undefined && item.costPct === undefined && item.netPct === undefined
  const shown = given || estimated ? gross : undefined
  const cost = costOf(item)
  const x = (value: number): number => Math.max(0, Math.min(WIDTH, (value / scale) * WIDTH))
  const kept = Math.max(net ?? 0, 0)
  if (item.spreadMissing) {
    return <span className="text-xs text-text-3">推送未带价差，以读取为准</span>
  }
  const words =
    shown === undefined
      ? `净价差 ${pctText(net)}`
      : `毛价差 ${pctText(shown)} 减${estimated ? '估算' : ''}往返成本 ${pctText(cost)}，净价差 ${pctText(net)}`
  return (
    <span className="inline-flex items-center gap-2" title={given ? costText(item) : undefined}>
      <svg width={WIDTH} height={HEIGHT} aria-hidden="true" className="shrink-0">
        <rect width={WIDTH} height={HEIGHT} rx={2} className="fill-ink-2" />
        {shown !== undefined && shown > kept && (
          <rect x={x(kept)} width={x(shown) - x(kept)} height={HEIGHT} className="fill-warning-fg/40" />
        )}
        {net !== undefined && net > 0 && <rect width={x(net)} height={HEIGHT} rx={2} className="fill-up-fg" />}
      </svg>
      <span aria-hidden="true" className="text-xs tabular">
        {shown === undefined ? (
          <>
            净 <span className={netTone(net)}>{pctText(net)}</span>
          </>
        ) : (
          <>
            <span className="text-text-2">毛 {pctText(shown)}</span>
            <span className="text-text-3">
              {' '}
              − {estimated ? '估算' : '成本'} {pctText(cost)} ={' '}
            </span>
            <span className={netTone(net)}>{pctText(net)}</span>
          </>
        )}
      </span>
      <span className="sr-only">{words}</span>
      {estimated && (
        <span title="该来源没有给出成本分解：按双边吃单各 0.1% 加滑点 0.05% 估算往返成本 0.25%">
          <Tag tone="info">估算</Tag>
        </span>
      )}
    </span>
  )
}
