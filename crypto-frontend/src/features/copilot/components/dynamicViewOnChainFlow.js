export const extractOnChainTransfers = (payload) => {
  if (Array.isArray(payload)) {
    return payload
  }
  return Array.isArray(payload?.transfers) ? payload.transfers : []
}

export const formatCompactAddress = (address) => {
  if (!address) return '-'
  const value = String(address)
  if (value.length <= 10) return value
  return `${value.substring(0, 6)}...${value.substring(value.length - 4)}`
}

const transferAmountLabel = (transfer) =>
  `${Math.round(Number(transfer?.amount || 0)).toLocaleString()} ${transfer?.asset || ''}`.trim()

const transferValueUsd = (transfer) => Number(transfer?.valueUsd || transfer?.amountUsd || 0)

const buildSourceNode = (transfer, name, colors) => ({
  name,
  value: transfer.fromAddress,
  symbolSize: 35,
  category: 0,
  itemStyle: { color: colors['color-brand-500'] }
})

const buildTargetNode = (transfer, name, colors) => ({
  name,
  value: transfer.toAddress,
  symbolSize: 35,
  category: 1,
  itemStyle: { color: colors['color-cognition'] }
})

export const buildOnChainGraphOption = (payload, colors = {}) => {
  const transfers = extractOnChainTransfers(payload)
  if (transfers.length === 0) {
    return {
      title: { text: '暂无链上转移数据', textStyle: { color: colors['color-text-secondary'] } }
    }
  }

  const nodeMap = new Map()
  const links = []

  transfers.slice(0, 10).forEach((transfer) => {
    const from = formatCompactAddress(transfer.fromAddress)
    const to = formatCompactAddress(transfer.toAddress)
    const amount = transferAmountLabel(transfer)

    if (!nodeMap.has(from)) {
      nodeMap.set(from, buildSourceNode(transfer, from, colors))
    }
    if (!nodeMap.has(to)) {
      nodeMap.set(to, buildTargetNode(transfer, to, colors))
    }

    links.push({
      source: from,
      target: to,
      value: amount,
      lineStyle: { width: Math.min(6, 1 + transferValueUsd(transfer) / 2000000), curveness: 0.15 },
      label: {
        show: true,
        formatter: amount,
        fontSize: 9,
        color: colors['color-text-tertiary']
      }
    })
  })

  return {
    backgroundColor: 'transparent',
    tooltip: {
      formatter: (params) => {
        if (params.dataType === 'edge') {
          return `大额资金转移: <strong>${params.value}</strong>`
        }
        return `钱包地址: <strong>${params.data.value}</strong>`
      }
    },
    series: [
      {
        type: 'graph',
        layout: 'force',
        data: Array.from(nodeMap.values()),
        links,
        roam: true,
        draggable: true,
        label: {
          show: true,
          position: 'bottom',
          color: colors['color-text-primary'],
          fontSize: 10
        },
        force: {
          repulsion: 150,
          edgeLength: 120,
          gravity: 0.05
        },
        edgeSymbol: ['circle', 'arrow'],
        edgeSymbolSize: [4, 8],
        lineStyle: {
          color: colors['color-border-strong']
        }
      }
    ]
  }
}
