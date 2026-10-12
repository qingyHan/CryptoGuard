/**
 * useKlineOverlays — K线信号 / 支撑压力位叠加 composable
 *
 * <p>从已有 API 拉取信号 (`getModelSignals` 走 active-write-path) 和
 * 支撑压力位 (`getSupportResistanceLevels`)，生成 ECharts markPoint/markLine
 * 叠加配置；切换状态与 sessionStorage 双向绑定。</p>
 *
 * <p>选择 sessionStorage 而非 localStorage 是为了避免跨标签页污染，与
 * 1.3 战略规划中 "信号叠加切换状态保留 session 期间" 一致。</p>
 */
import { ref, computed, watch, getCurrentScope, onScopeDispose } from 'vue'
import { getModelSignals, getSupportResistanceLevels } from '@/api/analysis'
import { parseDateTime } from '@/utils/datetime'

const STORAGE_KEY_SIGNALS = 'kline.overlay.signals'
const STORAGE_KEY_LEVELS = 'kline.overlay.levels'
// 拉取信号上限：已是 API 默认 120，对应当前 K线最长展示 100 根，足够覆盖
const SIGNAL_LIMIT = 120
// 级别计算窗口与当前 K 线视窗保持同量级，避免 1m 图只显示近两小时却把 24h 级别线全部画到视窗外。
const resolveLevelsWindowHours = (timeframe) =>
  ({ '1m': 2, '5m': 8, '15m': 24, '1h': 120, '4h': 480, '1d': 720 })[timeframe] || 24

const readToggle = (key, fallback) => {
  if (typeof window === 'undefined' || !window.sessionStorage) return fallback
  try {
    const raw = window.sessionStorage.getItem(key)
    if (raw === null) return fallback
    return raw === 'true'
  } catch {
    return fallback
  }
}

const writeToggle = (key, value) => {
  if (typeof window === 'undefined' || !window.sessionStorage) return
  try {
    window.sessionStorage.setItem(key, value ? 'true' : 'false')
  } catch {
    /* ignore quota / private mode */
  }
}

/**
 * 把 ISO 时间或 K线 openTime 字符串归一为可与 K线 X 轴匹配的 epoch ms。
 */
const toEpochMs = (value) => {
  if (value == null) return null
  if (value instanceof Date) return value.getTime()
  if (typeof value === 'number') return value
  const parsed = parseDateTime(value)
  return parsed ? parsed.getTime() : null
}

const signalTimestamp = (item) =>
  item?.ts ?? item?.signal_ts ?? item?.signalTs ?? item?.timestamp ?? item?.signalTime

/**
 * 给定 K 线 openTime 数组，找到最接近 signalTs 的索引（容错: 同一分钟桶内）。
 * 返回 null 表示不在当前展示窗口。
 */
const matchKlineIndex = (klineOpenTimes, signalTs) => {
  const target = toEpochMs(signalTs)
  if (target == null) return null
  // K线数据按时间正序，二分查找最接近的索引
  let lo = 0
  let hi = klineOpenTimes.length - 1
  while (lo <= hi) {
    const mid = (lo + hi) >>> 1
    const midTs = klineOpenTimes[mid]
    if (midTs === target) return mid
    if (midTs < target) lo = mid + 1
    else hi = mid - 1
  }
  // 最近邻；超出展示窗口的信号忽略，避免画在边界
  const candidates = []
  if (hi >= 0) candidates.push(hi)
  if (lo < klineOpenTimes.length) candidates.push(lo)
  if (candidates.length === 0) return null
  let best = candidates[0]
  let bestDiff = Math.abs(klineOpenTimes[best] - target)
  for (const idx of candidates.slice(1)) {
    const diff = Math.abs(klineOpenTimes[idx] - target)
    if (diff < bestDiff) {
      best = idx
      bestDiff = diff
    }
  }
  // 容差: 5 分钟内才认为在 K 线网格上
  const FIVE_MIN_MS = 5 * 60 * 1000
  if (bestDiff > FIVE_MIN_MS) return null
  return best
}

/**
 * 把 active model signal items 映射为 ECharts markPoint data。
 *
 * <p>BUY → 绿色向上箭头落在 K线 low 位置；SELL → 红色向下箭头落在 K线 high 位置。</p>
 */
