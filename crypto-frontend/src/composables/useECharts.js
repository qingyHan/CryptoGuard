/**
 * useECharts — 封装 ECharts 实例的创建、销毁与 resize 管理
 * 用法:
 *   const { chartRef, setOption, resize } = useECharts()
 *   onMounted(() => setOption(myOption))
 */
import { ref, onMounted, onBeforeUnmount, shallowRef } from 'vue'
import { init } from 'echarts/core'

export function useECharts(theme = null) {
  const chartRef = ref(null) // template ref
  const chartInstance = shallowRef(null)

  const initChart = () => {
    if (!chartRef.value) return null
    if (chartInstance.value) {
      chartInstance.value.dispose()
    }
    chartInstance.value = init(chartRef.value, theme)
    return chartInstance.value
  }

  const setOption = (option, opts = { notMerge: false }) => {
    if (!chartInstance.value) {
      initChart()
    }
    if (chartInstance.value) {
      chartInstance.value.setOption(option, opts)
    }
  }

  const resize = () => {
    chartInstance.value?.resize()
  }

  const dispose = () => {
    chartInstance.value?.dispose()
    chartInstance.value = null
  }

  const getInstance = () => chartInstance.value

  let resizeObserver = null

  onMounted(() => {
    // 自动监听 resize
    window.addEventListener('resize', resize)
    // 如果支持 ResizeObserver，对容器也监听
    if (chartRef.value && typeof ResizeObserver !== 'undefined') {
      resizeObserver = new ResizeObserver(() => resize())
      resizeObserver.observe(chartRef.value)
    }
  })

  onBeforeUnmount(() => {
    window.removeEventListener('resize', resize)
    if (resizeObserver) {
      resizeObserver.disconnect()
      resizeObserver = null
    }
    dispose()
  })

  return {
    chartRef,
    chartInstance,
    initChart,
    setOption,
    resize,
    dispose,
    getInstance
  }
}
