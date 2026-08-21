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
    <el-option v-for="s in symbols" :key="s" :label="formatLabel(s)" :value="s" />
  </el-select>
</template>

<script setup>
import { ref, onMounted } from 'vue'
import { getUserSymbolPreferences } from '@/api/userPreference'
import { devWarn } from '@/utils/devLog'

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

const formatLabel = (s) => s.replace('-', '/')

const loadUserSymbols = async () => {
  try {
    const res = await getUserSymbolPreferences()
    const selected = Array.isArray(res?.selectedSymbols) ? res.selectedSymbols.filter(Boolean) : []
    if (selected.length === 0) return
    symbols.value = selected
    if (!symbols.value.includes(props.modelValue)) {
      emit('update:modelValue', symbols.value[0])
    }
    emit('symbols-loaded', symbols.value)
  } catch (error) {
    devWarn('加载用户交易对偏好失败，使用默认交易对:', error)
  }
}

onMounted(() => {
  if (props.autoLoad) {
    loadUserSymbols()
  }
})

defineExpose({ symbols, loadUserSymbols })
</script>