const buildMarkPointData = (
  signals,
  klineOpenTimes,
  candlestickData,
  klineCategoryLabels,
  colors
) => {
  if (!Array.isArray(signals) || signals.length === 0) return []
  if (!Array.isArray(klineOpenTimes) || klineOpenTimes.length === 0) return []
  const points = []
  for (const item of signals) {
    const signal = String(item?.signal || '').toUpperCase()
    if (signal !== 'BUY' && signal !== 'SELL') continue
    const idx = matchKlineIndex(klineOpenTimes, signalTimestamp(item))
    if (idx == null) continue
    const candle = candlestickData[idx]
    if (!Array.isArray(candle)) continue
    const [, , low, high] = candle
    const isBuy = signal === 'BUY'
    points.push({
      // ECharts 在 candlestick 的 markPoint 内通过 coord 定位 [xCategory, yValue]
      coord: [klineCategoryLabels[idx], isBuy ? low : high],
      value: signal,
      symbol: isBuy ? 'arrow' : 'pin',
      symbolRotate: isBuy ? 0 : 180,
      symbolSize: 18,
      itemStyle: {
        color: isBuy ? colors['color-up'] : colors['color-down'],
        borderColor: colors['color-bg-elevated'],
        borderWidth: 1
      },
      label: {
        show: true,
        position: isBuy ? 'bottom' : 'top',
        fontSize: 10,
        color: isBuy ? colors['color-up'] : colors['color-down'],
        fontWeight: 600,
        formatter: signal
      },
      // tooltip 字段
      _signalMeta: {
        ts: signalTimestamp(item),
        modelName: item?.model_name || item?.modelName,
        score: item?.score,
        gateStatus: item?.gate_status || item?.gateStatus
      }
    })
  }
  // API 按最新时间倒序返回；图上按 K 线时间正序排列，摘要才能代表最近一条。
  return points.sort((a, b) => {
    const left = klineOpenTimes[klineCategoryLabels.indexOf(a.coord?.[0])] ?? 0
    const right = klineOpenTimes[klineCategoryLabels.indexOf(b.coord?.[0])] ?? 0
    return left - right
  })
}

/**
 * 构造支撑压力位水平线数据。
 */
const buildMarkLineData = (levels, colors) => {
  if (!levels || typeof levels !== 'object') return []
  const lines = []
  const safeNum = (v) => {
    const n = Number(v)
    return Number.isFinite(n) && n > 0 ? n : null
  }
  const r1 = safeNum(levels.resistance ?? levels.resistance1)
  const r2 = safeNum(levels.resistance2)
  const s1 = safeNum(levels.support ?? levels.support1)
  const s2 = safeNum(levels.support2)
  const pp = safeNum(levels.pivotPoint ?? levels.pivot)

  const pushLine = (yValue, label, color, width = 1) => {
    if (yValue == null) return
    lines.push({
      yAxis: yValue,
      lineStyle: {
        color,
        width,
        type: 'dashed'
      },
      label: {
        formatter: label,
        position: 'insideEndTop',
        color,
        fontSize: 10,
        fontWeight: 500
      }
    })
  }
  pushLine(r2, `R2 ${r2}`, colors['color-down'])
  pushLine(r1, `R1 ${r1}`, colors['color-warning'], 1.5)
  pushLine(pp, `PP ${pp}`, colors['color-cognition'], 1.5)
  pushLine(s1, `S1 ${s1}`, colors['color-up'], 1.5)
  pushLine(s2, `S2 ${s2}`, colors['color-success-hover'])
  return lines
}

/**
 * 主 composable。
 *
 * @param {Object} options
 * @param {import('vue').Ref<string>} options.symbol — 当前交易对
 * @param {import('vue').Ref<string>} options.timeframe — 当前 K 线周期
 * @param {() => { times: string[], openTimes: number[], candlesticks: number[][] }} options.getKlineSnapshot
 *   返回当前 K 线的 X 轴标签、开盘时间 epoch、candlestick 数据
 * @param {() => Object} options.getChartColors
 *   返回当前主题的已解析颜色；canvas 不能直接使用 CSS var
 * @param {(option: Object) => void} options.applyOverlays
 *   把构造出的 markPoint/markLine 注入到目标 chartOption
 */
