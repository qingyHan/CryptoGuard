/**
 * useSymbols — 封装交易对列表加载与选择逻辑
 * 消除各 View 中重复的 loadUserSymbols() 代码
 */
import { ref, onMounted } from 'vue'
import { getUserSymbolPreferences } from '@/api/userPreference'
import { devWarn } from '@/utils/devLog'

const DEFAULT_SYMBOLS = ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT', 'XRP-USDT', 'ADA-USDT']

export function useSymbols(initialSymbol = 'BTC-USDT', autoLoad = true) {
  const symbols = ref([...DEFAULT_SYMBOLS])
  const selectedSymbol = ref(initialSymbol)
  const loading = ref(false)

  const loadUserSymbols = async () => {
    loading.value = true
    try {
      const res = await getUserSymbolPreferences()
      const selected = Array.isArray(res?.selectedSymbols)
        ? res.selectedSymbols.filter(Boolean)
        : []
      if (selected.length === 0) return
      symbols.value = selected
      if (!symbols.value.includes(selectedSymbol.value)) {
        selectedSymbol.value = symbols.value[0]
      }
    } catch (error) {
      devWarn('加载用户交易对偏好失败，使用默认交易对:', error)
    } finally {
      loading.value = false
    }
  }

  onMounted(() => {
    if (autoLoad) {
      loadUserSymbols()
    }
  })

  return {
    symbols,
    selectedSymbol,
    loading,
    loadUserSymbols
  }
}
