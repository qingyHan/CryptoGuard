import { beforeEach, describe, expect, it, vi } from 'vitest'

/** A stand-in for Lightweight Charts that records what the model asks of it. */
const recorded = vi.hoisted(() => {
  interface SeriesOptions {
    lineColor?: string
    topColor?: string
    autoscaleInfoProvider?: (fit: () => unknown) => unknown
  }
  interface SeriesRecord {
    kind: string
    data: unknown[]
    updates: unknown[]
    options: SeriesOptions[]
  }
  const charts: { options: unknown[]; removed: boolean; series: SeriesRecord[] }[] = []
  /** A series definition: adding it to the latest chart records a new series there. */
  const series = (kind: string) => () => {
    const entry: SeriesRecord = { kind, data: [], updates: [], options: [] }
    charts.at(-1)?.series.push(entry)
    return {
      setData: (data: unknown[]) => {
        entry.data = data
      },
      update: (point: unknown) => {
        entry.updates.push(point)
      },
      applyOptions: (options: SeriesOptions) => {
        entry.options.push(options)
      },
    }
  }
  return { charts, series }
})

vi.mock('lightweight-charts', () => {
  const kinds = {
    Line: recorded.series('line'),
    Area: recorded.series('area'),
    Candlestick: recorded.series('candles'),
    Histogram: recorded.series('volume'),
  }
  return {
    LineSeries: 'Line',
    AreaSeries: 'Area',
    CandlestickSeries: 'Candlestick',
    HistogramSeries: 'Histogram',
    ColorType: { Solid: 'solid' },
    CrosshairMode: { Magnet: 1 },
    createChart: (_container: HTMLElement, options: unknown) => {
      const chart: (typeof recorded.charts)[number] = { options: [options], removed: false, series: [] }
      recorded.charts.push(chart)
      return {
        addSeries: (definition: keyof typeof kinds) => kinds[definition](),
        removeSeries: () => undefined,
        priceScale: () => ({ applyOptions: () => undefined }),
        applyOptions: (next: unknown) => {
          chart.options.push(next)
        },
        remove: () => {
          chart.removed = true
        },
      }
    },
  }
})

const { createChartModel } = await import('@/shared/charts/chart-model')

const options = { valueFormat: (value: number) => value.toFixed(2), range: undefined }
const minute = (index: number) => Date.parse('2026-10-18T02:00:00Z') + index * 60_000

beforeEach(() => {
  recorded.charts.length = 0
})

describe('chart model', () => {
  it('creates one chart and replaces data the first time, in whole seconds', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    model.setSeries([
      {
        id: 'score',
        kind: 'area',
        tone: 'brand',
        points: [
          { at: minute(1), value: 0.9 },
          { at: minute(0), value: 0.8 },
        ],
      },
    ])

    expect(recorded.charts).toHaveLength(1)
    expect(recorded.charts[0]?.series[0]?.data).toEqual([
      { time: minute(0) / 1000, value: 0.8 },
      { time: minute(1) / 1000, value: 0.9 },
    ])
  })

  it('extends a series by its newest point instead of replacing it', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const points = [0, 1, 2].map((index) => ({ at: minute(index), value: index }))
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points }])
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points: [...points, { at: minute(3), value: 3 }] }])
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points: [...points, { at: minute(3), value: 4 }] }])

    const series = recorded.charts[0]?.series[0]
    expect(series?.data).toHaveLength(3)
    expect(series?.updates).toEqual([
      { time: minute(3) / 1000, value: 3 },
      { time: minute(3) / 1000, value: 4 },
    ])
  })

  it('replaces the data when the series moved on or shrank', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    model.setSeries([
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: [0, 1].map((index) => ({ at: minute(index), value: index })),
      },
    ])
    model.setSeries([
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: [5, 6, 7].map((index) => ({ at: minute(index), value: index })),
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data).toHaveLength(3)
    expect(recorded.charts[0]?.series[0]?.updates).toEqual([])
  })

  it('keeps one point per second, the last one given, as the chart requires', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    model.setSeries([
      {
        id: 'price',
        kind: 'candles',
        points: [
          { at: minute(0) + 200, open: 1, high: 2, low: 1, close: 2 },
          { at: minute(0) + 700, open: 1, high: 3, low: 1, close: 3 },
        ],
      },
    ])
    expect(recorded.charts[0]?.series[0]?.data).toEqual([
      { time: minute(0) / 1000, open: 1, high: 3, low: 1, close: 3 },
    ])
  })

  it('restyles from the tokens without creating a new chart, and removes it when disposed', () => {
    document.documentElement.style.setProperty('--cg-brand', '#1f5eff')
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    model.setSeries([{ id: 'score', kind: 'area', tone: 'brand', points: [{ at: minute(0), value: 1 }] }])
    document.documentElement.style.setProperty('--cg-brand', '#5a95ff')

    model.applyTheme()

    expect(recorded.charts).toHaveLength(1)
    expect(recorded.charts[0]?.series[0]?.options.at(-1)).toMatchObject({ lineColor: '#5a95ff', topColor: '#5a95ff59' })
    model.dispose()
    expect(recorded.charts[0]?.removed).toBe(true)
    document.documentElement.style.removeProperty('--cg-brand')
  })

  it('fixes the value range when given one, and otherwise lets the chart fit the data', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', { ...options, range: { min: 0, max: 1 } })
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points: [{ at: minute(0), value: 0.5 }] }])
    const provider = recorded.charts[0]?.series[0]?.options[0]?.autoscaleInfoProvider
    expect(provider?.(() => null)).toEqual({ priceRange: { minValue: 0, maxValue: 1 } })

    model.setOptions(options)
    const fitted = recorded.charts[0]?.series[0]?.options.at(-1)?.autoscaleInfoProvider
    expect(fitted?.(() => 'fit')).toBe('fit')
  })

  it('draws volume bars in the rising or falling colour, and writes them again after a theme change', () => {
    const style = document.documentElement.style
    style.setProperty('--cg-up', '#11aa44')
    style.setProperty('--cg-down', '#dd3344')
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    model.setSeries([
      {
        id: 'volume',
        kind: 'volume',
        points: [
          { at: minute(0), value: 12, rising: true },
          { at: minute(1), value: 7, rising: false },
        ],
      },
    ])
    const series = recorded.charts[0]?.series[0]
    expect(series?.kind).toBe('volume')
    expect(series?.data).toEqual([
      { time: minute(0) / 1000, value: 12, color: '#11aa4480' },
      { time: minute(1) / 1000, value: 7, color: '#dd334480' },
    ])

    style.setProperty('--cg-up', '#2266ff')
    model.applyTheme()
    expect(series?.data[0]).toEqual({ time: minute(0) / 1000, value: 12, color: '#2266ff80' })
    style.removeProperty('--cg-up')
    style.removeProperty('--cg-down')
  })

  it('lets the reader drag and zoom only when asked to', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    expect(recorded.charts[0]?.options.at(-1)).toMatchObject({ handleScale: false, handleScroll: false })
    model.setOptions({ ...options, interactive: true })
    expect(recorded.charts[0]?.options.at(-1)).toMatchObject({ handleScale: true, handleScroll: true })
  })
})
