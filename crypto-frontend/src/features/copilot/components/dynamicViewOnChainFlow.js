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

const transferAmountLabel = (transfer) => (
  `${Math.round(Number(transfer?.amount || 0)).toLocaleString()} ${transfer?.asset || ''}`.trim()
)

const transferValueUsd = (transfer) => Number(transfer?.valueUsd || transfer?.amountUsd || 0)

const buildSourceNode = (transfer, name) => ({
  name,
  value: transfer.fromAddress,
  symbolSize: 35,
  category: 0,
  itemStyle: { color: '#3b82f6', shadowBlur: 10, shadowColor: 'rgba(59, 130, 246, 0.4)' }
})

const buildTargetNode = (transfer, name) => ({
  name,
  value: transfer.toAddress,
  symbolSize: 35,
  category: 1,
  itemStyle: { color: '#a78bfa', shadowBlur: 10, shadowColor: 'rgba(167, 139, 250, 0.4)' }
})

export const buildOnChainGraphOption = (payload) => {
  const transfers = extractOnChainTransfers(payload)
  if (transfers.length === 0) {
    return { title: { text: '暂无链上转移数据', textStyle: { color: '#64748b' } } }
  }

  const nodeMap = new Map()
  const links = []

  transfers.slice(0, 10).forEach(transfer => {
    const from = formatCompactAddress(transfer.fromAddress)
    const to = formatCompactAddress(transfer.toAddress)
    const amount = transferAmountLabel(transfer)

    if (!nodeMap.has(from)) {
      nodeMap.set(from, buildSourceNode(transfer, from))
    }
    if (!nodeMap.has(to)) {
      nodeMap.set(to, buildTargetNode(transfer, to))
    }

    links.push({
      source: from,
      target: to,
      value: amount,
      lineStyle: { width: Math.min(6, 1 + transferValueUsd(transfer) / 2000000), curveness: 0.15 },
      label: { show: true, formatter: amount, fontSize: 9, color: '#94a3b8' }
    })
  })

  return {
    backgroundColor: 'transparent',
    tooltip: {
      backgroundColor: '#0f172a',
      borderColor: 'rgba(255,255,255,0.1)',
      textStyle: { color: '#f1f5f9' },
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
          color: '#f1f5f9',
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
          color: 'rgba(255,255,255,0.15)'
        }
      }
    ]
  }
}
