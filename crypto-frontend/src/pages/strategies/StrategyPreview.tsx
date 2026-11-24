import { useMutation } from '@tanstack/react-query'
import { useState } from 'react'

import { strategyMutations, type StrategyDraft } from '@/domains/strategy'
import { refusalText } from '@/shared/lib/errors'
import type { Platform } from '@/shared/lib/platform'
import { Button, Select } from '@/shared/ui'

const HOURS = 24

const TIME = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

export interface StrategyPreviewProps {
  platform: Platform
  draft: StrategyDraft
  /** The pairs the draft watches, or the collected pool when it watches all of them. */
  pairs: readonly string[]
}

/**
 * How often the draft would have fired on one of its pairs over the last day: the backend replays the
 * candles with the engine's own checks and cooldown. A replay over missing candles says so, since its
 * count may be too low; a refusal is the backend's reason.
 */
export function StrategyPreview({ platform, draft, pairs }: StrategyPreviewProps): React.JSX.Element {
  const [chosen, setChosen] = useState<string | undefined>(undefined)
  const pair = chosen !== undefined && pairs.includes(chosen) ? chosen : pairs[0]
  const preview = useMutation(strategyMutations.preview(platform))
  const result = preview.data
  return (
    <section aria-label="预览命中" className="flex flex-col gap-2 rounded-control bg-ink-2 px-3 py-3">
      <h3 className="text-sm font-medium text-text-1">预览命中</h3>
      {pair === undefined ? (
        <p className="text-xs text-text-3">先选择要监控的交易对，才能预览。</p>
      ) : (
        <div className="flex flex-wrap items-end gap-2">
          <label className="flex flex-col gap-1 text-xs text-text-2">
            预览交易对
            <Select
              size="sm"
              value={pair}
              onChange={(event) => {
                setChosen(event.target.value)
                preview.reset()
              }}
            >
              {pairs.map((each) => (
                <option key={each} value={each}>
                  {each}
                </option>
              ))}
            </Select>
          </label>
          <Button
            size="sm"
            disabled={preview.isPending}
            onClick={() => {
              preview.mutate({ draft, symbol: pair, hours: HOURS })
            }}
          >
            {preview.isPending ? '回放中…' : `回放最近 ${String(HOURS)} 小时`}
          </Button>
        </div>
      )}
      {preview.isError && (
        <p role="alert" className="text-xs text-critical-fg">
          {`预览失败：${refusalText(preview.error)}`}
        </p>
      )}
      {result !== undefined && (
        <div className="flex flex-col gap-1 text-xs text-text-2">
          <p className="text-sm text-text-1">
            {`${result.symbol} 最近 ${String(result.hours)} 小时会触发 ${String(result.hits)} 次`}
          </p>
          {result.basis !== undefined && <p>{`口径：${result.basis}。`}</p>}
          {!result.complete && (
            <p className="text-warning-fg">
              {`数据不全：只回放到 ${String(result.bars)} 根 1 分钟 K 线（应有 ${String(result.hours * 60)} 根），或缺判定所需的历史，次数可能偏少。`}
            </p>
          )}
          {result.hitTimes.length > 0 && (
            <p className="tabular">{`触发时刻：${result.hitTimes
              .slice(0, 5)
              .map((at) => TIME.format(at))
              .join('、')}${result.hitTimes.length > 5 ? ' 等' : ''}`}</p>
          )}
        </div>
      )}
    </section>
  )
}
