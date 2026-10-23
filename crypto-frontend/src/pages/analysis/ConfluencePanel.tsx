import { ArrowDownRightIcon } from '@phosphor-icons/react/dist/csr/ArrowDownRight'
import { ArrowRightIcon } from '@phosphor-icons/react/dist/csr/ArrowRight'
import { ArrowUpRightIcon } from '@phosphor-icons/react/dist/csr/ArrowUpRight'

import { CONFLUENCE_TEXT, DIRECTION_TEXT, riskFlagText, type Confluence, type Direction } from '@/domains/analysis'
import { Tag } from '@/shared/ui'

import { numberText, timeText, UNKNOWN } from './format'
import { StaleNote } from './StaleNote'

const ICON: Readonly<Record<Direction, typeof ArrowUpRightIcon>> = {
  up: ArrowUpRightIcon,
  down: ArrowDownRightIcon,
  sideways: ArrowRightIcon,
}

const TEXT_TONE: Readonly<Record<Direction, string>> = {
  up: 'text-up-fg',
  down: 'text-down-fg',
  sideways: 'text-text-2',
}

/** A direction with its arrow and word: colour never carries it alone. */
export function DirectionMark({ direction }: { direction: Direction | undefined }): React.JSX.Element {
  if (direction === undefined) return <span className="text-text-3">方向未知</span>
  const Icon = ICON[direction]
  return (
    <span className={`inline-flex items-center gap-1 ${TEXT_TONE[direction]}`}>
      <Icon size={14} weight="bold" aria-hidden="true" />
      {DIRECTION_TEXT[direction]}
    </span>
  )
}

const AGREEING = new Set(['STRONG_CONFLUENCE', 'CONFLUENCE'])

/** How the 1m, 5m, 15m and 1h timeframes agree, and which of them could not be read. */
export function ConfluenceView({ confluence }: { confluence: Confluence }): React.JSX.Element {
  const status = confluence.status
  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <Tag tone={status !== undefined && AGREEING.has(status) ? 'ok' : 'warning'}>
          {status === undefined ? UNKNOWN : (CONFLUENCE_TEXT[status] ?? status)}
        </Tag>
        <span className="text-sm text-text-2">
          主导 <DirectionMark direction={confluence.dominant} /> · 信号 {confluence.signal ?? UNKNOWN} · 置信度{' '}
          {confluence.confidence === undefined ? UNKNOWN : `${numberText(confluence.confidence, 1)} / 100`}
        </span>
        <span className="text-xs text-text-3 tabular">
          覆盖 {confluence.available ?? '?'} / {confluence.expected ?? '?'}
        </span>
      </div>
      <StaleNote at={confluence.latestAt} what="特征快照" />
      {status === 'INSUFFICIENT_DATA' && (
        <p className="text-xs text-warning-fg">可用周期不足两个，方向与置信度只来自已有周期，不能作为共振结论。</p>
      )}
      <ul className="grid gap-2 sm:grid-cols-2">
        {confluence.timeframes.map((reading) => (
          <li key={reading.timeframe} className="flex flex-col gap-1 rounded-control bg-ink-2 px-3 py-2">
            <span className="flex items-center justify-between gap-2 text-sm">
              <span className="font-semibold text-text-1">{reading.timeframe}</span>
              <DirectionMark direction={reading.direction} />
            </span>
            <span className="text-xs text-text-2 tabular">
              强度 {numberText(reading.strength, 1)} · RSI {numberText(reading.rsi)} · MACD{' '}
              {numberText(reading.macd, 4)}
            </span>
            <span className="text-xs text-text-3">截至 {timeText(reading.latestAt)}</span>
          </li>
        ))}
        {confluence.missing.map((timeframe) => (
          <li
            key={timeframe}
            className="flex items-center justify-between rounded-control border border-dashed border-rule px-3 py-2 text-sm"
          >
            <span className="font-semibold text-text-2">{timeframe}</span>
            <span className="text-xs text-text-3">没有可用读数</span>
          </li>
        ))}
      </ul>
      {confluence.riskFlags.length > 0 && (
        <ul aria-label="风险标记" className="flex flex-wrap gap-1.5">
          {confluence.riskFlags.map((flag) => (
            <li key={flag}>
              <Tag tone="warning">{riskFlagText(flag)}</Tag>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}
