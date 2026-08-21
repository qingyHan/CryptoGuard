export const extractOrderbookSides = (payload) => ({
  bids: Array.isArray(payload?.bids) ? payload.bids : [],
  asks: Array.isArray(payload?.asks) ? payload.asks : []
})

const priceOf = (level) => Number(level?.[0] ?? 0)
const quantityOf = (level) => Number(level?.[1] ?? 0)

export const buildDepthSummary = (payload) => {
  const { bids, asks } = extractOrderbookSides(payload)
  if (bids.length === 0 || asks.length === 0) return null

  const bestBid = priceOf(bids[0])
  const bestAsk = priceOf(asks[0])
  const midPrice = (bestBid + bestAsk) / 2

  const bidTotal = bids.reduce((sum, level) => sum + quantityOf(level), 0)
  const askTotal = asks.reduce((sum, level) => sum + quantityOf(level), 0)
  const denominator = bidTotal + askTotal
  const imbalance = denominator === 0 ? 0 : (bidTotal - askTotal) / denominator

  return {
    midPrice,
    bidTotal,
    askTotal,
    imbalance
  }
}

export const buildDepthOption = (payload, colors = {}) => {
  const { bids, asks } = extractOrderbookSides(payload)
  const bidLevels = [...bids].sort((a, b) => priceOf(a) - priceOf(b))
  const askLevels = [...asks].sort((a, b) => priceOf(a) - priceOf(b))

  let cumBidVol = 0
  const bidPoints = []
  for (let i = bidLevels.length - 1; i >= 0; i -= 1) {
    cumBidVol += quantityOf(bidLevels[i])
    bidPoints.push([priceOf(bidLevels[i]), cumBidVol])
  }
  bidPoints.reverse()

  let cumAskVol = 0
  const askPoints = []
  for (let i = 0; i < askLevels.length; i += 1) {
    cumAskVol += quantityOf(askLevels[i])
    askPoints.push([priceOf(askLevels[i]), cumAskVol])
  }

  return {
    backgroundColor: 'transparent',
    grid: { left: '8%', right: '5%', top: '10%', bottom: '15%' },
    tooltip: {
      trigger: 'axis',
      axisPointer: { type: 'line' },
      formatter: (params) => {
        let result = ''
        params.forEach((p) => {
          result += `<span style="display:inline-block;margin-right:5px;border-radius:10px;width:9px;height:9px;background-color:${p.color}"></span>`
          result += `${p.seriesName}: 价格 <strong>$${Number(p.value[0]).toFixed(2)}</strong>, 深度总量 <strong>${Number(p.value[1]).toFixed(2)}</strong><br/>`
        })
        return result
      }
    },
    xAxis: {
      type: 'value',
      scale: true,
      axisLabel: { fontSize: 10 }
    },
    yAxis: {
      type: 'value',
      axisLabel: { fontSize: 10 }
    },
    series: [
      {
        name: '买单深度 (Bids)',
        type: 'line',
        data: bidPoints,
        step: 'end',
        symbol: 'none',
        lineStyle: { color: colors['color-up'], width: 2 },
        areaStyle: { color: colors['color-up'], opacity: 0.12 }
      },
      {
        name: '卖单深度 (Asks)',
        type: 'line',
        data: askPoints,
        step: 'start',
        symbol: 'none',
        lineStyle: { color: colors['color-down'], width: 2 },
        areaStyle: { color: colors['color-down'], opacity: 0.12 }
      }
    ]
  }
}
