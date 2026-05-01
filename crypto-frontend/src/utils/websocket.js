/**
 * WebSocket 连接服务
 * 基于 SockJS 和 STOMP 协议实现与后端的实时通信
 * 
 * @author Qingyang Han
 * @since 1.0.0
 */

const ACCESS_TOKEN_KEY = 'access_token'
const WS_ENDPOINT = import.meta.env.VITE_WS_ENDPOINT || '/ws'
const RECONNECT_DELAY = 3000

// WebSocket 连接状态
let stompClient = null
let isConnected = false

// 订阅回调存储
const subscriptions = new Map()
const callbacks = {
  onConnect: new Set(),
  onDisconnect: new Set(),
  onError: new Set(),
  onAlert: new Set(),
  onArbitrage: new Set(),
  onDqQuarantine: new Set(),
  onDqIncident: new Set(),
  onNotification: new Set(),
  onMarketStats: new Set(),
  onPriceUpdate: new Set()
}

const eventAliases = {
  connect: 'onConnect',
  onConnect: 'onConnect',
  disconnect: 'onDisconnect',
  onDisconnect: 'onDisconnect',
  error: 'onError',
  onError: 'onError',
  alert: 'onAlert',
  onAlert: 'onAlert',
  arbitrage: 'onArbitrage',
  onArbitrage: 'onArbitrage',
  dqQuarantine: 'onDqQuarantine',
  onDqQuarantine: 'onDqQuarantine',
  dqIncident: 'onDqIncident',
  onDqIncident: 'onDqIncident',
  notification: 'onNotification',
  onNotification: 'onNotification',
  marketStats: 'onMarketStats',
  onMarketStats: 'onMarketStats',
  priceUpdate: 'onPriceUpdate',
  onPriceUpdate: 'onPriceUpdate'
}

function normalizeEventName(event) {
  return eventAliases[event] || null
}

function emitEvent(event, payload) {
  const key = normalizeEventName(event)
  if (!key) {
    return
  }
  callbacks[key].forEach((callback) => {
    try {
      callback(payload)
    } catch (error) {
      console.error(`[WebSocket] Callback error for ${key}:`, error)
    }
  })
}

function getAccessToken() {
  try {
    return localStorage.getItem(ACCESS_TOKEN_KEY)
  } catch {
    return null
  }
}

function buildSockJsUrl() {
  const protocol = window.location.protocol === 'https:' ? 'https:' : 'http:'
  const normalizedEndpoint = WS_ENDPOINT.startsWith('/') ? WS_ENDPOINT : `/${WS_ENDPOINT}`
  return `${protocol}//${window.location.host}${normalizedEndpoint}`
}

/**
 * 初始化 WebSocket 连接
 * @returns {Promise<boolean>} 连接是否成功
 */
