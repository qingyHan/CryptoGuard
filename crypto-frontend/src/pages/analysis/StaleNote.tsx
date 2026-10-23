import { useNow } from '@/shared/lib/clock'
import { formatAge } from '@/shared/lib/format'

import { STALE_AFTER_MS, timeText } from './format'

/**
 * How old the newest reading behind a panel is; past STALE_AFTER_MS it is said plainly, since prices
 * on the same page are live and a conclusion drawn from old features would read as current.
 */
export function StaleNote({ at, what }: { at: number | undefined; what: string }): React.JSX.Element | null {
  const now = useNow()
  if (at === undefined) return null
  const stale = now - at > STALE_AFTER_MS
  return (
    <p className={stale ? 'text-xs text-warning-fg' : 'text-xs text-text-3'}>
      {stale
        ? `${what}最新读数在 ${timeText(at)}（${formatAge(at, now)}），已过时；以此得出的结论可能不反映当前行情。`
        : `${what}最新读数 ${timeText(at)}（${formatAge(at, now)}）`}
    </p>
  )
}
