<template>
  <span class="animated-number">{{ formattedValue }}</span>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'

const props = defineProps({
  value: {
    type: Number,
    default: 0
  },
  duration: {
    type: Number,
    default: 250
  },
  formatter: {
    type: Function,
    default: (value) => String(value)
  }
})

const displayedValue = ref(0)
let animationFrame = null
let initialized = false

const formattedValue = computed(() => props.formatter(displayedValue.value))

/**
 * 停止仍在执行的数字过渡，避免快速更新时出现旧动画覆盖新值。
 */
const cancelAnimation = () => {
  if (animationFrame !== null && typeof cancelAnimationFrame === 'function') {
    cancelAnimationFrame(animationFrame)
  }
  animationFrame = null
}

/**
 * 动画只服务于仪表盘 KPI 的状态变化；首次渲染和减少动态效果场景直接显示目标值。
 */
const animateTo = (target) => {
  cancelAnimation()

  const normalizedTarget = Number.isFinite(target) ? target : 0
  const reduceMotion = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches === true
  const canAnimate =
    initialized &&
    props.duration > 0 &&
    !reduceMotion &&
    typeof requestAnimationFrame === 'function'

  if (!canAnimate) {
    displayedValue.value = normalizedTarget
    initialized = true
    return
  }

  const startValue = displayedValue.value
  const delta = normalizedTarget - startValue
  let startTime = null

  const step = (timestamp) => {
    startTime ??= timestamp
    const progress = Math.min((timestamp - startTime) / props.duration, 1)
    const easedProgress = 1 - (1 - progress) ** 3
    displayedValue.value = startValue + delta * easedProgress

    if (progress < 1) {
      animationFrame = requestAnimationFrame(step)
      return
    }

    displayedValue.value = normalizedTarget
    animationFrame = null
  }

  animationFrame = requestAnimationFrame(step)
}

watch(() => props.value, animateTo, { immediate: true })

onBeforeUnmount(cancelAnimation)

defineExpose({ displayedValue })
</script>

<style scoped>
.animated-number {
  font-variant-numeric: tabular-nums;
}
</style>