export async function initWebSocket() {
  return new Promise((resolve) => {
    // 如果已经连接，直接返回
    if (isConnected && stompClient) {
      resolve(true)
      return
    }

    const token = getAccessToken()
    if (!token) {
      console.warn('[WebSocket] Missing access token, skip authenticated socket connection')
      emitEvent('error', new Error('Missing access token'))
      resolve(false)
      return
    }

    let settled = false
    const finish = (value) => {
      if (!settled) {
        settled = true
        resolve(value)
      }
    }

    try {
      // 动态导入 SockJS 和 STOMP (如果已安装)
      // 注意：需要先 npm install sockjs-client @stomp/stompjs
      import('sockjs-client').then((SockJS) => {
        import('@stomp/stompjs').then(({ Client }) => {
          const wsUrl = buildSockJsUrl()
          
          stompClient = new Client({
            webSocketFactory: () => new SockJS.default(wsUrl),
            connectHeaders: {
              Authorization: `Bearer ${token}`
            },
            reconnectDelay: RECONNECT_DELAY,
            connectionTimeout: 10000,
            heartbeatIncoming: 4000,
            heartbeatOutgoing: 4000,
            
            onConnect: () => {
              console.log('[WebSocket] Connected successfully')
              isConnected = true
              
              // 订阅默认主题
              subscribeToTopics()
              
              // 触发连接回调
              emitEvent('connect')
              finish(true)
            },
            
            onDisconnect: () => {
              console.log('[WebSocket] Disconnected')
              isConnected = false
              emitEvent('disconnect')
            },
            
            onStompError: (frame) => {
              console.error('[WebSocket] STOMP error:', frame.headers['message'])
              isConnected = false
              emitEvent('error', frame)
              if (stompClient) {
                stompClient.deactivate()
                stompClient = null
              }
              finish(false)
            },
            
            onWebSocketError: (event) => {
              console.error('[WebSocket] WebSocket error:', event)
              emitEvent('error', event)
              if (!isConnected) {
                if (stompClient) {
                  stompClient.deactivate()
                  stompClient = null
                }
                finish(false)
              }
            },

            onWebSocketClose: () => {
              if (isConnected) {
                isConnected = false
                emitEvent('disconnect')
                return
              }
              if (stompClient) {
                stompClient = null
              }
              finish(false)
            }
          })
          
          stompClient.activate()
        }).catch(() => {
          console.warn('[WebSocket] @stomp/stompjs not installed, using polling fallback')
          finish(false)
        })
      }).catch(() => {
        console.warn('[WebSocket] sockjs-client not installed, using polling fallback')
        finish(false)
      })
    } catch (error) {
      console.error('[WebSocket] Failed to initialize:', error)
      finish(false)
    }
  })
}

/**
 * 订阅默认主题
 */
function subscribeToTopics() {
  if (!stompClient || !isConnected) return
  
  // 订阅预警主题
  const alertSub = stompClient.subscribe('/topic/alerts', (message) => {
    try {
      const alert = JSON.parse(message.body)
      callbacks.onAlert.forEach(cb => cb(alert))
    } catch (e) {
      console.error('[WebSocket] Failed to parse alert message:', e)
    }
  })
  subscriptions.set('alerts', alertSub)

  const arbitrageSub = stompClient.subscribe('/topic/arbitrage', (message) => {
    try {
      const arbitrage = JSON.parse(message.body)
      callbacks.onArbitrage.forEach(cb => cb(arbitrage))
    } catch (e) {
      console.error('[WebSocket] Failed to parse arbitrage message:', e)
    }
  })
  subscriptions.set('arbitrage', arbitrageSub)

  const dqSub = stompClient.subscribe('/topic/dq-quarantine', (message) => {
    try {
      const dqEvent = JSON.parse(message.body)
      callbacks.onDqQuarantine.forEach(cb => cb(dqEvent))
    } catch (e) {
      console.error('[WebSocket] Failed to parse dq quarantine message:', e)
    }
  })
  subscriptions.set('dq-quarantine', dqSub)

  const dqIncidentSub = stompClient.subscribe('/topic/dq-quarantine/incident', (message) => {
    try {
      const incident = JSON.parse(message.body)
      callbacks.onDqIncident.forEach(cb => cb(incident))
    } catch (e) {
      console.error('[WebSocket] Failed to parse dq incident message:', e)
    }
  })
  subscriptions.set('dq-quarantine-incident', dqIncidentSub)

  const notificationSub = stompClient.subscribe('/user/queue/notifications', (message) => {
    try {
      const notification = JSON.parse(message.body)
      callbacks.onNotification.forEach(cb => cb(notification))
    } catch (e) {
      console.error('[WebSocket] Failed to parse user notification:', e)
    }
  })
  subscriptions.set('user-notifications', notificationSub)
  
  // 订阅市场统计主题
  const statsSub = stompClient.subscribe('/topic/market-stats', (message) => {
    try {
      const stats = JSON.parse(message.body)
      callbacks.onMarketStats.forEach(cb => cb(stats))
    } catch (e) {
      console.error('[WebSocket] Failed to parse market stats:', e)
    }
  })
  subscriptions.set('market-stats', statsSub)
  
  // 订阅系统消息
  const systemSub = stompClient.subscribe('/topic/system', (message) => {
    try {
      const systemMsg = JSON.parse(message.body)
      console.log('[WebSocket] System message:', systemMsg)
    } catch (e) {
      console.error('[WebSocket] Failed to parse system message:', e)
    }
  })
  subscriptions.set('system', systemSub)
}

