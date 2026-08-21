import { use } from 'echarts/core'
import { CanvasRenderer } from 'echarts/renderers'
import { BarChart, CandlestickChart } from 'echarts/charts'
import {
  AxisPointerComponent,
  DataZoomComponent,
  GridComponent,
  LegendComponent,
  TitleComponent,
  TooltipComponent
} from 'echarts/components'

use([
  CanvasRenderer,
  CandlestickChart,
  BarChart,
  TitleComponent,
  GridComponent,
  TooltipComponent,
  DataZoomComponent,
  AxisPointerComponent,
  LegendComponent
])

export const formatKlinePrice = (price) => {
  if (price === null || price === undefined || Number.isNaN(Number(price))) return '-'
  const numeric = Number(price)
  const digits = numeric >= 10_000 ? 1 : numeric >= 100 ? 2 : numeric >= 1 ? 4 : 6
  return numeric.toLocaleString('en-US', {
    minimumFractionDigits: digits,
    maximumFractionDigits: digits
  })
}

export const formatKlineVolume = (value) => {
  const volume = Number(value || 0)
  if (volume >= 1e9) return `${(volume / 1e9).toFixed(2)} B`
  if (volume >= 1e6) return `${(volume / 1e6).toFixed(2)} M`
  if (volume >= 1e3) return `${(volume / 1e3).toFixed(2)} K`
  return volume.toFixed(4)
}

export const formatKlineTooltip = (params = []) => {
  if (!params.length) return ''
  let result = `<strong>${params[0].axisValue}</strong><br/>`
  for (const param of params) {
    if (param.seriesName === 'K线' && param.data) {
      const [, open, close, low, high] = param.data
      result += `开: $${formatKlinePrice(open)}<br/>`
      result += `收: $${formatKlinePrice(close)}<br/>`
      result += `低: $${formatKlinePrice(low)}<br/>`
      result += `高: $${formatKlinePrice(high)}<br/>`
    } else if (param.seriesName === '成交量') {
      result += `成交量: ${formatKlineVolume(param.data?.value || param.data)} 个<br/>`
    }
  }
  return result
}

const formatVolumeAxis = (value) => {
  if (value >= 1e9) return `${(value / 1e9).toFixed(1)}B`
  if (value >= 1e6) return `${(value / 1e6).toFixed(1)}M`
  if (value >= 1e3) return `${(value / 1e3).toFixed(1)}K`
  return value.toFixed(0)
}

export const createKlineChartOption = (chartColors) => ({
  title: { text: 'K线图', left: 'center' },
  tooltip: {
    trigger: 'axis',
    axisPointer: { type: 'cross' },
    formatter: formatKlineTooltip
  },
  legend: { data: ['K线', '成交量'], top: 30 },
  grid: [
    { left: '10%', right: '8%', top: '12%', height: '48%' },
    { left: '10%', right: '8%', top: '68%', height: '15%' }
  ],
  xAxis: [
    {
      type: 'category',
      data: [],
      scale: true,
      boundaryGap: true,
      axisLine: { onZero: false },
      splitLine: { show: false },
      axisLabel: { show: true, fontSize: 10, interval: 'auto' }
    },
    {
      type: 'category',
      gridIndex: 1,
      data: [],
      scale: true,
      boundaryGap: true,
      axisLine: { onZero: false },
      axisLabel: { show: false },
      splitLine: { show: false }
    }
  ],
  yAxis: [
    { scale: true, splitArea: { show: true } },
    {
      scale: true,
      gridIndex: 1,
      splitNumber: 3,
      name: '',
      nameLocation: 'end',
      nameTextStyle: { fontSize: 12 },
      axisLabel: { show: true, fontSize: 10, formatter: formatVolumeAxis },
      axisLine: { show: true },
      axisTick: { show: true },
      splitLine: { show: true, lineStyle: { type: 'dashed' } }
    }
  ],
  dataZoom: [
    { type: 'inside', xAxisIndex: [0, 1], start: 60, end: 100 },
    {
      show: true,
      xAxisIndex: [0, 1],
      type: 'slider',
      top: '88%',
      height: 20,
      start: 60,
      end: 100
    }
  ],
  series: [
    {
      name: 'K线',
      type: 'candlestick',
      data: [],
      itemStyle: {
        color: chartColors['color-up'],
        color0: chartColors['color-down'],
        borderColor: chartColors['color-up'],
        borderColor0: chartColors['color-down']
      }
    },
    { name: '成交量', type: 'bar', xAxisIndex: 1, yAxisIndex: 1, data: [] }
  ]
})
