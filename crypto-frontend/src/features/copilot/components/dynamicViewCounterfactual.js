import dayjs from 'dayjs'

export const extractSandboxNarrative = (payload) => payload?.narrative || ''

export const renderSandboxNarrative = (content) => {
  if (!content) return ''

  return content
    .replace(/### (.*)/g, '<h4 class="cf-narrative-title">$1</h4>')
    .replace(/\n\n/g, '<br/>')
    .replace(/- \*\*(.*?)\*\*：/g, '<li><strong>$1</strong>: ')
    .replace(/`([^`]+)`/g, '<code class="cf-code font-mono">$1</code>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong class="text-glow">$1</strong>')
}

export const buildDoubleTrackOption = (payload) => {
  const result = payload || {}
  const timestamps = Array.isArray(result.timestamps) ? result.timestamps : []
  const realPrices = Array.isArray(result.realPrices) ? result.realPrices : []
  const counterfactualPrices = Array.isArray(result.counterfactualPrices)
    ? result.counterfactualPrices
    : []
  const realRsi = Array.isArray(result.realRsi) ? result.realRsi : []
  const counterfactualRsi = Array.isArray(result.counterfactualRsi) ? result.counterfactualRsi : []

  if (timestamps.length === 0) {
    return { title: { text: '反事实模拟轨迹为空', textStyle: { color: '#64748b' } } }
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
      axisPointer: { type: 'cross', lineStyle: { color: 'rgba(255,255,255,0.1)' } },
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' }
    },
    legend: {
      data: ['真实价格 (Real)', '反事实价格 (Counterfactual)', '真实 RSI', '反事实 RSI'],
      textStyle: { color: '#94a3b8', fontSize: 10 },
      top: '0%'
    },
    xAxis: [
      {
        type: 'category',
        data: formattedTimestamps,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: formattedTimestamps,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9, formatter: '${value}' },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      },
      {
        gridIndex: 1,
        min: 0,
        max: 100,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 9 },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      }
    ],
    series: [
      {
        name: '真实价格 (Real)',
        type: 'line',
        data: realPrices,
        symbol: 'none',
        lineStyle: { color: '#8b5cf6', width: 2 },
        markLine: targetLabel
          ? {
              symbol: ['none', 'none'],
              data: [
                {
                  xAxis: targetLabel,
                  lineStyle: { color: '#eab308', type: 'dotted', width: 1.5 },
                  label: {
                    show: true,
                    position: 'end',
                    formatter: '事件剔除点',
                    color: '#eab308',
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
        lineStyle: { color: '#f59e0b', width: 1.5, type: 'dashed' }
      },
      {
        name: '真实 RSI',
        type: 'line',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: realRsi,
        symbol: 'none',
        lineStyle: { color: '#8b5cf6', width: 1.5 },
        markLine: {
          symbol: ['none', 'none'],
          data: [
            {
              yAxis: 70,
              lineStyle: { color: 'rgba(239, 68, 68, 0.4)', type: 'dashed' },
              label: { show: false }
            },
            {
              yAxis: 30,
              lineStyle: { color: 'rgba(16, 185, 129, 0.4)', type: 'dashed' },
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
        lineStyle: { color: '#f59e0b', width: 1.2, type: 'dashed' }
      }
    ]
  }
}
