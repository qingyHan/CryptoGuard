/**
 * The sign-in page's illustration of the product's tolerance band (04 §5): source readings drift
 * inside the band around the fused price, and one that leaves it is marked as quarantined. It is a
 * labelled schematic, not data.
 */

const RULER_START = 16
const RULER_END = 464
const BASELINE = 96
const BAND = { from: 120, to: 360 }
const CENTRE = 240

/** Ruler ticks every 16 units, a longer one every 80. */
const TICKS = Array.from({ length: (RULER_END - RULER_START) / 16 + 1 }, (_, index) => RULER_START + index * 16)

interface DriftingSource {
  name: string
  x: number
  /** Labels alternate between two rows so neighbours never overlap. */
  labelY: number
  /** Arbitrary animation values: each source drifts at its own pace, so they never move in step. */
  motion: string
}

const DRIFTING: readonly DriftingSource[] = [
  { name: 'Binance', x: 152, labelY: 114, motion: 'animate-[instrument-drift_6.5s_ease-in-out_infinite_alternate]' },
  { name: 'OKX', x: 198, labelY: 128, motion: 'animate-[instrument-drift_8s_ease-in-out_-3s_infinite_alternate]' },
  { name: 'Bybit', x: 272, labelY: 114, motion: 'animate-[instrument-drift_9.5s_ease-in-out_-5s_infinite_alternate]' },
  {
    name: 'Coinbase',
    x: 318,
    labelY: 128,
    motion: 'animate-[instrument-drift_7.2s_ease-in-out_-1s_infinite_alternate]',
  },
]
const ESCAPING = { name: 'Kraken', x: 336, labelY: 114 }
const QUARANTINE_X = ESCAPING.x + 104

export function LoginInstrument(): React.JSX.Element {
  return (
    <figure className="flex flex-col gap-3">
      <div className="rounded-panel border border-rule bg-ink-1/80 px-5 pt-4 pb-3 backdrop-blur-sm">
        <div className="flex items-baseline justify-between text-xs">
          <span className="font-medium text-text-1">BTC-USDT · 融合价</span>
          <span className="text-text-3 tabular">容差 ±8 bps</span>
        </div>
        <svg viewBox="0 0 480 136" fill="none" aria-hidden="true" className="mt-2 w-full">
          {TICKS.map((x) => (
            <line
              key={x}
              x1={x}
              x2={x}
              y1={(x - RULER_START) % 80 === 0 ? BASELINE - 8 : BASELINE - 4}
              y2={BASELINE}
              className={(x - RULER_START) % 80 === 0 ? 'stroke-rule-strong' : 'stroke-rule'}
            />
          ))}
          <line x1={RULER_START} x2={RULER_END} y1={BASELINE} y2={BASELINE} className="stroke-rule-strong" />

          <rect
            x={BAND.from}
            y={40}
            width={BAND.to - BAND.from}
            height={BASELINE - 40}
            className="fill-consensus"
            fillOpacity={0.08}
          />
          {[BAND.from, BAND.to].map((x) => (
            <line key={x} x1={x} x2={x} y1={36} y2={BASELINE} className="stroke-consensus-fg" strokeDasharray="3 3" />
          ))}
          <text x={BAND.from} y={30} textAnchor="middle" className="fill-text-3 text-2xs">
            −8
          </text>
          <text x={BAND.to} y={30} textAnchor="middle" className="fill-text-3 text-2xs">
            +8
          </text>

          {DRIFTING.map((source) => (
            <g key={source.name} className={source.motion}>
              <line x1={source.x} x2={source.x} y1={56} y2={BASELINE} className="stroke-consensus-fg" strokeWidth={2} />
              <text x={source.x} y={source.labelY} textAnchor="middle" className="fill-text-2 text-2xs">
                {source.name}
              </text>
            </g>
          ))}

          <g className="animate-[instrument-escape_11s_ease-in-out_infinite] stroke-consensus-fg" strokeWidth={2}>
            <line x1={ESCAPING.x} x2={ESCAPING.x} y1={56} y2={BASELINE} />
            <text x={ESCAPING.x} y={ESCAPING.labelY} textAnchor="middle" stroke="none" className="fill-text-2 text-2xs">
              {ESCAPING.name}
            </text>
          </g>
          <g className="animate-[instrument-flag_11s_ease-in-out_infinite] opacity-0">
            <rect x={QUARANTINE_X - 5} y={50} width={10} height={10} className="stroke-quarantine-fg" />
            <text x={QUARANTINE_X} y={42} textAnchor="middle" className="fill-quarantine-fg text-2xs">
              隔离
            </text>
          </g>

          <line x1={CENTRE} x2={CENTRE} y1={34} y2={BASELINE + 4} className="stroke-brand" strokeWidth={2} />
          <path d={`M${CENTRE} ${BASELINE - 5}l5 5-5 5-5-5z`} className="fill-brand" />
        </svg>
      </div>
      <figcaption className="text-xs text-text-3">
        容差带示意：读数落在容差内即为共识；越界的数据源被隔离，不参与融合。
      </figcaption>
    </figure>
  )
}

/**
 * Behind the panel: graph-paper rules that fade out from where the eye lands (an alpha mask), and a
 * faint glow of the brand colour under the headline.
 */
export function LoginBackdrop(): React.JSX.Element {
  return (
    <svg aria-hidden="true" className="pointer-events-none absolute inset-0 -z-10 size-full">
      <defs>
        <pattern id="login-graph-paper" width="32" height="32" patternUnits="userSpaceOnUse">
          <path d="M32 0H0V32" className="stroke-rule" fill="none" />
        </pattern>
        <radialGradient id="login-fade" cx="30%" cy="40%" r="70%">
          <stop offset="0.3" className="[stop-color:var(--cg-text-1)]" stopOpacity={1} />
          <stop offset="1" className="[stop-color:var(--cg-text-1)]" stopOpacity={0} />
        </radialGradient>
        <mask id="login-paper-mask" className="[mask-type:alpha]">
          <rect width="100%" height="100%" fill="url(#login-fade)" />
        </mask>
        <radialGradient id="login-glow">
          <stop offset="0" className="[stop-color:var(--cg-brand)]" stopOpacity={0.16} />
          <stop offset="0.65" className="[stop-color:var(--cg-brand)]" stopOpacity={0} />
        </radialGradient>
      </defs>
      <rect width="100%" height="100%" fill="url(#login-graph-paper)" mask="url(#login-paper-mask)" />
      <circle cx="18%" cy="52%" r="340" fill="url(#login-glow)" />
    </svg>
  )
}
