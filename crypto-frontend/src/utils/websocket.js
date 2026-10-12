/**
 * WebSocket 连接服务
 * 基于 SockJS 和 STOMP 协议实现与后端的实时通信
 */

// accessToken 不再从 localStorage 读取，统一通过 request.js 的内存 getter 获取
import { getAccessToken as getAccessTokenFromAuth, ensureAccessToken } from './request'
import { devLog, devWarn, devError } from './devLog'

const WS_ENDPOINT = import.meta.env.VITE_WS_ENDPOINT || '/ws'
// @stomp/stompjs 的 reconnectDelay 是固定值；后端宕机时会形成 3s 高频重连风暴。
// 我们这里只能配它支持的常数；指数回退在外层用 attempt 计数做（onWebSocketClose 时 backoff）。
const RECONNECT_DELAY = 3000
const RECONNECT_MAX_DELAY = 30_000
let reconnectAttempt = 0
function nextBackoffDelay() {
  const base = Math.min(RECONNECT_MAX_DELAY, RECONNECT_DELAY * Math.pow(2, reconnectAttempt))
  const jitter = base * 0.3 * Math.random()
  return base + jitter
}

// WebSocket 连接状态
let stompClient = null
let isConnected = false
let initPromise = null
let lifecycleEpoch = 0

// connect/disconnect 改为 ref-count，避免任一 Workspace 卸载触发 closeWebSocket()
// 清空全员 callbacks 造成串货。只有当 connectRefCount 归零时才真正断开。
let connectRefCount = 0

// 订阅回调存储
const subscriptions = new Map()
// 一个交易对可被多个工作区同时消费；回调与 broker 订阅句柄分离，避免互相退订。
const priceSubscriptions = new Map()
const callbacks = {
  onConnect: new Set(),
  onDisconnect: new Set(),
  onError: new Set(),
  onAlert: new Set(),
  onAlertBrief: new Set(),
  onArbitrage: new Set(),
  onDqQuarantine: new Set(),
  onDqIncident: new Set(),
  onNotification: new Set(),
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
  alertBrief: 'onAlertBrief',
  onAlertBrief: 'onAlertBrief',
  arbitrage: 'onArbitrage',
  onArbitrage: 'onArbitrage',
  dqQuarantine: 'onDqQuarantine',
  onDqQuarantine: 'onDqQuarantine',
  dqIncident: 'onDqIncident',
  onDqIncident: 'onDqIncident',
  notification: 'onNotification',
  onNotification: 'onNotification',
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
      devError(`[WebSocket] Callback error for ${key}:`, error)
    }
  })
}

