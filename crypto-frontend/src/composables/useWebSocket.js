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
import {
  initWebSocket,
  closeWebSocket,
  onWebSocketEvent,
  getConnectionStatus
} from '@/utils/websocket'

export function useWebSocket(autoConnect = false) {
  const appStore = useAppStore()

  const connected = computed(() => appStore.wsConnected)

  const connect = async () => {
    try {
      appStore.setWsReconnecting(true)

      // 注册回调：将WS事件同步到Pinia
      onWebSocketEvent('onConnect', () => {
        appStore.setWsConnected(true)
      })
      onWebSocketEvent('onDisconnect', () => {
        appStore.setWsConnected(false)
      })
      onWebSocketEvent('onAlert', (alert) => {
        appStore.addAlert(alert)
      })
      onWebSocketEvent('onPriceUpdate', (data) => {
        if (data?.symbol) {
          appStore.updatePrice(data.symbol, data)
        }
      })

      const result = await initWebSocket()
      if (!result) {
        console.warn('[useWebSocket] WebSocket连接失败，回退到HTTP轮询')
      }
      return result
    } catch (error) {
      console.warn('[useWebSocket] WebSocket不可用:', error.message)
      appStore.setWsReconnecting(false)
      return false
    }
  }

  const disconnect = () => {
    closeWebSocket()
    appStore.setWsConnected(false)
  }

  onMounted(() => {
    if (autoConnect) {
      connect()
    }
  })

  onBeforeUnmount(() => {
    // 仅在组件级别使用时断开；全局使用不自动断开
  })

  return {
    connected,
    connect,
    disconnect,
    isConnected: getConnectionStatus
  }
}
