import { formatMonthDayTime, parseDateTime } from '@/utils/datetime'

export const extractKlines = (payload) => {
  if (Array.isArray(payload)) {
    return payload
  }
  return Array.isArray(payload?.klines) ? payload.klines : []
}

const valueOf = (kline, objectKey, arrayIndex) => {
  const raw = Array.isArray(kline) ? kline[arrayIndex] : kline?.[objectKey]
  if (typeof raw !== 'number' && (typeof raw !== 'string' || !raw.trim())) return null
  const number = Number(raw)
  return Number.isFinite(number) ? number : null
}
const timeOf = (kline) => kline?.open_time ?? kline?.openTime ?? kline?.time ?? kline?.[0]

export const qualifyKlines = (payload) => {
  if (!Array.isArray(payload) && !Array.isArray(payload?.klines)) {
    return { status: 'invalid', rows: [], missingVolumeCount: 0 }
  }
  const rows = []
  let missingVolumeCount = 0
  for (const kline of extractKlines(payload)) {
    const time = parseDateTime(timeOf(kline))?.getTime()
    const open = valueOf(kline, 'open', 1)
    const high = valueOf(kline, 'high', 2)
    const low = valueOf(kline, 'low', 3)
    const close = valueOf(kline, 'close', 4)
    const volume = valueOf(kline, 'volume', 5)
    // 不删除坏行后计算看似完整的窗口，也不以零或当前时间补造证据。
    if (
      !Number.isFinite(time) ||
      time <= 0 ||
      [open, high, low, close].some((value) => value === null || value <= 0) ||
      low > Math.min(open, close) ||
      high < Math.max(open, close) ||
      (volume !== null && volume < 0)
    ) {
      return { status: 'invalid', rows: [], missingVolumeCount: 0 }
    }
    if (volume === null) missingVolumeCount++
    rows.push({ time, open, high, low, close, volume })
  }
  // Java 内部接口按时间倒序查询；只对副本排序，不改写历史证据快照。
  rows.sort((left, right) => left.time - right.time)
  if (rows.some((row, index) => index > 0 && row.time === rows[index - 1].time)) {
    return { status: 'invalid', rows: [], missingVolumeCount: 0 }
  }
  return { status: rows.length ? 'valid' : 'empty', rows, missingVolumeCount }
}

export const buildKlineSummary = (payload) => {
  const { rows: list } = qualifyKlines(payload)
  if (!list || list.length === 0) return null

  const first = list[0]
  const last = list[list.length - 1]
  const firstClose = valueOf(first, 'close', 4)
  const lastClose = valueOf(last, 'close', 4)
  const change = ((lastClose - firstClose) / firstClose) * 100
  if (!Number.isFinite(change)) return null

  let high = -Infinity
  let low = Infinity
  list.forEach((kline) => {
    const h = kline.high
    const l = kline.low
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

export const buildKlineOption = (payload, colors = {}) => {
  const { rows: list } = qualifyKlines(payload)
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

    categoryData.push(formatMonthDayTime(time))
    values.push([open, close, low, high])
    volumes.push(volume)
  })

  return {
    backgroundColor: 'transparent',
    grid: [
      // 价格标签需要固定可读空间；百分比边距在窄停靠栏中会截断整数位。
      { left: 64, right: 12, height: '65%', top: '5%' },
      { left: 64, right: 12, top: '75%', height: '18%' }
    ],
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'cross' }
    },
    xAxis: [
      {
        type: 'category',
        data: categoryData,
        boundaryGap: true,
        axisLine: { show: true },
        axisLabel: { fontSize: 10 },
        splitLine: { show: false }
      },
      {
        type: 'category',
        gridIndex: 1,
        data: categoryData,
        boundaryGap: true,
        axisLine: { show: true },
        axisLabel: { show: false },
        splitLine: { show: false }
      }
    ],
    yAxis: [
      {
        scale: true,
        axisLine: { show: true },
        axisLabel: { fontSize: 10 }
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
          color: colors['color-up'],
          color0: colors['color-down'],
          borderColor: colors['color-up'],
          borderColor0: colors['color-down']
        }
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
              return colors['color-up']
            }
            return colors['color-down']
          },
          opacity: 0.42
        }
      }
    ]
  }
}
