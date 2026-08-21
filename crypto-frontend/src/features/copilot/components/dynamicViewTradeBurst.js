export const extractTrades = (payload) => {
  if (Array.isArray(payload)) {
    return payload
  }
  return Array.isArray(payload?.trades) ? payload.trades : []
}

const tradeTimeMs = (trade) => new Date(trade?.eventTime || trade?.time || trade?.T || 0).getTime()
const tradeNotional = (trade) => Number(trade?.price || 0) * Number(trade?.qty || 0)
const isSellTrade = (trade) => Boolean(trade?.maker || trade?.m)

export const sortTradesByTimeDesc = (payload) => {
  const list = extractTrades(payload)
  return [...list].sort((a, b) => tradeTimeMs(b) - tradeTimeMs(a))
}

export const buildTradeSummary = (payload) => {
  let buyVolume = 0
  let sellVolume = 0

  extractTrades(payload).forEach((trade) => {
    const volume = tradeNotional(trade)
    if (isSellTrade(trade)) {
      sellVolume += volume
    } else {
      buyVolume += volume
    }
  })

  const total = buyVolume + sellVolume
  const buyPct = total > 0 ? (buyVolume / total) * 100 : 50
  const sellPct = total > 0 ? (sellVolume / total) * 100 : 50

  return {
    buyVolume,
    sellVolume,
    buyPct,
    sellPct
  }
}

export const buildTradeRatioOption = (summary, colors = {}) => ({
  backgroundColor: 'transparent',
  tooltip: { trigger: 'item' },
  series: [
    {
      name: '主动成交构成',
      type: 'pie',
      radius: ['55%', '80%'],
      avoidLabelOverlap: false,
      label: { show: false },
      emphasis: { label: { show: false } },
      labelLine: { show: false },
      data: [
        {
          value: summary?.buyVolume || 0,
          name: 'BUY 主动买入',
          itemStyle: { color: colors['color-up'] }
        },
        {
          value: summary?.sellVolume || 0,
          name: 'SELL 主动卖出',
          itemStyle: { color: colors['color-down'] }
        }
      ]
    }
  ]
})
