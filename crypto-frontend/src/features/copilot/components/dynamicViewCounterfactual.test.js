import { describe, expect, it } from 'vitest'
import {
  buildDoubleTrackOption,
  extractSandboxNarrative,
  renderSandboxNarrative
} from './dynamicViewCounterfactual'

describe('dynamic view counterfactual helpers', () => {
  const colors = {
    'color-text-secondary': 'theme-secondary',
    'color-cognition': 'theme-cognition',
    'color-warning': 'theme-warning',
    'color-up': 'theme-up',
    'color-down': 'theme-down'
  }
  const payload = {
    narrative: '### 反事实解释\n\n- **冲击**：移除 `event-1`\n\n**结论**维持观望',
    timestamps: ['2026-06-18T00:00:00', '2026-06-18T00:01:00'],
    targetTime: '2026-06-18T00:01:00',
    realPrices: [100, 110],
    counterfactualPrices: [100, 104],
    realRsi: [72, 75],
    counterfactualRsi: [55, 58]
  }

  it('extracts and renders the sandbox narrative markdown-lite format', () => {
    expect(extractSandboxNarrative(payload)).toBe(payload.narrative)
    expect(extractSandboxNarrative(null)).toBe('')

    const html = renderSandboxNarrative(payload.narrative)
    expect(html).toContain('反事实解释')
    expect(html).toContain('<strong>冲击</strong>：移除 <code>event-1</code>')
    expect(html).toContain('<strong>结论</strong>维持观望')
    expect(renderSandboxNarrative('')).toBe('')
  })

  it('sanitizes executable HTML from the sandbox narrative', () => {
    const html = renderSandboxNarrative(
      '### 解释\n\n<img src=x onerror="window.__xss = true"><script>alert(1)</script>'
    )

    expect(html).toContain('解释')
    expect(html).toContain('&lt;img')
    expect(html).not.toContain('<script')
    expect(html).not.toContain('<img')
  })

  it('builds an empty-state chart option when trajectory timestamps are unavailable', () => {
    expect(buildDoubleTrackOption(null, colors)).toEqual({
      title: { text: '反事实模拟轨迹为空', textStyle: { color: 'theme-secondary' } }
    })
  })

  it('builds price and RSI double-track chart series with the target marker', () => {
    const option = buildDoubleTrackOption(payload, colors)

    expect(option.backgroundColor).toBe('transparent')
    expect(option.legend.data).toEqual([
      '真实价格 (Real)',
      '反事实价格 (Counterfactual)',
      '真实 RSI',
      '反事实 RSI'
    ])
    expect(option.xAxis[0].data).toEqual(['00:00', '00:01'])
    expect(option.xAxis[1].data).toEqual(['00:00', '00:01'])
    expect(option.series[0]).toMatchObject({
      name: '真实价格 (Real)',
      type: 'line',
      data: [100, 110],
      lineStyle: { color: 'theme-cognition', width: 2 }
    })
    expect(option.series[0].markLine.data[0]).toMatchObject({
      xAxis: '00:01',
      label: { formatter: '事件剔除点' }
    })
    expect(option.series[1]).toMatchObject({
      name: '反事实价格 (Counterfactual)',
      data: [100, 104],
      lineStyle: { color: 'theme-warning', width: 1.5, type: 'dashed' }
    })
    expect(option.series[2]).toMatchObject({
      name: '真实 RSI',
      xAxisIndex: 1,
      yAxisIndex: 1,
      data: [72, 75]
    })
    expect(option.series[2].markLine.data.map((item) => item.yAxis)).toEqual([70, 30])
    expect(option.series[3]).toMatchObject({
      name: '反事实 RSI',
      data: [55, 58],
      lineStyle: { color: 'theme-warning', width: 1.2, type: 'dashed' }
    })
  })
})
