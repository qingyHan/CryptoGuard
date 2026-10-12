import { parseDateTime } from '@/utils/datetime'

// 历史窗口固定为目标前后各 50 根，随周期变化而非随刷新时间漂移。
export function klineFocusWindow(at, interval) {
  const timestamp = typeof at === 'string' && /^\d+$/.test(at) ? Number(at) : at
  const duration = {
    '1m': 60000,
    '5m': 300000,
    '15m': 900000,
    '1h': 3600000,
    '4h': 14400000,
    '1d': 86400000
  }[interval]
  if (!Number.isSafeInteger(timestamp) || timestamp <= 0 || !duration) return null
  const center = Math.floor(timestamp / duration) * duration
  const start = center - 50 * duration
  const end = center + 50 * duration
  if (start <= 0 || !Number.isFinite(new Date(end).getTime())) return null
  return {
    timestamp,
    duration,
    startTime: new Date(start).toISOString(),
    endTime: new Date(end).toISOString(),
    limit: 101
  }
}

export function focusedCandleIndex(rows, focus) {
  if (!focus) return -1
  return rows.findIndex((row) => {
    const open = parseDateTime(row.openTime)?.getTime()
    return open !== undefined && open <= focus.timestamp && focus.timestamp < open + focus.duration
  })
}
