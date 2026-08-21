<template>
  <div class="welcome-box">
    <div class="welcome-icon">
      <el-icon><Cpu /></el-icon>
    </div>
    <h3>加密资产智能协同大脑</h3>
    <p>
      基于「思考-行动-观察」(ReAct) 推理框架，调用项目内行情 / 告警 / 套利 /
      链上数据进行多轮分析与追因。
    </p>
    <div class="quick-commands">
      <button
        v-for="item in quickCommands"
        :key="item.command"
        type="button"
        class="command-card"
        @click="$emit('apply-command', item.command)"
      >
        <el-icon>
          <component :is="resolveIcon(item.icon)" />
        </el-icon>
        <span>{{ item.label }}</span>
      </button>
    </div>
  </div>
</template>

<script setup>
import { Cpu, Aim, Histogram } from '@element-plus/icons-vue'

defineProps({
  quickCommands: {
    type: Array,
    default: () => []
  }
})

defineEmits(['apply-command'])

const iconMap = {
  Cpu,
  Aim,
  Histogram
}

const resolveIcon = (name) => iconMap[name] || Cpu
</script>

<style scoped lang="scss">
.welcome-box {
  max-width: 520px;
  margin: 60px auto 0 auto;
  text-align: center;
  background: var(--color-bg-card);
  border: 1px solid var(--color-border-light);
  border-radius: var(--radius-2xl);
  padding: 32px;

  .welcome-icon {
    font-size: 40px;
    color: var(--color-cognition);
    margin-bottom: 16px;
  }

  h3 {
    margin: 0 0 10px 0;
    color: var(--color-text-primary);
    font-size: 18px;
  }

  p {
    font-size: 12px;
    color: var(--color-text-tertiary);
    margin: 0 0 24px 0;
    line-height: 1.5;
  }

  .quick-commands {
    display: flex;
    flex-direction: column;
    gap: 10px;

    .command-card {
      width: 100%;
      background: var(--color-bg-hover);
      border: 1px solid var(--color-border-light);
      border-radius: var(--radius-lg);
      padding: 10px 16px;
      cursor: pointer;
      display: flex;
      align-items: center;
      gap: 10px;
      font-size: 12px;
      color: var(--color-text-secondary);
      transition: all var(--duration-base) ease;
      font-family: inherit;
      text-align: left;

      &:hover {
        border-color: var(--color-cognition-border);
        background: var(--color-cognition-bg);
        color: var(--color-cognition);
      }
    }
  }
}
</style>
