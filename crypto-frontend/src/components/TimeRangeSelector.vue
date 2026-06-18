<template>
  <div class="time-range-selector">
    <!-- 快速选择按钮 -->
    <div class="range-presets">
      <button
        v-for="preset in presets"
        :key="preset.value"
        class="preset-btn"
        :class="{ active: modelValue === preset.value && !customMode }"
        @click="selectPreset(preset)"
      >
        {{ preset.label }}
      </button>
      <button
        v-if="allowCustom"
        class="preset-btn"
        :class="{ active: customMode }"
        @click="customMode = !customMode"
      >
        自定义
      </button>
    </div>

    <!-- 自定义日期范围 -->
    <div v-if="customMode && allowCustom" class="custom-range">
      <input
        type="datetime-local"
        class="date-input"
        :value="customStart"
        @change="customStart = $event.target.value"
      />
      <span class="range-sep">→</span>
      <input
        type="datetime-local"
        class="date-input"
        :value="customEnd"
        @change="customEnd = $event.target.value"
      />
      <button class="apply-btn" :disabled="!customStart || !customEnd" @click="applyCustom">
        应用
      </button>
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'

const props = defineProps({
  /** v-model：当前选中的 preset value 或 'custom' */
  modelValue: { type: String, default: '1d' },
  /** 自定义预设列表；不传则使用内置预设 */
  presets: {
    type: Array,
    default: () => [
      { label: '1H', value: '1h', ms: 60 * 60 * 1000 },
      { label: '4H', value: '4h', ms: 4 * 60 * 60 * 1000 },
      { label: '1D', value: '1d', ms: 24 * 60 * 60 * 1000 },
      { label: '7D', value: '7d', ms: 7 * 24 * 60 * 60 * 1000 },
      { label: '30D', value: '30d', ms: 30 * 24 * 60 * 60 * 1000 },
      { label: '90D', value: '90d', ms: 90 * 24 * 60 * 60 * 1000 }
    ]
  },
  /** 是否允许自定义区间 */
  allowCustom: { type: Boolean, default: true }
})

const emit = defineEmits(['update:modelValue', 'change'])

const customMode = ref(props.modelValue === 'custom')
const customStart = ref('')
const customEnd = ref('')

function selectPreset(preset) {
  customMode.value = false
  const end = Date.now()
  const start = end - preset.ms
  emit('update:modelValue', preset.value)
  emit('change', { preset: preset.value, startMs: start, endMs: end })
}

function applyCustom() {
  if (!customStart.value || !customEnd.value) return
  const startMs = new Date(customStart.value).getTime()
  const endMs = new Date(customEnd.value).getTime()
  if (isNaN(startMs) || isNaN(endMs) || startMs >= endMs) return
  emit('update:modelValue', 'custom')
  emit('change', { preset: 'custom', startMs, endMs })
}

watch(
  () => props.modelValue,
  (v) => {
    customMode.value = v === 'custom'
  }
)
</script>

<style scoped>
.time-range-selector {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.range-presets {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.preset-btn {
  padding: 4px 10px;
  border-radius: 4px;
  border: 1px solid var(--border-card, #2a3450);
  background: transparent;
  color: var(--text-secondary, #94a3b8);
  font-size: 12px;
  cursor: pointer;
  transition:
    background 0.15s,
    color 0.15s,
    border-color 0.15s;
}

.preset-btn:hover {
  border-color: #63b3ed;
  color: #63b3ed;
}

.preset-btn.active {
  background: #2b4a7c;
  border-color: #63b3ed;
  color: #63b3ed;
  font-weight: 600;
}

.custom-range {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.date-input {
  padding: 4px 8px;
  border-radius: 4px;
  border: 1px solid var(--border-card, #2a3450);
  background: var(--bg-input, #0e1423);
  color: var(--text-primary, #e2e8f0);
  font-size: 12px;
}

.range-sep {
  color: var(--text-muted, #718096);
  font-size: 12px;
}

.apply-btn {
  padding: 4px 12px;
  border-radius: 4px;
  border: none;
  background: #3182ce;
  color: #fff;
  font-size: 12px;
  cursor: pointer;
}

.apply-btn:hover {
  background: #2b6cb0;
}
.apply-btn:disabled {
  background: #4a5568;
  cursor: not-allowed;
}
</style>
