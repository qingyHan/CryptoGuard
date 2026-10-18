import { cva } from 'class-variance-authority'

const lineVariants = cva('', {
  variants: { tone: { brand: 'text-brand', up: 'text-up-fg', down: 'text-down-fg' } },
  defaultVariants: { tone: 'brand' },
})

export interface SparklineProps {
  values: readonly number[]
  tone?: 'brand' | 'up' | 'down'
  width?: number
  height?: number
  /** What the line shows, for assistive technology: 「24 小时走势，上涨 0.82%」. */
  label: string
}

/** A small trend line with a soft area under it and its last point marked. */
export function Sparkline({ values, tone, width = 120, height = 32, label }: SparklineProps): React.JSX.Element {
  const min = Math.min(...values)
  const max = Math.max(...values)
  // A flat series is drawn through the middle rather than along the bottom edge.
  const yOf = (value: number): number =>
    max === min ? height / 2 : height - 3 - ((value - min) / (max - min)) * (height - 6)
  const points = values.map(
    (value, index) => [(index / Math.max(1, values.length - 1)) * (width - 4) + 2, yOf(value)] as const,
  )
  const line = points.map(([x, y], index) => `${index === 0 ? 'M' : 'L'}${x.toFixed(1)} ${y.toFixed(1)}`).join('')
  const last = points.at(-1)
  return (
    <span className="inline-flex">
      <span className="sr-only">{label}</span>
      <svg
        aria-hidden="true"
        width={width}
        height={height}
        viewBox={`0 0 ${width} ${height}`}
        className={lineVariants({ tone })}
      >
        {last !== undefined && (
          <>
            <path d={`${line}L${last[0]} ${height}L2 ${height}Z`} fill="currentColor" fillOpacity={0.12} />
            <path d={line} fill="none" stroke="currentColor" strokeWidth={1.5} />
            <circle cx={last[0]} cy={last[1]} r={2.3} fill="currentColor" />
          </>
        )}
      </svg>
    </span>
  )
}
