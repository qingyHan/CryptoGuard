/**
 * A Lightweight Charts instance driven imperatively: series are matched by id, complete snapshots
 * retain revisions while matching prefixes allow live updates, and the theme comes from the design
 * tokens and can be applied again without rebuilding the chart.
 */
import {
  AreaSeries,
  CandlestickSeries,
  ColorType,
  createChart,
  createSeriesMarkers,
  CrosshairMode,
  HistogramSeries,
  LineSeries,
  LineStyle,
  type AutoscaleInfo,
  type IChartApi,
  type IPriceLine,
  type ISeriesApi,
  type ISeriesMarkersPluginApi,
  type SeriesType,
  type Time,
  type UTCTimestamp,
} from 'lightweight-charts'

/** The colours a series can take, by design token. */
export type ChartTone = 'brand' | 'up' | 'down' | 'consensus' | 'warning' | 'critical'

interface ValuePoint {
  /** Epoch ms. */
  at: number
  value: number
}

/** A line point whose value may be missing: the line breaks there instead of dropping to zero. */
interface GapPoint {
  at: number
  value: number | undefined
}

interface CandlePoint {
  at: number
  open: number
  high: number
  low: number
  close: number
}

interface VolumePoint extends ValuePoint {
  /** The candle closed at or above its open: drawn in the rising colour. */
  rising: boolean
}

/** A mark on one candle: a signal, or the moment a reader was sent to look at. */
export interface ChartMarker {
  /** The candle's open time (epoch ms). */
  at: number
  position: 'above' | 'below' | 'on'
  shape: 'arrow-up' | 'arrow-down' | 'circle'
  tone: ChartTone
  /** A short label drawn next to the mark. */
  text?: string
}

/** A horizontal price line across the chart, labelled on the price axis. */
export interface ChartPriceLine {
  price: number
  tone: ChartTone
  title: string
  /** Wider for the levels that matter more. */
  width: 1 | 2
}

export type ChartSeries =
  | {
      id: string
      kind: 'line' | 'area'
      tone: ChartTone
      points: readonly GapPoint[]
      /** Marks on the line; a marked line is fitted to the width so every mark is in view. */
      markers?: readonly ChartMarker[]
    }
  | {
      id: string
      kind: 'candles'
      points: readonly CandlePoint[]
      markers?: readonly ChartMarker[]
      lines?: readonly ChartPriceLine[]
    }
  /** Bars along the bottom fifth of the chart, on a scale of their own. */
  | { id: string; kind: 'volume'; points: readonly VolumePoint[] }

export interface ChartOptions {
  /** Formats values on the axis and in the crosshair label. */
  valueFormat: (value: number) => string
  /** A fixed value range, such as 0–1 for shares; otherwise the axis fits the data. */
  range: { min: number; max: number } | undefined
  /** Whether the reader can drag and zoom the time axis. */
  interactive?: boolean
  /**
   * New candles show only the latest this many, so each stays readable however long the series; the
   * earlier ones are a drag away. Without it, or with no more candles than this, they fill the width.
   */
  visibleBars?: number | undefined
}

/** Room after the newest candle, in candles, when only the latest are shown. */
const ROOM_AFTER_LATEST = 2

const isWholeSecond = (value: number): value is UTCTimestamp => Number.isSafeInteger(value) && value >= 0

/** Epoch ms as the chart's UTC seconds. */
function secondsOf(at: number): UTCTimestamp {
  const seconds = Math.floor(at / 1000)
  if (!isWholeSecond(seconds)) throw new RangeError(`Not a chart time: ${String(at)}`)
  return seconds
}

/** Chart time back to epoch ms; business days and strings do not occur, since only seconds go in. */
const msOf = (time: Time): number => (typeof time === 'number' ? time * 1000 : Number.NaN)

/**
 * Points in time order with one point per second, the last one written winning: the chart refuses
 * data that is not strictly ascending.
 */
