import { useEffect, useEffectEvent, useRef, useState } from 'react'

import type { ChartModel, ChartSeries } from './chart-model'

/** How many candles a price chart shows at first: each still a few pixels wide at a page's chart width. */
export const READABLE_CANDLES = 90

export interface TimeSeriesChartProps {
  /** The chart's accessible name. */
  label: string
  /** What the chart shows, in words, for readers who cannot see it. */
  summary: string
  series: readonly ChartSeries[]
  /** Height in px; the width follows the container. With `fill`, the least height it takes. */
  height: number
  /** Grow with the box it sits in (a flex column), as tall as the content beside it. */
  fill?: boolean
  /** The surface the chart sits on, as an ink token, so its background matches. */
  surface?: 'ink-0' | 'ink-1'
  valueFormat: (value: number) => string
  /** A fixed value range, such as 0–1 for shares. */
  range?: { min: number; max: number }
  /** Whether the reader can drag and zoom the time axis. */
  interactive?: boolean
  /** New candles show only the latest this many; the earlier ones are a drag away. */
  visibleBars?: number
}

/**
 * A time-series chart (Lightweight Charts). The chart engine is its own chunk, loaded once the frame is
 * on screen; the frame keeps its height meanwhile, so nothing moves when the chart arrives. The instance
 * is created once and driven imperatively: new data extends the series in place, and a theme or
 * colour-convention change restyles it without rebuilding. The chart itself is hidden from assistive
 * technology; `summary` speaks for it.
 */
export function TimeSeriesChart({
  label,
  summary,
  series,
  height,
  surface = 'ink-1',
  valueFormat,
  range,
  interactive = false,
  visibleBars,
  fill = false,
}: TimeSeriesChartProps): React.JSX.Element {
  const containerRef = useRef<HTMLDivElement>(null)
  const [model, setModel] = useState<ChartModel | undefined>(undefined)
  const [engineFailed, setEngineFailed] = useState(false)
  // The chart is created once per surface; later options and data are applied by the effects below.
  const currentOptions = useEffectEvent(() => ({ valueFormat, range, interactive, visibleBars }))

  useEffect(() => {
    const container = containerRef.current
    if (container === null) return undefined
    let created: ChartModel | undefined
    let observer: MutationObserver | undefined
    let disposed = false
    const draw = async (): Promise<void> => {
      const engine = await import('./chart-model').catch(() => undefined)
      if (disposed) return
      if (engine === undefined) {
        setEngineFailed(true)
        return
      }
      const chart = engine.createChartModel(container, surface, currentOptions())
      created = chart
      setModel(chart)
      // The theme and the colour convention live on <html>; follow them without rebuilding the chart.
      observer = new MutationObserver(() => {
        chart.applyTheme()
      })
      observer.observe(document.documentElement, {
        attributes: true,
        attributeFilter: ['data-theme', 'data-direction'],
      })
    }
    void draw()
    return () => {
      disposed = true
      observer?.disconnect()
      created?.dispose()
      setModel(undefined)
    }
  }, [surface])

  useEffect(() => {
    model?.setOptions({ valueFormat, range, interactive, visibleBars })
  }, [model, valueFormat, range, interactive, visibleBars])

  useEffect(() => {
    model?.setSeries(series)
  }, [model, series])

  return (
    <figure aria-label={label} className={fill ? 'm-0 flex min-h-0 flex-1 flex-col' : 'm-0'}>
      <div
        ref={containerRef}
        aria-hidden="true"
        className={fill ? 'flex-1' : undefined}
        style={{
          height: fill ? undefined : `${String(height)}px`,
          minHeight: fill ? `${String(height)}px` : undefined,
        }}
      >
        {engineFailed ? (
          <p className="grid h-full place-items-center text-sm text-text-2">图表未能加载，刷新页面可重试。</p>
        ) : null}
      </div>
      <figcaption className="sr-only">{summary}</figcaption>
    </figure>
  )
}
