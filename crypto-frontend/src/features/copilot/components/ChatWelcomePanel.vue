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
      <div
        v-for="item in quickCommands"
        :key="item.command"
        class="command-card"
        @click="$emit('apply-command', item.command)"
      >
        <el-icon>
          <component :is="resolveIcon(item.icon)" />
        </el-icon>
        <span>{{ item.label }}</span>
      </div>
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
  background: rgba(30, 41, 59, 0.25);
  border: 1px solid rgba(255, 255, 255, 0.04);
  border-radius: 16px;
  padding: 32px;
  backdrop-filter: blur(8px);

  .welcome-icon {
    font-size: 40px;
    color: #a78bfa;
    margin-bottom: 16px;
    text-shadow: 0 0 20px rgba(167, 139, 250, 0.3);
  }

  h3 {
    margin: 0 0 10px 0;
    color: #f1f5f9;
    font-size: 18px;
  }

  p {
    font-size: 12px;
    color: #94a3b8;
    margin: 0 0 24px 0;
    line-height: 1.5;
  }

  .quick-commands {
    display: flex;
    flex-direction: column;
    gap: 10px;

    .command-card {
      background: rgba(15, 23, 42, 0.45);
      border: 1px solid rgba(255, 255, 255, 0.06);
      border-radius: 8px;
      padding: 10px 16px;
      cursor: pointer;
      display: flex;
      align-items: center;
      gap: 10px;
      font-size: 12px;
      color: #cbd5e1;
      transition: all 0.2s ease;

      &:hover {
        border-color: rgba(167, 139, 250, 0.4);
        background: rgba(167, 139, 250, 0.05);
        color: #a78bfa;
        transform: translateY(-2px);
      }
    }
  }
}
</style>