export function useKlineOverlays({
  symbol,
  timeframe,
  getKlineSnapshot,
  getChartColors = () => ({}),
  applyOverlays
}) {
  const showSignals = ref(readToggle(STORAGE_KEY_SIGNALS, true))
  const showLevels = ref(readToggle(STORAGE_KEY_LEVELS, true))
  const signals = ref([])
  const levels = ref(null)
  const overlayLoading = ref(false)

  const signalCount = computed(() => {
    const snapshot = getKlineSnapshot && getKlineSnapshot()
    if (!snapshot?.openTimes?.length) return 0
    return signals.value.reduce((count, item) => {
      const signal = String(item?.signal || '').toUpperCase()
      if (signal !== 'BUY' && signal !== 'SELL') return count
      return matchKlineIndex(snapshot.openTimes, signalTimestamp(item)) == null ? count : count + 1
    }, 0)
  })
  const hasLevels = computed(() => {
    const value = levels.value
    if (!value || typeof value !== 'object') return false
    return [
      value.support,
      value.support1,
      value.support2,
      value.resistance,
      value.resistance1,
      value.resistance2,
      value.pivotPoint,
      value.pivot
    ].some((item) => Number.isFinite(Number(item)) && Number(item) > 0)
  })

  watch(
    showSignals,
    (next) => {
      writeToggle(STORAGE_KEY_SIGNALS, next)
      applyAndForward()
    },
    { flush: 'sync' }
  )
  watch(
    showLevels,
    (next) => {
      writeToggle(STORAGE_KEY_LEVELS, next)
      applyAndForward()
    },
    { flush: 'sync' }
  )

  /**
   * 拉取当前 symbol 的最新信号 + 支撑压力位。
   * 不强制依赖 K 线本身的加载完成，因为 applyOverlays 会在每次 K 线刷新时再注入。
   */
  let overlayRequestSequence = 0
  let disposed = false
  if (getCurrentScope()) {
    onScopeDispose(() => {
      disposed = true
      overlayRequestSequence++
    })
  }

  const fetchOverlays = async () => {
    if (disposed || !symbol.value) return
    const requestSequence = ++overlayRequestSequence
    const requestedSymbol = symbol.value
    const requestedTimeframe = timeframe.value || '1m'
    const levelsWindowHours = resolveLevelsWindowHours(requestedTimeframe)
    overlayLoading.value = true
    try {
      const [signalRes, levelRes] = await Promise.allSettled([
        // 不传 model 走 active-write-path（gate 选中信号）
        getModelSignals(requestedSymbol, '', SIGNAL_LIMIT, requestedTimeframe),
        getSupportResistanceLevels(requestedSymbol, levelsWindowHours)
      ])
      if (
        requestSequence !== overlayRequestSequence ||
        symbol.value !== requestedSymbol ||
        (timeframe.value || '1m') !== requestedTimeframe
      ) {
        return
      }
      if (signalRes.status === 'fulfilled') {
        const items = signalRes.value?.items || signalRes.value?.data?.items || []
        signals.value = Array.isArray(items) ? items : []
      } else {
        signals.value = []
      }
      if (levelRes.status === 'fulfilled') {
        // analysis API 既可能裸返回 data，也可能 wrap 一层 { data }
        levels.value = levelRes.value?.data || levelRes.value || null
      } else {
        levels.value = null
      }
    } finally {
      if (requestSequence === overlayRequestSequence) {
        overlayLoading.value = false
        applyAndForward()
      }
    }
  }

  /**
   * 把 overlay 注入当前 chartOption — 由调用方在 K 线刷新后或切换显示开关时调用。
   */
  const applyAndForward = () => {
    const snapshot = getKlineSnapshot && getKlineSnapshot()
    if (!snapshot || !Array.isArray(snapshot.openTimes) || snapshot.openTimes.length === 0) {
      // 没有 K 线就清空 overlay；防止箭头悬空
      applyOverlays &&
        applyOverlays({
          markPoint: { data: [] },
          markLine: { data: [] }
        })
      return
    }
    const colors = getChartColors()
    const markPointData = showSignals.value
      ? buildMarkPointData(
          signals.value,
          snapshot.openTimes,
          snapshot.candlesticks,
          snapshot.times,
          colors
        )
      : []
    const markLineData = showLevels.value ? buildMarkLineData(levels.value, colors) : []
    applyOverlays &&
      applyOverlays({
        markPoint: {
          data: markPointData,
          // candlestick markPoint 默认 tooltip 没法读取自定义字段，这里把
          // _signalMeta 提到 label.formatter 触发 hover 时可看到模型名/score
          tooltip:
            markPointData.length > 0
              ? {
                  formatter: (params) => {
                    const meta = params?.data?._signalMeta || {}
                    const model = meta.modelName || '—'
                    const score = meta.score == null ? '—' : Number(meta.score).toFixed(3)
                    const gate = meta.gateStatus || '—'
                    return `${params.value || ''} 信号<br/>模型: ${model}<br/>评分: ${score}<br/>Gate: ${gate}`
                  }
                }
              : undefined
        },
        markLine: {
          symbol: ['none', 'none'],
          silent: true,
          data: markLineData
        }
      })
  }

  return {
    showSignals,
    showLevels,
    signalCount,
    hasLevels,
    overlayLoading,
    fetchOverlays,
    applyAndForward
  }
}
