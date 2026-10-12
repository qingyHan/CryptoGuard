import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const sockJsUrls = []
const createdClients = []
const subscriptionHandles = []

const MockSockJS = vi.fn(function (url) {
  this.url = url
  sockJsUrls.push(url)
})

class MockClient {
  constructor(config) {
    this.config = config
    this.publish = vi.fn()
    this.deactivate = vi.fn(() => Promise.resolve())
    this.subscribe = vi.fn((destination, callback) => {
      const handle = {
        destination,
        callback,
        unsubscribe: vi.fn()
      }
      subscriptionHandles.push(handle)
      return handle
    })
    createdClients.push(this)
  }

  activate() {
    this.config.webSocketFactory?.()
    this.config.onConnect?.()
  }
}

vi.mock('@stomp/stompjs', () => ({
  Client: MockClient
}))

vi.mock('sockjs-client', () => ({
  default: MockSockJS
}))

vi.mock('./devLog', () => ({
  devError: vi.fn(),
  devLog: vi.fn(),
  devWarn: vi.fn()
}))

vi.mock('@/api/auth', () => ({
  refreshToken: vi.fn().mockRejectedValue(new Error('refresh unavailable'))
}))

// 模块状态由 forceCloseWebSocket/clearAuthTokens 显式复位。不要在每个用例中
// resetModules 后重新转换整棵 axios/STOMP 依赖图，这在 Windows 上既慢也掩盖隔离缺陷。
const websocket = await import('./websocket')
const request = await import('./request')

// happy-dom 20.x 中 localStorage 通过 Proxy 暴露方法，在 vi.resetModules 后
// 这些方法的 this 绑定失效（typeof clear === 'function' 但 invoke 时抛 TypeError）。
// 这里直接替换为内存 Map mock，绕过 Proxy 行为差异。
function installMemoryStorage() {
  const store = new Map()
  const mock = {
    getItem: (k) => (store.has(k) ? store.get(k) : null),
    setItem: (k, v) => {
      store.set(k, String(v))
    },
    removeItem: (k) => {
      store.delete(k)
    },
    clear: () => {
      store.clear()
    },
    key: (i) => Array.from(store.keys())[i] ?? null,
    get length() {
      return store.size
    }
  }
  vi.stubGlobal('localStorage', mock)
  return mock
}

