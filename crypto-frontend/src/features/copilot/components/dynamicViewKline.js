import dayjs from 'dayjs'

export const extractKlines = (payload) => {
  if (Array.isArray(payload)) {
    return payload
  }
  return Array.isArray(payload?.klines) ? payload.klines : []
}

const valueOf = (kline, objectKey, arrayIndex, fallback = 0) =>
  Number(kline?.[objectKey] ?? kline?.[arrayIndex] ?? fallback)
const timeOf = (kline) => kline?.openTime ?? kline?.time ?? kline?.[0]

export const buildKlineSummary = (payload) => {
  const list = extractKlines(payload)
  if (!list || list.length === 0) return null

  const first = list[0]
  const last = list[list.length - 1]
  const firstClose = valueOf(first, 'close', 4)
  const lastClose = valueOf(last, 'close', 4)
  const change = firstClose === 0 ? 0 : ((lastClose - firstClose) / firstClose) * 100

  let high = -Infinity
  let low = Infinity
  list.forEach((kline) => {
    const h = valueOf(kline, 'high', 2, -Infinity)
    const l = valueOf(kline, 'low', 3, Infinity)
    if (h > high) high = h
    if (l < low) low = l
  })

  return {
    change,
    high,
    low,
    interval: payload?.interval || '1m'
  }
}

export const buildKlineOption = (payload) => {
  const list = extractKlines(payload)
  const categoryData = []
  const values = []
  const volumes = []

  list.forEach((kline) => {
    const time = timeOf(kline)
    const open = valueOf(kline, 'open', 1)
    const close = valueOf(kline, 'close', 4)
    const low = valueOf(kline, 'low', 3)
    const high = valueOf(kline, 'high', 2)
    const volume = valueOf(kline, 'volume', 5)

    categoryData.push(dayjs(time).format('MM-DD HH:mm'))
    values.push([open, close, low, high])
    volumes.push(volume)
  })

  const midIndex = Math.floor(list.length / 2)
  const triggerTimeLabel = list[midIndex] ? dayjs(timeOf(list[midIndex])).format('MM-DD HH:mm') : ''

  return {
    backgroundColor: 'transparent',
    grid: [
      { left: '8%', right: '4%', height: '65%', top: '5%' },
      { left: '8%', right: '4%', top: '75%', height: '18%' }
    ],
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross', lineStyle: { color: 'rgba(255,255,255,0.15)' } },
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' }
    },
    xAxis: [
      {
        type: 'category',
        data: categoryData,
        boundaryGap: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 10 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: categoryData,
        boundaryGap: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { show: false },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { lineStyle: { color: 'rgba(255,255,255,0.06)' } },
        axisLabel: { color: '#64748b', fontSize: 10 },
        splitLine: { lineStyle: { color: 'rgba(255,255,255,0.04)' } }
      },
      {
        scale: true,
        gridIndex: 1,
        splitNumber: 2,
        axisLabel: { show: false },
        axisLine: { show: false },
        axisTick: { show: false },
        splitLine: { show: false }
      }
    ],
    series: [
      {
        type: 'candlestick',
        data: values,
        itemStyle: {
          color: '#10b981',
          color0: '#ef4444',
          borderColor: '#10b981',
          borderColor0: '#ef4444'
        },
        markLine: triggerTimeLabel
          ? {
              symbol: ['none', 'none'],
              data: [
                {
                  xAxis: triggerTimeLabel,
                  lineStyle: { color: '#a78bfa', type: 'dashed', width: 1.5 },
                  label: {
                    show: true,
                    position: 'end',
                    formatter: '预警点位',
                    color: '#a78bfa',
                    fontSize: 10,
                    backgroundColor: 'rgba(15, 23, 42, 0.85)',
                    padding: [2, 4],
                    borderRadius: 4
                  }
                }
              ]
            }
          : undefined
      },
      {
        name: '成交量',
        type: 'bar',
        xAxisIndex: 1,
        yAxisIndex: 1,
        data: volumes,
        itemStyle: {
          color: (params) => {
            const value = values[params.dataIndex]
            if (value && value[1] >= value[0]) {
              return 'rgba(16, 185, 129, 0.4)'
            }
            return 'rgba(239, 68, 68, 0.4)'
          }
        }
      }
    ]
  }
}
