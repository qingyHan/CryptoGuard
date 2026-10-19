/**
 * The tolerance band (04 §5): a reference value at the centre and each reading as a tick at its
 * offset. With a `tolerance`, the allowed range either side is drawn; without one (fused prices,
 * whose trust is not a fixed bps limit, 09 D13) the scale fits the readings and no limit is shown.
 * The caller decides each reading's state — consensus, drift, or quarantine (a hollow mark, so the
 * state does not rely on colour); the band only draws it.
 */

type ReadingState = 'consensus' | 'drift' | 'quarantine'

export interface BandReading {
  name: string
  /** Offset from the reference, in the band's unit. */
  offset: number
  state: ReadingState
}

export interface ToleranceBandProps {
  readings: readonly BandReading[]
  /** Half-width of the allowed range, in `unit`; absent when the data has no fixed limit. */
  tolerance?: number | undefined
  unit?: string
  /** What the band shows, for assistive technology; the readings themselves are listed beside it. */
  label: string
  /** A small band without labels, for rows of a Table and the pulse strip. */
  compact?: boolean
  width?: number
}

const STROKE: Readonly<Record<ReadingState, string>> = {
  consensus: 'stroke-consensus-fg',
  drift: 'stroke-drift-fg',
  quarantine: 'stroke-quarantine-fg',
}
const FILL: Readonly<Record<ReadingState, string>> = {
  consensus: 'fill-text-2',
  drift: 'fill-text-2',
  quarantine: 'fill-quarantine-fg',
}
const CHAR_WIDTH = 6.2

/** A round tick step (1, 2 or 5 × 10ⁿ) that gives about five intervals across `span`. */
function tickStep(span: number): number {
  const raw = span / 5
  const magnitude = 10 ** Math.floor(Math.log10(raw))
  const step = [1, 2, 5, 10].find((factor) => factor * magnitude >= raw) ?? 10
  return step * magnitude
}
const LABEL_GAP = 6

interface LabelBox {
  index: number
  /** Where the reading's tick is. */
  x: number
  width: number
}

/**
 * Where each reading's name goes: under its tick when there is room; readings that crowd together
 * (a few bps apart) have their names pushed apart along the axis and joined to their ticks by leader
 * lines, so no two names overlap and none leaves the band.
 */
function labelPositions(boxes: readonly LabelBox[], minX: number, maxX: number): Map<number, number> {
  const placed = boxes.toSorted((a, b) => a.x - b.x).map((box) => ({ index: box.index, width: box.width, at: box.x }))
  for (let pass = 0; pass < 80; pass += 1) {
    let moved = false
    for (let i = 1; i < placed.length; i += 1) {
      const left = placed[i - 1]
      const right = placed[i]
      if (left === undefined || right === undefined) continue
      const overlap = left.at + left.width / 2 + LABEL_GAP - (right.at - right.width / 2)
      if (overlap > 0.5) {
        left.at -= overlap / 2
        right.at += overlap / 2
        moved = true
      }
    }
    for (const box of placed) box.at = Math.min(maxX - box.width / 2, Math.max(minX + box.width / 2, box.at))
    if (!moved) break
  }
  return new Map(placed.map((box) => [box.index, box.at]))
}

export function ToleranceBand({
  readings,
  tolerance,
  unit = 'bps',
  label,
  compact = false,
  width = 520,
}: ToleranceBandProps): React.JSX.Element {
  const pad = 22
  const range =
    tolerance === undefined
      ? Math.max(2, ...readings.map((reading) => Math.abs(reading.offset))) * 1.3
      : tolerance * 2.4
  const x = (value: number): number =>
    width / 2 + (Math.max(-range, Math.min(range, value)) / range) * (width / 2 - pad)
  const labels = labelPositions(
    readings.map((reading, index) => ({ index, x: x(reading.offset), width: reading.name.length * CHAR_WIDTH })),
    pad / 2,
    width - pad / 2,
  )
  const height = compact ? 28 : 82
  const top = compact ? 4 : 14
  const base = compact ? height - 6 : height - 32
  const step = tolerance === undefined ? tickStep(range) : 2
  const ticks = Array.from(
    { length: Math.floor(range / step) * 2 + 1 },
    (_, index) => (index - Math.floor(range / step)) * step,
  )

  return (
    <figure className="m-0 min-w-0">
      <figcaption className="sr-only">{label}</figcaption>
      <svg aria-hidden="true" viewBox={`0 0 ${width} ${height}`} className="block h-auto w-full">
        {tolerance !== undefined && (
          <>
            <rect
              x={x(-tolerance)}
              y={top}
              width={x(tolerance) - x(-tolerance)}
              height={base - top}
              className="fill-consensus"
              fillOpacity={0.08}
            />
            {[-tolerance, tolerance].map((edge) => (
              <g key={edge}>
                <line
                  x1={x(edge)}
                  x2={x(edge)}
                  y1={top - 4}
                  y2={base}
                  className="stroke-consensus-fg"
                  strokeDasharray="3 3"
                />
                {!compact && (
                  <text x={x(edge)} y={top - 6} textAnchor="middle" className="fill-text-3 text-2xs">
                    {edge > 0 ? `+${String(edge)}` : `−${String(-edge)}`}
                  </text>
                )}
              </g>
            ))}
          </>
        )}
        {ticks.map((value) => (
          <line
            key={value}
            x1={x(value)}
            x2={x(value)}
            y1={base}
            y2={base + (Math.round(value / step) % 2 === 0 ? 5 : 3)}
            className="stroke-rule-strong"
          />
        ))}
        <line x1={pad / 2} x2={width - pad / 2} y1={base} y2={base} className="stroke-rule-strong" />
        <line x1={x(0)} x2={x(0)} y1={top - 6} y2={base + 4} className="stroke-brand" strokeWidth={2} />
        <path d={`M${String(x(0))} ${String(base - 4)}l4 4-4 4-4-4z`} className="fill-brand" />
        {readings.map((reading, index) => {
          const position = x(reading.offset)
          const labelX = labels.get(index) ?? position
          return (
            <g key={reading.name}>
              {reading.state === 'quarantine' ? (
                <rect
                  x={position - 4}
                  y={top + 6}
                  width={8}
                  height={base - top - 10}
                  rx={1}
                  fill="none"
                  strokeWidth={1.6}
                  className={STROKE.quarantine}
                />
              ) : (
                <line
                  x1={position}
                  x2={position}
                  y1={top + 8}
                  y2={base}
                  strokeWidth={2.2}
                  className={STROKE[reading.state]}
                />
              )}
              {!compact && (
                <>
                  {Math.abs(labelX - position) > 1 && (
                    <path
                      d={`M${String(position)} ${String(base + 6)}L${String(labelX)} ${String(base + 16)}`}
                      fill="none"
                      className="stroke-rule-strong"
                    />
                  )}
                  <text x={labelX} y={base + 27} textAnchor="middle" className={`text-2xs ${FILL[reading.state]}`}>
                    {reading.name}
                  </text>
                </>
              )}
            </g>
          )
        })}
        {!compact && (
          <text x={width - pad / 2} y={top - 6} textAnchor="end" className="fill-text-3 text-2xs">
            {unit}
          </text>
        )}
      </svg>
    </figure>
  )
}
