import { cva } from 'class-variance-authority'

/**
 * How current a panel's data is. The caller decides the state from the data's own timestamps; this
 * only shows it: `fresh` (on time), `stale` (late, still showing the last reading), `lost` (no data
 * coming), `polling` (the live channel is down and the page asks on a timer).
 */
type Freshness = 'fresh' | 'stale' | 'lost' | 'polling'

const dotVariants = cva('size-1.5 shrink-0 rounded-full', {
  variants: {
    freshness: { fresh: 'bg-consensus-fg', stale: 'bg-warning-fg', lost: 'bg-critical-fg', polling: 'bg-info-fg' },
  },
})

const WORD: Readonly<Record<Freshness, string>> = { fresh: '', stale: '已延迟', lost: '已失联', polling: '轮询中' }

export interface FreshnessStampProps {
  freshness: Freshness
  /** When the data was last good, in words: 「3 秒前」. */
  age: string
  /** Where it came from: 「10 源」, 「/lineage/summary」. */
  source?: string
}

export function FreshnessStamp({ freshness, age, source }: FreshnessStampProps): React.JSX.Element {
  const word = WORD[freshness]
  return (
    <span className="inline-flex items-center gap-1.5 text-xs whitespace-nowrap text-text-3">
      <span aria-hidden="true" className={dotVariants({ freshness })} />
      {word !== '' && <span className="text-text-2">{word} ·</span>}
      {age}
      {source !== undefined && <span>· {source}</span>}
    </span>
  )
}
