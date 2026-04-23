const pad2 = (num) => String(num).padStart(2, '0')

const isFiniteNumber = (value) => Number.isFinite(Number(value))

const parseNaiveUtcString = (value) => {
  const normalized = value.includes(' ') ? value.replace(' ', 'T') : value
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d{1,9})?)?$/.test(normalized)) {
    return null
  }
  const date = new Date(`${normalized}Z`)
  return Number.isNaN(date.getTime()) ? null : date
}

export const parseDateTime = (value) => {
  if (value === null || value === undefined || value === '') {
    return null
  }
  if (value instanceof Date) {
    return Number.isNaN(value.getTime()) ? null : value
  }

  if (Array.isArray(value)) {
    const year = Number(value[0] ?? 0)
    const month = Number(value[1] ?? 1)
    const day = Number(value[2] ?? 1)
    const hour = Number(value[3] ?? 0)
    const minute = Number(value[4] ?? 0)
    const second = Number(value[5] ?? 0)
    const nanos = Number(value[6] ?? 0)
    if (!Number.isInteger(year) || year < 1970) {
      return null
    }
    const milliseconds = Math.floor(nanos / 1_000_000)
    const date = new Date(Date.UTC(
      year,
      Math.max(0, month - 1),
      Math.max(1, day),
      hour,
      minute,
      second,
      milliseconds
    ))
    return Number.isNaN(date.getTime()) ? null : date
  }

  if (typeof value === 'number' && Number.isFinite(value)) {
    const ms = value > 1e12 ? value : value > 1e9 ? value * 1000 : value
    const date = new Date(ms)
    return Number.isNaN(date.getTime()) ? null : date
  }

  if (typeof value === 'string') {
    const trimmed = value.trim()
    if (!trimmed) {
      return null
    }
    if (/^\d{10,17}$/.test(trimmed) && isFiniteNumber(trimmed)) {
      const numeric = Number(trimmed)
      return parseDateTime(numeric)
    }
    const naiveUtc = parseNaiveUtcString(trimmed)
    if (naiveUtc) {
      return naiveUtc
    }
    const date = new Date(trimmed)
    return Number.isNaN(date.getTime()) ? null : date
  }

  return null
}

export const formatDateTime = (value, options = {}) => {
  const {
    fallback = '-',
    showDate = true,
    showSeconds = true
  } = options

  const date = parseDateTime(value)
  if (!date) {
    return fallback
  }

  const hhmm = `${pad2(date.getHours())}:${pad2(date.getMinutes())}`
  const timePart = showSeconds ? `${hhmm}:${pad2(date.getSeconds())}` : hhmm
  if (!showDate) {
    return timePart
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${timePart}`
}

export const formatTimeOnly = (value, options = {}) =>
  formatDateTime(value, { ...options, showDate: false, showSeconds: options.showSeconds ?? true })

export const formatMonthDayTime = (value, options = {}) => {
  const { fallback = '-', showSeconds = false } = options
  const date = parseDateTime(value)
  if (!date) {
    return fallback
  }
  const hhmm = `${pad2(date.getHours())}:${pad2(date.getMinutes())}`
  const timePart = showSeconds ? `${hhmm}:${pad2(date.getSeconds())}` : hhmm
  return `${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${timePart}`
}
