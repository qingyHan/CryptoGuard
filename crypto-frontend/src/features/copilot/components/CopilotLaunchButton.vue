<template>
  <el-button :type="type" :plain="plain" :size="size" :icon="Cpu" @click="launch">
    <slot>智能研判</slot>
  </el-button>
</template>

<script setup>
import { Cpu } from '@element-plus/icons-vue'
import { useRouter } from 'vue-router'
import { copilotContextToQuery } from '../copilotContext'
import { useCopilotLaunchStore } from '../stores/copilotLaunch'

defineOptions({ name: 'CopilotLaunchButton' })

const props = defineProps({
  context: {
    type: Object,
    default: () => ({})
  },
  type: {
    type: String,
    default: 'default'
  },
  plain: {
    type: Boolean,
    default: true
  },
  size: {
    type: String,
    default: 'default'
  }
})

const emit = defineEmits(['launch'])
const router = useRouter()
const launchStore = useCopilotLaunchStore()

const launch = async () => {
  const context = launchStore.prepare(props.context)
  await router.push({ name: 'Copilot', query: copilotContextToQuery(context) })
  emit('launch', context)
}
</script>
