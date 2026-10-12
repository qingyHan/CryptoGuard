<template>
  <el-select
    :model-value="modelValue"
    :size="size"
    :style="{ width: width }"
    :placeholder="placeholder"
    :clearable="clearable"
    :filterable="filterable"
    :aria-label="ariaLabel"
    @update:model-value="$emit('update:modelValue', $event)"
    @change="$emit('change', $event)"
  >
    <el-option
      v-for="opt in prependOptions"
      :key="opt.value"
      :label="opt.label"
      :value="opt.value"
    />
    <el-option v-for="s in symbolOptions" :key="s" :label="formatLabel(s)" :value="s" />
  </el-select>
</template>

<script setup>
import { ref, onMounted, computed } from 'vue'
import { getUserSymbolPreferences } from '@/api/userPreference'
import { devWarn } from '@/utils/devLog'
import { createDataState, DATA_STATES } from '@/utils/dataState'

const props = defineProps({
  modelValue: { type: String, default: 'BTC-USDT' },
  size: { type: String, default: 'small' },
  width: { type: String, default: '160px' },
  ariaLabel: { type: String, default: '选择交易对' },
  placeholder: { type: String, default: '选择交易对' },
  clearable: { type: Boolean, default: false },
  filterable: { type: Boolean, default: true },
  defaultSymbols: {
    type: Array,
    default: () => ['BTC-USDT', 'ETH-USDT', 'SOL-USDT', 'BNB-USDT', 'XRP-USDT', 'ADA-USDT']
  },
  autoLoad: { type: Boolean, default: true },
  prependOptions: {
    type: Array,
    default: () => []
  }
})

const emit = defineEmits(['update:modelValue', 'change', 'symbols-loaded'])
const symbols = ref([...props.defaultSymbols])
// 自选仅提供候选项，不决定历史查询或当前上下文是否合法；保留明确选择及特殊选项。
const symbolOptions = computed(() => {
  const options = new Set(symbols.value)
  if (props.modelValue) options.add(props.modelValue)
  for (const option of props.prependOptions) options.delete(option.value)
  return [...options]
})
const preferenceError = ref(null)
const preferenceDataState = computed(() =>
  createDataState({
    state: preferenceError.value ? DATA_STATES.DEGRADED : DATA_STATES.SUCCESS,
    data: symbols.value,
    errorCode: preferenceError.value ? 'user_symbol_preferences_unavailable' : null,
    retryable: Boolean(preferenceError.value)
  })
)

const formatLabel = (s) => s.replace('-', '/')

const loadUserSymbols = async () => {
  try {
    const res = await getUserSymbolPreferences()
    const selected = Array.isArray(res?.selectedSymbols) ? res.selectedSymbols.filter(Boolean) : []
    if (selected.length === 0) return
    symbols.value = selected
    if (
      !props.modelValue &&
      !props.clearable &&
      !props.prependOptions.some((option) => option.value === props.modelValue)
    ) {
      emit('update:modelValue', symbols.value[0])
    }
    emit('symbols-loaded', symbols.value)
  } catch (error) {
    preferenceError.value = error
    devWarn('加载用户交易对偏好失败，使用默认交易对:', error)
  }
}

onMounted(() => {
  if (props.autoLoad) {
    loadUserSymbols()
  }
})

defineExpose({ symbols, loadUserSymbols, preferenceDataState })
</script>