/**
 * 订阅指定交易对的价格更新
 * @param {string} symbol 交易对符号
 * @param {Function} callback 回调函数
 */
export function subscribeToPriceUpdate(symbol, callback) {
  if (!stompClient || !isConnected) {
    console.warn('[WebSocket] Not connected, cannot subscribe to price updates')
    return null
  }
  
  const subId = `price-${symbol}`
  if (subscriptions.has(subId)) {
    return subscriptions.get(subId)
  }
  
  const sub = stompClient.subscribe(`/topic/price/${symbol}`, (message) => {
    try {
      const priceData = JSON.parse(message.body)
      callback(priceData)
    } catch (e) {
      console.error(`[WebSocket] Failed to parse price update for ${symbol}:`, e)
    }
  })
  
  subscriptions.set(subId, sub)
  return sub
}

/**
 * 取消订阅指定交易对的价格更新
 * @param {string} symbol 交易对符号
 */
export function unsubscribeFromPriceUpdate(symbol) {
  const subId = `price-${symbol}`
  const sub = subscriptions.get(subId)
  if (sub) {
    sub.unsubscribe()
    subscriptions.delete(subId)
  }
}

/**
 * 注册事件回调
 * @param {string} event 事件名称: 'connect', 'disconnect', 'error', 'alert', 'marketStats', 'priceUpdate'
 * @param {Function} callback 回调函数
 */
export function onWebSocketEvent(event, callback) {
  const key = normalizeEventName(event)
  if (key && callbacks[key]) {
    callbacks[key].add(callback)
    return () => offWebSocketEvent(event, callback)
  }
  return () => {}
}

/**
 * 移除事件回调
 * @param {string} event 事件名称
 * @param {Function} callback 回调函数
 */
export function offWebSocketEvent(event, callback) {
  const key = normalizeEventName(event)
  if (key && callbacks[key]) {
    callbacks[key].delete(callback)
  }
}

/**
 * 关闭 WebSocket 连接
 */
export function closeWebSocket() {
  if (stompClient) {
    // 取消所有订阅
    subscriptions.forEach(sub => {
      try {
        sub.unsubscribe()
      } catch (e) {
        // ignore
      }
    })
    subscriptions.clear()
    
    // 关闭连接
    stompClient.deactivate()
    stompClient = null
    isConnected = false

    // 清空所有事件回调，防止组件卸载后回调累积
    Object.keys(callbacks).forEach(key => {
      callbacks[key].clear()
    })
  }
}

/**
 * 获取连接状态
 * @returns {boolean} 是否已连接
 */
export function getConnectionStatus() {
  return isConnected
}

/**
 * 发送消息到后端
 * @param {string} destination 目标地址
 * @param {Object} body 消息体
 */
export function sendMessage(destination, body) {
  if (!stompClient || !isConnected) {
    console.warn('[WebSocket] Not connected, cannot send message')
    return false
  }
  
  try {
    stompClient.publish({
      destination: `/app${destination}`,
      body: JSON.stringify(body)
    })
    return true
  } catch (e) {
    console.error('[WebSocket] Failed to send message:', e)
    return false
  }
}

export default {
  init: initWebSocket,
  close: closeWebSocket,
  on: onWebSocketEvent,
  off: offWebSocketEvent,
  send: sendMessage,
  subscribeToPriceUpdate,
  unsubscribeFromPriceUpdate,
  isConnected: getConnectionStatus
}
