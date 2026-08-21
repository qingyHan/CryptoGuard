import dayjs from 'dayjs'
import { renderMarkdown } from '@/utils/markdown'

export const extractSandboxNarrative = (payload) => payload?.narrative || ''

export const renderSandboxNarrative = (content) => {
  if (!content) return ''
  return renderMarkdown(String(content))
}

export const buildDoubleTrackOption = (payload, colors = {}) => {
  const result = payload || {}
  const timestamps = Array.isArray(result.timestamps) ? result.timestamps : []
  const realPrices = Array.isArray(result.realPrices) ? result.realPrices : []
  const counterfactualPrices = Array.isArray(result.counterfactualPrices)
    ? result.counterfactualPrices
    : []
  const realRsi = Array.isArray(result.realRsi) ? result.realRsi : []
  const counterfactualRsi = Array.isArray(result.counterfactualRsi) ? result.counterfactualRsi : []

  if (timestamps.length === 0) {
    return {
      title: { text: '反事实模拟轨迹为空', textStyle: { color: colors['color-text-secondary'] } }
    }
  }

  const formattedTimestamps = timestamps.map((timestamp) => dayjs(timestamp).format('HH:mm'))
  const targetLabel = result.targetTime ? dayjs(result.targetTime).format('HH:mm') : ''

  return {
    backgroundColor: 'transparent',
    grid: [
      { left: '8%', right: '5%', height: '42%', top: '5%' },
      { left: '8%', right: '5%', top: '55%', height: '35%' }
    ],
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' }
    },
    legend: {
      data: ['真实价格 (Real)', '反事实价格 (Counterfactual)', '真实 RSI', '反事实 RSI'],
      textStyle: { fontSize: 10 },
      top: '0%'
    },
    xAxis: [
      {
        type: 'category',
        data: formattedTimestamps,
        axisLine: { show: true },
        axisLabel: { fontSize: 9 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: formattedTimestamps,
        axisLine: { show: true },
        axisLabel: { fontSize: 9 },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { show: true },
        axisLabel: { fontSize: 9, formatter: '${value}' }
      },
      {
        gridIndex: 1,
        min: 0,
        max: 100,
        axisLine: { show: true },
        axisLabel: { fontSize: 9 }
      }
    ],
    series: [
      {
        name: '真实价格 (Real)',
        type: 'line',
        data: realPrices,
        symbol: 'none',
        lineStyle: { color: colors['color-cognition'], width: 2 },
        markLine: targetLabel
          ? {
              symbol: ['none', 'none'],
              data: [
                {
                  xAxis: targetLabel,
                  lineStyle: { color: colors['color-warning'], type: 'dotted', width: 1.5 },
                  label: {
                    show: true,
                    position: 'end',
                    formatter: '事件剔除点',
                    color: colors['color-warning'],
                    fontSize: 9
                  }
                }
              ]
            }
          : undefined
      },
      {
        name: '反事实价格 (Counterfactual)',
        type: 'line',
        data: counterfactualPrices,
        symbol: 'none',
        lineStyle: { color: colors['color-warning'], width: 1.5, type: 'dashed' }
      },
      {
        name: '真实 RSI',
        type: 'line',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: realRsi,
        symbol: 'none',
        lineStyle: { color: colors['color-cognition'], width: 1.5 },
        markLine: {
          symbol: ['none', 'none'],
          data: [
            {
              yAxis: 70,
              lineStyle: { color: colors['color-down'], type: 'dashed', opacity: 0.4 },
              label: { show: false }
            },
            {
              yAxis: 30,
              lineStyle: { color: colors['color-up'], type: 'dashed', opacity: 0.4 },
              label: { show: false }
            }
          ]
        }
      },
      {
        name: '反事实 RSI',
        type: 'line',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: counterfactualRsi,
        symbol: 'none',
        lineStyle: { color: colors['color-warning'], width: 1.2, type: 'dashed' }
      }
    ]
  }
}
