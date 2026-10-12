/**
 * useWebSocket — Vue 3 composable wrapping the WebSocket service
 * Integrates with Pinia AppStore for global state visibility
 *
 * Usage:
 *   import { useWebSocket } from '@/composables/useWebSocket'
 *   const { connected, connect, disconnect } = useWebSocket()
 */
import { computed, onMounted, onBeforeUnmount } from 'vue'
import { useAppStore } from '@/stores'
import { devWarn } from '@/utils/devLog'
import {
  initWebSocket,
  closeWebSocket,
  onWebSocketEvent,
  offWebSocketEvent,
  getConnectionStatus
} from '@/utils/websocket'

export function useWebSocket(autoConnect = false) {
  const appStore = useAppStore()
  let listenersRegistered = false

  const handleConnect = () => {
    appStore.setWsConnected(true)
    appStore.setWsReconnecting(false)
  }

  const handleDisconnect = () => {
    appStore.setWsConnected(false)
    appStore.setWsReconnecting(true)
  }

  const handleError = () => {
    appStore.setWsReconnecting(true)
  }

  const handleAlert = (alert) => {
    appStore.addAlert(alert)
  }

  const handleNotification = (notification) => {
    appStore.addNotification(notification)
  }

  const handlePriceUpdate = (data) => {
    if (data?.symbol) {
      appStore.updatePrice(data.symbol, data)
    }
  }

  const registerListeners = () => {
    if (listenersRegistered) {
      return
    }
    onWebSocketEvent('connect', handleConnect)
    onWebSocketEvent('disconnect', handleDisconnect)
    onWebSocketEvent('error', handleError)
    onWebSocketEvent('alert', handleAlert)
    onWebSocketEvent('notification', handleNotification)
    onWebSocketEvent('priceUpdate', handlePriceUpdate)
    listenersRegistered = true
  }

  const unregisterListeners = () => {
    if (!listenersRegistered) {
      return
    }
    offWebSocketEvent('connect', handleConnect)
    offWebSocketEvent('disconnect', handleDisconnect)
    offWebSocketEvent('error', handleError)
    offWebSocketEvent('alert', handleAlert)
    offWebSocketEvent('notification', handleNotification)
    offWebSocketEvent('priceUpdate', handlePriceUpdate)
    listenersRegistered = false
  }

  const connected = computed(() => appStore.wsConnected)

  const connect = async () => {
    try {
      appStore.setWsReconnecting(true)
      registerListeners()

      const result = await initWebSocket()
      if (!result) {
        devWarn('[useWebSocket] WebSocket连接失败，回退到HTTP轮询')
        appStore.setWsConnected(false)
        appStore.setWsReconnecting(false)
      }
      return result
    } catch (error) {
      devWarn('[useWebSocket] WebSocket不可用:', error.message)
      appStore.setWsConnected(false)
      appStore.setWsReconnecting(false)
      return false
    }
  }

  const disconnect = () => {
    unregisterListeners()
    closeWebSocket()
    appStore.setWsConnected(false)
    appStore.setWsReconnecting(false)
  }

  onMounted(() => {
    if (autoConnect) {
      connect()
    }
  })

  onBeforeUnmount(() => {
    // 仅在组件级别使用时断开；全局使用不自动断开
    unregisterListeners()
  })

  return {
    connected,
    connect,
    disconnect,
    isConnected: getConnectionStatus
  }
}