function getAccessToken() {
  try {
    return getAccessTokenFromAuth()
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
  // 引用计数 ++，复用既有连接
  connectRefCount = Math.max(0, connectRefCount) + 1

  // 已连接：直接复用，无需重建
  if (isConnected && stompClient) {
    return true
  }

  // Only one connection attempt may own the shared client.  Other workspaces
  // join the same promise instead of creating parallel SockJS/STOMP clients.
  if (initPromise) {
    return initPromise
  }

  const epoch = lifecycleEpoch
  const promise = connectWebSocket(epoch)
  initPromise = promise
  try {
    return await promise
  } finally {
    if (initPromise === promise) {
      initPromise = null
    }
  }
}

async function connectWebSocket(epoch) {
  // accessToken 是内存态：刷新页面后要等 refresh 往返才会被填充。
  // 旧实现用同步 getAccessToken()，在 token 尚未就绪时立刻 resolve(false) 降级到
  // HTTP 轮询——表现为"刷新页面后实时通道总是降级、需要再刷一次才恢复"。这里先
  // await ensureAccessToken() 完成静默续签（命中内存直接返回，否则通过 HttpOnly Cookie
  // 续签一次），再判断是否真的缺凭据，从根上消除这个竞态。
  try {
    await ensureAccessToken()
  } catch (e) {
    devWarn('[WebSocket] ensureAccessToken failed:', e && e.message)
  }

  return new Promise((resolve) => {
    if (epoch !== lifecycleEpoch || connectRefCount === 0) {
      resolve(false)
      return
    }
    const token = getAccessToken()
    if (!token) {
      devWarn('[WebSocket] Missing access token, skip authenticated socket connection')
      emitEvent('error', new Error('Missing access token'))
      resolve(false)
      return
    }

    let settled = false
    const finish = (value) => {
      if (!settled) {
        settled = true
        clearTimeout(safetyTimer)
        resolve(value)
      }
    }

    // 外层兜底超时：即使 import / activate 卡死，也保证 Promise 必定 settle
    const safetyTimer = setTimeout(() => {
      if (!settled) {
        devWarn('[WebSocket] init safety timeout fired')
        finish(false)
      }
    }, 15000)

    // Promise.all 并行加载 SockJS + STOMP，避免嵌套 then 任一悬挂导致外层永不 settle
    Promise.all([import('sockjs-client'), import('@stomp/stompjs')])
      .then(([SockJS, { Client }]) => {
        if (epoch !== lifecycleEpoch || connectRefCount === 0) {
          finish(false)
          return
        }
        const wsUrl = buildSockJsUrl()
        stompClient = new Client({
          webSocketFactory: () => new SockJS.default(wsUrl),
          connectHeaders: { Authorization: `Bearer ${token}` },
          // 用动态 backoff 替代固定 reconnectDelay；连接成功时 attempt 清零
          reconnectDelay: nextBackoffDelay(),
          connectionTimeout: 10000,
          heartbeatIncoming: 4000,
          heartbeatOutgoing: 4000,

          onConnect: () => {
            isConnected = true
            reconnectAttempt = 0
            subscribeToTopics()
            emitEvent('connect')
            finish(true)
          },
          onDisconnect: () => {
            isConnected = false
            emitEvent('disconnect')
          },
          onStompError: (frame) => {
            devError('[WebSocket] STOMP error:', frame.headers && frame.headers['message'])
            isConnected = false
            emitEvent('error', frame)
            if (stompClient) {
              stompClient.deactivate()
              stompClient = null
            }
            finish(false)
          },
          onWebSocketError: (event) => {
            devError('[WebSocket] WebSocket error:', event)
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
            clearSubscriptions()
            // 每次关闭累加 attempt，放大下一次重连延迟
            reconnectAttempt = Math.min(8, reconnectAttempt + 1)
            if (isConnected) {
              isConnected = false
              // @stomp/stompjs 调度自动重连时只读取 client.reconnectDelay 这个字段，
              // 不会重新调用我们传入的 nextBackoffDelay()。旧实现里它在构造时被求值一次后就固定了，
              // 所谓"指数回退"从未生效。这里把新的退避延迟显式写回 client，回退才真正起作用。
              if (stompClient) {
                stompClient.reconnectDelay = nextBackoffDelay()
              }
              emitEvent('disconnect')
              return
            }
            stompClient = null
            finish(false)
          }
        })
        stompClient.activate()
      })
      .catch((err) => {
        devWarn('[WebSocket] dynamic import failed, polling fallback:', err && err.message)
        finish(false)
      })
  })
}

/**
 * 订阅默认主题
 */
// 拆分为"核心主题（连接即订阅）"+"feature 主题（按需懒订阅）"。
// 核心：alerts + 个人 notifications + system —— 任何已登录用户都需要。
// 按需：arbitrage / dq-quarantine / dq-incident —— 仅相关 Workspace 打开时订阅。
const FEATURE_TOPIC_DESCRIPTORS = {
  arbitrage: {
    destination: (tenantId) =>
      tenantId === null ? '/topic/arbitrage' : `/topic/tenant/${tenantId}/arbitrage`,
    callbackKey: 'onArbitrage',
    parseLabel: 'arbitrage'
  },
  'dq-quarantine': {
    destination: '/topic/dq-quarantine',
    callbackKey: 'onDqQuarantine',
    parseLabel: 'dq quarantine'
  },
  'dq-quarantine-incident': {
    destination: '/topic/dq-quarantine/incident',
    callbackKey: 'onDqIncident',
    parseLabel: 'dq incident'
  }
}

const featureRefCount = new Map()

function resolveFeatureDestination(descriptor) {
  return typeof descriptor.destination === 'function'
    ? descriptor.destination(getTenantId())
    : descriptor.destination
}

function safeSubscribe(key, destination, parseLabel, dispatchKey) {
  if (subscriptions.has(key)) return
  const sub = stompClient.subscribe(destination, (message) => {
    try {
      const payload = JSON.parse(message.body)
      callbacks[dispatchKey].forEach((cb) => cb(payload))
    } catch (e) {
      devError(`[WebSocket] Failed to parse ${parseLabel} message:`, e)
    }
  })
  subscriptions.set(key, sub)
}

function getProfileId(field) {
  try {
    const profile = JSON.parse(localStorage.getItem('user_profile') || 'null')
    const id = Number(profile?.[field])
    return Number.isSafeInteger(id) && id > 0 ? id : null
  } catch {
    return null
  }
}

function getTenantId() {
  return getProfileId('tenantId')
}

function clearSubscriptions() {
  subscriptions.forEach((sub) => {
    try {
      sub.unsubscribe()
    } catch (_) {
      // The broker may already have discarded the subscription after a close.
    }
  })
  subscriptions.clear()
  priceSubscriptions.forEach((entry) => {
    entry.subscription = null
  })
}

function subscribePriceEntry(symbol, entry) {
  if (!stompClient || !isConnected || entry.subscription) return
  entry.subscription = stompClient.subscribe(`/topic/price/${symbol}`, (message) => {
    try {
      const priceData = JSON.parse(message.body)
      emitEvent('priceUpdate', { ...priceData, symbol })
      entry.callbacks.forEach((callback) => {
        try {
          callback(priceData)
        } catch (error) {
          devError(`[WebSocket] Price subscriber failed for ${symbol}:`, error)
        }
      })
    } catch (e) {
      devError(`[WebSocket] Failed to parse price update for ${symbol}:`, e)
    }
  })
}

function resubscribePriceUpdates() {
  priceSubscriptions.forEach((entry, symbol) => subscribePriceEntry(symbol, entry))
}

function subscribeToTopics() {
  if (!stompClient || !isConnected) return

  // ── 核心主题（始终订阅）─────────────────────────────────────────
  safeSubscribe('alerts', '/topic/alerts', 'alert', 'onAlert')
  const tenantId = getTenantId()
  if (tenantId !== null) {
    safeSubscribe('tenant-alerts', `/topic/tenant/${tenantId}/alerts`, 'tenant alert', 'onAlert')
  }
  safeSubscribe('alert-brief', '/topic/alert-brief', 'alert brief', 'onAlertBrief')
  if (tenantId !== null) {
    safeSubscribe(
      'tenant-alert-brief',
      `/topic/tenant/${tenantId}/alert-brief`,
      'tenant alert brief',
      'onAlertBrief'
    )
    const userId = getProfileId('userId')
    if (userId !== null) {
      const prefix = `/topic/tenant/${tenantId}/user/${userId}`
      safeSubscribe('private-alerts', `${prefix}/alerts`, 'private alert', 'onAlert')
      safeSubscribe(
        'private-alert-brief',
        `${prefix}/alert-brief`,
        'private alert brief',
        'onAlertBrief'
      )
    }
  }

  const notificationSub = stompClient.subscribe('/user/queue/notifications', (message) => {
    try {
      const notification = JSON.parse(message.body)
      callbacks.onNotification.forEach((cb) => cb(notification))
    } catch (e) {
      devError('[WebSocket] Failed to parse user notification:', e)
    }
  })
  subscriptions.set('user-notifications', notificationSub)

  const systemSub = stompClient.subscribe('/topic/system', (message) => {
    try {
      const systemMsg = JSON.parse(message.body)
      if (import.meta.env.DEV) {
        devLog('[WebSocket] System message:', systemMsg)
      }
    } catch (e) {
      devError('[WebSocket] Failed to parse system message:', e)
    }
  })
  subscriptions.set('system', systemSub)

  // ── 重连场景：之前 ref-count > 0 的 feature 自动重新订阅 ─────
  for (const [name, count] of featureRefCount.entries()) {
    if (count > 0) {
      const desc = FEATURE_TOPIC_DESCRIPTORS[name]
      if (desc) {
        safeSubscribe(name, resolveFeatureDestination(desc), desc.parseLabel, desc.callbackKey)
      }
    }
  }
  resubscribePriceUpdates()
}

/**
 * 按 feature 懒订阅，引用计数 +1。Workspace 卸载时务必 release。
 * @param {keyof typeof FEATURE_TOPIC_DESCRIPTORS} feature
 */
export function subscribeFeatureTopic(feature) {
  const desc = FEATURE_TOPIC_DESCRIPTORS[feature]
  if (!desc) return
  const next = (featureRefCount.get(feature) || 0) + 1
  featureRefCount.set(feature, next)
  if (stompClient && isConnected) {
    safeSubscribe(feature, resolveFeatureDestination(desc), desc.parseLabel, desc.callbackKey)
  }
}

/** 与 subscribeFeatureTopic 配对调用；归零时真正退订。 */
export function releaseFeatureTopic(feature) {
  const desc = FEATURE_TOPIC_DESCRIPTORS[feature]
  if (!desc) return
  const next = Math.max(0, (featureRefCount.get(feature) || 0) - 1)
  featureRefCount.set(feature, next)
  if (next === 0) {
    const sub = subscriptions.get(feature)
    if (sub) {
      try {
        sub.unsubscribe()
      } catch (_) {
        /* ignore */
      }
      subscriptions.delete(feature)
    }
  }
}

/**
 * 订阅指定交易对的价格更新
 * @param {string} symbol 交易对符号
 * @param {Function} callback 回调函数
 */
export function subscribeToPriceUpdate(symbol, callback) {
  if (!stompClient || !isConnected) {
    devWarn('[WebSocket] Not connected, cannot subscribe to price updates')
    return null
  }
  if (typeof callback !== 'function') return null
  let entry = priceSubscriptions.get(symbol)
  if (!entry) {
    entry = { subscription: null, callbacks: new Set() }
    priceSubscriptions.set(symbol, entry)
  }
  entry.callbacks.add(callback)
  subscribePriceEntry(symbol, entry)
  let active = true
  return {
    unsubscribe: () => {
      if (!active) return
      active = false
      const current = priceSubscriptions.get(symbol)
      if (!current) return
      current.callbacks.delete(callback)
      if (current.callbacks.size === 0) {
        try {
          current.subscription?.unsubscribe()
        } catch (_) {
          // broker 可能已在断线时回收句柄
        }
        priceSubscriptions.delete(symbol)
      }
    }
  }
}

/**
 * 取消订阅指定交易对的价格更新
 * @param {string} symbol 交易对符号
 */
export function unsubscribeFromPriceUpdate(symbol, callback) {
  const entry = priceSubscriptions.get(symbol)
  if (!entry) return
  if (typeof callback === 'function') {
    entry.callbacks.delete(callback)
  } else {
    entry.callbacks.clear()
  }
  if (entry.callbacks.size === 0) {
    try {
      entry.subscription?.unsubscribe()
    } catch (_) {
      // broker 可能已在断线时回收句柄
    }
    priceSubscriptions.delete(symbol)
  }
}

/**
 * 注册事件回调
 * @param {string} event 事件名称: 'connect', 'disconnect', 'error', 'alert', 'priceUpdate'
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
 * 引用计数 --；只有归零时才真正断开并清空 callbacks，
 * 解决"任一 Workspace 卸载致全员哑火"的回归。
 * 强制断开请用 forceCloseWebSocket()。
 */
export function closeWebSocket() {
  connectRefCount = Math.max(0, connectRefCount - 1)
  if (connectRefCount > 0) {
    return
  }
  forceCloseWebSocket()
}

export function forceCloseWebSocket() {
  connectRefCount = 0
  lifecycleEpoch += 1
  clearSubscriptions()

  if (stompClient) {
    stompClient.deactivate()
  }
  stompClient = null
  isConnected = false
  priceSubscriptions.clear()
  featureRefCount.clear()
  Object.keys(callbacks).forEach((key) => {
    callbacks[key].clear()
  })
}

/**
 * 获取连接状态
 * @returns {boolean} 是否已连接
 */
export function getConnectionStatus() {
  return isConnected
}

export default {
  init: initWebSocket,
  close: closeWebSocket,
  on: onWebSocketEvent,
  off: offWebSocketEvent,
  subscribeToPriceUpdate,
  unsubscribeFromPriceUpdate,
  subscribeFeatureTopic,
  releaseFeatureTopic,
  isConnected: getConnectionStatus
}
