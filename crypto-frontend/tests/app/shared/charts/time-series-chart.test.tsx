import { render, screen } from '@testing-library/react'
import { act } from 'react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import type { ChartSeries } from '@/shared/charts/chart-model'

/** What the stand-in Lightweight Charts was asked to do. */
const recorded = vi.hoisted(() => ({
  containers: [] as HTMLElement[],
  data: [] as unknown[][],
  removed: 0,
}))

/** A stand-in for Lightweight Charts, enough for the chart model to draw one line. */
const library = {
  LineSeries: 'Line',
  AreaSeries: 'Area',
  CandlestickSeries: 'Candlestick',
  ColorType: { Solid: 'solid' },
  CrosshairMode: { Magnet: 1 },
  createChart: (container: HTMLElement) => {
    recorded.containers.push(container)
    return {
      addSeries: () => ({
        setData: (data: unknown[]) => {
          recorded.data.push(data)
        },
        update: () => undefined,
        applyOptions: () => undefined,
      }),
      removeSeries: () => undefined,
      priceScale: () => ({ applyOptions: () => undefined }),
      timeScale: () => ({ fitContent: () => undefined }),
      applyOptions: () => undefined,
      remove: () => {
        recorded.removed += 1
      },
    }
  },
}

/**
 * The chart engine is a chunk of its own; the library it is built on stands in for that chunk, and the
 * test decides when (and whether) it arrives.
 */
function engineGate(): { arrive: () => Promise<void>; fail: () => Promise<void> } {
  const settle: { resolve?: (module: typeof library) => void; reject?: (reason: Error) => void } = {}
  const pending = new Promise<typeof library>((onResolve, onReject) => {
    settle.resolve = onResolve
    settle.reject = onReject
  })
  vi.doMock('lightweight-charts', () => pending)
  return {
    arrive: async () => {
      await act(async () => {
        settle.resolve?.(library)
        await pending
      })
      // The chart module finishes evaluating after its dependency; the chart's own import resolves first.
      await act(async () => {
        await import('@/shared/charts/chart-model')
      })
    },
    fail: async () => {
      await act(async () => {
        settle.reject?.(new Error('chunk failed'))
        await pending.catch(() => undefined)
      })
      await act(async () => {
        await import('@/shared/charts/chart-model').catch(() => undefined)
      })
    },
  }
}

const SERIES: readonly ChartSeries[] = [{ id: 'price', kind: 'line', tone: 'brand', points: [{ at: 1_000, value: 1 }] }]

async function renderChart(fill = false): Promise<ReturnType<typeof render>> {
  const { TimeSeriesChart } = await import('@/shared/charts/TimeSeriesChart')
  return render(
    <TimeSeriesChart
      label="价格走势"
      summary="BTC 最近 2 小时"
      series={SERIES}
      height={240}
      fill={fill}
      valueFormat={String}
    />,
  )
}

describe('TimeSeriesChart', () => {
  beforeEach(() => {
    vi.resetModules()
    recorded.containers.length = 0
    recorded.data.length = 0
    recorded.removed = 0
  })

  it('shows its frame, name and summary before the chart engine has loaded', async () => {
    const gate = engineGate()
    const { container } = await renderChart()

    expect(screen.getByRole('figure', { name: '价格走势' })).toHaveTextContent('BTC 最近 2 小时')
    expect(container.querySelector('[aria-hidden="true"]')).toHaveStyle({ height: '240px' })
    expect(recorded.containers).toHaveLength(0)
    await gate.arrive()
    expect(recorded.containers).toHaveLength(1)
  })

  it('grows with its box when asked to fill, keeping its height as the least', async () => {
    engineGate()
    const { container } = await renderChart(true)
    const frame = container.querySelector('[aria-hidden="true"]')
    expect(frame).toHaveStyle({ minHeight: '240px' })
    expect(frame).toHaveClass('flex-1')
    expect(screen.getByRole('figure', { name: '价格走势' })).toHaveClass('flex-1')
  })

  it('draws the series in the frame once the engine arrives, and removes the chart on unmount', async () => {
    const gate = engineGate()
    const { container, unmount } = await renderChart()
    await gate.arrive()

    expect(recorded.containers).toHaveLength(1)
    expect(recorded.containers[0]).toBe(container.querySelector('[aria-hidden="true"]'))
    expect(recorded.data).toEqual([[{ time: 1, value: 1 }]])
    unmount()
    expect(recorded.removed).toBe(1)
  })

  it('says the chart could not load when its engine fails to arrive', async () => {
    const gate = engineGate()
    await renderChart()
    await gate.fail()

    expect(screen.getByText('图表未能加载，刷新页面可重试。')).toBeInTheDocument()
    expect(screen.getByRole('figure', { name: '价格走势' })).toHaveTextContent('BTC 最近 2 小时')
  })

  it('creates nothing when it is gone before the engine arrives', async () => {
    const gate = engineGate()
    const { unmount } = await renderChart()
    unmount()
    await gate.arrive()

    expect(recorded.containers).toHaveLength(0)
  })
})
