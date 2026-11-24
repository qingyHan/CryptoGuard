import { beforeEach, describe, expect, it, vi } from 'vitest'

function timeOf(point: unknown): number {
  if (typeof point !== 'object' || point === null || !('time' in point) || typeof point.time !== 'number')
    throw new TypeError('The chart point needs a timestamp.')
  return point.time
}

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
    markers: unknown[][]
    lines: { options: unknown; removed: boolean }[]
  }
  const charts: {
    options: unknown[]
    rightScale: unknown[]
    removed: boolean
    series: SeriesRecord[]
    views: unknown[]
  }[] = []
  /** A series definition: adding it to the latest chart records a new series there. */
  const series = (kind: string) => () => {
    const entry: SeriesRecord = { kind, data: [], updates: [], options: [], markers: [], lines: [] }
    charts.at(-1)?.series.push(entry)
    return {
      record: entry,
      createPriceLine: (options: unknown) => {
        const line = { options, removed: false }
        entry.lines.push(line)
        return line
      },
      removePriceLine: (line: { removed: boolean }) => {
        line.removed = true
      },
      setData: (data: unknown[]) => {
        entry.data = data
      },
      update: (point: unknown) => {
        entry.updates.push(point)
        const previous = entry.data.at(-1)
        if (previous !== undefined && timeOf(point) < timeOf(previous))
          throw new RangeError('A live update cannot replace an earlier chart point.')
        entry.data =
          previous !== undefined && timeOf(point) === timeOf(previous)
            ? [...entry.data.slice(0, -1), point]
            : [...entry.data, point]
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
    LineStyle: { Dashed: 2 },
    createSeriesMarkers: (series: { record: { markers: unknown[][] } }, markers: unknown[]) => {
      series.record.markers.push(markers)
      return {
        setMarkers: (next: unknown[]) => {
          series.record.markers.push(next)
        },
      }
    },
    ColorType: { Solid: 'solid' },
    CrosshairMode: { Magnet: 1 },
    createChart: (_container: HTMLElement, options: unknown) => {
      const chart: (typeof recorded.charts)[number] = {
        options: [options],
        rightScale: [],
        removed: false,
        series: [],
        views: [],
      }
      recorded.charts.push(chart)
      return {
        addSeries: (definition: keyof typeof kinds) => kinds[definition](),
        removeSeries: () => undefined,
        priceScale: (id: string) => ({
          applyOptions: (next: unknown) => {
            if (id === 'right') chart.rightScale.push(next)
          },
        }),
        timeScale: () => ({
          fitContent: () => {
            chart.views.push('fit')
          },
          setVisibleLogicalRange: (range: unknown) => {
            chart.views.push(range)
          },
        }),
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
const candle = (index: number) => ({ at: minute(index), open: 1, high: 2, low: 0.5, close: 1.5 })

beforeEach(() => {
  recorded.charts.length = 0
})

describe('chart model', () => {
  it('shows the latest candles when there are more than fit to read, the earlier ones a drag away', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', { ...options, visibleBars: 90 })
    model.setSeries([
      { id: 'price', kind: 'candles', points: Array.from({ length: 200 }, (_, index) => candle(index)) },
    ])

    // The last 90 of 200, with a little room after the newest.
    expect(recorded.charts[0]?.views).toEqual([{ from: 110, to: 201 }])
  })

  it('fills the width with the candles when there are no more than it shows', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', { ...options, visibleBars: 90 })
    model.setSeries([{ id: 'price', kind: 'candles', points: Array.from({ length: 40 }, (_, index) => candle(index)) }])

    expect(recorded.charts[0]?.views).toEqual(['fit'])
  })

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
    expect(series?.data).toEqual([
      { time: minute(0) / 1000, value: 0 },
      { time: minute(1) / 1000, value: 1 },
      { time: minute(2) / 1000, value: 2 },
      { time: minute(3) / 1000, value: 4 },
    ])
    expect(series?.updates).toEqual([
      { time: minute(3) / 1000, value: 3 },
      { time: minute(3) / 1000, value: 4 },
    ])
  })

  it.each(['line', 'area'] as const)('shows an interior revision in a %s with unchanged time bounds', (kind) => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const points = [0, 1, 2].map((index) => ({ at: minute(index), value: index }))
    model.setSeries([{ id: 'score', kind, tone: 'brand', points }])
    model.setSeries([
      {
        id: 'score',
        kind,
        tone: 'brand',
        points: points.map((point, index) => ({ at: point.at, value: index === 1 ? 9 : point.value })),
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data).toEqual([
      { time: minute(0) / 1000, value: 0 },
      { time: minute(1) / 1000, value: 9 },
      { time: minute(2) / 1000, value: 2 },
    ])
  })

  it('shows revised historical candles without moving the reader’s view', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', { ...options, visibleBars: 2 })
    const points = [0, 1, 2].map(candle)
    model.setSeries([{ id: 'price', kind: 'candles', points }])
    const before = [...(recorded.charts[0]?.views ?? [])]
    model.setSeries([
      {
        id: 'price',
        kind: 'candles',
        points: points.map((point, index) => (index === 1 ? Object.assign({}, point, { close: 1.8 }) : point)),
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data[1]).toMatchObject({ time: minute(1) / 1000, close: 1.8 })
    expect(recorded.charts[0]?.views).toEqual(before)
  })

  it('shows a historical volume direction revision even when its amount did not change', () => {
    const style = document.documentElement.style
    style.setProperty('--cg-up', '#11aa44')
    style.setProperty('--cg-down', '#dd3344')
    try {
      const model = createChartModel(document.createElement('div'), 'ink-1', options)
      const points = [0, 1, 2].map((index) => ({ at: minute(index), value: 7, rising: false }))
      model.setSeries([{ id: 'volume', kind: 'volume', points }])
      model.setSeries([
        {
          id: 'volume',
          kind: 'volume',
          points: points.map((point, index) => ({
            at: point.at,
            value: point.value,
            rising: index === 1 || point.rising,
          })),
        },
      ])

      expect(recorded.charts[0]?.series[0]?.data[1]).toEqual({ time: minute(1) / 1000, value: 7, color: '#11aa443d' })
    } finally {
      style.removeProperty('--cg-up')
      style.removeProperty('--cg-down')
    }
  })

  it('does not retain the old last point when a same-length sequence changes its last time', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const points = [0, 1, 2].map((index) => ({ at: minute(index), value: index }))
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points }])
    model.setSeries([
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: [...points.slice(0, 2), { at: minute(3), value: 3 }],
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data).toEqual([
      { time: minute(0) / 1000, value: 0 },
      { time: minute(1) / 1000, value: 1 },
      { time: minute(3) / 1000, value: 3 },
    ])
  })

  it('keeps a correction to the former last point when a new point arrives with it', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const points = [0, 1, 2].map((index) => ({ at: minute(index), value: index }))
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points }])
    model.setSeries([
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: [...points.slice(0, 2), { at: minute(2), value: 9 }, { at: minute(3), value: 3 }],
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data).toEqual([
      { time: minute(0) / 1000, value: 0 },
      { time: minute(1) / 1000, value: 1 },
      { time: minute(2) / 1000, value: 9 },
      { time: minute(3) / 1000, value: 3 },
    ])
  })

  it('does not rewrite an unchanged sequence', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const points = [0, 1, 2].map((index) => ({ at: minute(index), value: index }))
    model.setSeries([{ id: 'score', kind: 'line', tone: 'brand', points }])
    model.setSeries([
      {
        id: 'score',
        kind: 'line',
        tone: 'brand',
        points: points.map((point) => ({ at: point.at, value: point.value })),
      },
    ])

    expect(recorded.charts[0]?.series[0]?.data).toHaveLength(3)
    expect(recorded.charts[0]?.series[0]?.updates).toEqual([])
    expect(recorded.charts[0]?.rightScale).toHaveLength(1)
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
    expect(recorded.charts[0]?.rightScale).toHaveLength(1)
  })

  it('keeps one point per second, the last one given, as the chart requires [A-R7-32→M69]', () => {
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
      { time: minute(0) / 1000, value: 12, color: '#11aa443d' },
      { time: minute(1) / 1000, value: 7, color: '#dd33443d' },
    ])

    style.setProperty('--cg-up', '#2266ff')
    model.applyTheme()
    expect(series?.data[0]).toEqual({ time: minute(0) / 1000, value: 12, color: '#2266ff3d' })
    style.removeProperty('--cg-up')
    style.removeProperty('--cg-down')
  })

  it('creates the chart without the attribution link, which must not sit in a hidden container', () => {
    createChartModel(document.createElement('div'), 'ink-1', options)
    expect(recorded.charts[0]?.options[0]).toMatchObject({ layout: { attributionLogo: false } })
  })

  it('lets the reader drag and zoom only when asked to', () => {
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    expect(recorded.charts[0]?.options.at(-1)).toMatchObject({ handleScale: false, handleScroll: false })
    model.setOptions({ ...options, interactive: true })
    expect(recorded.charts[0]?.options.at(-1)).toMatchObject({ handleScale: true, handleScroll: true })
  })

  it('marks candles and draws price lines in the token colours, redrawing them only when they change', () => {
    const style = document.documentElement.style
    style.setProperty('--cg-up', '#11aa44')
    style.setProperty('--cg-down', '#dd3344')
    style.setProperty('--cg-brand', '#3366ff')
    const model = createChartModel(document.createElement('div'), 'ink-1', options)
    const candles = [0, 1, 2].map((index) => ({ at: minute(index), open: 10, high: 12, low: 9, close: 11 }))
    const spec = {
      id: 'candles',
      kind: 'candles' as const,
      points: candles,
      markers: [
        { at: minute(2), position: 'above' as const, shape: 'arrow-down' as const, tone: 'down' as const, text: '卖' },
        { at: minute(0), position: 'below' as const, shape: 'arrow-up' as const, tone: 'up' as const },
      ],
      lines: [{ price: 11.5, tone: 'brand' as const, title: 'PP', width: 2 as const }],
    }
    model.setSeries([spec])
    const series = recorded.charts[0]?.series[0]
    expect(series?.markers).toEqual([
      [
        { time: minute(0) / 1000, position: 'belowBar', shape: 'arrowUp', color: '#11aa44', text: '' },
        { time: minute(2) / 1000, position: 'aboveBar', shape: 'arrowDown', color: '#dd3344', text: '卖' },
      ],
    ])
    expect(series?.lines.map((line) => line.options)).toEqual([
      { price: 11.5, color: '#3366ff', lineWidth: 2, lineStyle: 2, axisLabelVisible: true, title: 'PP' },
    ])

    model.setSeries([{ ...spec, points: candles }])
    expect(series?.markers).toHaveLength(1)
    expect(series?.lines).toHaveLength(1)

    model.setSeries([{ ...spec, markers: [], lines: [] }])
    expect(series?.markers.at(-1)).toEqual([])
    expect(series?.lines[0]?.removed).toBe(true)

    style.setProperty('--cg-brand', '#aa22ff')
    model.setSeries([spec])
    model.applyTheme()
    expect(series?.lines.at(-1)?.options).toMatchObject({ color: '#aa22ff' })
    for (const name of ['--cg-up', '--cg-down', '--cg-brand']) style.removeProperty(name)
  })
})