describe('websocket utility', () => {
  beforeEach(() => {
    installMemoryStorage()
    request.clearAuthTokens()
    websocket.forceCloseWebSocket()
    sockJsUrls.length = 0
    createdClients.length = 0
    subscriptionHandles.length = 0
    MockSockJS.mockClear()
  })

  afterEach(() => {
    websocket.forceCloseWebSocket()
    request.clearAuthTokens()
    vi.unstubAllGlobals()
  })

  it('should fallback immediately when access token is missing', async () => {
    // 认证刷新失败由桩模拟，单元测试不向本机端口发送真实请求。
    const onError = vi.fn()
    websocket.onWebSocketEvent('error', onError)

    const connected = await websocket.initWebSocket()

    expect(connected).toBe(false)
    expect(createdClients).toHaveLength(0)
    expect(onError).toHaveBeenCalledTimes(1)
    expect(websocket.getConnectionStatus()).toBe(false)
  })

  it('should connect with JWT header on the correct websocket endpoint', async () => {
    // token 改为内存持有，必须通过 request.js setAuthTokens 注入
    request.setAuthTokens('jwt-token', null)

    const onConnect = vi.fn()
    const onLegacyConnect = vi.fn()
    const onAlert = vi.fn()
    const onAlertBrief = vi.fn()
    const onArbitrage = vi.fn()
    const onDqQuarantine = vi.fn()
    const onNotification = vi.fn()
    websocket.onWebSocketEvent('connect', onConnect)
    websocket.onWebSocketEvent('onConnect', onLegacyConnect)
    websocket.onWebSocketEvent('alert', onAlert)
    websocket.onWebSocketEvent('alertBrief', onAlertBrief)
    websocket.onWebSocketEvent('arbitrage', onArbitrage)
    websocket.onWebSocketEvent('dqQuarantine', onDqQuarantine)
    websocket.onWebSocketEvent('notification', onNotification)

    const connected = await websocket.initWebSocket()

    expect(connected).toBe(true)
    expect(createdClients).toHaveLength(1)
    expect(createdClients[0].config.connectHeaders.Authorization).toBe('Bearer jwt-token')
    expect(sockJsUrls).toEqual([`${window.location.protocol}//${window.location.host}/ws`])
    // 现行实现：核心主题 alerts + alert-brief + user-notifications + system 始终订阅；
    // arbitrage/dq-quarantine/dq-incident 改为 subscribeFeatureTopic 懒订阅
    expect(createdClients[0].subscribe).toHaveBeenCalledWith('/topic/alerts', expect.any(Function))
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/alert-brief',
      expect.any(Function)
    )
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/user/queue/notifications',
      expect.any(Function)
    )
    expect(createdClients[0].subscribe).toHaveBeenCalledWith('/topic/system', expect.any(Function))
    expect(onConnect).toHaveBeenCalledTimes(1)
    expect(onLegacyConnect).toHaveBeenCalledTimes(1)
    expect(websocket.getConnectionStatus()).toBe(true)

    // 核心主题数据可投递
    const alertSubscription = subscriptionHandles.find(
      (item) => item.destination === '/topic/alerts'
    )
    alertSubscription.callback({ body: JSON.stringify({ id: 1, symbol: 'BTC-USDT' }) })
    expect(onAlert).toHaveBeenCalledWith({ id: 1, symbol: 'BTC-USDT' })

    const alertBriefSubscription = subscriptionHandles.find(
      (item) => item.destination === '/topic/alert-brief'
    )
    alertBriefSubscription.callback({ body: JSON.stringify({ alertId: 'a-1', summary: 'brief' }) })
    expect(onAlertBrief).toHaveBeenCalledWith({ alertId: 'a-1', summary: 'brief' })

    const notificationSubscription = subscriptionHandles.find(
      (item) => item.destination === '/user/queue/notifications'
    )
    notificationSubscription.callback({
      body: JSON.stringify({ type: 'ALERT', symbol: 'BTC-USDT' })
    })
    expect(onNotification).toHaveBeenCalledWith({ type: 'ALERT', symbol: 'BTC-USDT' })

    // 验证按需订阅链路：调用 subscribeFeatureTopic('arbitrage') 后才会建立 /topic/arbitrage
    websocket.subscribeFeatureTopic('arbitrage')
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/arbitrage',
      expect.any(Function)
    )
    const arbitrageSubscription = subscriptionHandles.find(
      (item) => item.destination === '/topic/arbitrage'
    )
    arbitrageSubscription.callback({
      body: JSON.stringify({ symbol: 'BTC-USDT', spreadPct: 0.42 })
    })
    expect(onArbitrage).toHaveBeenCalledWith({ symbol: 'BTC-USDT', spreadPct: 0.42 })

    websocket.subscribeFeatureTopic('dq-quarantine')
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/dq-quarantine',
      expect.any(Function)
    )
    const dqSubscription = subscriptionHandles.find(
      (item) => item.destination === '/topic/dq-quarantine'
    )
    dqSubscription.callback({
      body: JSON.stringify({ stdSymbol: 'BTC-USDT', reasonCode: 'LOW_DQ_SCORE' })
    })
    expect(onDqQuarantine).toHaveBeenCalledWith({
      stdSymbol: 'BTC-USDT',
      reasonCode: 'LOW_DQ_SCORE'
    })
  })

  it('should cleanup subscriptions and reset connection state when closed', async () => {
    request.setAuthTokens('jwt-token', null)

    await websocket.initWebSocket()
    websocket.closeWebSocket()

    expect(createdClients).toHaveLength(1)
    expect(createdClients[0].deactivate).toHaveBeenCalledTimes(1)
    expect(subscriptionHandles.every((item) => item.unsubscribe.mock.calls.length === 1)).toBe(true)
    expect(websocket.getConnectionStatus()).toBe(false)
  })

  it('should subscribe tenant-scoped alert topics when the profile has a tenant', async () => {
    request.setAuthTokens('jwt-token', null)
    localStorage.setItem('user_profile', JSON.stringify({ tenantId: 7, userId: 23 }))

    await websocket.initWebSocket()

    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/tenant/7/alerts',
      expect.any(Function)
    )
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/tenant/7/alert-brief',
      expect.any(Function)
    )
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/tenant/7/user/23/alerts',
      expect.any(Function)
    )
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/tenant/7/user/23/alert-brief',
      expect.any(Function)
    )

    websocket.subscribeFeatureTopic('arbitrage')
    expect(createdClients[0].subscribe).toHaveBeenCalledWith(
      '/topic/tenant/7/arbitrage',
      expect.any(Function)
    )
  })
})
