const DEFAULT_META = {
  name: '量化数据看板',
  tagType: 'info',
  className: 'unknown',
  chartBacked: false
}

export const DYNAMIC_VIEW_REGISTRY = Object.freeze({
  KLINE_TREND: {
    name: 'K线趋势图',
    tagType: 'success',
    className: 'kline-trend',
    chartBacked: true
  },
  ORDERBOOK_AREA: {
    name: '盘口深度图',
    tagType: 'warning',
    className: 'orderbook-area',
    chartBacked: true
  },
  ORDERBOOK_SNAPSHOT: {
    name: '盘口深度图',
    tagType: 'warning',
    className: 'orderbook-snapshot',
    chartBacked: true
  },
  TRADE_BURST: {
    name: '成交大单脉冲',
    tagType: 'danger',
    className: 'trade-burst',
    chartBacked: false
  },
  ONCHAIN_FLOW: {
    name: '巨鲸链上流水',
    tagType: 'info',
    className: 'onchain-flow',
    chartBacked: false
  },
  COUNTERFACTUAL_DOUBLE_TRACK: {
    name: '反事实模拟沙箱',
    tagType: 'primary',
    className: 'counterfactual-double-track',
    chartBacked: true
  },
  SANDBOX_REPLAY: {
    name: '反事实模拟沙箱',
    tagType: 'primary',
    className: 'sandbox-replay',
    chartBacked: true
  }
})

export const normalizeDynamicViewType = (type) => {
  const normalized = String(type || '')
    .trim()
    .toUpperCase()
  return normalized || 'UNKNOWN'
}

const classNameFor = (type) => normalizeDynamicViewType(type).toLowerCase().replaceAll('_', '-')

export const getDynamicViewMeta = (type) => {
  const normalized = normalizeDynamicViewType(type)
  return {
    ...DEFAULT_META,
    className: classNameFor(normalized),
    ...(DYNAMIC_VIEW_REGISTRY[normalized] || {})
  }
}

export const isChartBackedView = (type) => getDynamicViewMeta(type).chartBacked