function bySecond<T extends { at: number }>(points: readonly T[]): T[] {
  const kept = new Map<number, T>()
  for (const point of points.toSorted((a, b) => a.at - b.at)) kept.set(secondsOf(point.at), point)
  return [...kept.values()]
}

interface Palette {
  surface: string
  text: string
  rule: string
  fontFamily: string
  tones: Readonly<Record<ChartTone, string>>
}

function readPalette(surface: string): Palette {
  const style = getComputedStyle(document.documentElement)
  const token = (name: string): string => style.getPropertyValue(`--cg-${name}`).trim()
  return {
    surface: token(surface),
    text: token('text-3'),
    rule: token('rule'),
    fontFamily: style.getPropertyValue('--font-sans').trim(),
    tones: {
      brand: token('brand'),
      up: token('up'),
      down: token('down'),
      consensus: token('consensus'),
      warning: token('warning'),
      critical: token('critical'),
    },
  }
}

/** A token colour made translucent, when it is a plain hex colour; any other value is used as it is. */
const translucent = (colour: string, alpha: string): string =>
  /^#[\da-f]{6}$/i.test(colour) ? `${colour}${alpha}` : colour

const TIME = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', hour12: false })
const DAY = new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit' })
const FULL = new Intl.DateTimeFormat('zh-CN', {
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

const POSITION = { above: 'aboveBar', below: 'belowBar', on: 'inBar' } as const
const SHAPE = { 'arrow-up': 'arrowUp', 'arrow-down': 'arrowDown', circle: 'circle' } as const

interface Entry {
  kind: ChartSeries['kind']
  api: ISeriesApi<SeriesType>
  /** The markers plugin, created the first time the series has markers. */
  markers: ISeriesMarkersPluginApi<Time> | undefined
  priceLines: IPriceLine[]
  /** The markers and lines last drawn, to leave them alone when they did not change. */
  decorations: string
  /** The values last given to the engine; a matching time range can still contain revised data. */
  points: readonly RenderedPoint[]
}

interface RenderedPoint {
  time: UTCTimestamp
  open?: number
  high?: number
  low?: number
  close?: number
  value?: number
  color?: string
}

const samePoint = (left: RenderedPoint, right: RenderedPoint): boolean =>
  left.time === right.time &&
  left.open === right.open &&
  left.high === right.high &&
  left.low === right.low &&
  left.close === right.close &&
  left.value === right.value &&
  left.color === right.color

export interface ChartModel {
  setSeries: (series: readonly ChartSeries[]) => void
  setOptions: (options: ChartOptions) => void
  /** Reads the design tokens again, after a theme or colour-convention change. */
  applyTheme: () => void
  dispose: () => void
}

export function createChartModel(container: HTMLElement, surface: string, initial: ChartOptions): ChartModel {
  let palette = readPalette(surface)
  let options = initial
  const chart: IChartApi = createChart(container, {
    autoSize: true,
    // Off from the start: the logo is a link, and the chart sits in a container hidden from assistive
    // technology, where a focusable element must never appear even for a moment.
    layout: { attributionLogo: false },
    handleScale: false,
    handleScroll: false,
    crosshair: { mode: CrosshairMode.Magnet },
    timeScale: {
      borderVisible: false,
      timeVisible: true,
      secondsVisible: false,
      tickMarkFormatter: (time: Time, type: number) => {
        // Year, month and day marks (types 0–2) show the date; time marks show hours and minutes.
        const at = msOf(time)
        return type <= 2 ? DAY.format(at) : TIME.format(at)
      },
    },
    rightPriceScale: { borderVisible: false },
    localization: { timeFormatter: (time: Time) => FULL.format(msOf(time)) },
  })
  const entries = new Map<string, Entry>()
  let specs: readonly ChartSeries[] = []
  let volumeMargin: boolean | undefined

  const toneOf = (spec: ChartSeries): string =>
    spec.kind === 'candles' || spec.kind === 'volume' ? palette.tones.brand : palette.tones[spec.tone]

  const styleChart = (): void => {
    chart.applyOptions({
      layout: {
        background: { type: ColorType.Solid, color: palette.surface },
        textColor: palette.text,
        fontFamily: palette.fontFamily,
        fontSize: 11,
        // Attribution is given once per page, as text (the logo would cover small charts).
        attributionLogo: false,
      },
      grid: { vertLines: { visible: false }, horzLines: { color: palette.rule } },
      localization: { priceFormatter: options.valueFormat },
      handleScale: options.interactive === true,
      handleScroll: options.interactive === true,
    })
  }

  const styleSeries = (spec: ChartSeries, api: ISeriesApi<SeriesType>): void => {
    const { range } = options
    // A fixed range replaces the chart's own fit; without one, the chart fits the data.
    const autoscaleInfoProvider = (fit: () => AutoscaleInfo | null): AutoscaleInfo | null =>
      range === undefined ? fit() : { priceRange: { minValue: range.min, maxValue: range.max } }
    if (spec.kind === 'volume') {
      api.applyOptions({ priceScaleId: 'volume', priceLineVisible: false, lastValueVisible: false })
      chart.priceScale('volume').applyOptions({ scaleMargins: { top: 0.8, bottom: 0 } })
      return
    }
    if (spec.kind === 'candles') {
      const { up, down } = palette.tones
      api.applyOptions({
        upColor: up,
        downColor: down,
        wickUpColor: up,
        wickDownColor: down,
        borderVisible: false,
        priceLineVisible: false,
        autoscaleInfoProvider,
      })
      return
    }
    const colour = toneOf(spec)
    api.applyOptions(
      spec.kind === 'area'
        ? {
            lineColor: colour,
            topColor: translucent(colour, '59'),
            bottomColor: translucent(colour, '00'),
            lineWidth: 2,
            priceLineVisible: false,
            autoscaleInfoProvider,
          }
        : { color: colour, lineWidth: 2, priceLineVisible: false, autoscaleInfoProvider },
    )
  }

  const create = (spec: ChartSeries): ISeriesApi<SeriesType> => {
    if (spec.kind === 'candles') return chart.addSeries(CandlestickSeries)
    if (spec.kind === 'volume') return chart.addSeries(HistogramSeries)
    if (spec.kind === 'area') return chart.addSeries(AreaSeries)
    return chart.addSeries(LineSeries)
  }

  const write = (spec: ChartSeries, entry: Entry): void => {
    const points =
      spec.kind === 'candles'
        ? bySecond(spec.points).map((point) => ({
            time: secondsOf(point.at),
            open: point.open,
            high: point.high,
            low: point.low,
            close: point.close,
          }))
        : spec.kind === 'volume'
          ? bySecond(spec.points).map((point) => ({
              time: secondsOf(point.at),
              value: point.value,
              // Faint, so the volume stays a backdrop to the candles above it.
              color: translucent(point.rising ? palette.tones.up : palette.tones.down, '3d'),
            }))
          : bySecond(spec.points).map((point) =>
              point.value === undefined
                ? { time: secondsOf(point.at) }
                : { time: secondsOf(point.at), value: point.value },
            )
    const previous = entry.points
    const changed = points.findIndex((point, index) => {
      const prior = previous[index]
      return prior === undefined || !samePoint(prior, point)
    })
    if (points.length === previous.length && changed === -1) return
    const last = points.at(-1)
    const priorLast = previous.at(-1)
    // Only a matching prefix and a valid last-point change can use the engine's live-update protocol.
    const grows =
      previous.length > 0 &&
      last !== undefined &&
      priorLast !== undefined &&
      ((points.length === previous.length && changed === previous.length - 1 && last.time === priorLast.time) ||
        (points.length === previous.length + 1 && changed === previous.length && last.time > priorLast.time))
    if (grows) entry.api.update(last)
    else {
      entry.api.setData(points)
      const sameTimeline =
        points.length === previous.length && points.every((point, index) => point.time === previous[index]?.time)
      // A value correction keeps the reader's view; a new window gets its initial readable range.
      if (!sameTimeline) {
        const { visibleBars } = options
        if (spec.kind === 'candles' && visibleBars !== undefined && points.length > visibleBars) {
          chart.timeScale().setVisibleLogicalRange({
            from: points.length - visibleBars,
            to: points.length - 1 + ROOM_AFTER_LATEST,
          })
        } else if (spec.kind === 'candles' || (spec.kind !== 'volume' && spec.markers !== undefined)) {
          chart.timeScale().fitContent()
        }
      }
    }
    entry.points = points
  }

  /** Draws a series' markers (and a candle series' price lines) in the current colours, when they changed or `force`. */
  const decorate = (spec: ChartSeries, entry: Entry, force: boolean): void => {
    if (spec.kind === 'volume' || (spec.kind !== 'candles' && spec.markers === undefined)) return
    const markers = spec.markers ?? []
    const lines = spec.kind === 'candles' ? (spec.lines ?? []) : []
    const key = JSON.stringify([markers, lines])
    if (!force && key === entry.decorations) return
    entry.decorations = key
    const drawn = markers
      .toSorted((a, b) => a.at - b.at)
      .map((marker) => ({
        time: secondsOf(marker.at),
        position: POSITION[marker.position],
        shape: SHAPE[marker.shape],
        color: palette.tones[marker.tone],
        text: marker.text ?? '',
      }))
    if (entry.markers === undefined) entry.markers = createSeriesMarkers(entry.api, drawn)
    else entry.markers.setMarkers(drawn)
    for (const line of entry.priceLines) entry.api.removePriceLine(line)
    entry.priceLines = lines.map((line) =>
      entry.api.createPriceLine({
        price: line.price,
        color: palette.tones[line.tone],
        lineWidth: line.width,
        lineStyle: LineStyle.Dashed,
        axisLabelVisible: true,
        title: line.title,
      }),
    )
  }

  styleChart()

  return {
    setSeries(next) {
      specs = next
      // Volume takes the bottom fifth; the price scale above it keeps clear of the bars.
      const withVolume = next.some((spec) => spec.kind === 'volume')
      if (withVolume !== volumeMargin) {
        volumeMargin = withVolume
        chart.priceScale('right').applyOptions({ scaleMargins: { top: 0.08, bottom: withVolume ? 0.25 : 0.08 } })
      }
      const wanted = new Set(next.map((spec) => spec.id))
      for (const [id, entry] of entries) {
        if (!wanted.has(id)) {
          chart.removeSeries(entry.api)
          entries.delete(id)
        }
      }
      for (const spec of next) {
        let entry = entries.get(spec.id)
        if (entry?.kind !== spec.kind) {
          if (entry !== undefined) chart.removeSeries(entry.api)
          entry = {
            kind: spec.kind,
            api: create(spec),
            markers: undefined,
            priceLines: [],
            decorations: '',
            points: [],
          }
          entries.set(spec.id, entry)
          styleSeries(spec, entry.api)
        }
        write(spec, entry)
        decorate(spec, entry, false)
      }
    },
    setOptions(next) {
      options = next
      styleChart()
      for (const spec of specs) {
        const entry = entries.get(spec.id)
        if (entry !== undefined) styleSeries(spec, entry.api)
      }
    },
    applyTheme() {
      palette = readPalette(surface)
      styleChart()
      for (const spec of specs) {
        const entry = entries.get(spec.id)
        if (entry === undefined) continue
        styleSeries(spec, entry.api)
        // Volume bars carry their colour in the data, so compare them against the new palette.
        if (spec.kind === 'volume') {
          write(spec, entry)
        }
        decorate(spec, entry, true)
      }
    },
    dispose() {
      chart.remove()
      entries.clear()
    },
  }
}
