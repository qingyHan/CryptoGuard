export function useAlertPresentation() {
  const getAlertTypeName = (type) => {
    const types = {
      PRICE_SPIKE: '价格暴涨',
      PRICE_DROP: '价格暴跌',
      VOLUME_ANOMALY: '交易量异常',
      WHALE_TRADE: '巨鲸交易',
      ARBITRAGE_OPPORTUNITY: '价差套利'
    }
    return types[type] || type
  }

  const getAlertTypeTag = (type) => {
    const tags = {
      PRICE_SPIKE: 'danger',
      PRICE_DROP: 'warning',
      VOLUME_ANOMALY: 'success',
      WHALE_TRADE: 'info',
      ARBITRAGE_OPPORTUNITY: ''
    }
    return tags[type] || ''
  }

  const getSeverityName = (severity) => {
    const names = {
      CRITICAL: '严重',
      HIGH: '高',
      MEDIUM: '中',
      LOW: '低'
    }
    return names[severity] || severity
  }

  const getSeverityType = (severity) => {
    const types = {
      CRITICAL: 'danger',
      HIGH: 'warning',
      MEDIUM: 'info',
      LOW: 'success'
    }
    return types[severity] || ''
  }

  const getLifecycleName = (status) => {
    const names = {
      OPEN: '待处理',
      ACKED: '已确认',
      RESOLVED: '已解除'
    }
    return names[status] || status || '待处理'
  }

  const getLifecycleTag = (status) => {
    const tags = {
      OPEN: 'danger',
      ACKED: 'warning',
      RESOLVED: 'success'
    }
    return tags[status] || 'danger'
  }

  const formatPrice = (price) => {
    if (!price) return '0.00'
    return Number(price).toLocaleString('en-US', {
      minimumFractionDigits: 2,
      maximumFractionDigits: 2
    })
  }

  const formatLargeNumber = (num) => {
    if (!num && num !== 0) return '-'
    const n = Number(num)
    if (n >= 1e9) return (n / 1e9).toFixed(2) + 'B'
    if (n >= 1e6) return (n / 1e6).toFixed(2) + 'M'
    if (n >= 1e3) return (n / 1e3).toFixed(1) + 'K'
    return n.toLocaleString('en-US', { maximumFractionDigits: 2 })
  }

  const formatTime = (time) => {
    if (!time) return '-'
    return new Date(time).toLocaleString('zh-CN', {
      year: 'numeric',
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit',
      second: '2-digit'
    })
  }

  // [C-09 修复] v-html 渲染前先做 HTML escape，防止后端透传字符串形成 XSS
  const escapeHtml = (raw) => {
    return String(raw)
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;')
  }

  const formatExplanation = (text) => {
    if (!text) return ''
    // 先 escape 任何用户/后端可控内容，再做受控的样式替换。
    // 注意：替换后的 【】 已是 escape 后的安全文本，不会触发新的注入面。
    const safe = escapeHtml(text)
    return safe
      .replace(/【(.+?)】/g, '<strong class="explanation-heading">【$1】</strong>')
      .replace(/\n/g, '<br/>')
  }

  return {
    getAlertTypeName,
    getAlertTypeTag,
    getSeverityName,
    getSeverityType,
    getSeverityTagType: getSeverityType,
    getLifecycleName,
    getLifecycleTag,
    formatPrice,
    formatLargeNumber,
    formatTime,
    formatExplanation
  }
}
